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

export const AUDIT_PERMISSION_MESSAGE = 'This screen requires audit permission (vetogate:audit)';

interface EventTypeOption {
  readonly value: AuditEventType;
  readonly label: string;
}

interface EventTypeGroup {
  readonly label: string;
  readonly options: readonly EventTypeOption[];
}

type EventBadgeTone = 'red' | 'blue' | 'orange' | 'green' | 'purple' | 'gray';

/** Time ranges offered as one-tap chips; "custom" shows from/to fields. */
export type TimeRange = 'all' | '1h' | '24h' | '7d' | 'custom';

export const TIME_RANGES: readonly { readonly value: TimeRange; readonly label: string }[] = [
  { value: 'all', label: 'All time' },
  { value: '1h', label: 'Last hour' },
  { value: '24h', label: 'Last 24 hours' },
  { value: '7d', label: 'Last 7 days' },
  { value: 'custom', label: 'Custom' },
];

const RANGE_MS: Readonly<Record<'1h' | '24h' | '7d', number>> = {
  '1h': 60 * 60 * 1000,
  '24h': 24 * 60 * 60 * 1000,
  '7d': 7 * 24 * 60 * 60 * 1000,
};

const EVENT_TYPE_GROUPS: readonly EventTypeGroup[] = [
  {
    label: 'Tool calls',
    options: [
      { value: 'tool_call.forwarded', label: 'Sent to the tool' },
      { value: 'tool_call.completed', label: 'Tool call finished' },
      { value: 'tool_call.denied', label: 'Blocked by policy' },
      { value: 'tool_call.rejected', label: 'Stopped by a limit or loop breaker' },
    ],
  },
  {
    label: 'Approvals',
    options: [
      { value: 'approval.requested', label: 'Approval requested' },
      { value: 'approval.approved', label: 'Approved' },
      { value: 'approval.rejected', label: 'Rejected' },
      { value: 'approval.expired', label: 'Expired without a decision' },
      { value: 'approval.executed', label: 'Approved call ran' },
      { value: 'approval.execution_unknown', label: 'Approved call: outcome unknown' },
    ],
  },
  {
    label: 'System',
    options: [
      { value: 'circuit.reset', label: 'Stopped assistant unblocked' },
      { value: 'budget.redis_failure_allowed', label: 'Limit check skipped (Redis unavailable)' },
    ],
  },
];

const EVENT_TYPE_OPTIONS: readonly EventTypeOption[] = EVENT_TYPE_GROUPS.flatMap(
  (group) => group.options,
);

const EVENT_TYPE_LABELS: Readonly<Record<string, string>> = Object.fromEntries(
  EVENT_TYPE_OPTIONS.map((option) => [option.value, option.label]),
);

/** One applied filter shown as a removable chip. */
export interface ActiveFilter {
  readonly key: FilterKey;
  readonly label: string;
}

type FilterKey = 'type' | 'agent' | 'tool' | 'correlationId' | 'approvalId' | 'time';

const BREAK_REASON_LABELS: Record<AuditBreakReason, string> = {
  seq_gap: 'Missing record (sequence gap)',
  prev_hash_mismatch: 'Previous hash does not match',
  hash_mismatch: 'Record was modified',
};

interface AuditEventView {
  readonly seq: number;
  readonly id: string;
  readonly rawApprovalId: string | null;
  readonly rawTool: string | null;
  readonly rawCorrelationId: string | null;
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
    rawTool: event.tool && event.tool.trim().length > 0 ? event.tool.trim() : null,
    rawCorrelationId:
      event.correlationId && event.correlationId.trim().length > 0
        ? event.correlationId.trim()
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
  protected readonly eventTypeGroups = EVENT_TYPE_GROUPS;
  protected readonly timeRanges = TIME_RANGES;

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
  protected readonly timeRange = signal<TimeRange>('all');
  protected readonly moreOpen = signal(false);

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

  private readonly applied = signal<AuditEventsFilter>({});
  private readonly appliedRange = signal<TimeRange>('all');

  protected readonly activeFilters = computed<readonly ActiveFilter[]>(() => {
    const filter = this.applied();
    const chips: ActiveFilter[] = [];
    if (filter.type) {
      chips.push({ key: 'type', label: EVENT_TYPE_LABELS[filter.type] ?? filter.type });
    }
    if (filter.tool) {
      chips.push({ key: 'tool', label: `Tool: ${filter.tool}` });
    }
    if (filter.agent) {
      chips.push({ key: 'agent', label: `Agent: ${filter.agent}` });
    }
    if (filter.correlationId) {
      chips.push({ key: 'correlationId', label: `Request: ${filter.correlationId}` });
    }
    if (filter.approvalId) {
      chips.push({ key: 'approvalId', label: `Approval: ${filter.approvalId}` });
    }
    const range = this.appliedRange();
    if (range === 'custom' && (filter.from || filter.to)) {
      chips.push({
        key: 'time',
        label: `${filter.from ? formatShortDateTime(filter.from) : '…'} – ${filter.to ? formatShortDateTime(filter.to) : 'now'}`,
      });
    } else if (range !== 'all' && range !== 'custom') {
      chips.push({
        key: 'time',
        label: TIME_RANGES.find((item) => item.value === range)?.label ?? range,
      });
    }
    return chips;
  });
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
    const rangeParam = queryParams.get('range')?.trim() ?? '';

    this.filterType.set(type);
    this.filterAgent.set(agent);
    this.filterTool.set(tool);
    this.filterCorrelationId.set(correlationId);
    this.filterApprovalId.set(approvalId);
    this.filterFrom.set(isoToLocalDateTime(fromIso));
    this.filterTo.set(isoToLocalDateTime(toIso));
    if (rangeParam === '1h' || rangeParam === '24h' || rangeParam === '7d') {
      this.timeRange.set(rangeParam);
    } else if (fromIso || toIso) {
      this.timeRange.set('custom');
    }
    this.moreOpen.set(correlationId.length > 0 || approvalId.length > 0);

    this.applied.set(this.buildFilter());
    this.appliedRange.set(this.timeRange());

    this.loadCheckpoint();
    this.fetchEvents(this.applied(), false);
  }

  protected onFilterTypeChange(event: Event): void {
    this.filterType.set((event.target as HTMLSelectElement).value);
    this.apply();
  }

  protected selectTimeRange(range: TimeRange): void {
    this.timeRange.set(range);
    if (range !== 'custom') {
      this.filterFrom.set('');
      this.filterTo.set('');
      this.apply();
    }
  }

  protected toggleMore(): void {
    this.moreOpen.update((open) => !open);
  }

  /** Narrows the list to one value taken from an event, e.g. its tool or its request. */
  protected filterBy(key: 'tool' | 'agent' | 'correlationId', value: string): void {
    if (key === 'tool') {
      this.filterTool.set(value);
    } else if (key === 'agent') {
      this.filterAgent.set(value);
    } else {
      this.filterCorrelationId.set(value);
      this.moreOpen.set(true);
    }
    this.apply();
  }

  protected removeFilter(key: FilterKey): void {
    switch (key) {
      case 'type':
        this.filterType.set('');
        break;
      case 'agent':
        this.filterAgent.set('');
        break;
      case 'tool':
        this.filterTool.set('');
        break;
      case 'correlationId':
        this.filterCorrelationId.set('');
        break;
      case 'approvalId':
        this.filterApprovalId.set('');
        break;
      case 'time':
        this.timeRange.set('all');
        this.filterFrom.set('');
        this.filterTo.set('');
        break;
    }
    this.apply();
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
    this.apply();
  }

  protected onClearFilters(): void {
    this.filterType.set('');
    this.filterAgent.set('');
    this.filterTool.set('');
    this.filterCorrelationId.set('');
    this.filterApprovalId.set('');
    this.filterFrom.set('');
    this.filterTo.set('');
    this.timeRange.set('all');
    this.apply();
  }

  private apply(): void {
    if (this.showPermissionBlock()) {
      return;
    }
    const filter = this.buildFilter();
    this.applied.set(filter);
    this.appliedRange.set(this.timeRange());
    this.syncQueryParams(filter, this.timeRange());
    this.expandedSeqs.set(new Set());
    this.fetchEvents(filter, false);
  }

  private buildFilter(): AuditEventsFilter {
    const range = this.timeRange();
    let from: string | null = null;
    let to: string | null = null;
    if (range === 'custom') {
      from = localDateTimeToIso(this.filterFrom());
      to = localDateTimeToIso(this.filterTo());
    } else if (range !== 'all') {
      from = new Date(Date.now() - RANGE_MS[range]).toISOString();
    }
    return {
      type: this.filterType().trim() || null,
      agent: this.filterAgent().trim() || null,
      tool: this.filterTool().trim() || null,
      correlationId: this.filterCorrelationId().trim() || null,
      approvalId: this.filterApprovalId().trim() || null,
      from,
      to,
    };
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
    this.fetchEvents({ ...this.applied(), beforeSeq }, true);
  }

  protected retryEvents(): void {
    if (this.showPermissionBlock()) {
      return;
    }
    this.fetchEvents(this.applied(), false);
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

  private syncQueryParams(filter: AuditEventsFilter, range: TimeRange): void {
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
    if (range === 'custom') {
      if (filter.from) {
        queryParams['from'] = filter.from;
      }
      if (filter.to) {
        queryParams['to'] = filter.to;
      }
    } else if (range !== 'all') {
      // Presets stay relative to the moment the link is opened.
      queryParams['range'] = range;
    }

    void this.router.navigate([], {
      relativeTo: this.route,
      queryParams,
    });
  }
}
