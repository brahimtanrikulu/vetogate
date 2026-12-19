import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { ApprovalEvents } from '../../core/approval-events';
import { Approval, ApprovalDisplay } from '../../core/models';
import { ApprovalListPage } from './approval-list';

const DISPLAY: ApprovalDisplay = {
  agents: { 'demo-agent': 'Support assistant' },
  tools: [
    {
      match: 'payments.refund_payment',
      label: 'Refund a payment',
      summary: 'Refund {amount} to {accountId}',
      action: 'Approve refund',
      fields: [{ arg: 'amount', label: 'Amount', format: 'MONEY' }],
      untrustedContent: false,
    },
  ],
};

let counter = 0;

function makeApproval(overrides: Partial<Approval> = {}): Approval {
  counter += 1;
  return {
    id: `550e8400-e29b-41d4-a716-44665544${String(counter).padStart(4, '0')}`,
    tool: 'payments.refund_payment',
    upstream: 'payments',
    upstreamTool: 'refund_payment',
    arguments: { accountId: 'ACC-1', amount: 1500 },
    agentId: 'demo-agent',
    onBehalfOf: 'ayse',
    sessionId: 's',
    correlationId: 'c',
    policyVersion: 'v1',
    ruleId: 'high-value-refund',
    status: 'PENDING',
    createdAt: '2026-12-18T09:50:00Z',
    expiresAt: '2026-12-18T10:10:00Z',
    decidedAt: null,
    decidedBy: null,
    decisionReason: null,
    execution: 'NOT_STARTED',
    result: null,
    executedAt: null,
    version: 0,
    ...overrides,
  };
}

describe('ApprovalListPage', () => {
  let httpMock: HttpTestingController;

  beforeEach(async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] });
    vi.setSystemTime(new Date('2026-12-18T10:00:00Z'));

    await TestBed.configureTestingModule({
      imports: [ApprovalListPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();

    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.verify();
    vi.useRealTimers();
  });

  function open(items: readonly Approval[]): ComponentFixture<ApprovalListPage> {
    const fixture = TestBed.createComponent(ApprovalListPage);
    fixture.detectChanges();
    httpMock.expectOne('/api/approvals/display').flush(DISPLAY);
    httpMock.expectOne('/api/approvals').flush(items);
    fixture.detectChanges();
    return fixture;
  }

  function rowTitles(fixture: ComponentFixture<ApprovalListPage>): string[] {
    return Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('.row__title')).map(
      (el) => el.textContent?.trim() ?? '',
    );
  }

  function tab(fixture: ComponentFixture<ApprovalListPage>, label: string): HTMLButtonElement {
    return Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('[role="tab"]')).find(
      (el) => el.textContent?.includes(label),
    ) as HTMLButtonElement;
  }

  it('shows waiting requests as sentences, soonest deadline first, with a count', () => {
    const fixture = open([
      makeApproval({
        arguments: { accountId: 'ACC-1', amount: 1500 },
        expiresAt: '2026-12-18T10:14:00Z',
      }),
      makeApproval({
        arguments: { accountId: 'ACC-9', amount: 5000 },
        expiresAt: '2026-12-18T10:12:00Z',
      }),
      makeApproval({ status: 'APPROVED', decidedBy: 'mehmet', decidedAt: '2026-12-18T09:58:00Z' }),
    ]);

    expect(rowTitles(fixture)).toEqual(['Refund 5,000.00 to ACC-9', 'Refund 1,500.00 to ACC-1']);
    expect(tab(fixture, 'Waiting').textContent).toContain('2');
    const meta = (fixture.nativeElement as HTMLElement).querySelector('.row__meta')?.textContent;
    expect(meta).toContain('Support assistant for ayse');
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('12m 0s left');
    fixture.destroy();
  });

  it('lists decided requests with who decided them', () => {
    const fixture = open([
      makeApproval(),
      makeApproval({ status: 'APPROVED', decidedBy: 'mehmet', decidedAt: '2026-12-18T09:58:00Z' }),
      makeApproval({ status: 'EXPIRED' }),
    ]);

    tab(fixture, 'Decided').click();
    fixture.detectChanges();

    const pills = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('.pill')).map(
      (el) => el.textContent?.trim(),
    );
    expect(pills).toEqual(['Approved by mehmet', 'Expired']);
    fixture.destroy();
  });

  it('tells the approver when nothing is waiting', () => {
    const fixture = open([]);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'Nothing is waiting for you',
    );
    fixture.destroy();
  });

  it('refreshes every 5 seconds and right after a decision on this page', () => {
    const fixture = open([makeApproval()]);

    vi.advanceTimersByTime(5000);
    httpMock.expectOne('/api/approvals').flush([]);

    TestBed.inject(ApprovalEvents).notifyChanged('x');
    httpMock.expectOne('/api/approvals').flush([]);
    fixture.detectChanges();

    expect((fixture.nativeElement as HTMLElement).textContent).toContain(
      'Nothing is waiting for you',
    );
    fixture.destroy();
  });
});
