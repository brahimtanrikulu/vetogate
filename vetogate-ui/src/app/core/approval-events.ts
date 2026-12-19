import { Injectable } from '@angular/core';
import { Subject } from 'rxjs';

/** Tells open pages that an approval changed here, so lists refresh without waiting for the next poll. */
@Injectable({ providedIn: 'root' })
export class ApprovalEvents {
  private readonly changedSubject = new Subject<string>();

  readonly changed = this.changedSubject.asObservable();

  notifyChanged(approvalId: string): void {
    this.changedSubject.next(approvalId);
  }
}
