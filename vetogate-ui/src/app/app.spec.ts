import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { App } from './app';
import { AuthService } from './core/auth.service';

function encodeBase64Url(input: string): string {
  const bytes = new TextEncoder().encode(input);
  let binary = '';
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function makeValidJwt(sub: string, scope = 'vetogate:approve', tenant?: string): string {
  const header = encodeBase64Url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const claims: Record<string, unknown> = {
    sub,
    exp: Math.floor(Date.now() / 1000) + 3600,
    scope,
  };
  if (tenant !== undefined) {
    claims['tenant'] = tenant;
  }
  const payload = encodeBase64Url(JSON.stringify(claims));
  return `${header}.${payload}.sig`;
}

describe('App', () => {
  beforeEach(async () => {
    sessionStorage.clear();
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [provideRouter([])],
    }).compileComponents();
  });

  afterEach(() => {
    sessionStorage.clear();
  });

  it('renders the Vetogate Approvals header', () => {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('Vetogate Approvals');
    expect(host.querySelector('button')).toBeNull();
  });

  it('displays signed-in user and logs out on click', () => {
    const auth = TestBed.inject(AuthService);
    const router = TestBed.inject(Router);
    const navigateSpy = vi.spyOn(router, 'navigate').mockResolvedValue(true);

    auth.setToken(makeValidJwt('mehmet'));

    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('mehmet');

    const logoutBtn = host.querySelector('button') as HTMLButtonElement;
    expect(logoutBtn.textContent?.trim()).toBe('Sign out');
    logoutBtn.click();
    fixture.detectChanges();

    expect(auth.isAuthenticated()).toBe(false);
    expect(navigateSpy).toHaveBeenCalledWith(['/login']);
  });

  it('shows the Audit tab only when the user has the vetogate:audit scope', () => {
    const auth = TestBed.inject(AuthService);
    auth.setToken(makeValidJwt('mehmet', 'vetogate:approve'));

    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const getTabLabels = (): string[] =>
      Array.from(host.querySelectorAll('nav a')).map((el) => el.textContent?.trim() ?? '');

    expect(getTabLabels()).toEqual(['Approvals']);

    auth.setToken(makeValidJwt('mehmet', 'vetogate:approve vetogate:audit'));
    fixture.detectChanges();

    expect(getTabLabels()).toEqual(['Approvals', 'Audit']);
  });

  it('shows the tenant ID next to the signed-in user when the tenant claim exists and hides it otherwise', () => {
    const auth = TestBed.inject(AuthService);
    auth.setToken(makeValidJwt('mehmet', 'vetogate:approve'));

    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('.tenant-pill')).toBeNull();

    auth.setToken(makeValidJwt('mehmet', 'vetogate:approve', 'acme'));
    fixture.detectChanges();

    const tenantPill = host.querySelector('.tenant-pill');
    expect(tenantPill).not.toBeNull();
    expect(tenantPill?.textContent?.trim()).toBe('acme');
  });
});
