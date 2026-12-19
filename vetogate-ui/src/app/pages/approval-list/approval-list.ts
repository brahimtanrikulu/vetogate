import {
  ChangeDetectionStrategy,
  Component,
  DOCUMENT,
  DestroyRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterOutlet } from '@angular/router';
import { Subscription, filter, map } from 'rxjs';
import { ApprovalApi } from '../../core/approval-api';
import { ApprovalEvents } from '../../core/approval-events';
import { presentApproval } from '../../core/display';
import { DisplayStore } from '../../core/display-store';
import { Approval, ApprovalStatus } from '../../core/models';
import { parseApiError } from '../../core/problem';
import { Countdown } from '../../shared/countdown/countdown';
import { formatShortDateTime, isUuid } from '../../shared/time';

export type RequestTab = 'waiting' | 'decided';

export interface RequestRow {
  readonly id: string;
  readonly status: ApprovalStatus;
  readonly title: string;
  readonly subtitle: string;
  readonly expiresAt: string;
  readonly outcome: string;
}

const POLL_INTERVAL_MS = 5000;

const OUTCOME_LABELS: Record<ApprovalStatus, string> = {
  PENDING: 'Waiting',
  APPROVED: 'Approved',
  REJECTED: 'Rejected',
  EXPIRED: 'Expired',
};

function selectedIdFromUrl(url: string): string | null {
  const path = url.split(/[?#]/, 1)[0] ?? '';
  const segment = path.replace(/^\/+/, '').split('/', 1)[0] ?? '';
  return isUuid(segment) ? segment : null;
}

/**
 * Requests screen: the list of requests next to the selected request on wide screens, and one of
 * the two at a time on phones.
 */
@Component({
  selector: 'app-approval-list-page',
  imports: [RouterLink, RouterOutlet, Countdown],
  templateUrl: './approval-list.html',
  styleUrl: './approval-list.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ApprovalListPage implements OnInit {
  private readonly api = inject(ApprovalApi);
  private readonly events = inject(ApprovalEvents);
  private readonly displayStore = inject(DisplayStore);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);
  private readonly doc = inject(DOCUMENT);

  protected readonly tab = signal<RequestTab>('waiting');
  protected readonly approvals = signal<readonly Approval[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  private readonly currentUrl = toSignal(
    this.router.events.pipe(
      filter((event): event is NavigationEnd => event instanceof NavigationEnd),
      map((event) => event.urlAfterRedirects),
    ),
    { initialValue: this.router.url },
  );

  protected readonly selectedId = computed(() => selectedIdFromUrl(this.currentUrl()));

  protected readonly waiting = computed(() =>
    this.approvals()
      .filter((item) => item.status === 'PENDING')
      .sort((a, b) => Date.parse(a.expiresAt) - Date.parse(b.expiresAt))
      .map((item) => this.toRow(item)),
  );

  protected readonly decided = computed(() =>
    this.approvals()
      .filter((item) => item.status !== 'PENDING')
      .sort(
        (a, b) => Date.parse(b.decidedAt ?? b.createdAt) - Date.parse(a.decidedAt ?? a.createdAt),
      )
      .map((item) => this.toRow(item)),
  );

  protected readonly rows = computed(() =>
    this.tab() === 'waiting' ? this.waiting() : this.decided(),
  );

  private activeRequest: Subscription | null = null;
  private pollTimerId: ReturnType<typeof setInterval> | null = null;
  private tabChosenFromSelection = false;

  private readonly onVisibilityChange = (): void => {
    if (this.doc.visibilityState === 'visible') {
      this.fetch(true);
    }
  };

  ngOnInit(): void {
    this.displayStore.load();
    this.fetch(false);

    this.pollTimerId = globalThis.setInterval(() => {
      if (this.doc.visibilityState === 'visible') {
        this.fetch(true);
      }
    }, POLL_INTERVAL_MS);
    this.doc.addEventListener('visibilitychange', this.onVisibilityChange);
    this.events.changed.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => this.fetch(true));

    this.destroyRef.onDestroy(() => {
      this.activeRequest?.unsubscribe();
      if (this.pollTimerId !== null) {
        globalThis.clearInterval(this.pollTimerId);
      }
      this.doc.removeEventListener('visibilitychange', this.onVisibilityChange);
    });
  }

  protected selectTab(tab: RequestTab): void {
    this.tab.set(tab);
    this.tabChosenFromSelection = true;
  }

  protected retry(): void {
    this.fetch(false);
  }

  private fetch(silent: boolean): void {
    this.activeRequest?.unsubscribe();
    if (!silent) {
      this.loading.set(true);
    }
    this.activeRequest = this.api.list().subscribe({
      next: (items) => {
        this.approvals.set(items);
        this.error.set(null);
        this.loading.set(false);
        this.showTabOfSelection(items);
      },
      error: (err: unknown) => {
        this.error.set(parseApiError(err, 'Could not load requests.').detail);
        this.loading.set(false);
      },
    });
  }

  /** Opens the "Decided" tab once when a decided request was opened by its link. */
  private showTabOfSelection(items: readonly Approval[]): void {
    if (this.tabChosenFromSelection) {
      return;
    }
    const selected = this.selectedId();
    const item =
      selected === null ? undefined : items.find((candidate) => candidate.id === selected);
    if (item !== undefined) {
      this.tab.set(item.status === 'PENDING' ? 'waiting' : 'decided');
      this.tabChosenFromSelection = true;
    }
  }

  private toRow(item: Approval): RequestRow {
    const view = presentApproval(item, this.displayStore.display());
    const forWhom = item.onBehalfOf ? ` for ${item.onBehalfOf}` : '';
    let outcome = OUTCOME_LABELS[item.status];
    if (item.status === 'APPROVED' || item.status === 'REJECTED') {
      outcome += item.decidedBy ? ` by ${item.decidedBy}` : '';
    }
    const when =
      item.status === 'PENDING'
        ? ''
        : ` · ${formatShortDateTime(item.decidedAt ?? item.expiresAt)}`;
    return {
      id: item.id,
      status: item.status,
      title: view.title,
      subtitle: `${view.agentName}${forWhom}${when}`,
      expiresAt: item.expiresAt,
      outcome,
    };
  }
}
