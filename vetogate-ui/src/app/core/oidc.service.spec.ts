import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { authInterceptor } from './auth.interceptor';
import { AuthService, OIDC_SESSION_STORAGE_KEY } from './auth.service';
import { BrowserLocation } from './browser-location';
import { OidcConfig } from './models';
import { OIDC_PENDING_STORAGE_KEY, OidcService, SilentLoginRequiredError } from './oidc.service';
import { createCodeChallenge } from './pkce';

function encodeBase64Url(input: string): string {
  const bytes = new TextEncoder().encode(input);
  let binary = '';
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function makeValidJwt(sub: string, scope = 'vetogate:approve'): string {
  const header = encodeBase64Url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
  const payload = encodeBase64Url(
    JSON.stringify({
      sub,
      exp: Math.floor(Date.now() / 1000) + 3600,
      scope,
    }),
  );
  return `${header}.${payload}.sig`;
}

const OIDC_CONFIG: OidcConfig = {
  issuer: 'https://idp.example.com/realms/vetogate',
  clientId: 'vetogate-ui',
  scope: 'openid vetogate:approve',
};

const DISCOVERY_URL = 'https://idp.example.com/realms/vetogate/.well-known/openid-configuration';
const AUTH_ENDPOINT = 'https://idp.example.com/realms/vetogate/protocol/openid-connect/auth';
const TOKEN_ENDPOINT = 'https://idp.example.com/realms/vetogate/protocol/openid-connect/token';
const END_SESSION_ENDPOINT = 'https://idp.example.com/realms/vetogate/protocol/openid-connect/logout';

class FakeBrowserLocation {
  currentOrigin = 'https://app.example.com';
  readonly assignedUrls: string[] = [];

  origin(): string {
    return this.currentOrigin;
  }

  assign(url: string): void {
    this.assignedUrls.push(url);
  }
}

describe('OidcService', () => {
  let service: OidcService;
  let auth: AuthService;
  let httpMock: HttpTestingController;
  let fakeLocation: FakeBrowserLocation;

  beforeEach(() => {
    sessionStorage.clear();
    fakeLocation = new FakeBrowserLocation();

    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
        { provide: BrowserLocation, useValue: fakeLocation },
      ],
    });

    service = TestBed.inject(OidcService);
    auth = TestBed.inject(AuthService);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.verify();
    sessionStorage.clear();
  });

  it('beginLogin builds the authorize URL with all PKCE params and stores pending state', async () => {
    const returnUrl = '/550e8400-e29b-41d4-a716-446655440000';
    const promise = service.beginLogin(OIDC_CONFIG, returnUrl);

    const discoveryReq = httpMock.expectOne(DISCOVERY_URL);
    expect(discoveryReq.request.method).toBe('GET');
    discoveryReq.flush({
      issuer: 'https://idp.example.com/realms/vetogate/',
      authorization_endpoint: AUTH_ENDPOINT,
      token_endpoint: TOKEN_ENDPOINT,
      code_challenge_methods_supported: ['S256'],
    });

    await promise;

    expect(fakeLocation.assignedUrls).toHaveLength(1);
    const assigned = new URL(fakeLocation.assignedUrls[0]);
    expect(`${assigned.origin}${assigned.pathname}`).toBe(AUTH_ENDPOINT);

    const rawPending = sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY);
    expect(rawPending).not.toBeNull();
    const pending = JSON.parse(rawPending!) as Record<string, unknown>;

    expect(pending['tokenEndpoint']).toBe(TOKEN_ENDPOINT);
    expect(pending['clientId']).toBe('vetogate-ui');
    expect(pending['redirectUri']).toBe('https://app.example.com/approvals/callback');
    expect(pending['returnUrl']).toBe(returnUrl);
    expect(typeof pending['verifier']).toBe('string');
    expect(typeof pending['state']).toBe('string');
    expect(typeof pending['nonce']).toBe('string');
    expect(typeof pending['createdAt']).toBe('number');

    const expectedChallenge = await createCodeChallenge(pending['verifier'] as string);
    expect(assigned.searchParams.get('response_type')).toBe('code');
    expect(assigned.searchParams.get('client_id')).toBe('vetogate-ui');
    expect(assigned.searchParams.get('redirect_uri')).toBe(
      'https://app.example.com/approvals/callback',
    );
    expect(assigned.searchParams.get('scope')).toBe('openid vetogate:approve');
    expect(assigned.searchParams.get('state')).toBe(pending['state']);
    expect(assigned.searchParams.get('nonce')).toBe(pending['nonce']);
    expect(assigned.searchParams.get('code_challenge')).toBe(expectedChallenge);
    expect(assigned.searchParams.get('code_challenge_method')).toBe('S256');
  });

  it('rejects discovery documents with a mismatched issuer', async () => {
    const promise = service.beginLogin(OIDC_CONFIG, '/');
    const assertion = expect(promise).rejects.toThrow(/issuer/i);

    httpMock.expectOne(DISCOVERY_URL).flush({
      issuer: 'https://evil.example.com/realms/vetogate',
      authorization_endpoint: AUTH_ENDPOINT,
      token_endpoint: TOKEN_ENDPOINT,
    });

    await assertion;
    expect(fakeLocation.assignedUrls).toHaveLength(0);
    expect(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)).toBeNull();
  });

  it('rejects discovery documents with a cross-origin token endpoint', async () => {
    const promise = service.beginLogin(OIDC_CONFIG, '/');
    const assertion = expect(promise).rejects.toThrow(/token_endpoint/i);

    httpMock.expectOne(DISCOVERY_URL).flush({
      issuer: OIDC_CONFIG.issuer,
      authorization_endpoint: AUTH_ENDPOINT,
      token_endpoint: 'https://evil.example.com/token',
    });

    await assertion;
    expect(fakeLocation.assignedUrls).toHaveLength(0);
    expect(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)).toBeNull();
  });

  it('rejects discovery documents that omit S256 from code_challenge_methods_supported', async () => {
    const promise = service.beginLogin(OIDC_CONFIG, '/');
    const assertion = expect(promise).rejects.toThrow(/S256/i);

    httpMock.expectOne(DISCOVERY_URL).flush({
      issuer: OIDC_CONFIG.issuer,
      authorization_endpoint: AUTH_ENDPOINT,
      token_endpoint: TOKEN_ENDPOINT,
      code_challenge_methods_supported: ['plain'],
    });

    await assertion;
    expect(fakeLocation.assignedUrls).toHaveLength(0);
  });

  it('completeLogin posts form body without Authorization header, sets token, and returns returnUrl', async () => {
    // Seed an existing token to prove the interceptor does not leak it to the token endpoint.
    auth.setToken(makeValidJwt('existing-user'));

    sessionStorage.setItem(
      OIDC_PENDING_STORAGE_KEY,
      JSON.stringify({
        state: 'state-123',
        verifier: 'verifier-456',
        nonce: 'nonce-789',
        tokenEndpoint: TOKEN_ENDPOINT,
        clientId: 'vetogate-ui',
        redirectUri: 'https://app.example.com/approvals/callback',
        returnUrl: '/550e8400-e29b-41d4-a716-446655440000',
        createdAt: Date.now(),
      }),
    );

    const newToken = makeValidJwt('alice', 'vetogate:approve vetogate:audit');
    const promise = service.completeLogin({ code: 'auth-code-xyz', state: 'state-123' });

    const tokenReq = httpMock.expectOne(TOKEN_ENDPOINT);
    expect(tokenReq.request.method).toBe('POST');
    expect(tokenReq.request.headers.get('Content-Type')).toBe(
      'application/x-www-form-urlencoded',
    );
    expect(tokenReq.request.headers.has('Authorization')).toBe(false);

    const form = new URLSearchParams(tokenReq.request.body as string);
    expect(form.get('grant_type')).toBe('authorization_code');
    expect(form.get('code')).toBe('auth-code-xyz');
    expect(form.get('redirect_uri')).toBe('https://app.example.com/approvals/callback');
    expect(form.get('client_id')).toBe('vetogate-ui');
    expect(form.get('code_verifier')).toBe('verifier-456');

    tokenReq.flush({
      access_token: newToken,
      token_type: 'bearer',
    });

    const returnUrl = await promise;
    expect(returnUrl).toBe('/550e8400-e29b-41d4-a716-446655440000');
    expect(auth.token()).toBe(newToken);
    expect(auth.subject()).toBe('alice');
    expect(auth.hasAuditScope()).toBe(true);
    expect(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)).toBeNull();
  });

  it('rejects state mismatch and removes the pending record', async () => {
    sessionStorage.setItem(
      OIDC_PENDING_STORAGE_KEY,
      JSON.stringify({
        state: 'expected-state',
        verifier: 'verifier-456',
        nonce: 'nonce-789',
        tokenEndpoint: TOKEN_ENDPOINT,
        clientId: 'vetogate-ui',
        redirectUri: 'https://app.example.com/approvals/callback',
        returnUrl: '/',
        createdAt: Date.now(),
      }),
    );

    await expect(
      service.completeLogin({ code: 'auth-code-xyz', state: 'wrong-state' }),
    ).rejects.toThrow(/state/i);
    expect(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)).toBeNull();
  });

  it('rejects when no pending record exists', async () => {
    await expect(
      service.completeLogin({ code: 'auth-code-xyz', state: 'any-state' }),
    ).rejects.toThrow(/pending/i);
    expect(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)).toBeNull();
  });

  it('rejects expired pending records older than 10 minutes and removes them', async () => {
    sessionStorage.setItem(
      OIDC_PENDING_STORAGE_KEY,
      JSON.stringify({
        state: 'state-123',
        verifier: 'verifier-456',
        nonce: 'nonce-789',
        tokenEndpoint: TOKEN_ENDPOINT,
        clientId: 'vetogate-ui',
        redirectUri: 'https://app.example.com/approvals/callback',
        returnUrl: '/',
        createdAt: Date.now() - 11 * 60 * 1000,
      }),
    );

    await expect(
      service.completeLogin({ code: 'auth-code-xyz', state: 'state-123' }),
    ).rejects.toThrow(/expired/i);
    expect(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)).toBeNull();
  });

  it('rejects error=access_denied with description and removes the pending record', async () => {
    sessionStorage.setItem(
      OIDC_PENDING_STORAGE_KEY,
      JSON.stringify({
        state: 'state-123',
        verifier: 'verifier-456',
        nonce: 'nonce-789',
        tokenEndpoint: TOKEN_ENDPOINT,
        clientId: 'vetogate-ui',
        redirectUri: 'https://app.example.com/approvals/callback',
        returnUrl: '/',
        createdAt: Date.now(),
      }),
    );

    await expect(
      service.completeLogin({
        error: 'access_denied',
        errorDescription: 'User cancelled consent',
        state: 'state-123',
      }),
    ).rejects.toThrow(/User cancelled consent/);
    expect(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)).toBeNull();
  });

  it('rejects missing authorization code and removes the pending record', async () => {
    sessionStorage.setItem(
      OIDC_PENDING_STORAGE_KEY,
      JSON.stringify({
        state: 'state-123',
        verifier: 'verifier-456',
        nonce: 'nonce-789',
        tokenEndpoint: TOKEN_ENDPOINT,
        clientId: 'vetogate-ui',
        redirectUri: 'https://app.example.com/approvals/callback',
        returnUrl: '/',
        createdAt: Date.now(),
      }),
    );

    await expect(service.completeLogin({ state: 'state-123' })).rejects.toThrow(/code/i);
    expect(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)).toBeNull();
  });

  function seedPending(overrides: Record<string, unknown> = {}): void {
    sessionStorage.setItem(
      OIDC_PENDING_STORAGE_KEY,
      JSON.stringify({
        state: 'state-123',
        verifier: 'verifier-456',
        nonce: 'nonce-789',
        tokenEndpoint: TOKEN_ENDPOINT,
        clientId: 'vetogate-ui',
        redirectUri: 'https://app.example.com/approvals/callback',
        returnUrl: '/audit',
        createdAt: Date.now(),
        ...overrides,
      }),
    );
  }

  async function beginWithDiscovery(
    options: { silent?: boolean },
    discoveryExtra: Record<string, unknown> = {},
  ): Promise<URL> {
    const promise = service.beginLogin(OIDC_CONFIG, '/audit', options);
    httpMock.expectOne(DISCOVERY_URL).flush({
      issuer: 'https://idp.example.com/realms/vetogate',
      authorization_endpoint: AUTH_ENDPOINT,
      token_endpoint: TOKEN_ENDPOINT,
      ...discoveryExtra,
    });
    await promise;
    return new URL(fakeLocation.assignedUrls[fakeLocation.assignedUrls.length - 1]);
  }

  it('silent beginLogin asks for prompt=none and remembers the end-session endpoint', async () => {
    const assigned = await beginWithDiscovery(
      { silent: true },
      { end_session_endpoint: END_SESSION_ENDPOINT },
    );

    expect(assigned.searchParams.get('prompt')).toBe('none');
    const pending = JSON.parse(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)!) as Record<
      string,
      unknown
    >;
    expect(pending['silent']).toBe(true);
    expect(pending['endSessionEndpoint']).toBe(END_SESSION_ENDPOINT);
  });

  it('interactive beginLogin does not send prompt', async () => {
    const assigned = await beginWithDiscovery({});
    expect(assigned.searchParams.has('prompt')).toBe(false);
  });

  it('ignores an end-session endpoint on another origin', async () => {
    await beginWithDiscovery({}, { end_session_endpoint: 'https://evil.example/logout' });
    const pending = JSON.parse(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)!) as Record<
      string,
      unknown
    >;
    expect(pending['endSessionEndpoint']).toBeNull();
  });

  it('maps login_required after a silent attempt to SilentLoginRequiredError with the returnUrl', async () => {
    seedPending({ silent: true });

    const error = await service
      .completeLogin({ state: 'state-123', error: 'login_required' })
      .catch((e: unknown) => e);

    expect(error).toBeInstanceOf(SilentLoginRequiredError);
    expect((error as SilentLoginRequiredError).returnUrl).toBe('/audit');
    expect(sessionStorage.getItem(OIDC_PENDING_STORAGE_KEY)).toBeNull();
  });

  it('keeps login_required as a normal error after an interactive attempt', async () => {
    seedPending({ silent: false });

    const error = await service
      .completeLogin({ state: 'state-123', error: 'login_required' })
      .catch((e: unknown) => e);

    expect(error).toBeInstanceOf(Error);
    expect(error).not.toBeInstanceOf(SilentLoginRequiredError);
  });

  it('stores the id_token and end-session endpoint after sign-in', async () => {
    seedPending({ endSessionEndpoint: END_SESSION_ENDPOINT });
    const promise = service.completeLogin({ code: 'auth-code-xyz', state: 'state-123' });
    httpMock
      .expectOne(TOKEN_ENDPOINT)
      .flush({ access_token: makeValidJwt('alice'), token_type: 'Bearer', id_token: 'id.token.value' });
    await promise;

    expect(auth.oidcSession()).toEqual({
      clientId: 'vetogate-ui',
      idToken: 'id.token.value',
      endSessionEndpoint: END_SESSION_ENDPOINT,
    });
  });

  it('beginLogout signs out at the identity provider with id_token_hint', () => {
    auth.setToken(makeValidJwt('alice'));
    auth.setOidcSession({
      clientId: 'vetogate-ui',
      idToken: 'id.token.value',
      endSessionEndpoint: END_SESSION_ENDPOINT,
    });

    expect(service.beginLogout()).toBe(true);

    const assigned = new URL(fakeLocation.assignedUrls[0]);
    expect(`${assigned.origin}${assigned.pathname}`).toBe(END_SESSION_ENDPOINT);
    expect(assigned.searchParams.get('id_token_hint')).toBe('id.token.value');
    expect(assigned.searchParams.get('client_id')).toBe('vetogate-ui');
    expect(assigned.searchParams.get('post_logout_redirect_uri')).toBe(
      'https://app.example.com/approvals/login',
    );
    expect(auth.token()).toBeNull();
    expect(sessionStorage.getItem(OIDC_SESSION_STORAGE_KEY)).toBeNull();
  });

  it('beginLogout only signs out locally without an end-session endpoint or id_token', () => {
    auth.setToken(makeValidJwt('alice'));
    auth.setOidcSession({ clientId: 'vetogate-ui', idToken: null, endSessionEndpoint: END_SESSION_ENDPOINT });

    expect(service.beginLogout()).toBe(false);
    expect(fakeLocation.assignedUrls).toHaveLength(0);
    expect(auth.token()).toBeNull();
  });
});
