import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { OidcService, SilentLoginRequiredError } from '../../core/oidc.service';

@Component({
  selector: 'app-callback-page',
  imports: [RouterLink],
  templateUrl: './callback.html',
  styleUrl: './callback.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CallbackPage implements OnInit {
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly oidc = inject(OidcService);

  protected readonly working = signal(true);
  protected readonly errorMessage = signal<string | null>(null);

  ngOnInit(): void {
    void this.finishSignIn();
  }

  private async finishSignIn(): Promise<void> {
    const query = this.route.snapshot.queryParamMap;
    try {
      const returnUrl = await this.oidc.completeLogin({
        code: query.get('code'),
        state: query.get('state'),
        error: query.get('error'),
        errorDescription: query.get('error_description'),
      });
      await this.router.navigateByUrl(returnUrl, { replaceUrl: true });
    } catch (err: unknown) {
      if (err instanceof SilentLoginRequiredError) {
        await this.router.navigate(['/login'], {
          queryParams: { returnUrl: err.returnUrl, sessionEnded: '1' },
          replaceUrl: true,
        });
        return;
      }
      const message =
        err instanceof Error && err.message.trim().length > 0
          ? err.message
          : 'Unable to complete sign-in.';
      this.errorMessage.set(message);
      this.working.set(false);
    }
  }
}
