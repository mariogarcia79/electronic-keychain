import { fail } from './errors';

export const NAME_MAX = 32;
// Letters and marks of any language, digits, space and . _ - '
const ALLOWED = /^[\p{L}\p{M}\p{N} ._'-]+$/u;

export interface Name { display: string; key: string }

// Normalised display name (NFC, single spaces) and a comparison key (case-insensitive).
export function normalizeName(raw: unknown): Name {
  if (typeof raw !== 'string') return fail('BAD_REQUEST', 'invalid name');
  const display = raw.normalize('NFC').trim().replace(/ {2,}/g, ' ');
  const chars = [...display].length;
  if (chars < 1 || chars > NAME_MAX || !ALLOWED.test(display)) return fail('BAD_REQUEST', 'invalid name');
  return { display, key: display.normalize('NFKC').toLocaleLowerCase('es') };
}
