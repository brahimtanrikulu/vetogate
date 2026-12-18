import { HttpClient, HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import { AuthService, sanitizeReturnUrl } from './auth.service';
import { BrowserLocation } from './browser-location';
import { OidcConfig } from './models';
import { createCodeChallenge, createCodeVerifier, randomUrlSafe } from './pkce';

export const OIDC_PENDING_STORAGE_KEY = 'vetogate.oidc.pending';

const MAX_PENDING_AGE_MS = 10 * 60 * 1000;
const CALLBACK_PATH = '/approvals/callback';
const POST_LOGOUT_PATH = '/approvals/login';

// Errors an identity provider returns to prompt=none when the user must interact.
const INTERACTION_REQUIRED_ERRORS = new Set([
  'login_required',
  'interaction_required',
  'consent_required',
  'account_selection_required',
]);

/** A silent sign-in (prompt=none) could not finish because the user has to sign in again. */
export class SilentLoginRequiredError extends Error {
  constructor(readonly returnUrl: string) {
    super('Your session has ended. Sign in again.');
    this.name = 'SilentLoginRequiredError';
  }
}

export interface BeginLoginOptions {
  /** Ask the identity provider not to show any page (prompt=none). */
  readonly silent?: boolean;
}

export interface OidcCallbackParams {
  readonly code?: string | null;
  readonly state?: string | null;
  readonly error?: string | null;
  readonly errorDescription?: string | null;
}

interface OidcPendingRecord {
  readonly state: string;
  readonly verifier: string;
  readonly nonce: string;
  readonly tokenEndpoint: string;
  readonly clientId: string;
  readonly redirectUri: string;
  readonly returnUrl: string;
  readonly createdAt: number;
  readonly silent: boolean;
  readonly endSessionEndpoint: string | null;
}

interface ValidatedDiscovery {
  readonly authorizationEndpoint: URL;
  readonly tokenEndpoint: URL;
  readonly endSessionEndpoint: URL | null;
}

function stripSingleTrailingSlash(value: string): string {
  return value.endsWith('/') ? value.slice(0, -1) : value;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function parseHttpUrl(raw: unknown, label: string): URL {
  if (typeof raw !== 'string' || raw.trim().length === 0) {
    throw new Error(`OIDC ${label} is missing or invalid.`);
  }
  let parsed: URL;
  try {
    parsed = new URL(raw.trim());
  } catch {
    throw new Error(`OIDC ${label} must be a valid absolute URL.`);
  }
  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
    throw new Error(`OIDC ${label} must use the http or https scheme.`);
  }
  return parsed;
}

function parseDiscoveryDocument(
  rawDoc: unknown,
  normalizedConfiguredIssuer: string,
  configuredIssuerOrigin: string,
): ValidatedDiscovery {
  if (!isRecord(rawDoc)) {
    throw new Error('OIDC discovery document is not a valid JSON object.');
  }

  const docIssuer = rawDoc['issuer'];
  if (typeof docIssuer !== 'string' || docIssuer.trim().length === 0) {
    throw new Error('OIDC discovery document is missing the issuer field.');
  }
  if (stripSingleTrailingSlash(docIssuer.trim()) !== normalizedConfiguredIssuer) {
    throw new Error('OIDC discovery issuer does not match the configured issuer.');
  }

  const authorizationEndpoint = parseHttpUrl(
    rawDoc['authorization_endpoint'],
    'authorization_endpoint',
  );
  if (authorizationEndpoint.origin !== configuredIssuerOrigin) {
    throw new Error('OIDC authorization_endpoint must have the same origin as the issuer.');
  }

  const tokenEndpoint = parseHttpUrl(rawDoc['token_endpoint'], 'token_endpoint');
  if (tokenEndpoint.origin !== configuredIssuerOrigin) {
    throw new Error('OIDC token_endpoint must have the same origin as the issuer.');
  }

  const supportedMethods = rawDoc['code_challenge_methods_supported'];
  if (supportedMethods !== undefined && supportedMethods !== null) {
    if (!Array.isArray(supportedMethods) || !supportedMethods.includes('S256')) {
      throw new Error('OIDC provider does not support PKCE S256 code challenges.');
    }
  }

  // Optional. Ignored unless it is a valid URL on the issuer's origin.
  let endSessionEndpoint: URL | null = null;
  const rawEndSession = rawDoc['end_session_endpoint'];
  if (rawEndSession !== undefined && rawEndSession !== null) {
    try {
      const parsed = parseHttpUrl(rawEndSession, 'end_session_endpoint');
      endSessionEndpoint = parsed.origin === configuredIssuerOrigin ? parsed : null;
    } catch {
      endSessionEndpoint = null;
    }
  }

  return { authorizationEndpoint, tokenEndpoint, endSessionEndpoint };
}

function parsePendingRecord(raw: string): OidcPendingRecord | null {
  try {
    const parsed: unknown = JSON.parse(raw);
    if (!isRecord(parsed)) {
      return null;
    }
    const state = parsed['state'];
    const verifier = parsed['verifier'];
    const nonce = parsed['nonce'];
    const tokenEndpoint = parsed['tokenEndpoint'];
    const clientId = parsed['clientId'];
    const redirectUri = parsed['redirectUri'];
    const returnUrl = parsed['returnUrl'];
    const createdAt = parsed['createdAt'];
    const silent = parsed['silent'];
    const endSessionEndpoint = parsed['endSessionEndpoint'];

    if (
      typeof state !== 'string' ||
      state.length === 0 ||
      typeof verifier !== 'string' ||
      verifier.length === 0 ||
      typeof nonce !== 'string' ||
      nonce.length === 0 ||
      typeof tokenEndpoint !== 'string' ||
      tokenEndpoint.length === 0 ||
      typeof clientId !== 'string' ||
      clientId.length === 0 ||
      typeof redirectUri !== 'string' ||
      redirectUri.length === 0 ||
      typeof returnUrl !== 'string' ||
      typeof createdAt !== 'number' ||
      !Number.isFinite(createdAt)
    ) {
      return null;
    }

    return {
      state,
      verifier,
      nonce,
      tokenEndpoint,
      clientId,
      redirectUri,
      returnUrl,
      createdAt,
      silent: silent === true,
      endSessionEndpoint:
        typeof endSessionEndpoint === 'string' && endSessionEndpoint.length > 0
          ? endSessionEndpoint
          : null,
    };
  } catch {
    return null;
  }
}

function describeHttpError(error: unknown, fallback: string): string {
  if (!(error instanceof HttpErrorResponse)) {
    return error instanceof Error && error.message.trim().length > 0 ? error.message : fallback;
  }
  if (error.status === 0) {
    return 'Unable to reach the identity provider. Check your network connection.';
  }
  const body: unknown = error.error;
  if (isRecord(body)) {
    const oauthDescription = body['error_description'];
    const oauthError = body['error'];
    if (typeof oauthDescription === 'string' && oauthDescription.trim().length > 0) {
      if (typeof oauthError === 'string' && oauthError.trim().length > 0) {
        return `${oauthError.trim()}: ${oauthDescription.trim()}`;
      }
      return oauthDescription.trim();
    }
    if (typeof oauthError === 'string' && oauthError.trim().length > 0) {
      return `Identity provider error: ${oauthError.trim()}.`;
    }
  }
  return `${fallback} (HTTP ${error.status}).`;
}

@Injectable({ providedIn: 'root' })
export class OidcService {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  private readonly browserLocation = inject(BrowserLocation);

  async beginLogin(
    config: OidcConfig,
    returnUrl: string,
    options: BeginLoginOptions = {},
  ): Promise<void> {
    const normalizedIssuer = stripSingleTrailingSlash(config.issuer.trim());
    const issuerUrl = parseHttpUrl(normalizedIssuer, 'issuer');
    const clientId = config.clientId.trim();
    if (clientId.length === 0) {
      throw new Error('OIDC clientId is missing.');
    }

    const discoveryUrl = `${normalizedIssuer}/.well-known/openid-configuration`;
    let discoveryDoc: unknown;
    try {
      discoveryDoc = await firstValueFrom(this.http.get<unknown>(discoveryUrl));
    } catch (error: unknown) {
      throw new Error(describeHttpError(error, 'Failed to load OIDC discovery configuration'));
    }

    const discovery = parseDiscoveryDocument(discoveryDoc, normalizedIssuer, issuerUrl.origin);

    const verifier = createCodeVerifier();
    const challenge = await createCodeChallenge(verifier);
    const state = randomUrlSafe(16);
    const nonce = randomUrlSafe(16);
    const redirectUri = `${stripSingleTrailingSlash(this.browserLocation.origin())}${CALLBACK_PATH}`;
    const safeReturnUrl = sanitizeReturnUrl(returnUrl);

    const pending: OidcPendingRecord = {
      state,
      verifier,
      nonce,
      tokenEndpoint: discovery.tokenEndpoint.toString(),
      clientId,
      redirectUri,
      returnUrl: safeReturnUrl,
      createdAt: Date.now(),
      silent: options.silent === true,
      endSessionEndpoint: discovery.endSessionEndpoint?.toString() ?? null,
    };

    this.writePendingRecord(pending);

    const authorizeUrl = new URL(discovery.authorizationEndpoint.toString());
    const params = new URLSearchParams(authorizeUrl.search);
    params.set('response_type', 'code');
    params.set('client_id', clientId);
    params.set('redirect_uri', redirectUri);
    params.set('scope', config.scope);
    params.set('state', state);
    params.set('nonce', nonce);
    params.set('code_challenge', challenge);
    params.set('code_challenge_method', 'S256');
    if (options.silent === true) {
      params.set('prompt', 'none');
    }
    authorizeUrl.search = params.toString();

    this.browserLocation.assign(authorizeUrl.toString());
  }

  async completeLogin(params: OidcCallbackParams): Promise<string> {
    const pending = this.consumePendingRecord();

    const errorCode = params.error?.trim() ?? '';
    if (pending !== null && pending.silent && INTERACTION_REQUIRED_ERRORS.has(errorCode)) {
      throw new SilentLoginRequiredError(sanitizeReturnUrl(pending.returnUrl));
    }
    if (errorCode.length > 0) {
      const description = params.errorDescription?.trim() ?? '';
      const message =
        description.length > 0
          ? `Sign-in failed (${errorCode}): ${description}`
          : `Sign-in failed (${errorCode}).`;
      throw new Error(message);
    }

    if (pending === null) {
      throw new Error('No pending sign-in session was found. Please sign in again.');
    }

    if (Date.now() - pending.createdAt > MAX_PENDING_AGE_MS) {
      throw new Error('Sign-in session expired. Please sign in again.');
    }

    const state = params.state?.trim() ?? '';
    if (state.length === 0 || state !== pending.state) {
      throw new Error('Sign-in state mismatch. Please sign in again.');
    }

    const code = params.code?.trim() ?? '';
    if (code.length === 0) {
      throw new Error('Authorization code is missing from the sign-in response.');
    }

    const formBody = new URLSearchParams({
      grant_type: 'authorization_code',
      code,
      redirect_uri: pending.redirectUri,
      client_id: pending.clientId,
      code_verifier: pending.verifier,
    }).toString();

    const headers = new HttpHeaders({
      'Content-Type': 'application/x-www-form-urlencoded',
    });

    let tokenResponse: unknown;
    try {
      tokenResponse = await firstValueFrom(
        this.http.post<unknown>(pending.tokenEndpoint, formBody, { headers }),
      );
    } catch (error: unknown) {
      throw new Error(describeHttpError(error, 'Failed to exchange authorization code for token'));
    }

    if (!isRecord(tokenResponse)) {
      throw new Error('Token endpoint returned an invalid response.');
    }

    const tokenType = tokenResponse['token_type'];
    if (tokenType !== undefined && tokenType !== null) {
      if (typeof tokenType !== 'string' || tokenType.trim().toLowerCase() !== 'bearer') {
        throw new Error('Token endpoint returned an unsupported token_type; expected Bearer.');
      }
    }

    const accessToken = tokenResponse['access_token'];
    if (typeof accessToken !== 'string' || accessToken.trim().length === 0) {
      throw new Error('Token endpoint response is missing an access_token.');
    }

    const validation = this.auth.setToken(accessToken);
    if (!validation.ok) {
      throw new Error(validation.error);
    }

    const idToken = tokenResponse['id_token'];
    this.auth.setOidcSession({
      clientId: pending.clientId,
      idToken: typeof idToken === 'string' && idToken.trim().length > 0 ? idToken.trim() : null,
      endSessionEndpoint: pending.endSessionEndpoint,
    });

    return sanitizeReturnUrl(pending.returnUrl);
  }

  /**
   * Signs out locally and, when the identity provider supports it, at the identity provider too
   * (OpenID Connect RP-initiated logout). Returns true when the browser is being redirected.
   */
  beginLogout(): boolean {
    const session = this.auth.oidcSession();
    this.auth.logout();
    if (session === null || session.endSessionEndpoint === null || session.idToken === null) {
      return false;
    }
    let logoutUrl: URL;
    try {
      logoutUrl = new URL(session.endSessionEndpoint);
    } catch {
      return false;
    }
    const params = new URLSearchParams(logoutUrl.search);
    params.set('id_token_hint', session.idToken);
    params.set('client_id', session.clientId);
    params.set(
      'post_logout_redirect_uri',
      `${stripSingleTrailingSlash(this.browserLocation.origin())}${POST_LOGOUT_PATH}`,
    );
    logoutUrl.search = params.toString();
    this.browserLocation.assign(logoutUrl.toString());
    return true;
  }

  private writePendingRecord(record: OidcPendingRecord): void {
    try {
      if (!globalThis.sessionStorage) {
        throw new Error('sessionStorage is unavailable.');
      }
      globalThis.sessionStorage.setItem(OIDC_PENDING_STORAGE_KEY, JSON.stringify(record));
    } catch {
      throw new Error('Unable to store OIDC sign-in state in session storage.');
    }
  }

  private consumePendingRecord(): OidcPendingRecord | null {
    let raw: string | null = null;
    try {
      raw = globalThis.sessionStorage?.getItem(OIDC_PENDING_STORAGE_KEY) ?? null;
    } catch {
      raw = null;
    } finally {
      try {
        globalThis.sessionStorage?.removeItem(OIDC_PENDING_STORAGE_KEY);
      } catch {
        // sessionStorage may be unavailable in restricted contexts
      }
    }

    if (raw === null) {
      return null;
    }
    return parsePendingRecord(raw);
  }
}
