import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  input,
  output,
  signal,
} from '@angular/core';
import { formatRemainingTime } from '../time';

@Component({
  selector: 'app-countdown',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <span
      class="countdown"
      [class.countdown--urgent]="remaining().urgent"
      [class.countdown--expired]="remaining().expired"
    >
      {{ label() }}
    </span>
  `,
  styles: `
    :host {
      display: inline-flex;
      align-items: center;
    }

    .countdown {
      font-variant-numeric: tabular-nums;
      font-size: 0.8125rem;
      font-weight: 600;
      color: var(--color-orange-text);
      white-space: nowrap;
    }

    .countdown--urgent {
      color: var(--color-red-text);
    }

    .countdown--expired {
      color: var(--color-gray-text);
    }
  `,
})
export class Countdown {
  readonly expiresAt = input.required<string>();
  /** Text after the remaining time while it runs, e.g. "left". */
  readonly suffix = input('');
  readonly expiredChange = output<boolean>();

  private readonly nowMs = signal(Date.now());
  protected readonly remaining = computed(() =>
    formatRemainingTime(this.expiresAt(), this.nowMs()),
  );

  protected readonly label = computed(() => {
    const remaining = this.remaining();
    const suffix = this.suffix();
    return remaining.expired || suffix.length === 0
      ? remaining.text
      : `${remaining.text} ${suffix}`;
  });

  constructor() {
    effect((onCleanup) => {
      const target = this.expiresAt();
      const initialNow = Date.now();
      this.nowMs.set(initialNow);

      if (formatRemainingTime(target, initialNow).expired) {
        this.expiredChange.emit(true);
        return;
      }

      this.expiredChange.emit(false);

      const timerId = globalThis.setInterval(() => {
        const currentNow = Date.now();
        this.nowMs.set(currentNow);
        if (formatRemainingTime(target, currentNow).expired) {
          this.expiredChange.emit(true);
          globalThis.clearInterval(timerId);
        }
      }, 1000);

      onCleanup(() => {
        globalThis.clearInterval(timerId);
      });
    });
  }
}
