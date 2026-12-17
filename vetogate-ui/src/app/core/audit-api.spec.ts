import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { AuditApi } from './audit-api';

describe('AuditApi', () => {
  let api: AuditApi;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    api = TestBed.inject(AuditApi);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('builds query params from non-empty filters and omits empty values', () => {
    api
      .listEvents({
        type: 'tool_call.denied',
        agent: '  support-agent  ',
        tool: '',
        approvalId: '   ',
        correlationId: null,
        from: '2026-12-18T09:00:00Z',
        to: undefined,
      })
      .subscribe();

    const filteredReq = httpMock.expectOne((req) => req.url === '/api/audit/events');
    expect(filteredReq.request.method).toBe('GET');
    expect(filteredReq.request.params.keys()).toEqual(['type', 'agent', 'from']);
    expect(filteredReq.request.params.get('type')).toBe('tool_call.denied');
    expect(filteredReq.request.params.get('agent')).toBe('support-agent');
    expect(filteredReq.request.params.get('from')).toBe('2026-12-18T09:00:00Z');
    filteredReq.flush({ events: [], nextBeforeSeq: null });

    api.listEvents().subscribe();
    const emptyReq = httpMock.expectOne('/api/audit/events');
    expect(emptyReq.request.params.keys()).toEqual([]);
    emptyReq.flush({ events: [], nextBeforeSeq: null });
  });

  it('passes beforeSeq and limit params for pagination', () => {
    api.listEvents({ type: 'approval.approved', beforeSeq: 42, limit: 50 }).subscribe();

    const req = httpMock.expectOne((r) => r.url === '/api/audit/events');
    expect(req.request.method).toBe('GET');
    expect(req.request.params.get('type')).toBe('approval.approved');
    expect(req.request.params.get('beforeSeq')).toBe('42');
    expect(req.request.params.get('limit')).toBe('50');
    req.flush({ events: [], nextBeforeSeq: null });
  });

  it('calls verify and checkpoint endpoints', () => {
    api.verify().subscribe();
    const verifyReq = httpMock.expectOne('/api/audit/verify');
    expect(verifyReq.request.method).toBe('GET');
    verifyReq.flush({
      valid: true,
      checked: 10,
      lastSeq: 10,
      headHash: 'abc',
      brokenAt: null,
      verifiedAt: '2026-12-18T10:00:00Z',
    });

    api.getCheckpoint().subscribe();
    const checkpointReq = httpMock.expectOne('/api/audit/checkpoint');
    expect(checkpointReq.request.method).toBe('GET');
    checkpointReq.flush({
      seq: 10,
      hash: 'abc',
      occurredAt: '2026-12-18T09:59:00Z',
      createdAt: '2026-12-18T09:59:01Z',
      signature: 'sig',
    });
  });
});
