import { normalizeName } from '../src/domain/names';
import { isId, isChallenge } from '../src/domain/ids';

describe('names', () => {
  it('normalises spaces and Unicode and builds a case-insensitive key', () => {
    expect(normalizeName('  Mario   García ')).toEqual({ display: 'Mario García', key: 'mario garcía' });
    // composed and decomposed "é" are the same name
    expect(normalizeName('Jose\u0301').key).toBe(normalizeName('José').key);
    expect(normalizeName('ÁLVARO').key).toBe('álvaro');
  });
  it('rejects empty, long, control and odd characters', () => {
    for (const bad of ['', '   ', 'a'.repeat(33), 'a\u0000b', 'a\nb', '<script>', 'a/b', 'x\u202Ey', '😀']) {
      expect(() => normalizeName(bad)).toThrow();
    }
    expect(() => normalizeName(42 as unknown as string)).toThrow();
  });
  it('allows letters, digits, spaces and . _ - \'', () => {
    expect(normalizeName("Ana-María O'Neil_2.").display).toBe("Ana-María O'Neil_2.");
  });
});

describe('identifiers', () => {
  it('only 16 bytes in base64url', () => {
    expect(isId('AAAAAAAAAAAAAAAAAAAAAA')).toBe(true);
    expect(isId('AAAAAAAAAAAAAAAAAAAAA')).toBe(false);
    expect(isId('../../../../etc/passwd')).toBe(false);
    expect(isId('AAAAAAAAAAAAAAAAAAAA+/')).toBe(false);
    expect(isId(undefined)).toBe(false);
  });
  it('retos de 32 bytes', () => {
    expect(isChallenge('a'.repeat(43))).toBe(true);
    expect(isChallenge('a'.repeat(44))).toBe(false);
  });
});
