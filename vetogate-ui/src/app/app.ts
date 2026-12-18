import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterOutlet } from '@angular/router';
import { filter, map } from 'rxjs';
import { AuthService } from './core/auth.service';
import { OidcService } from './core/oidc.service';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink],
  templateUrl: './app.html',
  styleUrl: './app.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class App {
  protected readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly oidc = inject(OidcService);

  private readonly currentUrl = toSignal(
    this.router.events.pipe(
      filter((event): event is NavigationEnd => event instanceof NavigationEnd),
      map((event) => event.urlAfterRedirects),
    ),
    { initialValue: this.router.url },
  );

  protected readonly isAuditRoute = computed(() => {
    const path = this.currentUrl().split(/[?#]/, 1)[0] ?? '';
    return path === '/audit' || path.startsWith('/audit/');
  });

  protected readonly isApprovalsRoute = computed(() => {
    const path = this.currentUrl().split(/[?#]/, 1)[0] ?? '';
    return (
      !this.isAuditRoute() &&
      path !== '/login' &&
      !path.startsWith('/login/') &&
      path !== '/callback' &&
      !path.startsWith('/callback/')
    );
  });

  protected onLogout(): void {
    if (!this.oidc.beginLogout()) {
      void this.router.navigate(['/login']);
    }
  }
}
