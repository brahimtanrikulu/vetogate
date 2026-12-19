import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { AuthService } from '../../core/auth.service';
import { AuditEvent } from '../../core/models';
import { AuditPage } from './audit';

function encodeBase64Url(input: string): string {
  const bytes = new TextEncoder().encode(input);
  let binary = '';
  for (const byte of bytes) {
    binary += String.fromCharCode(byte);
  }
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function makeJwt(scope: string): string {
  const header = encodeBase64Url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const payload = encodeBase64Url(
    JSON.stringify({
      sub: 'auditor',
      exp: Math.floor(Date.now() / 1000) + 3600,
      scope,
    }),
  );
  return `${header}.${payload}.sig`;
}

function makeAuditEvent(overrides: Partial<AuditEvent> = {}): AuditEvent {
  return {
    seq: 10,
    id: 'evt-10',
    occurredAt: '2026-12-18T09:55:00Z',
    eventType: 'tool_call.denied',
    agentId: 'support-agent',
    onBehalfOf: 'alice',
    sessionId: 'sess-1',
    correlationId: 'corr-1',
    tool: 'billing.refund_payment',
    argsHash: 'sha256:args',
    decision: 'DENY',
    risk: 'HIGH',
    ruleId: 'deny-large-refund',
    policyVersion: 'v3',
    approvalId: null,
    actor: null,
    details: { reason: 'Limit exceeded' },
    prevHash: '00000000000000000000000000000000',
    hash: 'abcdef0123456789abcdef0123456789',
    ...overrides,
  };
}

describe('AuditPage', () => {
  afterEach(() => {
    sessionStorage.clear();
  });

  async function setup(scope: string) {
    sessionStorage.clear();
    await TestBed.configureTestingModule({
      imports: [AuditPage],
      providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()],
    }).compileComponents();

    const auth = TestBed.inject(AuthService);
    auth.setToken(makeJwt(scope));

    const httpMock = TestBed.inject(HttpTestingController);
    const router = TestBed.inject(Router);
    const navigateSpy = vi.spyOn(router, 'navigate').mockResolvedValue(true);

    const fixture = TestBed.createComponent(AuditPage);
    fixture.detectChanges();

    return { fixture, httpMock, navigateSpy };
  }

  function flushInitialLoad(
    httpMock: HttpTestingController,
    events: readonly AuditEvent[] = [],
    nextBeforeSeq: number | null = null,
  ): void {
    httpMock.expectOne('/api/audit/checkpoint').flush({
      seq: 10,
      hash: '11223344556677889900aabbccddeeff',
      occurredAt: '2026-12-18T09:55:00Z',
      createdAt: '2026-12-18T09:55:01Z',
      signature: 'ed25519:sig',
    });
    httpMock.expectOne('/api/audit/events').flush({ events, nextBeforeSeq });
  }

  it('shows permission message and sends no requests when vetogate:audit scope is missing', async () => {
    const { fixture, httpMock } = await setup('vetogate:approve');

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('This screen requires audit permission (vetogate:audit)');

    httpMock.expectNone('/api/audit/events');
    httpMock.expectNone('/api/audit/checkpoint');
    httpMock.expectNone('/api/audit/verify');
    httpMock.verify();
  });

  it('shows green verification card with record count and disables Verify button while in flight', async () => {
    const { fixture, httpMock } = await setup('vetogate:approve vetogate:audit');
    flushInitialLoad(httpMock);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const verifyBtn = Array.from(host.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'Verify chain',
    ) as HTMLButtonElement;
    expect(verifyBtn).toBeTruthy();
    expect(verifyBtn.disabled).toBe(false);

    verifyBtn.click();
    fixture.detectChanges();

    expect(verifyBtn.disabled).toBe(true);
    expect(verifyBtn.textContent?.trim()).toBe('Verifying…');

    const fullHeadHash = 'abcdef0123456789fedcba9876543210abcdef0123456789fedcba9876543210';
    httpMock.expectOne('/api/audit/verify').flush({
      valid: true,
      checked: 42,
      lastSeq: 42,
      headHash: fullHeadHash,
      brokenAt: null,
      verifiedAt: '2026-12-18T10:00:00Z',
    });
    fixture.detectChanges();

    expect(verifyBtn.disabled).toBe(false);
    const validCard = host.querySelector('.verify-card--valid') as HTMLElement;
    expect(validCard).toBeTruthy();
    expect(validCard.textContent).toContain('Chain intact — 42 records, last seq 42');
    expect(validCard.textContent).toContain(fullHeadHash.slice(0, 16));
    expect(validCard.querySelector('code')?.textContent).toContain(fullHeadHash);

    httpMock.verify();
  });

  it('shows red verification card with English reason and seq when chain is broken', async () => {
    const { fixture, httpMock } = await setup('vetogate:audit');
    flushInitialLoad(httpMock);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const verifyBtn = Array.from(host.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'Verify chain',
    ) as HTMLButtonElement;
    verifyBtn.click();
    fixture.detectChanges();

    httpMock.expectOne('/api/audit/verify').flush({
      valid: false,
      checked: 15,
      lastSeq: 15,
      headHash: null,
      brokenAt: {
        seq: 7,
        reason: 'hash_mismatch',
        expected: 'expected-hash-111',
        actual: 'actual-hash-222',
      },
      verifiedAt: '2026-12-18T10:00:00Z',
    });
    fixture.detectChanges();

    const brokenCard = host.querySelector('.verify-card--broken') as HTMLElement;
    expect(brokenCard).toBeTruthy();
    expect(brokenCard.textContent).toContain('Chain broken — seq 7');
    expect(brokenCard.textContent).toContain('Record was modified');
    expect(brokenCard.textContent).toContain('expected-hash-111');
    expect(brokenCard.textContent).toContain('actual-hash-222');

    httpMock.verify();
  });

  it('applies the event type at once and the text filters with Apply, and keeps them in the URL', async () => {
    const { fixture, httpMock, navigateSpy } = await setup('vetogate:audit');
    httpMock
      .expectOne('/api/audit/checkpoint')
      .flush({ title: 'Not Found', status: 404 }, { status: 404, statusText: 'Not Found' });
    httpMock.expectOne('/api/audit/events').flush({ events: [], nextBeforeSeq: null });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('No checkpoint yet');

    const typeSelect = host.querySelector('#audit-filter-type') as HTMLSelectElement;
    typeSelect.value = 'tool_call.denied';
    typeSelect.dispatchEvent(new Event('change'));
    httpMock
      .expectOne(
        (req) => req.url === '/api/audit/events' && req.params.get('type') === 'tool_call.denied',
      )
      .flush({ events: [], nextBeforeSeq: null });
    fixture.detectChanges();
    expect(host.querySelector('.active-filters')?.textContent).toContain('Blocked by policy');

    const agentInput = host.querySelector('#audit-filter-agent') as HTMLInputElement;
    agentInput.value = 'support-agent';
    agentInput.dispatchEvent(new Event('input'));
    const toolInput = host.querySelector('#audit-filter-tool') as HTMLInputElement;
    toolInput.value = 'billing.refund_payment';
    toolInput.dispatchEvent(new Event('input'));

    (
      Array.from(host.querySelectorAll('button')).find(
        (b) => b.textContent?.trim() === 'More filters',
      ) as HTMLButtonElement
    ).click();
    fixture.detectChanges();
    const corrInput = host.querySelector('#audit-filter-correlation') as HTMLInputElement;
    corrInput.value = 'corr-99';
    corrInput.dispatchEvent(new Event('input'));
    fixture.detectChanges();

    (host.querySelector('form button[type="submit"]') as HTMLButtonElement).click();
    fixture.detectChanges();

    const searchReq = httpMock.expectOne(
      (req) => req.url === '/api/audit/events' && req.params.get('correlationId') === 'corr-99',
    );
    expect(searchReq.request.params.get('type')).toBe('tool_call.denied');
    expect(searchReq.request.params.get('agent')).toBe('support-agent');
    expect(searchReq.request.params.get('tool')).toBe('billing.refund_payment');
    searchReq.flush({
      events: [makeAuditEvent({ seq: 33, correlationId: 'corr-99' })],
      nextBeforeSeq: null,
    });
    fixture.detectChanges();

    expect(host.textContent).toContain('#33');
    expect(navigateSpy).toHaveBeenLastCalledWith(
      [],
      expect.objectContaining({
        queryParams: {
          type: 'tool_call.denied',
          agent: 'support-agent',
          tool: 'billing.refund_payment',
          correlationId: 'corr-99',
        },
      }),
    );
    httpMock.verify();
  });

  it('filters by a time range chip and removes a filter from its chip', async () => {
    const { fixture, httpMock, navigateSpy } = await setup('vetogate:audit');
    flushInitialLoad(httpMock);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    const before = Date.now();
    (
      Array.from(host.querySelectorAll('.range')).find(
        (b) => b.textContent?.trim() === 'Last 24 hours',
      ) as HTMLButtonElement
    ).click();
    const rangeReq = httpMock.expectOne(
      (req) => req.url === '/api/audit/events' && req.params.has('from'),
    );
    const from = Date.parse(rangeReq.request.params.get('from') ?? '');
    expect(before - from).toBeGreaterThanOrEqual(24 * 60 * 60 * 1000 - 1000);
    expect(before - from).toBeLessThanOrEqual(24 * 60 * 60 * 1000 + 1000);
    rangeReq.flush({ events: [], nextBeforeSeq: null });
    fixture.detectChanges();
    expect(navigateSpy).toHaveBeenLastCalledWith(
      [],
      expect.objectContaining({ queryParams: { range: '24h' } }),
    );

    const chip = host.querySelector('.filter-chip') as HTMLElement;
    expect(chip.textContent).toContain('Last 24 hours');
    (chip.querySelector('button') as HTMLButtonElement).click();
    const clearedReq = httpMock.expectOne('/api/audit/events');
    expect(clearedReq.request.params.has('from')).toBe(false);
    clearedReq.flush({ events: [], nextBeforeSeq: null });
    fixture.detectChanges();
    expect(host.querySelector('.active-filters')).toBeNull();
    httpMock.verify();
  });

  it('narrows the list to one request from an expanded event', async () => {
    const { fixture, httpMock } = await setup('vetogate:audit');
    flushInitialLoad(httpMock, [makeAuditEvent({ correlationId: 'corr-7' })]);
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;

    (host.querySelector('.audit-row__trigger') as HTMLButtonElement).click();
    fixture.detectChanges();
    (
      Array.from(host.querySelectorAll('button')).find(
        (b) => b.textContent?.trim() === 'Show only this request',
      ) as HTMLButtonElement
    ).click();

    httpMock
      .expectOne(
        (req) => req.url === '/api/audit/events' && req.params.get('correlationId') === 'corr-7',
      )
      .flush({ events: [], nextBeforeSeq: null });
    fixture.detectChanges();
    expect(host.querySelector('.active-filters')?.textContent).toContain('Request: corr-7');
    httpMock.verify();
  });

  it('fetches next page with beforeSeq and appends rows when Load more is clicked', async () => {
    const { fixture, httpMock } = await setup('vetogate:audit');
    flushInitialLoad(httpMock, [makeAuditEvent({ seq: 20, tool: 'billing.first' })], 20);
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const loadMoreBtn = Array.from(host.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'Load more',
    ) as HTMLButtonElement;
    expect(loadMoreBtn).toBeTruthy();

    loadMoreBtn.click();
    fixture.detectChanges();

    const moreReq = httpMock.expectOne(
      (req) => req.url === '/api/audit/events' && req.params.get('beforeSeq') === '20',
    );
    moreReq.flush({
      events: [makeAuditEvent({ seq: 19, tool: 'billing.second' })],
      nextBeforeSeq: null,
    });
    fixture.detectChanges();

    expect(host.textContent).toContain('billing.first');
    expect(host.textContent).toContain('billing.second');
    const remainingLoadMore = Array.from(host.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'Load more',
    );
    expect(remainingLoadMore).toBeUndefined();

    httpMock.verify();
  });

  it('renders HTML payload inside details as plain text without creating img elements', async () => {
    const xssPayload = '<img src=x onerror=alert(1)>';
    const approvalId = '550e8400-e29b-41d4-a716-446655440000';
    const { fixture, httpMock } = await setup('vetogate:audit');
    flushInitialLoad(
      httpMock,
      [
        makeAuditEvent({
          seq: 50,
          approvalId,
          details: { payload: xssPayload },
        }),
      ],
      null,
    );
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    const rowTrigger = host.querySelector('.audit-row__trigger') as HTMLButtonElement;
    expect(rowTrigger).toBeTruthy();
    rowTrigger.click();
    fixture.detectChanges();

    expect(host.querySelector('img')).toBeNull();
    expect(host.querySelector('pre')?.textContent).toContain(xssPayload);
    expect(host.querySelector('.approval-link')?.textContent?.trim()).toBe(approvalId);

    httpMock.verify();
  });

  it('shows permission message when server responds with 403', async () => {
    const { fixture, httpMock } = await setup('vetogate:audit');
    httpMock
      .expectOne('/api/audit/checkpoint')
      .flush({ title: 'Forbidden', status: 403 }, { status: 403, statusText: 'Forbidden' });
    httpMock
      .expectOne('/api/audit/events')
      .flush({ title: 'Forbidden', status: 403 }, { status: 403, statusText: 'Forbidden' });
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.textContent).toContain('This screen requires audit permission (vetogate:audit)');

    httpMock.verify();
  });
});
