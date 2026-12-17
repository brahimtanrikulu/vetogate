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
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApprovalApi } from '../../core/approval-api';
import { Approval, ApprovalStatus } from '../../core/models';
import { parseApiError } from '../../core/problem';
import { Countdown } from '../../shared/countdown/countdown';
import { StatusBadge } from '../../shared/status-badge/status-badge';
import { formatShortDateTimeTr } from '../../shared/time';

export type StatusFilter = ApprovalStatus | 'ALL';

interface FilterOption {
  readonly value: StatusFilter;
  readonly label: string;
}

const FILTER_OPTIONS: readonly FilterOption[] = [
  { value: 'PENDING', label: 'Bekleyen' },
  { value: 'APPROVED', label: 'Onaylanan' },
  { value: 'REJECTED', label: 'Reddedilen' },
  { value: 'EXPIRED', label: 'Süresi dolan' },
  { value: 'ALL', label: 'Tümü' },
];

const EMPTY_MESSAGES: Record<StatusFilter, { readonly title: string; readonly detail: string }> = {
  PENDING: {
    title: 'Bekleyen onay isteği yok',
    detail: 'Yüksek riskli bir araç çağrısı geldiğinde burada otomatik olarak görünecektir.',
  },
  APPROVED: {
    title: 'Onaylanan kayıt bulunamadı',
    detail: 'Henüz onaylanmış bir araç çağrısı yok.',
  },
  REJECTED: {
    title: 'Reddedilen kayıt bulunamadı',
    detail: 'Henüz reddedilmiş bir araç çağrısı yok.',
  },
  EXPIRED: {
    title: 'Süresi dolan kayıt bulunamadı',
    detail: 'Süresi dolmuş onay isteği bulunmuyor.',
  },
  ALL: {
    title: 'Kayıt bulunamadı',
    detail: 'Henüz herhangi bir onay kaydı oluşturulmamış.',
  },
};

const POLL_INTERVAL_MS = 5000;

@Component({
  selector: 'app-approval-list-page',
  imports: [RouterLink, StatusBadge, Countdown],
  templateUrl: './approval-list.html',
  styleUrl: './approval-list.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ApprovalListPage implements OnInit {
  private readonly api = inject(ApprovalApi);
  private readonly destroyRef = inject(DestroyRef);
  private readonly doc = inject(DOCUMENT);

  protected readonly filterOptions = FILTER_OPTIONS;
  protected readonly selectedFilter = signal<StatusFilter>('PENDING');
  protected readonly approvals = signal<readonly Approval[]>([]);
  protected readonly loading = signal(true);
  protected readonly error = signal<string | null>(null);

  protected readonly emptyState = computed(() => EMPTY_MESSAGES[this.selectedFilter()]);

  private activeRequest: Subscription | null = null;
  private pollTimerId: ReturnType<typeof setInterval> | null = null;

  private readonly onVisibilityChange = (): void => {
    if (this.doc.visibilityState === 'visible') {
      this.fetchApprovals(true);
    }
  };

  ngOnInit(): void {
    this.fetchApprovals(false);

    this.pollTimerId = globalThis.setInterval(() => {
      if (this.doc.visibilityState === 'visible') {
        this.fetchApprovals(true);
      }
    }, POLL_INTERVAL_MS);

    this.doc.addEventListener('visibilitychange', this.onVisibilityChange);

    this.destroyRef.onDestroy(() => {
      this.activeRequest?.unsubscribe();
      this.activeRequest = null;
      if (this.pollTimerId !== null) {
        globalThis.clearInterval(this.pollTimerId);
        this.pollTimerId = null;
      }
      this.doc.removeEventListener('visibilitychange', this.onVisibilityChange);
    });
  }

  protected selectFilter(filter: StatusFilter): void {
    if (this.selectedFilter() === filter) {
      return;
    }
    this.selectedFilter.set(filter);
    this.fetchApprovals(false);
  }

  protected formatCreatedAt(iso: string): string {
    return formatShortDateTimeTr(iso);
  }

  protected retry(): void {
    this.fetchApprovals(false);
  }

  private fetchApprovals(silent: boolean): void {
    this.activeRequest?.unsubscribe();

    if (!silent) {
      this.loading.set(true);
    }

    const currentFilter = this.selectedFilter();
    const statusParam: ApprovalStatus | undefined =
      currentFilter === 'ALL' ? undefined : currentFilter;

    this.activeRequest = this.api.list(statusParam).subscribe({
      next: (items) => {
        this.approvals.set(items);
        this.error.set(null);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        const parsed = parseApiError(err, 'Onay listesi yüklenemedi.');
        this.error.set(parsed.detail);
        this.loading.set(false);
      },
    });
  }
}
