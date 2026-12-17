export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED';

export type ExecutionState = 'NOT_STARTED' | 'RUNNING' | 'DONE';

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

export interface UiConfig {
  readonly devLogin: boolean;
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
