import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  computed,
  inject,
  signal,
} from '@angular/core';
import { ActivatedRoute, Params, Router, RouterLink } from '@angular/router';
import { Subscription } from 'rxjs';
import { AuditApi } from '../../core/audit-api';
import { AuthService } from '../../core/auth.service';
import {
  AuditBreakReason,
  AuditCheckpoint,
  AuditEvent,
  AuditEventType,
  AuditEventsFilter,
  AuditVerifyResult,
} from '../../core/models';
import { parseApiError } from '../../core/problem';
import { formatJsonSafely, revealInvisible } from '../../shared/reveal-invisible';
import {
  formatDateTime,
  formatShortDateTime,
  isoToLocalDateTime,
  localDateTimeToIso,
} from '../../shared/time';

export const AUDIT_PERMISSION_MESSAGE =
  'This screen requires audit permission (vetogate:audit)';

interface EventTypeOption {
  readonly value: AuditEventType;
  readonly label: string;
}

type EventBadgeTone = 'red' | 'blue' | 'orange' | 'green' | 'purple' | 'gray';

const EVENT_TYPE_OPTIONS: readonly EventTypeOption[] = [
  { value: 'tool_call.denied', label: 'Tool call denied' },
  { value: 'tool_call.rejected', label: 'Tool call rejected' },
  { value: 'tool_call.forwarded', label: 'Tool call forwarded' },
  { value: 'tool_call.completed', label: 'Tool call completed' },
  { value: 'approval.requested', label: 'Approval requested' },
  { value: 'approval.approved', label: 'Approval approved' },
  { value: 'approval.rejected', label: 'Approval rejected' },
  { value: 'approval.expired', label: 'Approval expired' },
  { value: 'approval.executed', label: 'Approval executed' },
  { value: 'approval.execution_unknown', label: 'Approval execution unknown' },
  { value: 'circuit.reset', label: 'Circuit breaker reset' },
  { value: 'budget.redis_failure_allowed', label: 'Budget Redis failure allowed' },
];

const EVENT_TYPE_LABELS: Readonly<Record<string, string>> = Object.fromEntries(
  EVENT_TYPE_OPTIONS.map((option) => [option.value, option.label]),
);

const BREAK_REASON_LABELS: Record<AuditBreakReason, string> = {
  seq_gap: 'Missing record (sequence gap)',
  prev_hash_mismatch: 'Previous hash does not match',
  hash_mismatch: 'Record was modified',
};

interface AuditEventView {
  readonly seq: number;
  readonly id: string;
  readonly rawApprovalId: string | null;
  readonly shortTime: string;
  readonly fullTime: string;
  readonly eventType: string;
  readonly eventLabel: string;
  readonly tone: EventBadgeTone;
  readonly agent: string;
  readonly onBehalfOf: string;
  readonly actor: string;
  readonly tool: string;
  readonly decision: string;
  readonly risk: string;
  readonly ruleId: string;
  readonly policyVersion: string;
  readonly sessionId: string;
  readonly correlationId: string;
  readonly argsHash: string;
  readonly approvalIdDisplay: string;
  readonly detailsText: string;
  readonly prevHash: string;
  readonly hash: string;
  readonly hasInvisible: boolean;
}

function resolveEventTone(eventType: string): EventBadgeTone {
  switch (eventType) {
    case 'tool_call.denied':
    case 'tool_call.rejected':
    case 'approval.rejected':
      return 'red';
    case 'tool_call.forwarded':
    case 'tool_call.completed':
      return 'blue';
    case 'approval.approved':
    case 'approval.executed':
      return 'green';
    case 'approval.requested':
    case 'approval.expired':
    case 'approval.execution_unknown':
    case 'budget.redis_failure_allowed':
      return 'orange';
    case 'circuit.reset':
      return 'purple';
    default:
      return 'gray';
  }
}

function toAuditEventView(event: AuditEvent): AuditEventView {
  let hasInvisible = false;

  const sanitize = (value: string | null | undefined): string => {
    if (value === null || value === undefined || value.length === 0) {
      return '—';
    }
    const revealed = revealInvisible(value);
    if (revealed.found) {
      hasInvisible = true;
    }
    return revealed.text;
  };

  const eventTypeRevealed = revealInvisible(event.eventType);
  if (eventTypeRevealed.found) {
    hasInvisible = true;
  }

  const detailsView = formatJsonSafely(event.details ?? {});
  if (detailsView.found) {
    hasInvisible = true;
  }

  return {
    seq: event.seq,
    id: sanitize(event.id),
    rawApprovalId:
      event.approvalId !== null && event.approvalId.trim().length > 0
        ? event.approvalId.trim()
        : null,
    shortTime: formatShortDateTime(event.occurredAt),
    fullTime: formatDateTime(event.occurredAt),
    eventType: eventTypeRevealed.text,
    eventLabel: EVENT_TYPE_LABELS[event.eventType] ?? eventTypeRevealed.text,
    tone: resolveEventTone(event.eventType),
    agent: sanitize(event.agentId),
    onBehalfOf: sanitize(event.onBehalfOf),
    actor: sanitize(event.actor),
    tool: sanitize(event.tool),
    decision: sanitize(event.decision),
    risk: sanitize(event.risk),
    ruleId: sanitize(event.ruleId),
    policyVersion: sanitize(event.policyVersion),
    sessionId: sanitize(event.sessionId),
    correlationId: sanitize(event.correlationId),
    argsHash: sanitize(event.argsHash),
    approvalIdDisplay: sanitize(event.approvalId),
    detailsText: detailsView.text,
    prevHash: sanitize(event.prevHash),
    hash: sanitize(event.hash),
    hasInvisible,
  };
}

@Component({
  selector: 'app-audit-page',
  imports: [RouterLink],
  templateUrl: './audit.html',
  styleUrl: './audit.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AuditPage implements OnInit {
  private readonly api = inject(AuditApi);
  private readonly auth = inject(AuthService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly permissionMessage = AUDIT_PERMISSION_MESSAGE;
  protected readonly eventTypeOptions = EVENT_TYPE_OPTIONS;

  protected readonly hasAuditScope = this.auth.hasAuditScope;
  protected readonly permissionDenied = signal(false);
  protected readonly showPermissionBlock = computed(
    () => !this.hasAuditScope() || this.permissionDenied(),
  );

  // Filter form fields
  protected readonly filterType = signal('');
  protected readonly filterAgent = signal('');
  protected readonly filterTool = signal('');
  protected readonly filterCorrelationId = signal('');
  protected readonly filterApprovalId = signal('');
  protected readonly filterFrom = signal('');
  protected readonly filterTo = signal('');

  // Events list state
  protected readonly events = signal<readonly AuditEvent[]>([]);
  protected readonly eventViews = computed(() => this.events().map(toAuditEventView));
  protected readonly nextBeforeSeq = signal<number | null>(null);
  protected readonly loading = signal(false);
  protected readonly loadingMore = signal(false);
  protected readonly eventsError = signal<string | null>(null);
  protected readonly expandedSeqs = signal<ReadonlySet<number>>(new Set());

  // Chain verification state
  protected readonly verifying = signal(false);
  protected readonly verifyResult = signal<AuditVerifyResult | null>(null);
  protected readonly verifyError = signal<string | null>(null);

  // Checkpoint state
  protected readonly checkpoint = signal<AuditCheckpoint | null>(null);
  protected readonly checkpointLoading = signal(false);
  protected readonly checkpointEmpty = signal(false);
  protected readonly checkpointError = signal<string | null>(null);

  private appliedFilter: AuditEventsFilter = {};
  private eventsSub: Subscription | null = null;
  private checkpointSub: Subscription | null = null;
  private verifySub: Subscription | null = null;

  ngOnInit(): void {
    this.destroyRef.onDestroy(() => {
      this.eventsSub?.unsubscribe();
      this.checkpointSub?.unsubscribe();
      this.verifySub?.unsubscribe();
    });

    if (!this.hasAuditScope()) {
      return;
    }

    const queryParams = this.route.snapshot.queryParamMap;
    const type = queryParams.get('type')?.trim() ?? '';
    const agent = queryParams.get('agent')?.trim() ?? '';
    const tool = queryParams.get('tool')?.trim() ?? '';
    const correlationId = queryParams.get('correlationId')?.trim() ?? '';
    const approvalId = queryParams.get('approvalId')?.trim() ?? '';
    const fromIso = queryParams.get('from')?.trim() ?? '';
    const toIso = queryParams.get('to')?.trim() ?? '';

    this.filterType.set(type);
    this.filterAgent.set(agent);
    this.filterTool.set(tool);
    this.filterCorrelationId.set(correlationId);
    this.filterApprovalId.set(approvalId);
    this.filterFrom.set(isoToLocalDateTime(fromIso));
    this.filterTo.set(isoToLocalDateTime(toIso));

    this.appliedFilter = {
      type: type || null,
      agent: agent || null,
      tool: tool || null,
      correlationId: correlationId || null,
      approvalId: approvalId || null,
      from: fromIso || null,
      to: toIso || null,
    };

    this.loadCheckpoint();
    this.fetchEvents(this.appliedFilter, false);
  }

  protected onFilterTypeChange(event: Event): void {
    this.filterType.set((event.target as HTMLSelectElement).value);
  }

  protected onFilterAgentInput(event: Event): void {
    this.filterAgent.set((event.target as HTMLInputElement).value);
  }

  protected onFilterToolInput(event: Event): void {
    this.filterTool.set((event.target as HTMLInputElement).value);
  }

  protected onFilterCorrelationInput(event: Event): void {
    this.filterCorrelationId.set((event.target as HTMLInputElement).value);
  }

  protected onFilterApprovalInput(event: Event): void {
    this.filterApprovalId.set((event.target as HTMLInputElement).value);
  }

  protected onFilterFromInput(event: Event): void {
    this.filterFrom.set((event.target as HTMLInputElement).value);
  }

  protected onFilterToInput(event: Event): void {
    this.filterTo.set((event.target as HTMLInputElement).value);
  }

  protected onSearchSubmit(event: Event): void {
    event.preventDefault();
    if (this.showPermissionBlock()) {
      return;
    }

    const filter: AuditEventsFilter = {
      type: this.filterType().trim() || null,
      agent: this.filterAgent().trim() || null,
      tool: this.filterTool().trim() || null,
      correlationId: this.filterCorrelationId().trim() || null,
      approvalId: this.filterApprovalId().trim() || null,
      from: localDateTimeToIso(this.filterFrom()),
      to: localDateTimeToIso(this.filterTo()),
    };

    this.appliedFilter = filter;
    this.syncQueryParams(filter);
    this.expandedSeqs.set(new Set());
    this.fetchEvents(filter, false);
  }

  protected onClearFilters(): void {
    if (this.showPermissionBlock()) {
      return;
    }

    this.filterType.set('');
    this.filterAgent.set('');
    this.filterTool.set('');
    this.filterCorrelationId.set('');
    this.filterApprovalId.set('');
    this.filterFrom.set('');
    this.filterTo.set('');

    this.appliedFilter = {};
    this.syncQueryParams({});
    this.expandedSeqs.set(new Set());
    this.fetchEvents({}, false);
  }

  protected onVerifyChain(): void {
    if (this.verifying() || this.showPermissionBlock()) {
      return;
    }

    this.verifySub?.unsubscribe();
    this.verifying.set(true);
    this.verifyError.set(null);

    this.verifySub = this.api.verify().subscribe({
      next: (result) => {
        this.verifyResult.set(result);
        this.verifying.set(false);
      },
      error: (err: unknown) => {
        this.verifying.set(false);
        const parsed = parseApiError(err, 'Failed to verify audit chain.');
        if (parsed.isForbidden) {
          this.permissionDenied.set(true);
          return;
        }
        this.verifyError.set(parsed.detail);
      },
    });
  }

  protected onLoadMore(): void {
    const beforeSeq = this.nextBeforeSeq();
    if (beforeSeq === null || this.loadingMore() || this.loading() || this.showPermissionBlock()) {
      return;
    }
    this.fetchEvents({ ...this.appliedFilter, beforeSeq }, true);
  }

  protected retryEvents(): void {
    if (this.showPermissionBlock()) {
      return;
    }
    this.fetchEvents(this.appliedFilter, false);
  }

  protected toggleRow(seq: number): void {
    this.expandedSeqs.update((current) => {
      const next = new Set(current);
      if (next.has(seq)) {
        next.delete(seq);
      } else {
        next.add(seq);
      }
      return next;
    });
  }

  protected isExpanded(seq: number): boolean {
    return this.expandedSeqs().has(seq);
  }

  protected formatDateTime(iso: string | null | undefined): string {
    return formatDateTime(iso);
  }

  protected shortenHash(hash: string | null | undefined): string {
    if (!hash) {
      return '—';
    }
    return revealInvisible(hash.slice(0, 16)).text;
  }

  protected safeText(value: string | null | undefined): string {
    if (!value) {
      return '—';
    }
    return revealInvisible(value).text;
  }

  protected formatBreakReason(reason: AuditBreakReason): string {
    return BREAK_REASON_LABELS[reason];
  }

  protected isCheckpointSigned(checkpoint: AuditCheckpoint): boolean {
    return checkpoint.signature !== null && checkpoint.signature.trim().length > 0;
  }

  private loadCheckpoint(): void {
    this.checkpointSub?.unsubscribe();
    this.checkpointLoading.set(true);
    this.checkpointError.set(null);
    this.checkpointEmpty.set(false);

    this.checkpointSub = this.api.getCheckpoint().subscribe({
      next: (cp) => {
        this.checkpoint.set(cp);
        this.checkpointEmpty.set(false);
        this.checkpointLoading.set(false);
      },
      error: (err: unknown) => {
        this.checkpointLoading.set(false);
        const parsed = parseApiError(err, 'Failed to load checkpoint.');
        if (parsed.isNotFound) {
          this.checkpoint.set(null);
          this.checkpointEmpty.set(true);
          return;
        }
        if (parsed.isForbidden) {
          this.permissionDenied.set(true);
          return;
        }
        this.checkpointError.set(parsed.detail);
      },
    });
  }

  private fetchEvents(filter: AuditEventsFilter, append: boolean): void {
    this.eventsSub?.unsubscribe();

    if (append) {
      this.loadingMore.set(true);
    } else {
      this.loading.set(true);
    }
    this.eventsError.set(null);

    this.eventsSub = this.api.listEvents(filter).subscribe({
      next: (response) => {
        if (append) {
          this.events.update((previous) => [...previous, ...response.events]);
          this.loadingMore.set(false);
        } else {
          this.events.set(response.events);
          this.loading.set(false);
        }
        this.nextBeforeSeq.set(response.nextBeforeSeq);
      },
      error: (err: unknown) => {
        if (append) {
          this.loadingMore.set(false);
        } else {
          this.loading.set(false);
        }
        const parsed = parseApiError(err, 'Failed to load audit events.');
        if (parsed.isForbidden) {
          this.permissionDenied.set(true);
          return;
        }
        this.eventsError.set(parsed.detail);
      },
    });
  }

  private syncQueryParams(filter: AuditEventsFilter): void {
    const queryParams: Params = {};
    if (filter.type) {
      queryParams['type'] = filter.type;
    }
    if (filter.agent) {
      queryParams['agent'] = filter.agent;
    }
    if (filter.tool) {
      queryParams['tool'] = filter.tool;
    }
    if (filter.correlationId) {
      queryParams['correlationId'] = filter.correlationId;
    }
    if (filter.approvalId) {
      queryParams['approvalId'] = filter.approvalId;
    }
    if (filter.from) {
      queryParams['from'] = filter.from;
    }
    if (filter.to) {
      queryParams['to'] = filter.to;
    }

    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams,
    });
  }
}
