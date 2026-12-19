import { Approval, ApprovalDisplay } from './models';
import {
  agentName,
  findTool,
  formatValue,
  humanizeKey,
  humanizeTool,
  presentApproval,
  renderSummary,
  toolLabel,
} from './display';

const DISPLAY: ApprovalDisplay = {
  agents: { 'demo-agent': 'Support assistant' },
  tools: [
    {
      match: 'payments.refund_payment',
      label: 'Refund a payment',
      summary: 'Refund {amount} to {accountId}',
      action: 'Approve refund',
      fields: [
        { arg: 'amount', label: 'Amount', format: 'MONEY' },
        { arg: 'accountId', label: 'To account', format: 'TEXT' },
      ],
      untrustedContent: false,
    },
    {
      match: 'db.read_*',
      label: null,
      summary: null,
      action: null,
      fields: [],
      untrustedContent: true,
    },
  ],
};

function approval(tool: string, args: Record<string, unknown>): Approval {
  return {
    id: '11111111-1111-1111-1111-111111111111',
    tool,
    upstream: 'payments',
    upstreamTool: 'refund_payment',
    arguments: args,
    agentId: 'demo-agent',
    onBehalfOf: 'ayse',
    sessionId: 's',
    correlationId: 'c',
    policyVersion: 'v',
    ruleId: 'high-value-refund',
    status: 'PENDING',
    createdAt: '2026-12-19T10:00:00Z',
    expiresAt: '2026-12-19T10:15:00Z',
    decidedAt: null,
    decidedBy: null,
    decisionReason: null,
    execution: 'NOT_STARTED',
    result: null,
    executedAt: null,
    version: 0,
  };
}

describe('display', () => {
  it('finds tools by glob like the gateway', () => {
    expect(findTool(DISPLAY, 'payments.refund_payment')?.label).toBe('Refund a payment');
    expect(findTool(DISPLAY, 'db.read_ticket')?.untrustedContent).toBe(true);
    expect(findTool(DISPLAY, 'db.delete_customer')).toBeNull();
    expect(findTool(DISPLAY, 'paymentsXrefund_payment')).toBeNull();
  });

  it('humanizes argument and tool names', () => {
    expect(humanizeKey('accountId')).toBe('Account ID');
    expect(humanizeKey('ticket_id')).toBe('Ticket ID');
    expect(humanizeTool('payments.refund_payment')).toBe('Refund payment');
    expect(toolLabel(DISPLAY, 'db.read_ticket')).toBe('Read ticket');
    expect(toolLabel(DISPLAY, 'payments.refund_payment')).toBe('Refund a payment');
  });

  it('formats money, numbers and hidden characters', () => {
    expect(formatValue(5000, 'MONEY')).toBe('5,000.00');
    expect(formatValue('1500', 'MONEY')).toBe('1,500.00');
    expect(formatValue(1234567, 'NUMBER')).toBe('1,234,567');
    expect(formatValue('abc', 'MONEY')).toBe('abc');
    expect(formatValue(null)).toBe('—');
    expect(formatValue('ACC​-9')).not.toBe('ACC​-9');
  });

  it('renders summary templates and marks missing arguments', () => {
    const tool = findTool(DISPLAY, 'payments.refund_payment');
    expect(
      renderSummary('Refund {amount} to {accountId}', { amount: 5000, accountId: 'ACC-9' }, tool),
    ).toBe('Refund 5,000.00 to ACC-9');
    expect(renderSummary('Refund {amount} to {accountId}', { amount: 1 }, tool)).toBe(
      'Refund 1.00 to …',
    );
  });

  it('presents a configured approval as a sentence with labelled facts', () => {
    const view = presentApproval(
      approval('payments.refund_payment', { accountId: 'ACC-9', amount: 5000 }),
      DISPLAY,
    );
    expect(view.title).toBe('Refund 5,000.00 to ACC-9');
    expect(view.approveLabel).toBe('Approve refund');
    expect(view.agentName).toBe('Support assistant');
    expect(view.facts).toEqual([
      { label: 'Amount', value: '5,000.00' },
      { label: 'To account', value: 'ACC-9' },
    ]);
  });

  it('falls back to readable names when nothing is configured', () => {
    const view = presentApproval(approval('crm.close_account', { accountId: 'A-1', force: true }), {
      tools: [],
      agents: {},
    });
    expect(view.title).toBe('Close account');
    expect(view.approveLabel).toBe('Approve');
    expect(view.agentName).toBe('demo-agent');
    expect(view.facts).toEqual([
      { label: 'Account ID', value: 'A-1' },
      { label: 'Force', value: 'true' },
    ]);
    expect(agentName({ tools: [], agents: {} }, 'x')).toBe('x');
  });
});
