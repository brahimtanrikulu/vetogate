import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router, convertToParamMap, provideRouter } from '@angular/router';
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

  async function setup(returnUrl: string | null) {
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
              queryParamMap: convertToParamMap(returnUrl !== null ? { returnUrl } : {}),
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

  function submitToken(host: HTMLElement, token: string): void {
    const textarea = host.querySelector('#jwt-token') as HTMLTextAreaElement;
    textarea.value = token;
    textarea.dispatchEvent(new Event('input'));
  }

  it('rejects protocol-relative returnUrl=//evil.example and navigates to /', async () => {
    const { fixture, httpMock, navigateSpy } = await setup('//evil.example');
    httpMock.expectOne('/api/ui/config').flush({ devLogin: false });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    submitToken(host, makeValidJwt());
    fixture.detectChanges();

    const submitBtn = host.querySelector('button[type="submit"]') as HTMLButtonElement;
    submitBtn.click();
    fixture.detectChanges();

    expect(navigateSpy).toHaveBeenCalledWith('/');
    httpMock.verify();
  });

  it('rejects absolute returnUrl=https://evil.example and navigates to /', async () => {
    const { fixture, httpMock, navigateSpy } = await setup('https://evil.example');
    httpMock.expectOne('/api/ui/config').flush({ devLogin: false });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    submitToken(host, makeValidJwt());
    fixture.detectChanges();

    const submitBtn = host.querySelector('button[type="submit"]') as HTMLButtonElement;
    submitBtn.click();
    fixture.detectChanges();

    expect(navigateSpy).toHaveBeenCalledWith('/');
    httpMock.verify();
  });

  it('navigates to safe internal returnUrl after login', async () => {
    const target = '/550e8400-e29b-41d4-a716-446655440000';
    const { fixture, httpMock, navigateSpy } = await setup(target);
    httpMock.expectOne('/api/ui/config').flush({ devLogin: false });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    submitToken(host, makeValidJwt());
    fixture.detectChanges();

    const submitBtn = host.querySelector('button[type="submit"]') as HTMLButtonElement;
    submitBtn.click();
    fixture.detectChanges();

    expect(navigateSpy).toHaveBeenCalledWith(target);
    httpMock.verify();
  });

  it('displays developer login only when devLogin is enabled in config', async () => {
    const { fixture, httpMock, navigateSpy } = await setup('/');
    httpMock.expectOne('/api/ui/config').flush({ devLogin: true });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('Developer login');
    expect(host.textContent).toContain('local development');

    const checkbox = host.querySelector('#dev-admin') as HTMLInputElement;
    expect(checkbox).toBeTruthy();
    expect(checkbox.checked).toBe(false);

    const input = host.querySelector('#dev-subject') as HTMLInputElement;
    input.value = 'mehmet';
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    const form = input.closest('form') as HTMLFormElement;
    form.dispatchEvent(new Event('submit', { cancelable: true }));
    fixture.detectChanges();

    const devReq = httpMock.expectOne('/api/dev/token');
    expect(devReq.request.body).toEqual({ subject: 'mehmet' });
    devReq.flush({ token: makeValidJwt(), expiresAt: '2026-12-18T11:00:00Z' });
    fixture.detectChanges();

    expect(navigateSpy).toHaveBeenCalledWith('/');
    httpMock.verify();
  });

  it('includes admin: true when the admin/auditor checkbox is checked', async () => {
    const { fixture, httpMock, navigateSpy } = await setup('/');
    httpMock.expectOne('/api/ui/config').flush({ devLogin: true });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const input = host.querySelector('#dev-subject') as HTMLInputElement;
    input.value = 'auditor';
    input.dispatchEvent(new Event('input'));

    const checkbox = host.querySelector('#dev-admin') as HTMLInputElement;
    checkbox.checked = true;
    checkbox.dispatchEvent(new Event('change'));
    fixture.detectChanges();

    const form = input.closest('form') as HTMLFormElement;
    form.dispatchEvent(new Event('submit', { cancelable: true }));
    fixture.detectChanges();

    const devReq = httpMock.expectOne('/api/dev/token');
    expect(devReq.request.body).toEqual({ subject: 'auditor', admin: true });
    devReq.flush({ token: makeValidJwt(), expiresAt: '2026-12-18T11:00:00Z' });
    fixture.detectChanges();

    expect(navigateSpy).toHaveBeenCalledWith('/');
    httpMock.verify();
  });
});
