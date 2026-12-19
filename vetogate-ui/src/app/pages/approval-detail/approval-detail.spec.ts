import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { AuthService } from '../../core/auth.service';
import { Approval, ApprovalContext, ApprovalDisplay } from '../../core/models';
import { ApprovalDetailPage } from './approval-detail';

const VALID_ID = '550e8400-e29b-41d4-a716-446655440000';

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
      match: 'db.read_ticket',
      label: 'Read a support ticket',
      summary: null,
      action: null,
      fields: [],
      untrustedContent: true,
    },
  ],
};

const QUIET_CONTEXT: ApprovalContext = {
  ruleDescription: 'Refunds over 1000 require human approval',
  earlierCalls: [],
  untrustedContent: false,
};

function makeApproval(overrides: Partial<Approval> = {}): Approval {
  return {
    id: VALID_ID,
    tool: 'payments.refund_payment',
    upstream: 'payments',
    upstreamTool: 'refund_payment',
    arguments: { accountId: 'ACC-9', amount: 5000 },
    agentId: 'demo-agent',
    onBehalfOf: 'ayse',
    sessionId: 'sess-1',
    correlationId: 'corr-1',
    policyVersion: 'v3',
    ruleId: 'high-value-refund',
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

function encodeBase64Url(input: string): string {
  return btoa(input).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function jwtFor(sub: string): string {
  const header = encodeBase64Url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const payload = encodeBase64Url(
    JSON.stringify({ sub, exp: Math.floor(Date.now() / 1000) + 3600, scope: 'vetogate:approve' }),
  );
  return `${header}.${payload}.sig`;
}

describe('ApprovalDetailPage', () => {
  let httpMock: HttpTestingController;

  beforeEach(async () => {
    sessionStorage.clear();
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] });
    vi.setSystemTime(new Date('2026-12-18T10:00:00Z'));

    await TestBed.configureTestingModule({
      imports: [ApprovalDetailPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();

    httpMock = TestBed.inject(HttpTestingController);
    TestBed.inject(AuthService).setToken(jwtFor('mehmet'));
  });

  afterEach(() => {
    httpMock.verify();
    vi.useRealTimers();
    sessionStorage.clear();
  });

  function open(
    approval: Approval = makeApproval(),
    context: ApprovalContext = QUIET_CONTEXT,
  ): ComponentFixture<ApprovalDetailPage> {
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', VALID_ID);
    fixture.detectChanges();
    httpMock.expectOne('/api/approvals/display').flush(DISPLAY);
    httpMock.expectOne(`/api/approvals/${VALID_ID}`).flush(approval);
    httpMock.expectOne(`/api/approvals/${VALID_ID}/context`).flush(context);
    fixture.detectChanges();
    return fixture;
  }

  function text(fixture: ComponentFixture<ApprovalDetailPage>): string {
    return (fixture.nativeElement as HTMLElement).textContent ?? '';
  }

  function button(
    fixture: ComponentFixture<ApprovalDetailPage>,
    label: string,
  ): HTMLButtonElement | undefined {
    return Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === label,
    );
  }

  it('asks a plain question with the facts, the rule and the decision buttons', () => {
    const fixture = open();

    const title = (fixture.nativeElement as HTMLElement).querySelector('h1')?.textContent?.trim();
    expect(title).toBe('Refund 5,000.00 to ACC-9?');
    expect(text(fixture)).toContain('The Support assistant wants to do this on behalf of ayse.');
    expect(text(fixture)).toContain('Amount');
    expect(text(fixture)).toContain('To account');
    expect(text(fixture)).toContain('Refunds over 1000 require human approval');
    expect(text(fixture)).not.toContain('Look closely');
    expect(button(fixture, 'Approve refund')).toBeTruthy();
    expect(button(fixture, 'Reject')).toBeTruthy();
    fixture.destroy();
  });

  it('warns when the assistant read outside content earlier in the session', () => {
    const fixture = open(makeApproval(), {
      ruleDescription: null,
      untrustedContent: true,
      earlierCalls: [
        {
          tool: 'db.read_ticket',
          occurredAt: '2026-12-18T09:54:00Z',
          outcome: 'RAN',
          untrustedContent: true,
        },
      ],
    });

    expect(text(fixture)).toContain('Look closely');
    expect(text(fixture)).toContain('read a support ticket');
    expect(text(fixture)).toContain('What the assistant did before this (1)');
    expect(text(fixture)).toContain('Your organization’s rules say a person has to approve this');
    fixture.destroy();
  });

  it('requires a reason to reject and offers ready-made reasons', () => {
    const fixture = open();
    const host = fixture.nativeElement as HTMLElement;

    button(fixture, 'Reject')!.click();
    fixture.detectChanges();

    const submitBtn = host.querySelector('dialog button[type="submit"]') as HTMLButtonElement;
    expect(submitBtn.disabled).toBe(true);

    const textarea = host.querySelector('#reason-input') as HTMLTextAreaElement;
    textarea.value = '   ';
    textarea.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    expect(submitBtn.disabled).toBe(true);

    button(fixture, 'The customer did not ask for this')!.click();
    fixture.detectChanges();
    expect(submitBtn.disabled).toBe(false);

    submitBtn.click();
    fixture.detectChanges();
    const rejectReq = httpMock.expectOne(`/api/approvals/${VALID_ID}/reject`);
    expect(rejectReq.request.body).toEqual({ reason: 'The customer did not ask for this' });
    rejectReq.flush(
      makeApproval({
        status: 'REJECTED',
        decidedBy: 'mehmet',
        decidedAt: '2026-12-18T10:00:30Z',
        decisionReason: 'The customer did not ask for this',
      }),
    );
    fixture.detectChanges();

    expect(text(fixture)).toContain('Rejected by you');
    expect(text(fixture)).toContain('It did not happen.');
    expect((fixture.nativeElement as HTMLElement).querySelector('.actions')).toBeNull();
    fixture.destroy();
  });

  it('approves after confirmation with an optional note', () => {
    const fixture = open();
    const host = fixture.nativeElement as HTMLElement;

    button(fixture, 'Approve refund')!.click();
    fixture.detectChanges();
    expect(host.querySelector('dialog')?.textContent).toContain('Approve refund?');

    (host.querySelector('dialog button[type="submit"]') as HTMLButtonElement).click();
    const approveReq = httpMock.expectOne(`/api/approvals/${VALID_ID}/approve`);
    expect(approveReq.request.body).toEqual({});
    approveReq.flush(makeApproval({ status: 'APPROVED', decidedBy: 'mehmet', execution: 'DONE' }));
    fixture.detectChanges();

    expect(text(fixture)).toContain('Approved by you');
    expect(text(fixture)).toContain('It has been done.');
    fixture.destroy();
  });

  it('does not let a person decide a request made on their behalf', () => {
    TestBed.inject(AuthService).setToken(jwtFor('ayse'));
    const fixture = open();

    expect(text(fixture)).toContain('This request was made on your behalf');
    expect(button(fixture, 'Approve refund')).toBeUndefined();
    fixture.destroy();
  });

  it('explains the separation of duties error from the server', () => {
    const fixture = open();
    const host = fixture.nativeElement as HTMLElement;

    button(fixture, 'Approve refund')!.click();
    fixture.detectChanges();
    (host.querySelector('dialog button[type="submit"]') as HTMLButtonElement).click();
    httpMock
      .expectOne(`/api/approvals/${VALID_ID}/approve`)
      .flush(
        { title: 'Separation of duties violation', detail: 'Separation of duties' },
        { status: 403, statusText: 'Forbidden' },
      );
    fixture.detectChanges();

    expect(text(fixture)).toContain('You cannot approve your own request');
    fixture.destroy();
  });

  it('says plainly when it is unknown whether an approved call ran', () => {
    const fixture = open(
      makeApproval({ status: 'APPROVED', decidedBy: 'alice', execution: 'UNKNOWN' }),
    );

    expect(text(fixture)).toContain('Approved by alice');
    expect(text(fixture)).toContain('We could not confirm whether it ran');
    expect((fixture.nativeElement as HTMLElement).querySelector('.actions')).toBeNull();
    fixture.destroy();
  });

  it('shows argument values as text and reveals hidden characters', () => {
    const fixture = open(
      makeApproval({ arguments: { accountId: '<img src=x onerror=alert(1)>', amount: 'ACC‮-9' } }),
    );
    const host = fixture.nativeElement as HTMLElement;

    expect(host.querySelector('img')).toBeNull();
    expect(text(fixture)).toContain('<img src=x onerror=alert(1)>');
    expect(text(fixture)).not.toContain('‮');
    expect(text(fixture)).toContain('hidden characters made visible');
    fixture.destroy();
  });

  it('shows an error for a link that is not a request ID without calling the API', () => {
    const fixture = TestBed.createComponent(ApprovalDetailPage);
    fixture.componentRef.setInput('id', 'not-a-uuid');
    fixture.detectChanges();
    httpMock.expectOne('/api/approvals/display').flush(DISPLAY);

    expect(text(fixture)).toContain('This link does not point to a request');
    httpMock.expectNone(`/api/approvals/not-a-uuid`);
    fixture.destroy();
  });
});
