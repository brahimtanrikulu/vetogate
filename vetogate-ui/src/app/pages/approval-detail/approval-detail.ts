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
import { ApprovalEvents } from '../../core/approval-events';
import { AuthService } from '../../core/auth.service';
import { presentApproval, toolLabel } from '../../core/display';
import { DisplayStore } from '../../core/display-store';
import { Approval, ApprovalContext, EarlierCallOutcome, McpContentItem } from '../../core/models';
import { ParsedApiError, parseApiError } from '../../core/problem';
import { Countdown } from '../../shared/countdown/countdown';
import { formatJsonSafely, revealInvisible } from '../../shared/reveal-invisible';
import { formatDateTime, formatShortDateTime, isUuid } from '../../shared/time';

type DecisionAction = 'approve' | 'reject';

type OutcomeTone = 'success' | 'danger' | 'neutral' | 'warning';

interface Outcome {
  readonly tone: OutcomeTone;
  readonly title: string;
  readonly detail: string | null;
  readonly reason: string | null;
}

interface EarlierCallRow {
  readonly key: string;
  readonly label: string;
  readonly time: string;
  readonly outcome: string;
  readonly untrusted: boolean;
}

const EARLIER_OUTCOME_LABELS: Record<EarlierCallOutcome, string> = {
  RAN: 'Done',
  BLOCKED: 'Blocked by policy',
  STOPPED: 'Stopped by a limit',
  APPROVAL_REQUESTED: 'Asked for approval',
};

/** Ready-made rejection reasons; the approver can still type their own. */
export const QUICK_REJECT_REASONS: readonly string[] = [
  'The customer did not ask for this',
  'The amount or account looks wrong',
  'Looks like a trick in a message or ticket',
];

const timeFormatter = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit' });

const POLL_INTERVAL_MS = 5000;

@Component({
  selector: 'app-approval-detail-page',
  imports: [RouterLink, Countdown],
  templateUrl: './approval-detail.html',
  styleUrl: './approval-detail.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ApprovalDetailPage {
  readonly id = input.required<string>();

  private readonly api = inject(ApprovalApi);
  private readonly events = inject(ApprovalEvents);
  private readonly displayStore = inject(DisplayStore);
  private readonly auth = inject(AuthService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly doc = inject(DOCUMENT);

  private readonly dialogRef = viewChild<ElementRef<HTMLDialogElement>>('decisionDialog');
  private readonly reasonInputRef = viewChild<ElementRef<HTMLTextAreaElement>>('reasonInput');

  protected readonly quickReasons = QUICK_REJECT_REASONS;

  protected readonly invalidId = computed(() => !isUuid(this.id()));
  protected readonly approval = signal<Approval | null>(null);
  protected readonly context = signal<ApprovalContext | null>(null);
  protected readonly loading = signal(false);
  protected readonly loadError = signal<ParsedApiError | null>(null);

  protected readonly countdownExpired = signal(false);
  protected readonly activeAction = signal<DecisionAction | null>(null);
  protected readonly reason = signal('');
  protected readonly submitting = signal(false);
  protected readonly actionError = signal<ParsedApiError | null>(null);

  protected readonly view = computed(() => {
    const item = this.approval();
    return item === null ? null : presentApproval(item, this.displayStore.display());
  });

  /** The request was made on behalf of the signed-in person, who therefore may not decide it. */
  protected readonly isOwnRequest = computed(() => {
    const item = this.approval();
    const me = this.auth.subject();
    return item !== null && me !== null && item.onBehalfOf === me;
  });

  protected readonly isPending = computed(() => {
    const item = this.approval();
    return item !== null && item.status === 'PENDING' && !this.countdownExpired();
  });

  protected readonly canDecide = computed(() => this.isPending() && !this.isOwnRequest());

  protected readonly ruleText = computed(() => {
    const described = this.context()?.ruleDescription;
    if (described) {
      return described;
    }
    return 'Your organization’s rules say a person has to approve this before it happens.';
  });

  protected readonly earlierCalls = computed<readonly EarlierCallRow[]>(() => {
    const calls = this.context()?.earlierCalls ?? [];
    const display = this.displayStore.display();
    return calls.map((call, index) => ({
      key: `${index}-${call.occurredAt}`,
      label: toolLabel(display, call.tool),
      time: this.formatTime(call.occurredAt),
      outcome: EARLIER_OUTCOME_LABELS[call.outcome] ?? call.outcome,
      untrusted: call.untrustedContent,
    }));
  });

  /** Names of earlier steps that read outside content, such as "Read a support ticket". */
  protected readonly untrustedSteps = computed(() => {
    const labels = this.earlierCalls()
      .filter((call) => call.untrusted)
      .map((call) => call.label.charAt(0).toLowerCase() + call.label.slice(1));
    return Array.from(new Set(labels));
  });

  protected readonly outcome = computed<Outcome | null>(() => {
    const item = this.approval();
    if (item === null) {
      return null;
    }
    const me = this.auth.subject();
    const who = item.decidedBy === me ? 'you' : (item.decidedBy ?? 'someone');
    const when = item.decidedAt ? ` · ${formatShortDateTime(item.decidedAt)}` : '';
    const isError = item.result?.isError === true;
    switch (item.status) {
      case 'APPROVED': {
        let tone: OutcomeTone = 'success';
        let detail: string;
        if (item.execution === 'DONE') {
          detail = isError
            ? 'It ran, but the system reported an error. See the result below.'
            : 'It has been done.';
          tone = isError ? 'warning' : 'success';
        } else if (item.execution === 'UNKNOWN') {
          detail =
            'We could not confirm whether it ran. Check with the team that owns this system before trying again.';
          tone = 'warning';
        } else if (item.execution === 'RUNNING') {
          detail = 'Running now…';
        } else {
          detail = 'It runs as soon as the assistant checks back, usually within seconds.';
        }
        return { tone, title: `Approved by ${who}${when}`, detail, reason: item.decisionReason };
      }
      case 'REJECTED':
        return {
          tone: 'danger',
          title: `Rejected by ${who}${when}`,
          detail: 'It did not happen.',
          reason: item.decisionReason,
        };
      case 'EXPIRED':
        return {
          tone: 'neutral',
          title: 'Expired',
          detail: 'Nobody decided in time, so it did not happen.',
          reason: null,
        };
      default:
        if (this.countdownExpired()) {
          return {
            tone: 'neutral',
            title: 'Time is up',
            detail: 'Nobody decided in time, so it will not happen.',
            reason: null,
          };
        }
        return null;
    }
  });

  protected readonly argumentsView = computed(() => {
    const item = this.approval();
    return item ? formatJsonSafely(item.arguments) : { text: '{}', found: false, count: 0 };
  });

  protected readonly resultTextBlocks = computed(() => {
    const content = this.approval()?.result?.content;
    if (!content || content.length === 0) {
      return [];
    }
    return content.map((entry, index) => ({
      key: `${index}-${entry.type}`,
      text: this.formatContentItem(entry),
    }));
  });

  protected readonly isSubmitDisabled = computed(() => {
    if (this.submitting()) {
      return true;
    }
    return this.activeAction() === 'reject' && this.reason().trim().length === 0;
  });

  private activeRequest: Subscription | null = null;
  private contextRequest: Subscription | null = null;
  private decisionRequest: Subscription | null = null;
  private pollTimerId: ReturnType<typeof setInterval> | null = null;
  private lastTriggerElement: HTMLElement | null = null;

  private readonly onVisibilityChange = (): void => {
    const current = this.approval();
    if (
      this.doc.visibilityState === 'visible' &&
      current?.status === 'PENDING' &&
      !this.submitting()
    ) {
      this.fetchApproval(current.id, true);
    }
  };

  constructor() {
    this.displayStore.load();
    this.doc.addEventListener('visibilitychange', this.onVisibilityChange);

    effect(() => {
      const currentId = this.id();
      untracked(() => {
        this.stopPolling();
        this.activeRequest?.unsubscribe();
        this.contextRequest?.unsubscribe();
        this.decisionRequest?.unsubscribe();
        this.approval.set(null);
        this.context.set(null);
        this.loadError.set(null);
        this.actionError.set(null);
        this.countdownExpired.set(false);
        this.closeDialogInternal(false);

        if (!isUuid(currentId)) {
          this.loading.set(false);
          return;
        }
        this.fetchApproval(currentId, false);
        this.fetchContext(currentId);
      });
    });

    effect(() => {
      const inputEl = this.reasonInputRef()?.nativeElement;
      if (inputEl && this.activeAction() === 'reject') {
        inputEl.focus();
      }
    });

    this.destroyRef.onDestroy(() => {
      this.stopPolling();
      this.activeRequest?.unsubscribe();
      this.contextRequest?.unsubscribe();
      this.decisionRequest?.unsubscribe();
      this.doc.removeEventListener('visibilitychange', this.onVisibilityChange);
    });
  }

  protected formatDateTime(iso: string | null | undefined): string {
    return formatDateTime(iso);
  }

  protected formatShortDateTime(iso: string | null | undefined): string {
    return formatShortDateTime(iso);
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
    this.reason.set((event.target as HTMLTextAreaElement).value);
  }

  protected useQuickReason(text: string): void {
    this.reason.set(text);
  }

  protected onSubmitDecision(event: Event): void {
    event.preventDefault();
    const action = this.activeAction();
    const current = this.approval();
    if (!action || !current || this.isSubmitDisabled()) {
      return;
    }
    const trimmedReason = this.reason().trim();

    this.submitting.set(true);
    this.actionError.set(null);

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
        this.events.notifyChanged(updated.id);
      },
      error: (err: unknown) => {
        this.submitting.set(false);
        const parsed = parseApiError(
          err,
          action === 'approve' ? 'Could not approve the request.' : 'Could not reject the request.',
        );
        this.actionError.set(parsed);
        this.closeDialogInternal(true);
        if (parsed.isConflict) {
          this.fetchApproval(current.id, true);
          this.events.notifyChanged(current.id);
        }
      },
    });
  }

  protected retryLoad(): void {
    const currentId = this.id();
    if (isUuid(currentId)) {
      this.fetchApproval(currentId, false);
      this.fetchContext(currentId);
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
        const wasPending = this.approval()?.status === 'PENDING';
        this.applyApproval(item);
        this.loadError.set(null);
        this.loading.set(false);
        if (wasPending && item.status !== 'PENDING') {
          this.events.notifyChanged(item.id);
        }
      },
      error: (err: unknown) => {
        const parsed = parseApiError(err, 'Could not load the request.');
        if (!silent || parsed.isNotFound) {
          this.loadError.set(parsed);
          this.stopPolling();
        }
        this.loading.set(false);
      },
    });
  }

  private fetchContext(id: string): void {
    this.contextRequest?.unsubscribe();
    this.contextRequest = this.api.context(id).subscribe({
      next: (context) => this.context.set(context),
      // The context only adds explanations; without it the page still works.
      error: () => this.context.set(null),
    });
  }

  private applyApproval(item: Approval): void {
    this.approval.set(item);
    const expiresMs = Date.parse(item.expiresAt);
    this.countdownExpired.set(
      item.status === 'PENDING' && !Number.isNaN(expiresMs) && expiresMs <= Date.now(),
    );
    const settling =
      item.status === 'APPROVED' &&
      (item.execution === 'NOT_STARTED' || item.execution === 'RUNNING');
    if (item.status === 'PENDING' || settling) {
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

  private formatTime(iso: string): string {
    const ms = Date.parse(iso);
    return Number.isNaN(ms) ? '' : timeFormatter.format(new Date(ms));
  }

  private formatContentItem(item: McpContentItem): string {
    const record = item as Record<string, unknown>;
    if (item.type === 'text' && typeof record['text'] === 'string') {
      return revealInvisible(record['text']).text;
    }
    return formatJsonSafely(item).text;
  }
}
