import { Injectable, computed, signal } from '@angular/core';

export const DEFAULT_TENANT_CLAIM = 'tenant';

export interface JwtClaims {
  readonly sub: string;
  readonly exp: number;
  readonly scopes: readonly string[];
  readonly tenant?: string | null;
}

export type TokenValidationResult =
  | { readonly ok: true; readonly claims: JwtClaims }
  | { readonly ok: false; readonly error: string };

const STORAGE_KEY = 'vetogate.auth.token';
const OIDC_PENDING_STORAGE_KEY = 'vetogate.oidc.pending';
export const OIDC_SESSION_STORAGE_KEY = 'vetogate.oidc.session';
export const OIDC_RESUME_STORAGE_KEY = 'vetogate.oidc.resume';

/** What a single sign-on login leaves behind for renewing the session and signing out. */
export interface OidcSession {
  readonly clientId: string;
  readonly idToken: string | null;
  readonly endSessionEndpoint: string | null;
}

function parseOidcSession(raw: string | null): OidcSession | null {
  if (raw === null) {
    return null;
  }
  try {
    const parsed: unknown = JSON.parse(raw);
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return null;
    }
    const record = parsed as Record<string, unknown>;
    const clientId = record['clientId'];
    const idToken = record['idToken'];
    const endSessionEndpoint = record['endSessionEndpoint'];
    if (typeof clientId !== 'string' || clientId.length === 0) {
      return null;
    }
    return {
      clientId,
      idToken: typeof idToken === 'string' && idToken.length > 0 ? idToken : null,
      endSessionEndpoint:
        typeof endSessionEndpoint === 'string' && endSessionEndpoint.length > 0
          ? endSessionEndpoint
          : null,
    };
  } catch {
    return null;
  }
}
const BASE64URL_SEGMENT = /^[A-Za-z0-9_-]+$/;
const CONTROL_CHARS = /[\u0000-\u001F\u007F]/;

export function sanitizeReturnUrl(raw: string | null | undefined): string {
  if (typeof raw !== 'string') {
    return '/';
  }
  const trimmed = raw.trim();
  if (!trimmed.startsWith('/') || trimmed.startsWith('//') || trimmed.startsWith('/\\')) {
    return '/';
  }
  if (trimmed.includes('\\') || CONTROL_CHARS.test(trimmed)) {
    return '/';
  }
  if (
    trimmed === '/login' ||
    trimmed.startsWith('/login?') ||
    trimmed.startsWith('/login/') ||
    trimmed === '/callback' ||
    trimmed.startsWith('/callback?') ||
    trimmed.startsWith('/callback/')
  ) {
    return '/';
  }
  try {
    const parsed = new URL(trimmed, 'https://vetogate.local');
    if (parsed.origin !== 'https://vetogate.local') {
      return '/';
    }
    return parsed.pathname + parsed.search + parsed.hash;
  } catch {
    return '/';
  }
}

function decodeBase64UrlToUtf8(segment: string): string | null {
  if (!BASE64URL_SEGMENT.test(segment)) {
    return null;
  }
  const base64 = segment.replace(/-/g, '+').replace(/_/g, '/');
  const paddingLength = (4 - (base64.length % 4)) % 4;
  const padded = base64 + '='.repeat(paddingLength);
  try {
    const binary = atob(padded);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i += 1) {
      bytes[i] = binary.charCodeAt(i);
    }
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch {
    return null;
  }
}

function parseJsonObject(text: string): Record<string, unknown> | null {
  try {
    const parsed: unknown = JSON.parse(text);
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return null;
    }
    return parsed as Record<string, unknown>;
  } catch {
    return null;
  }
}

function extractScopes(payload: Record<string, unknown>): readonly string[] {
  const rawScope = payload['scope'] ?? payload['scp'];
  if (typeof rawScope === 'string') {
    return rawScope
      .split(/\s+/)
      .map((item) => item.trim())
      .filter((item) => item.length > 0);
  }
  if (Array.isArray(rawScope)) {
    return rawScope
      .filter((item): item is string => typeof item === 'string')
      .map((item) => item.trim())
      .filter((item) => item.length > 0);
  }
  return [];
}

function extractTenant(payload: Record<string, unknown>, claimName: string): string | null {
  const raw = payload[claimName];
  if (typeof raw !== 'string') {
    return null;
  }
  const trimmed = raw.trim();
  return trimmed.length > 0 ? trimmed : null;
}

export function parseAndValidateJwt(
  rawToken: string,
  nowMs: number = Date.now(),
  tenantClaim: string = DEFAULT_TENANT_CLAIM,
): TokenValidationResult {
  const token = rawToken.trim();
  if (token.length === 0) {
    return { ok: false, error: 'Token cannot be empty.' };
  }

  const parts = token.split('.');
  if (parts.length !== 3) {
    return { ok: false, error: 'Invalid JWT format. A token must have 3 parts.' };
  }

  const [headerPart, payloadPart, signaturePart] = parts;
  if (!BASE64URL_SEGMENT.test(signaturePart)) {
    return { ok: false, error: 'Invalid JWT format. Base64url characters expected.' };
  }

  const headerText = decodeBase64UrlToUtf8(headerPart);
  const payloadText = decodeBase64UrlToUtf8(payloadPart);
  if (headerText === null || payloadText === null) {
    return { ok: false, error: 'Could not decode token. Enter a valid base64url JWT.' };
  }

  const header = parseJsonObject(headerText);
  const payload = parseJsonObject(payloadText);
  if (header === null || payload === null) {
    return { ok: false, error: 'Token payload is not a valid JSON object.' };
  }

  const sub = payload['sub'];
  if (typeof sub !== 'string' || sub.trim().length === 0) {
    return { ok: false, error: 'Token does not contain a valid subject (sub).' };
  }

  const exp = payload['exp'];
  if (typeof exp !== 'number' || !Number.isFinite(exp)) {
    return { ok: false, error: 'Token does not contain a valid expiration time (exp).' };
  }

  if (exp * 1000 <= nowMs) {
    return { ok: false, error: 'Token has expired. Sign in with a new token.' };
  }

  return {
    ok: true,
    claims: {
      sub: sub.trim(),
      exp,
      scopes: extractScopes(payload),
      tenant: extractTenant(payload, tenantClaim),
    },
  };
}

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly tokenSignal = signal<string | null>(null);
  private readonly claimsSignal = signal<JwtClaims | null>(null);

  readonly token = this.tokenSignal.asReadonly();
  readonly claims = this.claimsSignal.asReadonly();
  readonly subject = computed(() => this.claimsSignal()?.sub ?? null);
  readonly tenant = computed(() => this.claimsSignal()?.tenant ?? null);
  readonly scopes = computed(() => this.claimsSignal()?.scopes ?? []);
  readonly hasApproveScope = computed(() => this.scopes().includes('vetogate:approve'));
  readonly hasAuditScope = computed(() => this.scopes().includes('vetogate:audit'));
  readonly isAuthenticated = computed(() => {
    const currentClaims = this.claimsSignal();
    return currentClaims !== null && currentClaims.exp * 1000 > Date.now();
  });

  constructor() {
    this.restoreFromSessionStorage();
  }

  setToken(rawToken: string): TokenValidationResult {
    const token = rawToken.trim();
    const validation = parseAndValidateJwt(token);
    if (!validation.ok) {
      return validation;
    }

    this.writeStorage(token);
    this.tokenSignal.set(token);
    this.claimsSignal.set(validation.claims);
    return validation;
  }

  getValidToken(): string | null {
    const currentToken = this.tokenSignal();
    const currentClaims = this.claimsSignal();
    if (currentToken === null || currentClaims === null) {
      return null;
    }
    if (currentClaims.exp * 1000 <= Date.now()) {
      this.expire();
      return null;
    }
    return currentToken;
  }

  /** Signs out on request: clears the token and every single sign-on record. */
  logout(): void {
    this.clearStorage();
    this.clearOidcPending();
    this.removeItem(OIDC_SESSION_STORAGE_KEY);
    this.removeItem(OIDC_RESUME_STORAGE_KEY);
    this.tokenSignal.set(null);
    this.claimsSignal.set(null);
  }

  /**
   * Ends a session whose token expired or was refused. If it came from single sign-on, the login
   * page may try once to renew it silently at the identity provider.
   */
  expire(): void {
    const wasOidc = this.oidcSession() !== null;
    this.logout();
    if (wasOidc) {
      this.setItem(OIDC_RESUME_STORAGE_KEY, '1');
    }
  }

  /** Records a completed single sign-on login. */
  setOidcSession(session: OidcSession): void {
    this.setItem(OIDC_SESSION_STORAGE_KEY, JSON.stringify(session));
  }

  /** Returns the single sign-on record of the current session, if any. */
  oidcSession(): OidcSession | null {
    return parseOidcSession(this.getItem(OIDC_SESSION_STORAGE_KEY));
  }

  /** Returns true once after an expired single sign-on session, then forgets it. */
  consumeOidcResume(): boolean {
    const requested = this.getItem(OIDC_RESUME_STORAGE_KEY) === '1';
    this.removeItem(OIDC_RESUME_STORAGE_KEY);
    return requested;
  }

  private getItem(key: string): string | null {
    try {
      return globalThis.sessionStorage?.getItem(key) ?? null;
    } catch {
      return null;
    }
  }

  private setItem(key: string, value: string): void {
    try {
      globalThis.sessionStorage?.setItem(key, value);
    } catch {
      // sessionStorage may be unavailable in restricted contexts
    }
  }

  private removeItem(key: string): void {
    try {
      globalThis.sessionStorage?.removeItem(key);
    } catch {
      // sessionStorage may be unavailable in restricted contexts
    }
  }

  private restoreFromSessionStorage(): void {
    const stored = this.readStorage();
    if (stored === null) {
      return;
    }
    const validation = parseAndValidateJwt(stored);
    if (!validation.ok) {
      this.clearStorage();
      return;
    }
    this.tokenSignal.set(stored);
    this.claimsSignal.set(validation.claims);
  }

  private readStorage(): string | null {
    try {
      return globalThis.sessionStorage?.getItem(STORAGE_KEY) ?? null;
    } catch {
      return null;
    }
  }

  private writeStorage(value: string): void {
    try {
      globalThis.sessionStorage?.setItem(STORAGE_KEY, value);
    } catch {
      // sessionStorage may be unavailable in restricted contexts
    }
  }

  private clearStorage(): void {
    try {
      globalThis.sessionStorage?.removeItem(STORAGE_KEY);
    } catch {
      // sessionStorage may be unavailable in restricted contexts
    }
  }

  private clearOidcPending(): void {
    try {
      globalThis.sessionStorage?.removeItem(OIDC_PENDING_STORAGE_KEY);
    } catch {
      // sessionStorage may be unavailable in restricted contexts
    }
  }
}
