import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { ApprovalApi } from '../../core/approval-api';
import { AuthService, sanitizeReturnUrl } from '../../core/auth.service';
import { OidcConfig } from '../../core/models';
import { OidcService } from '../../core/oidc.service';
import { parseApiError } from '../../core/problem';

/** A ready-made demo person; matches the demo identity provider's accounts. */
export interface DemoPerson {
  readonly name: string;
  readonly description: string;
  readonly auditor: boolean;
}

export const DEMO_PEOPLE: readonly DemoPerson[] = [
  { name: 'mehmet', description: 'Approver and auditor', auditor: true },
  {
    name: 'ayse',
    description: 'Approver. The assistant works for ayse, so ayse cannot approve its requests.',
    auditor: false,
  },
];

@Component({
  selector: 'app-login-page',
  templateUrl: './login.html',
  styleUrl: './login.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LoginPage implements OnInit {
  private readonly api = inject(ApprovalApi);
  private readonly auth = inject(AuthService);
  private readonly oidc = inject(OidcService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly devLogin = signal(false);
  protected readonly oidcConfig = signal<OidcConfig | null>(null);
  protected readonly configLoaded = signal(false);

  protected readonly oidcStarting = signal(false);
  protected readonly oidcRenewing = signal(false);
  protected readonly oidcError = signal<string | null>(null);
  protected readonly sessionEnded = signal(false);

  protected readonly demoPeople = DEMO_PEOPLE;
  protected readonly showOtherPerson = signal(false);
  protected readonly devSubject = signal('');
  protected readonly devAdmin = signal(false);
  protected readonly devSubmitting = signal(false);
  protected readonly devError = signal<string | null>(null);

  ngOnInit(): void {
    if (this.auth.getValidToken() !== null) {
      this.navigateAfterLogin();
      return;
    }
    this.sessionEnded.set(this.route.snapshot.queryParamMap.get('sessionEnded') === '1');
    this.api
      .getUiConfig()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (config) => {
          this.devLogin.set(config.devLogin === true);
          this.oidcConfig.set(config.oidc ?? null);
          this.configLoaded.set(true);
          this.resumeExpiredSession();
        },
        error: () => {
          this.devLogin.set(false);
          this.oidcConfig.set(null);
          this.configLoaded.set(true);
        },
      });
  }

  // After a single sign-on session expires, try once to renew it without showing the
  // identity provider's page. If the user must sign in again, the callback comes back here
  // with sessionEnded=1 and the resume request is already gone, so there is no loop.
  private resumeExpiredSession(): void {
    const config = this.oidcConfig();
    if (!this.auth.consumeOidcResume() || config === null) {
      return;
    }
    this.oidcStarting.set(true);
    this.oidcRenewing.set(true);
    const rawReturnUrl = this.route.snapshot.queryParamMap.get('returnUrl') ?? '/';
    void this.oidc.beginLogin(config, rawReturnUrl, { silent: true }).catch(() => {
      this.oidcStarting.set(false);
      this.oidcRenewing.set(false);
    });
  }

  protected onSsoSignIn(): void {
    const config = this.oidcConfig();
    if (config === null || this.oidcStarting()) {
      return;
    }

    this.oidcStarting.set(true);
    this.oidcError.set(null);

    const rawReturnUrl = this.route.snapshot.queryParamMap.get('returnUrl') ?? '/';
    void this.oidc.beginLogin(config, rawReturnUrl).catch((err: unknown) => {
      this.oidcStarting.set(false);
      const message =
        err instanceof Error && err.message.trim().length > 0
          ? err.message
          : 'Could not open your company sign-in page.';
      this.oidcError.set(message);
    });
  }

  protected onDevSubjectInput(event: Event): void {
    const target = event.target as HTMLInputElement;
    this.devSubject.set(target.value);
    if (this.devError() !== null) {
      this.devError.set(null);
    }
  }

  protected onDevAdminChange(event: Event): void {
    const target = event.target as HTMLInputElement;
    this.devAdmin.set(target.checked);
  }

  protected signInAs(person: DemoPerson): void {
    this.devSubject.set(person.name);
    this.devAdmin.set(person.auditor);
    this.submitDevLogin();
  }

  protected onDevLoginSubmit(event: Event): void {
    event.preventDefault();
    this.submitDevLogin();
  }

  private submitDevLogin(): void {
    if (this.devSubmitting()) {
      return;
    }

    const subject = this.devSubject().trim();
    if (subject.length === 0) {
      this.devError.set('Enter a name.');
      return;
    }

    this.devSubmitting.set(true);
    this.devError.set(null);

    this.api
      .requestDevToken(subject, this.devAdmin())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (response) => {
          const result = this.auth.setToken(response.token);
          this.devSubmitting.set(false);
          if (!result.ok) {
            this.devError.set(result.error);
            return;
          }
          this.navigateAfterLogin();
        },
        error: (err: unknown) => {
          this.devSubmitting.set(false);
          const parsed = parseApiError(err, 'Could not sign in.');
          this.devError.set(parsed.detail);
        },
      });
  }

  private navigateAfterLogin(): void {
    const rawReturnUrl = this.route.snapshot.queryParamMap.get('returnUrl');
    const safeTarget = sanitizeReturnUrl(rawReturnUrl);
    void this.router.navigateByUrl(safeTarget);
  }
}
