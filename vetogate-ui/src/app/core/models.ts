export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED';

export type ExecutionState = 'NOT_STARTED' | 'RUNNING' | 'DONE' | 'UNKNOWN';

export interface McpTextContent {
  readonly type: 'text';
  readonly text: string;
}

export interface McpOtherContent {
  readonly type: string;
  readonly [key: string]: unknown;
}

export type McpContentItem = McpTextContent | McpOtherContent;

export interface McpCallToolResult {
  readonly content?: readonly McpContentItem[] | null;
  readonly isError?: boolean | null;
  readonly structuredContent?: Readonly<Record<string, unknown>> | null;
}

export interface Approval {
  readonly id: string;
  readonly tool: string;
  readonly upstream: string;
  readonly upstreamTool: string;
  readonly arguments: Readonly<Record<string, unknown>>;
  readonly agentId: string;
  readonly onBehalfOf: string | null;
  readonly sessionId: string;
  readonly correlationId: string;
  readonly policyVersion: string;
  readonly ruleId: string | null;
  readonly status: ApprovalStatus;
  readonly createdAt: string;
  readonly expiresAt: string;
  readonly decidedAt: string | null;
  readonly decidedBy: string | null;
  readonly decisionReason: string | null;
  readonly execution: ExecutionState;
  readonly result: McpCallToolResult | null;
  readonly executedAt: string | null;
  readonly version: number;
}

export interface OidcConfig {
  readonly issuer: string;
  readonly clientId: string;
  readonly scope: string;
}

export interface UiConfig {
  readonly devLogin: boolean;
  readonly oidc: OidcConfig | null;
}

export interface DevTokenResponse {
  readonly token: string;
  readonly expiresAt: string;
}

export interface ProblemDetail {
  readonly title?: string;
  readonly detail?: string;
  readonly status?: number;
}

export type AuditEventType =
  | 'tool_call.denied'
  | 'tool_call.rejected'
  | 'tool_call.forwarded'
  | 'tool_call.completed'
  | 'approval.requested'
  | 'approval.approved'
  | 'approval.rejected'
  | 'approval.expired'
  | 'approval.executed'
  | 'approval.execution_unknown'
  | 'circuit.reset'
  | 'budget.redis_failure_allowed';

export interface AuditEvent {
  readonly seq: number;
  readonly id: string;
  readonly occurredAt: string;
  readonly eventType: string;
  readonly agentId: string | null;
  readonly onBehalfOf: string | null;
  readonly sessionId: string | null;
  readonly correlationId: string | null;
  readonly tool: string | null;
  readonly argsHash: string | null;
  readonly decision: string | null;
  readonly risk: string | null;
  readonly ruleId: string | null;
  readonly policyVersion: string | null;
  readonly approvalId: string | null;
  readonly actor: string | null;
  readonly details: Readonly<Record<string, unknown>>;
  readonly prevHash: string;
  readonly hash: string;
}

export interface AuditEventsResponse {
  readonly events: readonly AuditEvent[];
  readonly nextBeforeSeq: number | null;
}

export interface AuditEventsFilter {
  readonly type?: string | null;
  readonly agent?: string | null;
  readonly tool?: string | null;
  readonly approvalId?: string | null;
  readonly correlationId?: string | null;
  readonly from?: string | null;
  readonly to?: string | null;
  readonly beforeSeq?: number | null;
  readonly limit?: number | null;
}

export type AuditBreakReason = 'seq_gap' | 'prev_hash_mismatch' | 'hash_mismatch';

export interface AuditBrokenAt {
  readonly seq: number;
  readonly reason: AuditBreakReason;
  readonly expected: string | null;
  readonly actual: string | null;
}

export interface AuditVerifyResult {
  readonly valid: boolean;
  readonly checked: number;
  readonly lastSeq: number | null;
  readonly headHash: string | null;
  readonly brokenAt: AuditBrokenAt | null;
  readonly verifiedAt: string;
}

export interface AuditCheckpoint {
  readonly seq: number;
  readonly hash: string;
  readonly occurredAt: string;
  readonly createdAt: string;
  readonly signature: string | null;
}

export type DisplayFormat = 'TEXT' | 'NUMBER' | 'MONEY';

export interface DisplayField {
  readonly arg: string;
  readonly label: string | null;
  readonly format: DisplayFormat;
}

export interface DisplayTool {
  readonly match: string;
  readonly label: string | null;
  readonly summary: string | null;
  readonly action: string | null;
  readonly fields: readonly DisplayField[];
  readonly untrustedContent: boolean;
}

/** How tools and agents are presented to approvers (GET /api/approvals/display). */
export interface ApprovalDisplay {
  readonly tools: readonly DisplayTool[];
  readonly agents: Readonly<Record<string, string>>;
}

export type EarlierCallOutcome = 'RAN' | 'BLOCKED' | 'STOPPED' | 'APPROVAL_REQUESTED';

export interface EarlierCall {
  readonly tool: string;
  readonly occurredAt: string;
  readonly outcome: EarlierCallOutcome;
  readonly untrustedContent: boolean;
}

/** Rule description and earlier calls of the same session (GET /api/approvals/{id}/context). */
export interface ApprovalContext {
  readonly ruleDescription: string | null;
  readonly earlierCalls: readonly EarlierCall[];
  readonly untrustedContent: boolean;
}
