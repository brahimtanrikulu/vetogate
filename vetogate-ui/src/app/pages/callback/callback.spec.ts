import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, Router, convertToParamMap, provideRouter } from '@angular/router';
import {
  OidcCallbackParams,
  OidcService,
  SilentLoginRequiredError,
} from '../../core/oidc.service';
import { CallbackPage } from './callback';

async function flushMicrotasks(): Promise<void> {
  await new Promise<void>((resolve) => setTimeout(resolve, 0));
}

describe('CallbackPage', () => {
  async function setup(
    queryParams: Record<string, string>,
    completeLoginMock: (params: OidcCallbackParams) => Promise<string>,
  ) {
    await TestBed.configureTestingModule({
      imports: [CallbackPage],
      providers: [
        provideRouter([]),
        {
          provide: ActivatedRoute,
          useValue: {
            snapshot: {
              queryParamMap: convertToParamMap(queryParams),
            },
          },
        },
        {
          provide: OidcService,
          useValue: {
            completeLogin: completeLoginMock,
          },
        },
      ],
    }).compileComponents();

    const router = TestBed.inject(Router);
    const navigateSpy = vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    const routeNavigateSpy = vi.spyOn(router, 'navigate').mockResolvedValue(true);

    const fixture = TestBed.createComponent(CallbackPage);
    fixture.detectChanges();

    return { fixture, navigateSpy, routeNavigateSpy };
  }

  it('completes sign-in and navigates to the stored returnUrl', async () => {
    const completeLogin = vi.fn().mockResolvedValue('/550e8400-e29b-41d4-a716-446655440000');
    const { fixture, navigateSpy } = await setup(
      { code: 'code-123', state: 'state-456' },
      completeLogin,
    );

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('Completing sign-in…');

    await flushMicrotasks();
    fixture.detectChanges();

    expect(completeLogin).toHaveBeenCalledWith({
      code: 'code-123',
      state: 'state-456',
      error: null,
      errorDescription: null,
    });
    expect(navigateSpy).toHaveBeenCalledWith('/550e8400-e29b-41d4-a716-446655440000', {
      replaceUrl: true,
    });
  });

  it('renders the error alert and a link back to /login on failure', async () => {
    const completeLogin = vi
      .fn()
      .mockRejectedValue(new Error('Sign-in failed (access_denied): User denied access'));
    const { fixture, navigateSpy } = await setup(
      { error: 'access_denied', error_description: 'User denied access' },
      completeLogin,
    );

    await flushMicrotasks();
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const alert = host.querySelector('.alert.alert--error') as HTMLElement;
    expect(alert).toBeTruthy();
    expect(alert.textContent).toContain('Sign-in failed (access_denied): User denied access');

    const backLink = host.querySelector('a[href="/login"]') as HTMLAnchorElement;
    expect(backLink).toBeTruthy();
    expect(navigateSpy).not.toHaveBeenCalled();
  });

  it('sends the user to /login with sessionEnded=1 when silent renewal needs a sign-in', async () => {
    const completeLogin = vi.fn().mockRejectedValue(new SilentLoginRequiredError('/audit'));
    const { fixture, routeNavigateSpy: navigateSpy } = await setup(
      { error: 'login_required', state: 's' },
      completeLogin,
    );

    await flushMicrotasks();
    fixture.detectChanges();

    expect(navigateSpy).toHaveBeenCalledWith(['/login'], {
      queryParams: { returnUrl: '/audit', sessionEnded: '1' },
      replaceUrl: true,
    });
    expect((fixture.nativeElement as HTMLElement).querySelector('[role="alert"]')).toBeNull();
  });
});
