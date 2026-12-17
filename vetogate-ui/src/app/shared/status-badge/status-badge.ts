import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { ApprovalStatus } from '../../core/models';

const STATUS_LABELS: Record<ApprovalStatus, string> = {
  PENDING: 'Bekliyor',
  APPROVED: 'Onaylandı',
  REJECTED: 'Reddedildi',
  EXPIRED: 'Süresi doldu',
};

@Component({
  selector: 'app-status-badge',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <span class="badge" [class]="'badge badge--' + status().toLowerCase()">
      <span class="badge__dot" aria-hidden="true"></span>
      {{ label() }}
    </span>
  `,
  styles: `
    :host {
      display: inline-flex;
      flex-shrink: 0;
    }

    .badge {
      display: inline-flex;
      align-items: center;
      gap: 0.375rem;
      padding: 0.25rem 0.7rem;
      border-radius: 999px;
      font-size: 0.8125rem;
      font-weight: 600;
      line-height: 1.25;
      letter-spacing: -0.01em;
      white-space: nowrap;
      border: 1px solid transparent;
    }

    .badge__dot {
      width: 0.45rem;
      height: 0.45rem;
      border-radius: 50%;
      background: currentColor;
    }

    .badge--pending {
      color: var(--color-orange-text);
      background: var(--color-orange-tint);
      border-color: var(--color-orange-border);
    }

    .badge--approved {
      color: var(--color-green-text);
      background: var(--color-green-tint);
      border-color: var(--color-green-border);
    }

    .badge--rejected {
      color: var(--color-red-text);
      background: var(--color-red-tint);
      border-color: var(--color-red-border);
    }

    .badge--expired {
      color: var(--color-gray-text);
      background: var(--color-gray-tint);
      border-color: var(--color-gray-border);
    }
  `,
})
export class StatusBadge {
  readonly status = input.required<ApprovalStatus>();
  protected readonly label = computed(() => STATUS_LABELS[this.status()]);
}
