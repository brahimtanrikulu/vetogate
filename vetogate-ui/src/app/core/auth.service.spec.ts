import { TestBed } from '@angular/core/testing';
import { AuthService, sanitizeReturnUrl } from './auth.service';

function encodeBase64Url(input: string): string {
  const bytes = new TextEncoder().encode(input);
  let binary = '';
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function makeJwt(payload: Record<string, unknown>): string {
  const header = encodeBase64Url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const body = encodeBase64Url(JSON.stringify(payload));
  return `${header}.${body}.sig-part`;
}

describe('AuthService', () => {
  beforeEach(() => {
    sessionStorage.clear();
    localStorage.clear();
    TestBed.configureTestingModule({});
  });

  afterEach(() => {
    sessionStorage.clear();
    localStorage.clear();
  });

  it('stores a valid token in sessionStorage and reads sub and scope', () => {
    const service = TestBed.inject(AuthService);
    const futureExp = Math.floor(Date.now() / 1000) + 3600;
    const token = makeJwt({ sub: 'ayşe', exp: futureExp, scope: 'vetogate:approve openid' });

    const result = service.setToken(token);

    expect(result.ok).toBe(true);
    expect(service.subject()).toBe('ayşe');
    expect(service.hasApproveScope()).toBe(true);
    expect(service.hasAuditScope()).toBe(false);
    expect(service.isAuthenticated()).toBe(true);
    expect(sessionStorage.getItem('vetogate.auth.token')).toBe(token);
    expect(localStorage.length).toBe(0);
  });

  it('recognizes vetogate:audit scope from JWT claims', () => {
    const service = TestBed.inject(AuthService);
    const futureExp = Math.floor(Date.now() / 1000) + 3600;
    const token = makeJwt({
      sub: 'auditor',
      exp: futureExp,
      scope: 'vetogate:approve vetogate:admin vetogate:audit',
    });

    const result = service.setToken(token);

    expect(result.ok).toBe(true);
    expect(service.hasApproveScope()).toBe(true);
    expect(service.hasAuditScope()).toBe(true);
  });

  it('reads optional tenant claim when present and returns null when absent or blank', () => {
    const service = TestBed.inject(AuthService);
    const futureExp = Math.floor(Date.now() / 1000) + 3600;

    service.setToken(makeJwt({ sub: 'mehmet', exp: futureExp, scope: 'vetogate:approve' }));
    expect(service.tenant()).toBeNull();

    service.setToken(makeJwt({ sub: 'mehmet', exp: futureExp, scope: 'vetogate:approve', tenant: '   ' }));
    expect(service.tenant()).toBeNull();

    service.setToken(makeJwt({ sub: 'mehmet', exp: futureExp, scope: 'vetogate:approve', tenant: 'acme' }));
    expect(service.tenant()).toBe('acme');

    service.logout();
    expect(service.tenant()).toBeNull();
  });

  it('rejects expired tokens', () => {
    const service = TestBed.inject(AuthService);
    const pastExp = Math.floor(Date.now() / 1000) - 60;
    const expiredToken = makeJwt({ sub: 'mehmet', exp: pastExp, scope: 'vetogate:approve' });

    const result = service.setToken(expiredToken);

    expect(result.ok).toBe(false);
    expect(service.isAuthenticated()).toBe(false);
    expect(service.token()).toBeNull();
    expect(sessionStorage.getItem('vetogate.auth.token')).toBeNull();
  });

  it('rejects malformed tokens', () => {
    const service = TestBed.inject(AuthService);

    expect(service.setToken('not-a-jwt').ok).toBe(false);
    expect(service.setToken('a.b').ok).toBe(false);
    expect(service.setToken('a.!!!.c').ok).toBe(false);
    expect(service.setToken(makeJwt({ exp: Math.floor(Date.now() / 1000) + 60 })).ok).toBe(false);
    expect(service.isAuthenticated()).toBe(false);
  });

  it('clears sessionStorage on logout', () => {
    const service = TestBed.inject(AuthService);
    const futureExp = Math.floor(Date.now() / 1000) + 3600;
    service.setToken(makeJwt({ sub: 'mehmet', exp: futureExp, scope: 'vetogate:approve' }));
    sessionStorage.setItem('vetogate.oidc.pending', '{"state":"abc"}');

    service.logout();

    expect(service.token()).toBeNull();
    expect(service.subject()).toBeNull();
    expect(service.isAuthenticated()).toBe(false);
    expect(sessionStorage.getItem('vetogate.auth.token')).toBeNull();
    expect(sessionStorage.getItem('vetogate.oidc.pending')).toBeNull();
  });

  it('discards an expired token restored from sessionStorage', () => {
    const pastExp = Math.floor(Date.now() / 1000) - 10;
    const expiredToken = makeJwt({ sub: 'eski', exp: pastExp });
    sessionStorage.setItem('vetogate.auth.token', expiredToken);

    const service = TestBed.inject(AuthService);

    expect(service.isAuthenticated()).toBe(false);
    expect(service.token()).toBeNull();
    expect(sessionStorage.getItem('vetogate.auth.token')).toBeNull();
  });
});

describe('sanitizeReturnUrl', () => {
  it('allows internal relative paths and rejects external or protocol-relative URLs', () => {
    expect(sanitizeReturnUrl('/550e8400-e29b-41d4-a716-446655440000')).toBe(
      '/550e8400-e29b-41d4-a716-446655440000',
    );
    expect(sanitizeReturnUrl('//evil.example')).toBe('/');
    expect(sanitizeReturnUrl('https://evil.example/steal')).toBe('/');
    expect(sanitizeReturnUrl('http://evil.example')).toBe('/');
    expect(sanitizeReturnUrl('/\\evil.example')).toBe('/');
    expect(sanitizeReturnUrl('/login?returnUrl=/')).toBe('/');
    expect(sanitizeReturnUrl(null)).toBe('/');
  });

  it('expire() asks the login page to renew only sessions that came from single sign-on', () => {
    const service = TestBed.inject(AuthService);
    const futureExp = Math.floor(Date.now() / 1000) + 3600;

    service.setToken(makeJwt({ sub: 'pasted', exp: futureExp }));
    service.expire();
    expect(service.consumeOidcResume()).toBe(false);

    service.setToken(makeJwt({ sub: 'sso-user', exp: futureExp }));
    service.setOidcSession({ clientId: 'vetogate-ui', idToken: 'id', endSessionEndpoint: null });
    service.expire();

    expect(service.token()).toBeNull();
    expect(service.oidcSession()).toBeNull();
    expect(service.consumeOidcResume()).toBe(true);
    expect(service.consumeOidcResume()).toBe(false);
  });

  it('logout() clears the single sign-on record and any pending renewal', () => {
    const service = TestBed.inject(AuthService);
    service.setOidcSession({ clientId: 'vetogate-ui', idToken: 'id', endSessionEndpoint: null });
    sessionStorage.setItem('vetogate.oidc.resume', '1');

    service.logout();

    expect(service.oidcSession()).toBeNull();
    expect(service.consumeOidcResume()).toBe(false);
  });
});
