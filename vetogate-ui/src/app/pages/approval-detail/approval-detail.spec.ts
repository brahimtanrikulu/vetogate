import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Approval } from '../../core/models';
import { ApprovalDetailPage } from './approval-detail';

const VALID_ID = '550e8400-e29b-41d4-a716-446655440000';

function makeApproval(overrides: Partial<Approval> = {}): Approval {
  return {
    id: VALID_ID,
    tool: 'billing.refund_payment',
    upstream: 'billing-mcp',
    upstreamTool: 'refund_payment',
    arguments: { paymentId: 'pay_123', amount: 250.5 },
    agentId: 'support-agent',
    onBehalfOf: 'ayse',
    sessionId: 'sess-1',
    correlationId: 'corr-1',
    policyVersion: 'v3',
    ruleId: 'high-risk-refund',
    status: 'PENDING',
    createdAt: '2026-12-18T09:55:00Z',
    expiresAt: '2026-12-18T10:10:00Z',
    decidedAt: null,
    decidedBy: null,
    decisionReason: null,
    execution: 'NOT_STARTED',
    result: null,
    executedAt: null,
    version: 1,
    ...overrides,
  };
}

describe('ApprovalDetailPage', () => {
  let httpMock: HttpTestingController;

  beforeEach(async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] });
    vi.setSystemTime(new Date('2026-12-18T10:00:00Z'));

    await TestBed.configureTestingModule({
      imports: [ApprovalDetailPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();

    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.verify();
    vi.useRealTimers();
  });

  it('shows Approve and Reject buttons for a PENDING record', () => {
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', VALID_ID);
    fixture.detectChanges();

    httpMock.expectOne(`/api/approvals/${VALID_ID}`).flush(makeApproval());
    fixture.detectChanges();

    const buttons = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button'),
    ).map((btn) => btn.textContent?.trim());

    expect(buttons).toContain('Approve');
    expect(buttons).toContain('Reject');

    fixture.destroy();
  });

  it('blocks reject submission without a reason and submits once a reason is entered', () => {
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', VALID_ID);
    fixture.detectChanges();

    httpMock.expectOne(`/api/approvals/${VALID_ID}`).flush(makeApproval());
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const rejectTrigger = Array.from(host.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'Reject',
    );
    expect(rejectTrigger).toBeTruthy();
    rejectTrigger!.click();
    fixture.detectChanges();

    const submitBtn = host.querySelector('dialog button[type="submit"]') as HTMLButtonElement;
    const textarea = host.querySelector('#decision-reason') as HTMLTextAreaElement;
    expect(submitBtn).toBeTruthy();
    expect(submitBtn.disabled).toBe(true);

    textarea.value = '   ';
    textarea.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(submitBtn.disabled).toBe(true);

    textarea.value = 'Customer approval missing';
    textarea.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(submitBtn.disabled).toBe(false);

    submitBtn.click();
    fixture.detectChanges();

    const rejectReq = httpMock.expectOne(`/api/approvals/${VALID_ID}/reject`);
    expect(rejectReq.request.method).toBe('POST');
    expect(rejectReq.request.body).toEqual({ reason: 'Customer approval missing' });
    rejectReq.flush(
      makeApproval({
        status: 'REJECTED',
        decidedBy: 'mehmet',
        decidedAt: '2026-12-18T10:01:00Z',
        decisionReason: 'Customer approval missing',
      }),
    );
    fixture.detectChanges();

    expect(host.textContent).toContain('Rejected');
    expect(host.textContent).toContain('Customer approval missing');

    fixture.destroy();
  });

  it('shows separation of duties error message on 403 ProblemDetail', () => {
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', VALID_ID);
    fixture.detectChanges();

    httpMock.expectOne(`/api/approvals/${VALID_ID}`).flush(makeApproval());
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const approveTrigger = Array.from(host.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'Approve',
    );
    approveTrigger!.click();
    fixture.detectChanges();

    const submitBtn = host.querySelector('dialog button[type="submit"]') as HTMLButtonElement;
    submitBtn.click();
    fixture.detectChanges();

    const approveReq = httpMock.expectOne(`/api/approvals/${VALID_ID}/approve`);
    approveReq.flush(
      {
        title: 'Separation of duties violation',
        detail: 'ayse cannot approve a request initiated on their own behalf.',
        status: 403,
      },
      { status: 403, statusText: 'Forbidden' },
    );
    fixture.detectChanges();

    expect(host.textContent).toContain('You cannot approve your own request');
    expect(host.textContent).toContain(
      'ayse cannot approve a request initiated on their own behalf.',
    );

    fixture.destroy();
  });

  it('does not render Approve or Reject buttons for an APPROVED record', () => {
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', VALID_ID);
    fixture.detectChanges();

    httpMock.expectOne(`/api/approvals/${VALID_ID}`).flush(
      makeApproval({
        status: 'APPROVED',
        decidedBy: 'mehmet',
        decidedAt: '2026-12-18T09:58:00Z',
        execution: 'DONE',
        executedAt: '2026-12-18T09:58:02Z',
        result: { content: [{ type: 'text', text: 'Refund completed' }], isError: false },
      }),
    );
    fixture.detectChanges();

    const buttons = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('button'),
    ).map((btn) => btn.textContent?.trim());

    expect(buttons).not.toContain('Approve');
    expect(buttons).not.toContain('Reject');
    expect((fixture.nativeElement as HTMLElement).textContent).not.toContain(
      'Execution outcome unknown — check the upstream system before retrying',
    );

    fixture.destroy();
  });

  it('shows warning alert and badge when execution state is UNKNOWN', () => {
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', VALID_ID);
    fixture.detectChanges();

    httpMock.expectOne(`/api/approvals/${VALID_ID}`).flush(
      makeApproval({
        status: 'APPROVED',
        decidedBy: 'mehmet',
        decidedAt: '2026-12-18T09:50:00Z',
        execution: 'UNKNOWN',
        executedAt: null,
        result: null,
      }),
    );
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const warningAlert = host.querySelector('.alert--warning') as HTMLElement | null;
    expect(warningAlert).toBeTruthy();
    expect(warningAlert?.textContent).toContain(
      'Execution outcome unknown — check the upstream system before retrying',
    );
    const warningBadge = host.querySelector('.execution-warning-badge') as HTMLElement | null;
    expect(warningBadge?.textContent?.trim()).toBe('Unknown');

    fixture.destroy();
  });

  it('renders HTML payload in arguments strictly as text without creating DOM elements', () => {
    const xssPayload = '<img src=x onerror=alert(1)>';
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', VALID_ID);
    fixture.detectChanges();

    httpMock.expectOne(`/api/approvals/${VALID_ID}`).flush(
      makeApproval({
        arguments: { note: xssPayload },
      }),
    );
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('img')).toBeNull();
    expect(host.querySelector('pre')?.textContent).toContain(xssPayload);

    fixture.destroy();
  });

  it('warns when parameters contain invisible or bidi characters', () => {
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', VALID_ID);
    fixture.detectChanges();

    httpMock.expectOne(`/api/approvals/${VALID_ID}`).flush(
      makeApproval({
        arguments: { target: 'account\u202E123' },
      }),
    );
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain(
      'Arguments contain invisible or directional control characters — review carefully.',
    );
    expect(host.querySelector('pre')?.textContent).toContain('\\u202E');

    fixture.destroy();
  });

  it('shows invalid id error without calling the API for non-UUID route params', () => {
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', 'not-a-uuid');
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('Invalid approval ID');
    httpMock.expectNone('/api/approvals/not-a-uuid');

    fixture.destroy();
  });
});
