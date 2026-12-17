import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { Approval } from '../../core/models';
import { ApprovalListPage } from './approval-list';

function makeApproval(overrides: Partial<Approval> = {}): Approval {
  return {
    id: '550e8400-e29b-41d4-a716-446655440000',
    tool: 'billing.refund_payment',
    upstream: 'billing-mcp',
    upstreamTool: 'refund_payment',
    arguments: { amount: 100 },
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

  it('loads PENDING approvals by default and renders list rows', () => {
    const fixture = TestBed.createComponent(ApprovalListPage);
    fixture.detectChanges();

    const req = httpMock.expectOne('/api/approvals?status=PENDING');
    expect(req.request.method).toBe('GET');
    req.flush([makeApproval()]);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('billing.refund_payment');
    expect(host.textContent).toContain('support-agent');
    expect(host.textContent).toContain('ayse');
    expect(host.textContent).toContain('Pending');

    fixture.destroy();
  });

  it('updates the status query parameter when filter segments are clicked', () => {
    const fixture = TestBed.createComponent(ApprovalListPage);
    fixture.detectChanges();

    httpMock.expectOne('/api/approvals?status=PENDING').flush([]);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const tabs = Array.from(host.querySelectorAll('button[role="tab"]')) as HTMLButtonElement[];

    const approvedTab = tabs.find((btn) => btn.textContent?.trim() === 'Approved');
    expect(approvedTab).toBeTruthy();
    approvedTab!.click();
    fixture.detectChanges();

    const approvedReq = httpMock.expectOne('/api/approvals?status=APPROVED');
    approvedReq.flush([makeApproval({ status: 'APPROVED' })]);
    fixture.detectChanges();
    expect(host.querySelector('app-status-badge')?.textContent?.trim()).toBe('Approved');

    const allTab = tabs.find((btn) => btn.textContent?.trim() === 'All');
    expect(allTab).toBeTruthy();
    allTab!.click();
    fixture.detectChanges();

    const allReq = httpMock.expectOne('/api/approvals');
    allReq.flush([]);
    fixture.detectChanges();

    fixture.destroy();
  });

  it('refreshes every 5 seconds while visible', () => {
    const fixture = TestBed.createComponent(ApprovalListPage);
    fixture.detectChanges();

    httpMock.expectOne('/api/approvals?status=PENDING').flush([]);
    fixture.detectChanges();

    vi.advanceTimersByTime(5000);
    const pollReq = httpMock.expectOne('/api/approvals?status=PENDING');
    pollReq.flush([makeApproval()]);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('billing.refund_payment');

    fixture.destroy();
  });
});
