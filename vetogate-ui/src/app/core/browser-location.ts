import { Injectable } from '@angular/core';

@Injectable({ providedIn: 'root' })
export class BrowserLocation {
  origin(): string {
    return window.location.origin;
  }

  assign(url: string): void {
    window.location.assign(url);
  }
}
