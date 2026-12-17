export interface RevealResult {
  readonly text: string;
  readonly found: boolean;
  readonly count: number;
}

/**
 * Matches Unicode bidirectional controls (U+202A-U+202E, U+2066-U+2069, U+200E, U+200F, U+061C),
 * zero-width and invisible format characters (U+00AD, U+180E, U+200B-U+200D, U+2028-U+2029,
 * U+2060-U+2064, U+206A-U+206F, U+FEFF, U+FFF9-U+FFFB), Hangul fillers (U+115F-U+1160, U+3164,
 * U+FFA0), variation selectors (U+FE00-U+FE0F, U+E0100-U+E01EF), Unicode Tag characters
 * (U+E0000-U+E007F), and control characters (U+0000-U+001F excluding \t and \n, plus
 * U+007F-U+009F).
 */
const INVISIBLE_OR_CONTROL_REGEX =
  /[\u0000-\u0008\u000B-\u001F\u007F-\u009F\u00AD\u061C\u115F-\u1160\u180E\u200B-\u200F\u2028-\u202E\u2060-\u2064\u2066-\u206F\u3164\uFE00-\uFE0F\uFEFF\uFFA0\uFFF9-\uFFFB\u{E0000}-\u{E007F}\u{E0100}-\u{E01EF}]/gu;

export function revealInvisible(input: string): RevealResult {
  let count = 0;
  const text = input.replace(INVISIBLE_OR_CONTROL_REGEX, (char) => {
    count += 1;
    const codePoint = char.codePointAt(0) ?? 0;
    if (codePoint > 0xffff) {
      return `\\u{${codePoint.toString(16).toUpperCase()}}`;
    }
    const hex = codePoint.toString(16).toUpperCase().padStart(4, '0');
    return `\\u${hex}`;
  });
  return {
    text,
    found: count > 0,
    count,
  };
}

function escapeJsonStructuralChars(input: string): string {
  return input
    .replace(/\\/g, '\\\\')
    .replace(/"/g, '\\"')
    .replace(/\n/g, '\\n')
    .replace(/\t/g, '\\t');
}

export function formatJsonSafely(value: unknown): RevealResult {
  let totalCount = 0;
  const seen = new WeakSet<object>();

  const formatStringToken = (str: string): string => {
    const escaped = escapeJsonStructuralChars(str);
    const revealed = revealInvisible(escaped);
    totalCount += revealed.count;
    return `"${revealed.text}"`;
  };

  const serialize = (current: unknown, depth: number): string => {
    if (current === null || current === undefined) {
      return 'null';
    }
    if (typeof current === 'boolean') {
      return current ? 'true' : 'false';
    }
    if (typeof current === 'number') {
      return Number.isFinite(current) ? String(current) : 'null';
    }
    if (typeof current === 'string') {
      return formatStringToken(current);
    }
    if (typeof current === 'object') {
      if (seen.has(current)) {
        return '"[circular]"';
      }
      seen.add(current);
      try {
        const indent = '  '.repeat(depth);
        const childIndent = '  '.repeat(depth + 1);

        if (Array.isArray(current)) {
          if (current.length === 0) {
            return '[]';
          }
          const items = current.map((item) => `${childIndent}${serialize(item, depth + 1)}`);
          return `[\n${items.join(',\n')}\n${indent}]`;
        }

        const entries = Object.entries(current as Record<string, unknown>).filter(
          ([, entryValue]) => entryValue !== undefined,
        );
        if (entries.length === 0) {
          return '{}';
        }
        const lines = entries.map(
          ([key, entryValue]) =>
            `${childIndent}${formatStringToken(key)}: ${serialize(entryValue, depth + 1)}`,
        );
        return `{\n${lines.join(',\n')}\n${indent}}`;
      } finally {
        seen.delete(current);
      }
    }
    return formatStringToken(String(current));
  };

  const text = serialize(value, 0);
  return {
    text,
    found: totalCount > 0,
    count: totalCount,
  };
}
