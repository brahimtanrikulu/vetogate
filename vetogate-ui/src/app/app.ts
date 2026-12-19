import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  inject,
  signal,
} from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterOutlet } from '@angular/router';
import { filter, map } from 'rxjs';
import { AuthService } from './core/auth.service';
import { OidcService } from './core/oidc.service';

const timeFormatter = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit' });

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink],
  templateUrl: './app.html',
  styleUrl: './app.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    '(document:click)': 'closeMenu()',
    '(document:keydown.escape)': 'closeMenu()',
  },
})
export class App {
  protected readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly oidc = inject(OidcService);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly menuOpen = signal(false);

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

  protected readonly initial = computed(() => (this.auth.subject() ?? '?').charAt(0).toUpperCase());

  protected readonly roles = computed(() => {
    const scopes = this.auth.scopes();
    const roles: string[] = [];
    if (scopes.includes('vetogate:approve')) {
      roles.push('Approve or reject requests');
    }
    if (scopes.includes('vetogate:audit')) {
      roles.push('View the audit log');
    }
    if (scopes.includes('vetogate:admin')) {
      roles.push('Unblock stopped assistants');
    }
    return roles.length > 0 ? roles : ['View requests'];
  });

  protected readonly sessionEnds = computed(() => {
    const exp = this.auth.claims()?.exp;
    return exp ? timeFormatter.format(new Date(exp * 1000)) : '—';
  });

  protected readonly signInMethod = signal('');

  constructor() {
    this.destroyRef.onDestroy(() => this.menuOpen.set(false));
  }

  protected toggleMenu(event: Event): void {
    event.stopPropagation();
    if (!this.menuOpen()) {
      this.signInMethod.set(
        this.auth.oidcSession() !== null ? 'Signed in with your company account' : 'Demo sign-in',
      );
    }
    this.menuOpen.update((open) => !open);
  }

  protected closeMenu(): void {
    this.menuOpen.set(false);
  }

  protected onLogout(): void {
    this.menuOpen.set(false);
    if (!this.oidc.beginLogout()) {
      void this.router.navigate(['/login']);
    }
  }
}
