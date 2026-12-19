import { revealInvisible } from '../shared/reveal-invisible';
import { Approval, ApprovalDisplay, DisplayFormat, DisplayTool } from './models';

/** One labelled value shown to the approver, such as "Amount: 5,000.00". */
export interface Fact {
  readonly label: string;
  readonly value: string;
}

/** Plain-language view of an approval request. */
export interface ApprovalPresentation {
  /** One-line sentence, e.g. "Refund 5,000.00 to ACC-9". */
  readonly title: string;
  /** Approve button label, e.g. "Approve refund". */
  readonly approveLabel: string;
  /** Display name of the agent, e.g. "Support assistant". */
  readonly agentName: string;
  readonly facts: readonly Fact[];
}

export const EMPTY_DISPLAY: ApprovalDisplay = { tools: [], agents: {} };

const MAX_FALLBACK_FACTS = 8;
const PLACEHOLDER = /\{([A-Za-z0-9_.-]+)\}/g;

const moneyFormatter = new Intl.NumberFormat('en-US', {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});
const numberFormatter = new Intl.NumberFormat('en-US', { maximumFractionDigits: 6 });

function globToRegExp(glob: string): RegExp {
  const escaped = Array.from(glob)
    .map((char) => {
      if (char === '*') {
        return '.*';
      }
      if (char === '?') {
        return '.';
      }
      return char.replace(/[.+^${}()|[\]\\]/g, '\\$&');
    })
    .join('');
  return new RegExp(`^${escaped}$`, 's');
}

/** Returns the first display entry whose glob matches the catalog tool name, like the gateway does. */
export function findTool(display: ApprovalDisplay, toolName: string): DisplayTool | null {
  for (const tool of display.tools) {
    if (typeof tool?.match === 'string' && globToRegExp(tool.match).test(toolName)) {
      return tool;
    }
  }
  return null;
}

/** Turns an argument name such as "accountId" or "ticket_id" into "Account ID" or "Ticket ID". */
export function humanizeKey(key: string): string {
  const words = key
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .replace(/[_\-.]+/g, ' ')
    .trim()
    .split(/\s+/)
    .filter((word) => word.length > 0)
    .map((word) => (word.toLowerCase() === 'id' ? 'ID' : word.toLowerCase()));
  if (words.length === 0) {
    return key;
  }
  const sentence = words.join(' ');
  return sentence.charAt(0).toUpperCase() + sentence.slice(1);
}

/** Turns a catalog tool name such as "payments.refund_payment" into "Refund payment". */
export function humanizeTool(toolName: string): string {
  const dot = toolName.indexOf('.');
  const local = dot >= 0 ? toolName.slice(dot + 1) : toolName;
  return humanizeKey(local.length > 0 ? local : toolName);
}

function toNumber(value: unknown): number | null {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return value;
  }
  if (typeof value === 'string' && /^-?\d+(\.\d+)?$/.test(value.trim())) {
    return Number(value.trim());
  }
  return null;
}

/** Formats an argument value for people; hidden characters are made visible. */
export function formatValue(value: unknown, format: DisplayFormat = 'TEXT'): string {
  if (value === null || value === undefined) {
    return '—';
  }
  if (format === 'MONEY' || format === 'NUMBER') {
    const numeric = toNumber(value);
    if (numeric !== null) {
      return format === 'MONEY' ? moneyFormatter.format(numeric) : numberFormatter.format(numeric);
    }
  }
  if (typeof value === 'string') {
    return revealInvisible(value).text;
  }
  if (typeof value === 'number' || typeof value === 'boolean') {
    return String(value);
  }
  try {
    return revealInvisible(JSON.stringify(value)).text;
  } catch {
    return String(value);
  }
}

function formatOf(tool: DisplayTool | null, arg: string): DisplayFormat {
  const field = tool?.fields?.find((candidate) => candidate.arg === arg);
  return field?.format ?? 'TEXT';
}

/** Fills "{argument}" placeholders of a summary template with formatted argument values. */
export function renderSummary(
  template: string,
  args: Readonly<Record<string, unknown>>,
  tool: DisplayTool | null = null,
): string {
  return template.replace(PLACEHOLDER, (_match, name: string) =>
    Object.prototype.hasOwnProperty.call(args, name)
      ? formatValue(args[name], formatOf(tool, name))
      : '…',
  );
}

/** Display name of an agent, or its ID when none is configured. */
export function agentName(display: ApprovalDisplay, agentId: string): string {
  const name = display.agents?.[agentId];
  return typeof name === 'string' && name.trim().length > 0 ? name : agentId;
}

/** Short name of what a tool does, e.g. "Read a support ticket". */
export function toolLabel(display: ApprovalDisplay, toolName: string): string {
  return findTool(display, toolName)?.label ?? humanizeTool(toolName);
}

/** Builds the plain-language view of an approval request. */
export function presentApproval(
  approval: Approval,
  display: ApprovalDisplay,
): ApprovalPresentation {
  const tool = findTool(display, approval.tool);
  const args = approval.arguments ?? {};

  let title: string;
  if (tool?.summary) {
    title = renderSummary(tool.summary, args, tool);
  } else if (tool?.label) {
    title = tool.label;
  } else {
    title = humanizeTool(approval.tool);
  }

  let facts: Fact[];
  if (tool && tool.fields.length > 0) {
    facts = tool.fields.map((field) => ({
      label: field.label ?? humanizeKey(field.arg),
      value: formatValue(args[field.arg], field.format),
    }));
  } else {
    facts = Object.keys(args)
      .slice(0, MAX_FALLBACK_FACTS)
      .map((key) => ({ label: humanizeKey(key), value: formatValue(args[key]) }));
  }

  return {
    title,
    approveLabel: tool?.action ?? 'Approve',
    agentName: agentName(display, approval.agentId),
    facts,
  };
}
