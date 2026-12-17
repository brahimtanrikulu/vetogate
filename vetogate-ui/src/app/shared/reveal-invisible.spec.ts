import { formatJsonSafely, revealInvisible } from './reveal-invisible';

describe('revealInvisible', () => {
  it('makes Unicode bidi control characters visible and reports found=true', () => {
    const bidiInput = 'a\u202Ab\u202Ec\u2066d\u2069e\u200Ef\u200Fg\u061Ch';
    const result = revealInvisible(bidiInput);

    expect(result.found).toBe(true);
    expect(result.count).toBe(7);
    expect(result.text).toBe(
      'a\\u202Ab\\u202Ec\\u2066d\\u2069e\\u200Ef\\u200Fg\\u061Ch',
    );
  });

  it('makes zero-width characters visible', () => {
    const zwInput = 'x\u200By\u200Cz\u200Dw\u2060q\uFEFFr';
    const result = revealInvisible(zwInput);

    expect(result.found).toBe(true);
    expect(result.count).toBe(5);
    expect(result.text).toBe('x\\u200By\\u200Cz\\u200Dw\\u2060q\\uFEFFr');
  });

  it('escapes control characters except newline and tab', () => {
    const ctrlInput = 'ok\n\t\u0000\u0007\u000D\u001F\u007F\u0085\u009F';
    const result = revealInvisible(ctrlInput);

    expect(result.found).toBe(true);
    expect(result.count).toBe(7);
    expect(result.text).toBe(
      'ok\n\t\\u0000\\u0007\\u000D\\u001F\\u007F\\u0085\\u009F',
    );
  });

  it('makes Unicode tag characters (ASCII smuggling) visible with code point escapes', () => {
    const hiddenIgnore = String.fromCodePoint(
      0xe0069,
      0xe0067,
      0xe006e,
      0xe006f,
      0xe0072,
      0xe0065,
    );
    const result = revealInvisible(`hello${hiddenIgnore}`);

    expect(result.found).toBe(true);
    expect(result.count).toBe(6);
    expect(result.text).toBe(
      'hello\\u{E0069}\\u{E0067}\\u{E006E}\\u{E006F}\\u{E0072}\\u{E0065}',
    );
  });

  it('makes soft hyphen, line separators, variation selectors, Hangul fillers, and format chars visible', () => {
    const input =
      'a\u00ADb\u180Ec\u2028d\u2029e\u2061f\u206Ag\u115Fh\u1160i\u3164j\uFFA0k\uFFF9l\uFE0Fm' +
      String.fromCodePoint(0xe0100);
    const result = revealInvisible(input);

    expect(result.found).toBe(true);
    expect(result.count).toBe(13);
    expect(result.text).toBe(
      'a\\u00ADb\\u180Ec\\u2028d\\u2029e\\u2061f\\u206Ag\\u115Fh\\u1160i\\u3164j\\uFFA0k\\uFFF9l\\uFE0Fm\\u{E0100}',
    );
  });

  it('leaves normal Turkish text, whitespace, and plain emoji unchanged', () => {
    const normal = 'Ödeme iadesi: Çığ öşü İ 😀 🎉 🔒\nİkinci satır\tsekme';
    const result = revealInvisible(normal);

    expect(result.found).toBe(false);
    expect(result.count).toBe(0);
    expect(result.text).toBe(normal);
  });

  it('reveals ZWJ and variation selector-16 inside compound emoji sequences', () => {
    const compoundEmoji = '\u2764\uFE0F\u200D\u{1F525}';
    const result = revealInvisible(compoundEmoji);

    expect(result.found).toBe(true);
    expect(result.count).toBe(2);
    expect(result.text).toBe('\u2764\\uFE0F\\u200D\u{1F525}');
  });
});

describe('formatJsonSafely', () => {
  it('detects invisible characters inside nested values and object keys', () => {
    const result = formatJsonSafely({
      'tutar\u200B': 1234567890.12345,
      not: 'normal \u202Eters',
      liste: ['\uFEFFbaş'],
    });

    expect(result.found).toBe(true);
    expect(result.count).toBe(3);
    expect(result.text).toContain('"tutar\\u200B": 1234567890.12345');
    expect(result.text).toContain('"not": "normal \\u202Eters"');
    expect(result.text).toContain('"\\uFEFFbaş"');
  });

  it('keeps clean Turkish JSON with newlines unchanged and reports found=false', () => {
    const result = formatJsonSafely({
      kullanici: 'Ayşe Yılmaz',
      aciklama: 'İlk satır\nİkinci satır',
      tutar: 42.75,
    });

    expect(result.found).toBe(false);
    expect(result.count).toBe(0);
    expect(result.text).toContain('"kullanici": "Ayşe Yılmaz"');
    expect(result.text).toContain('"tutar": 42.75');
  });

  it('detects Unicode tag characters inside nested objects', () => {
    const hiddenTag = String.fromCodePoint(0xe0069, 0xe0067);
    const result = formatJsonSafely({
      istek: {
        detay: {
          mesaj: `onay${hiddenTag}`,
        },
      },
    });

    expect(result.found).toBe(true);
    expect(result.count).toBe(2);
    expect(result.text).toContain('"mesaj": "onay\\u{E0069}\\u{E0067}"');
  });
});
