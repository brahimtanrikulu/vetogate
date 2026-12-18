import {
  ChangeDetectionStrategy,
  Component,
  DOCUMENT,
  DestroyRef,
  ElementRef,
  computed,
  effect,
  inject,
  input,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import { RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApprovalApi } from '../../core/approval-api';
import { Approval, ExecutionState, McpContentItem } from '../../core/models';
import { ParsedApiError, parseApiError } from '../../core/problem';
import { Countdown } from '../../shared/countdown/countdown';
import { formatJsonSafely, revealInvisible } from '../../shared/reveal-invisible';
import { StatusBadge } from '../../shared/status-badge/status-badge';
import { formatDateTime, isUuid } from '../../shared/time';

type DecisionAction = 'approve' | 'reject';

const EXECUTION_LABELS: Record<ExecutionState, string> = {
  NOT_STARTED: 'Not started',
  RUNNING: 'Running',
  DONE: 'Completed',
  UNKNOWN: 'Unknown',
};

const POLL_INTERVAL_MS = 5000;

@Component({
  selector: 'app-approval-detail-page',
  imports: [RouterLink, StatusBadge, Countdown],
  templateUrl: './approval-detail.html',
  styleUrl: './approval-detail.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ApprovalDetailPage {
  readonly id = input.required<string>();

  private readonly api = inject(ApprovalApi);
  private readonly destroyRef = inject(DestroyRef);
  private readonly doc = inject(DOCUMENT);

  private readonly dialogRef = viewChild<ElementRef<HTMLDialogElement>>('decisionDialog');
  private readonly reasonInputRef = viewChild<ElementRef<HTMLTextAreaElement>>('reasonInput');

  protected readonly invalidId = computed(() => !isUuid(this.id()));
  protected readonly approval = signal<Approval | null>(null);
  protected readonly loading = signal(false);
  protected readonly loadError = signal<ParsedApiError | null>(null);

  protected readonly countdownExpired = signal(false);
  protected readonly activeAction = signal<DecisionAction | null>(null);
  protected readonly reason = signal('');
  protected readonly submitting = signal(false);
  protected readonly actionError = signal<ParsedApiError | null>(null);
  protected readonly actionSuccess = signal<string | null>(null);

  protected readonly canDecide = computed(() => {
    const item = this.approval();
    return item !== null && item.status === 'PENDING' && !this.countdownExpired();
  });

  protected readonly argumentsView = computed(() => {
    const item = this.approval();
    if (!item) {
      return { text: '{}', found: false, count: 0 };
    }
    return formatJsonSafely(item.arguments);
  });

  protected readonly structuredResultView = computed(() => {
    const structured = this.approval()?.result?.structuredContent;
    if (!structured) {
      return null;
    }
    return formatJsonSafely(structured);
  });

  protected readonly resultTextBlocks = computed(() => {
    const content = this.approval()?.result?.content;
    if (!content || content.length === 0) {
      return [];
    }
    return content.map((entry, index) => ({
      key: `${index}-${entry.type}`,
      type: entry.type,
      text: this.formatContentItem(entry),
    }));
  });

  protected readonly isSubmitDisabled = computed(() => {
    if (this.submitting()) {
      return true;
    }
    if (this.activeAction() === 'reject') {
      return this.reason().trim().length === 0;
    }
    return false;
  });

  private activeRequest: Subscription | null = null;
  private decisionRequest: Subscription | null = null;
  private pollTimerId: ReturnType<typeof setInterval> | null = null;
  private lastTriggerElement: HTMLElement | null = null;

  private readonly onVisibilityChange = (): void => {
    const current = this.approval();
    if (
      this.doc.visibilityState === 'visible' &&
      current !== null &&
      current.status === 'PENDING' &&
      !this.submitting()
    ) {
      this.fetchApproval(current.id, true);
    }
  };

  constructor() {
    this.doc.addEventListener('visibilitychange', this.onVisibilityChange);

    effect(() => {
      const currentId = this.id();
      untracked(() => {
        this.stopPolling();
        this.activeRequest?.unsubscribe();
        this.decisionRequest?.unsubscribe();
        this.approval.set(null);
        this.loadError.set(null);
        this.actionError.set(null);
        this.actionSuccess.set(null);
        this.countdownExpired.set(false);
        this.closeDialogInternal(false);

        if (!isUuid(currentId)) {
          this.loading.set(false);
          return;
        }

        this.fetchApproval(currentId, false);
      });
    });

    effect(() => {
      const inputEl = this.reasonInputRef()?.nativeElement;
      if (inputEl && this.activeAction() !== null) {
        inputEl.focus();
      }
    });

    this.destroyRef.onDestroy(() => {
      this.stopPolling();
      this.activeRequest?.unsubscribe();
      this.decisionRequest?.unsubscribe();
      this.doc.removeEventListener('visibilitychange', this.onVisibilityChange);
    });
  }

  protected formatDateTime(iso: string | null | undefined): string {
    return formatDateTime(iso);
  }

  protected formatExecutionState(state: ExecutionState): string {
    return EXECUTION_LABELS[state];
  }

  protected onCountdownExpired(expired: boolean): void {
    this.countdownExpired.set(expired);
    if (expired && this.activeAction() !== null && !this.submitting()) {
      this.closeDialog();
    }
  }

  protected openSheet(action: DecisionAction, event: Event): void {
    if (!this.canDecide() || this.submitting()) {
      return;
    }
    this.lastTriggerElement = event.currentTarget as HTMLElement | null;
    this.activeAction.set(action);
    this.reason.set('');
    this.actionError.set(null);
    this.actionSuccess.set(null);

    const dialog = this.dialogRef()?.nativeElement;
    if (dialog) {
      if (typeof dialog.showModal === 'function') {
        if (!dialog.open) {
          dialog.showModal();
        }
      } else {
        dialog.setAttribute('open', '');
      }
    }
  }

  protected closeDialog(): void {
    if (this.submitting()) {
      return;
    }
    this.closeDialogInternal(true);
  }

  protected onDialogCancel(event: Event): void {
    event.preventDefault();
    this.closeDialog();
  }

  protected onDialogBackdropClick(event: MouseEvent): void {
    const dialog = this.dialogRef()?.nativeElement;
    if (dialog && event.target === dialog) {
      this.closeDialog();
    }
  }

  protected onReasonInput(event: Event): void {
    const target = event.target as HTMLTextAreaElement;
    this.reason.set(target.value);
  }

  protected onSubmitDecision(event: Event): void {
    event.preventDefault();
    const action = this.activeAction();
    const current = this.approval();
    if (!action || !current || this.isSubmitDisabled()) {
      return;
    }

    const trimmedReason = this.reason().trim();
    if (action === 'reject' && trimmedReason.length === 0) {
      return;
    }

    this.submitting.set(true);
    this.actionError.set(null);
    this.actionSuccess.set(null);

    const request$ =
      action === 'approve'
        ? this.api.approve(current.id, trimmedReason)
        : this.api.reject(current.id, trimmedReason);

    this.decisionRequest?.unsubscribe();
    this.decisionRequest = request$.subscribe({
      next: (updated) => {
        this.submitting.set(false);
        this.applyApproval(updated);
        this.closeDialogInternal(false);
        this.actionSuccess.set(
          action === 'approve' ? 'Request approved successfully.' : 'Request rejected.',
        );
      },
      error: (err: unknown) => {
        this.submitting.set(false);
        const parsed = parseApiError(
          err,
          action === 'approve' ? 'Failed to approve request.' : 'Failed to reject request.',
        );
        this.actionError.set(parsed);
        this.closeDialogInternal(true);
        if (parsed.isConflict) {
          this.fetchApproval(current.id, true);
        }
      },
    });
  }

  protected retryLoad(): void {
    const currentId = this.id();
    if (isUuid(currentId)) {
      this.fetchApproval(currentId, false);
    }
  }

  private fetchApproval(id: string, silent: boolean): void {
    this.activeRequest?.unsubscribe();
    if (!silent) {
      this.loading.set(true);
      this.loadError.set(null);
    }

    this.activeRequest = this.api.get(id).subscribe({
      next: (item) => {
        this.applyApproval(item);
        this.loadError.set(null);
        this.loading.set(false);
      },
      error: (err: unknown) => {
        const parsed = parseApiError(err, 'Failed to load approval record.');
        if (!silent) {
          this.loadError.set(parsed);
        } else if (parsed.isNotFound) {
          this.loadError.set(parsed);
          this.stopPolling();
        }
        this.loading.set(false);
      },
    });
  }

  private applyApproval(item: Approval): void {
    this.approval.set(item);
    const expiresMs = Date.parse(item.expiresAt);
    this.countdownExpired.set(!Number.isNaN(expiresMs) && expiresMs <= Date.now());

    if (item.status === 'PENDING') {
      this.startPolling(item.id);
    } else {
      this.stopPolling();
    }
  }

  private startPolling(id: string): void {
    if (this.pollTimerId !== null) {
      return;
    }
    this.pollTimerId = globalThis.setInterval(() => {
      if (this.doc.visibilityState === 'visible' && !this.submitting()) {
        this.fetchApproval(id, true);
      }
    }, POLL_INTERVAL_MS);
  }

  private stopPolling(): void {
    if (this.pollTimerId !== null) {
      globalThis.clearInterval(this.pollTimerId);
      this.pollTimerId = null;
    }
  }

  private closeDialogInternal(restoreFocus: boolean): void {
    const dialog = this.dialogRef()?.nativeElement;
    if (dialog) {
      if (typeof dialog.close === 'function' && dialog.open) {
        dialog.close();
      } else {
        dialog.removeAttribute('open');
      }
    }
    this.activeAction.set(null);
    this.reason.set('');
    if (restoreFocus && this.lastTriggerElement) {
      this.lastTriggerElement.focus();
      this.lastTriggerElement = null;
    }
  }

  private formatContentItem(item: McpContentItem): string {
    const record = item as Record<string, unknown>;
    if (item.type === 'text' && typeof record['text'] === 'string') {
      return revealInvisible(record['text']).text;
    }
    return formatJsonSafely(item).text;
  }
}
