import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, map } from 'rxjs';
import {
  Approval,
  ApprovalContext,
  ApprovalDisplay,
  ApprovalStatus,
  DevTokenResponse,
  UiConfig,
} from './models';

@Injectable({ providedIn: 'root' })
export class ApprovalApi {
  private readonly http = inject(HttpClient);

  getUiConfig(): Observable<UiConfig> {
    return this.http.get<Partial<UiConfig>>('/api/ui/config').pipe(
      map((config) => ({
        devLogin: config?.devLogin === true,
        oidc: config?.oidc ?? null,
      })),
    );
  }

  requestDevToken(subject: string, admin = false): Observable<DevTokenResponse> {
    const body = admin ? { subject, admin: true } : { subject };
    return this.http.post<DevTokenResponse>('/api/dev/token', body);
  }

  list(status?: ApprovalStatus | null): Observable<readonly Approval[]> {
    let params = new HttpParams();
    if (status) {
      params = params.set('status', status);
    }
    return this.http.get<readonly Approval[]>('/api/approvals', { params });
  }

  get(id: string): Observable<Approval> {
    return this.http.get<Approval>(`/api/approvals/${encodeURIComponent(id)}`);
  }

  approve(id: string, reason?: string): Observable<Approval> {
    const trimmed = reason?.trim() ?? '';
    const body = trimmed.length > 0 ? { reason: trimmed } : {};
    return this.http.post<Approval>(`/api/approvals/${encodeURIComponent(id)}/approve`, body);
  }

  reject(id: string, reason: string): Observable<Approval> {
    return this.http.post<Approval>(`/api/approvals/${encodeURIComponent(id)}/reject`, {
      reason: reason.trim(),
    });
  }

  display(): Observable<ApprovalDisplay> {
    return this.http.get<Partial<ApprovalDisplay>>('/api/approvals/display').pipe(
      map((display) => ({
        tools: Array.isArray(display?.tools) ? display.tools : [],
        agents: display?.agents ?? {},
      })),
    );
  }

  context(id: string): Observable<ApprovalContext> {
    return this.http.get<ApprovalContext>(`/api/approvals/${encodeURIComponent(id)}/context`);
  }
}
