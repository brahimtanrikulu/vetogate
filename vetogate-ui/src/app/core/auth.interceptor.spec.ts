import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { authInterceptor } from './auth.interceptor';
import { AuthService } from './auth.service';

function encodeBase64Url(input: string): string {
  const bytes = new TextEncoder().encode(input);
  let binary = '';
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function makeValidJwt(): string {
  const header = encodeBase64Url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const payload = encodeBase64Url(
    JSON.stringify({
      sub: 'mehmet',
      exp: Math.floor(Date.now() / 1000) + 3600,
      scope: 'vetogate:approve',
    }),
  );
  return `${header}.${payload}.sig`;
}

describe('authInterceptor', () => {
  let http: HttpClient;
  let httpMock: HttpTestingController;
  let auth: AuthService;
  let router: Router;

  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpClient);
    httpMock = TestBed.inject(HttpTestingController);
    auth = TestBed.inject(AuthService);
    router = TestBed.inject(Router);
  });

  afterEach(() => {
    httpMock.verify();
    sessionStorage.clear();
  });

  it('adds Authorization header to same-origin /api/ requests', () => {
    const token = makeValidJwt();
    auth.setToken(token);

    http.get('/api/approvals').subscribe();

    const req = httpMock.expectOne('/api/approvals');
    expect(req.request.headers.get('Authorization')).toBe(`Bearer ${token}`);
    req.flush([]);
  });

  it('never adds Authorization header to cross-origin requests', () => {
    const token = makeValidJwt();
    auth.setToken(token);

    http.get('https://evil.example/api/x').subscribe();
    http.get('//evil.example/api/x').subscribe();

    const req1 = httpMock.expectOne('https://evil.example/api/x');
    expect(req1.request.headers.has('Authorization')).toBe(false);
    req1.flush({});

    const req2 = httpMock.expectOne('//evil.example/api/x');
    expect(req2.request.headers.has('Authorization')).toBe(false);
    req2.flush({});
  });

  it('logs out and redirects to /login with returnUrl on 401', () => {
    const token = makeValidJwt();
    auth.setToken(token);
    const navigateSpy = vi.spyOn(router, 'navigate').mockResolvedValue(true);

    let receivedStatus: number | undefined;
    http.get('/api/approvals').subscribe({
      error: (err: { status?: number }) => {
        receivedStatus = err.status;
      },
    });

    const req = httpMock.expectOne('/api/approvals');
    req.flush(
      { title: 'Unauthorized', status: 401 },
      { status: 401, statusText: 'Unauthorized' },
    );

    expect(receivedStatus).toBe(401);
    expect(auth.token()).toBeNull();
    expect(sessionStorage.getItem('vetogate.auth.token')).toBeNull();
    expect(navigateSpy).toHaveBeenCalledWith(['/login'], {
      queryParams: { returnUrl: '/' },
    });
  });

  it('marks an expired single sign-on session for silent renewal on 401', () => {
    auth.setToken(makeValidJwt());
    auth.setOidcSession({ clientId: 'vetogate-ui', idToken: 'id', endSessionEndpoint: null });
    vi.spyOn(router, 'navigate').mockResolvedValue(true);

    http.get('/api/approvals').subscribe({ error: () => undefined });
    httpMock
      .expectOne('/api/approvals')
      .flush({ status: 401 }, { status: 401, statusText: 'Unauthorized' });

    expect(auth.token()).toBeNull();
    expect(auth.consumeOidcResume()).toBe(true);
  });
});
