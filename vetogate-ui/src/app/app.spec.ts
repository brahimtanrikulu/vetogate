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
  return `${header}.${encodeBase64Url(JSON.stringify(claims))}.sig`;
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

  function openMenu(host: HTMLElement): void {
    (host.querySelector('.account__button') as HTMLButtonElement).click();
  }

  it('shows only the brand when signed out', () => {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('Vetogate');
    expect(host.querySelector('.account__button')).toBeNull();
  });

  it('shows the account menu with name, abilities and sign-out', () => {
    const auth = TestBed.inject(AuthService);
    const router = TestBed.inject(Router);
    const navigateSpy = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    auth.setToken(makeValidJwt('mehmet', 'vetogate:approve vetogate:audit'));

    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('.account__button')?.textContent).toContain('mehmet');
    expect(host.querySelector('#account-menu')).toBeNull();

    openMenu(host);
    fixture.detectChanges();
    const menu = host.querySelector('#account-menu') as HTMLElement;
    expect(menu.textContent).toContain('Approve or reject requests');
    expect(menu.textContent).toContain('View the audit log');
    expect(menu.textContent).toContain('Demo sign-in');

    const signOut = Array.from(menu.querySelectorAll('button')).find((b) =>
      b.textContent?.includes('Sign out'),
    );
    signOut!.click();
    fixture.detectChanges();

    expect(auth.isAuthenticated()).toBe(false);
    expect(navigateSpy).toHaveBeenCalledWith(['/login']);
  });

  it('closes the account menu on Escape', () => {
    TestBed.inject(AuthService).setToken(makeValidJwt('mehmet'));
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    openMenu(host);
    fixture.detectChanges();
    expect(host.querySelector('#account-menu')).not.toBeNull();

    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    fixture.detectChanges();
    expect(host.querySelector('#account-menu')).toBeNull();
  });

  it('shows the navigation only to people who can view the audit log', () => {
    const auth = TestBed.inject(AuthService);
    auth.setToken(makeValidJwt('ayse'));
    const approverOnly = TestBed.createComponent(App);
    approverOnly.detectChanges();
    expect((approverOnly.nativeElement as HTMLElement).textContent).not.toContain('Audit log');

    auth.setToken(makeValidJwt('mehmet', 'vetogate:approve vetogate:audit'));
    const auditor = TestBed.createComponent(App);
    auditor.detectChanges();
    expect((auditor.nativeElement as HTMLElement).textContent).toContain('Audit log');
  });

  it('shows the workspace in the account menu when the token has a tenant', () => {
    TestBed.inject(AuthService).setToken(makeValidJwt('mehmet', 'vetogate:approve', 'acme'));
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    openMenu(host);
    fixture.detectChanges();
    expect(host.querySelector('#account-menu')?.textContent).toContain('acme');
  });
});
