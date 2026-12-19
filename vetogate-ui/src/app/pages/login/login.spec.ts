import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router, convertToParamMap, provideRouter } from '@angular/router';
import { OidcService } from '../../core/oidc.service';
import { LoginPage } from './login';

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

describe('LoginPage', () => {
  afterEach(() => {
    sessionStorage.clear();
  });

  async function setup(returnUrl: string | null, extraParams: Record<string, string> = {}) {
    await TestBed.configureTestingModule({
      imports: [LoginPage],
      providers: [
        provideRouter([]),
        provideHttpClient(),
        provideHttpClientTesting(),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              queryParamMap: convertToParamMap({
                ...(returnUrl !== null ? { returnUrl } : {}),
                ...extraParams,
              }),
            },
          },
        },
      ],
    }).compileComponents();

    const httpMock = TestBed.inject(HttpTestingController);
    const router = TestBed.inject(Router);
    const navigateSpy = vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);

    const fixture = TestBed.createComponent(LoginPage);
    fixture.detectChanges();

    return { fixture, httpMock, navigateSpy };
  }

  function clickButton(host: HTMLElement, text: string): HTMLButtonElement {
    const btn = Array.from(host.querySelectorAll('button')).find((candidate) =>
      candidate.textContent?.includes(text),
    ) as HTMLButtonElement;
    expect(btn).toBeTruthy();
    btn.click();
    return btn;
  }

  async function signInAsMehmet(returnUrl: string | null): Promise<ReturnType<typeof vi.fn>> {
    const { fixture, httpMock, navigateSpy } = await setup(returnUrl);
    httpMock.expectOne('/api/ui/config').flush({ devLogin: true, oidc: null });
    fixture.detectChanges();

    clickButton(fixture.nativeElement as HTMLElement, 'mehmet');
    const devReq = httpMock.expectOne('/api/dev/token');
    expect(devReq.request.body).toEqual({ subject: 'mehmet', admin: true });
    devReq.flush({ token: makeValidJwt(), expiresAt: '2026-12-18T11:00:00Z' });
    fixture.detectChanges();
    httpMock.verify();
    return navigateSpy as unknown as ReturnType<typeof vi.fn>;
  }

  it('rejects protocol-relative returnUrl=//evil.example and navigates to /', async () => {
    expect(await signInAsMehmet('//evil.example')).toHaveBeenCalledWith('/');
  });

  it('rejects absolute returnUrl=https://evil.example and navigates to /', async () => {
    expect(await signInAsMehmet('https://evil.example')).toHaveBeenCalledWith('/');
  });

  it('navigates to a safe internal returnUrl after sign-in', async () => {
    const target = '/550e8400-e29b-41d4-a716-446655440000';
    expect(await signInAsMehmet(target)).toHaveBeenCalledWith(target);
  });

  it('sends a person who is already signed in straight on', async () => {
    sessionStorage.setItem('vetogate.auth.token', makeValidJwt());
    const { httpMock, navigateSpy } = await setup('/audit');

    expect(navigateSpy).toHaveBeenCalledWith('/audit');
    httpMock.expectNone('/api/ui/config');
    httpMock.verify();
  });

  it('never offers pasting a raw token', async () => {
    const { fixture, httpMock } = await setup('/');
    httpMock.expectOne('/api/ui/config').flush({ devLogin: true, oidc: null });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('textarea')).toBeNull();
    expect(host.textContent).not.toContain('JWT');
    httpMock.verify();
  });

  it('shows demo people only when demo sign-in is enabled', async () => {
    const { fixture, httpMock } = await setup('/');
    httpMock.expectOne('/api/ui/config').flush({ devLogin: false, oidc: null });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).not.toContain('Demo sign-in');
    expect(host.textContent).toContain('Sign-in is not set up');
    httpMock.verify();
  });

  it('signs in someone else with the audit permission when asked', async () => {
    const { fixture, httpMock, navigateSpy } = await setup('/');
    httpMock.expectOne('/api/ui/config').flush({ devLogin: true, oidc: null });
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    clickButton(host, 'Someone else');
    fixture.detectChanges();

    const input = host.querySelector('#dev-subject') as HTMLInputElement;
    input.value = 'alice';
    input.dispatchEvent(new Event('input'));
    const checkbox = host.querySelector('#dev-admin') as HTMLInputElement;
    checkbox.checked = true;
    checkbox.dispatchEvent(new Event('change'));
    fixture.detectChanges();

    (input.closest('form') as HTMLFormElement).dispatchEvent(
      new Event('submit', { cancelable: true }),
    );
    const devReq = httpMock.expectOne('/api/dev/token');
    expect(devReq.request.body).toEqual({ subject: 'alice', admin: true });
    devReq.flush({ token: makeValidJwt(), expiresAt: '2026-12-18T11:00:00Z' });
    fixture.detectChanges();

    expect(navigateSpy).toHaveBeenCalledWith('/');
    httpMock.verify();
  });

  const SSO_CONFIG = {
    issuer: 'https://idp.example.com/realms/vetogate',
    clientId: 'vetogate-ui',
    scope: 'openid vetogate:approve',
  };

  it('signs in with the company account when single sign-on is configured', async () => {
    const target = '/550e8400-e29b-41d4-a716-446655440000';
    const { fixture, httpMock } = await setup(target);
    const beginLoginSpy = vi
      .spyOn(TestBed.inject(OidcService), 'beginLogin')
      .mockReturnValue(new Promise<void>(() => undefined));

    httpMock.expectOne('/api/ui/config').flush({ devLogin: false, oidc: SSO_CONFIG });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('Vetogate never sees it');
    expect(host.textContent).not.toContain('Demo sign-in');
    const btn = clickButton(host, 'Sign in with your company account');
    fixture.detectChanges();

    expect(beginLoginSpy).toHaveBeenCalledWith(SSO_CONFIG, target);
    expect(btn.disabled).toBe(true);
    httpMock.verify();
  });

  it('shows an error and re-enables the button if single sign-on cannot start', async () => {
    const { fixture, httpMock } = await setup('/');
    vi.spyOn(TestBed.inject(OidcService), 'beginLogin').mockRejectedValue(
      new Error('OIDC discovery failed.'),
    );

    httpMock.expectOne('/api/ui/config').flush({ devLogin: false, oidc: SSO_CONFIG });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const btn = clickButton(host, 'Sign in with your company account');
    await new Promise<void>((resolve) => setTimeout(resolve, 0));
    fixture.detectChanges();

    expect(btn.disabled).toBe(false);
    expect(host.querySelector('.alert.alert--error')?.textContent).toContain(
      'OIDC discovery failed.',
    );
    httpMock.verify();
  });

  it('renews an expired single sign-on session silently, once', async () => {
    sessionStorage.setItem('vetogate.oidc.resume', '1');
    const { fixture, httpMock } = await setup('/audit');
    const beginLoginSpy = vi
      .spyOn(TestBed.inject(OidcService), 'beginLogin')
      .mockReturnValue(new Promise<void>(() => undefined));

    httpMock.expectOne('/api/ui/config').flush({ devLogin: false, oidc: SSO_CONFIG });
    fixture.detectChanges();

    expect(beginLoginSpy).toHaveBeenCalledWith(SSO_CONFIG, '/audit', { silent: true });
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Signing you in again…');
    expect(sessionStorage.getItem('vetogate.oidc.resume')).toBeNull();
    httpMock.verify();
  });

  it('does not start a silent renewal without a pending request', async () => {
    const { fixture, httpMock } = await setup('/');
    const beginLoginSpy = vi.spyOn(TestBed.inject(OidcService), 'beginLogin');

    httpMock.expectOne('/api/ui/config').flush({ devLogin: false, oidc: SSO_CONFIG });
    fixture.detectChanges();

    expect(beginLoginSpy).not.toHaveBeenCalled();
    httpMock.verify();
  });

  it('tells the user the session has ended when sessionEnded=1', async () => {
    const { fixture, httpMock } = await setup('/', { sessionEnded: '1' });

    httpMock.expectOne('/api/ui/config').flush({ devLogin: false, oidc: SSO_CONFIG });
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).textContent).toContain('Your session has ended.');
    httpMock.verify();
  });
});
