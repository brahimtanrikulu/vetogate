import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ApprovalApi } from './approval-api';

describe('ApprovalApi', () => {
  let api: ApprovalApi;
  let httpMock: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    api = TestBed.inject(ApprovalApi);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.verify();
  });

  it('requests /api/approvals with optional status filter', () => {
    api.list('PENDING').subscribe();
    const pendingReq = httpMock.expectOne('/api/approvals?status=PENDING');
    expect(pendingReq.request.method).toBe('GET');
    pendingReq.flush([]);

    api.list().subscribe();
    const allReq = httpMock.expectOne('/api/approvals');
    expect(allReq.request.method).toBe('GET');
    allReq.flush([]);
  });

  it('fetches a single approval by id', () => {
    const id = '550e8400-e29b-41d4-a716-446655440000';
    api.get(id).subscribe();

    const req = httpMock.expectOne(`/api/approvals/${id}`);
    expect(req.request.method).toBe('GET');
    req.flush({});
  });

  it('sends approve with optional reason and reject with required reason', () => {
    const id = '550e8400-e29b-41d4-a716-446655440000';

    api.approve(id, 'Müşteri talebi doğrulandı').subscribe();
    const approveWithReason = httpMock.expectOne(`/api/approvals/${id}/approve`);
    expect(approveWithReason.request.method).toBe('POST');
    expect(approveWithReason.request.body).toEqual({ reason: 'Müşteri talebi doğrulandı' });
    approveWithReason.flush({});

    api.approve(id, '   ').subscribe();
    const approveWithoutReason = httpMock.expectOne(`/api/approvals/${id}/approve`);
    expect(approveWithoutReason.request.body).toEqual({});
    approveWithoutReason.flush({});

    api.reject(id, '  Riskli işlem  ').subscribe();
    const rejectReq = httpMock.expectOne(`/api/approvals/${id}/reject`);
    expect(rejectReq.request.method).toBe('POST');
    expect(rejectReq.request.body).toEqual({ reason: 'Riskli işlem' });
    rejectReq.flush({});
  });

  it('fetches ui config and requests dev token', () => {
    api.getUiConfig().subscribe();
    const cfgReq = httpMock.expectOne('/api/ui/config');
    expect(cfgReq.request.method).toBe('GET');
    cfgReq.flush({ devLogin: true });

    api.requestDevToken('mehmet').subscribe();
    const tokenReq = httpMock.expectOne('/api/dev/token');
    expect(tokenReq.request.method).toBe('POST');
    expect(tokenReq.request.body).toEqual({ subject: 'mehmet' });
    tokenReq.flush({ token: 'a.b.c', expiresAt: '2026-12-18T11:00:00Z' });
  });
});
