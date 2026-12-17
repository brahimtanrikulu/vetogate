import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import {
  AuditCheckpoint,
  AuditEventsFilter,
  AuditEventsResponse,
  AuditVerifyResult,
} from './models';

@Injectable({ providedIn: 'root' })
export class AuditApi {
  private readonly http = inject(HttpClient);

  listEvents(filter: AuditEventsFilter = {}): Observable<AuditEventsResponse> {
    let params = new HttpParams();

    const appendIfPresent = (key: string, value: string | null | undefined): void => {
      const trimmed = value?.trim() ?? '';
      if (trimmed.length > 0) {
        params = params.set(key, trimmed);
      }
    };

    appendIfPresent('type', filter.type);
    appendIfPresent('agent', filter.agent);
    appendIfPresent('tool', filter.tool);
    appendIfPresent('approvalId', filter.approvalId);
    appendIfPresent('correlationId', filter.correlationId);
    appendIfPresent('from', filter.from);
    appendIfPresent('to', filter.to);

    if (filter.beforeSeq !== undefined && filter.beforeSeq !== null) {
      params = params.set('beforeSeq', String(filter.beforeSeq));
    }
    if (filter.limit !== undefined && filter.limit !== null) {
      params = params.set('limit', String(filter.limit));
    }

    return this.http.get<AuditEventsResponse>('/api/audit/events', { params });
  }

  verify(): Observable<AuditVerifyResult> {
    return this.http.get<AuditVerifyResult>('/api/audit/verify');
  }

  getCheckpoint(): Observable<AuditCheckpoint> {
    return this.http.get<AuditCheckpoint>('/api/audit/checkpoint');
  }
}
