import { ChangeDetectionStrategy, Component } from '@angular/core';

/** Right-hand pane on wide screens when no request is selected. */
@Component({
  selector: 'app-no-selection',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="empty">
      <svg width="40" height="40" viewBox="0 0 24 24" fill="none" aria-hidden="true">
        <path
          d="M12 2.5L4.5 5.75V11.5C4.5 16.45 7.7 20.92 12 22C16.3 20.92 19.5 16.45 19.5 11.5V5.75L12 2.5Z"
          stroke="currentColor"
          stroke-width="1.6"
          stroke-linejoin="round"
        />
      </svg>
      <p class="empty__title">Select a request</p>
      <p class="empty__text">Pick a request on the left to see what the assistant wants to do.</p>
    </div>
  `,
  styles: `
    .empty {
      display: flex;
      flex-direction: column;
      align-items: center;
      justify-content: center;
      gap: 0.4rem;
      min-height: 320px;
      padding: 2rem;
      text-align: center;
      color: var(--text-tertiary);
    }
    .empty__title {
      font-size: 1.0625rem;
      font-weight: 650;
      color: var(--text-secondary);
    }
    .empty__text {
      font-size: 0.9375rem;
      max-width: 28ch;
    }
  `,
})
export class NoSelection {}
