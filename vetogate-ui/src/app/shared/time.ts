const fullDateTimeFormatter = new Intl.DateTimeFormat('tr-TR', {
  day: '2-digit',
  month: 'long',
  year: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
});

const shortDateTimeFormatter = new Intl.DateTimeFormat('tr-TR', {
  day: '2-digit',
  month: 'short',
  hour: '2-digit',
  minute: '2-digit',
});

const UUID_REGEX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export interface RemainingTime {
  readonly text: string;
  readonly expired: boolean;
  readonly urgent: boolean;
}

export function isUuid(value: string): boolean {
  return UUID_REGEX.test(value);
}

export function formatDateTimeTr(iso: string | null | undefined): string {
  if (!iso) {
    return '—';
  }
  const timestamp = Date.parse(iso);
  if (Number.isNaN(timestamp)) {
    return '—';
  }
  return fullDateTimeFormatter.format(new Date(timestamp));
}

export function formatShortDateTimeTr(iso: string | null | undefined): string {
  if (!iso) {
    return '—';
  }
  const timestamp = Date.parse(iso);
  if (Number.isNaN(timestamp)) {
    return '—';
  }
  return shortDateTimeFormatter.format(new Date(timestamp));
}

export function formatRemainingTime(expiresAtIso: string, nowMs: number): RemainingTime {
  const targetMs = Date.parse(expiresAtIso);
  if (Number.isNaN(targetMs)) {
    return { text: '—', expired: false, urgent: false };
  }

  const diffMs = targetMs - nowMs;
  if (diffMs <= 0) {
    return { text: 'Süresi doldu', expired: true, urgent: false };
  }

  const totalSeconds = Math.ceil(diffMs / 1000);
  const hours = Math.floor(totalSeconds / 3600);
  const minutes = Math.floor((totalSeconds % 3600) / 60);
  const seconds = totalSeconds % 60;

  let text: string;
  if (hours > 0) {
    text = `${hours} sa ${minutes} dk`;
  } else if (minutes > 0) {
    text = `${minutes} dk ${seconds} sn`;
  } else {
    text = `${seconds} sn`;
  }

  return {
    text,
    expired: false,
    urgent: totalSeconds <= 60,
  };
}
