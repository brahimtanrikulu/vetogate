import { Injectable, inject, signal } from '@angular/core';
import { ApprovalApi } from './approval-api';
import { EMPTY_DISPLAY } from './display';
import { ApprovalDisplay } from './models';

/**
 * Loads how tools and agents are presented once per session. Until it arrives, or if it fails,
 * pages fall back to readable names derived from the tool and argument names.
 */
@Injectable({ providedIn: 'root' })
export class DisplayStore {
  private readonly api = inject(ApprovalApi);
  private readonly displaySignal = signal<ApprovalDisplay>(EMPTY_DISPLAY);
  private requested = false;

  readonly display = this.displaySignal.asReadonly();

  load(): void {
    if (this.requested) {
      return;
    }
    this.requested = true;
    this.api.display().subscribe({
      next: (display) => this.displaySignal.set(display),
      error: () => {
        this.requested = false;
      },
    });
  }
}
