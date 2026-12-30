// Cryptographic adapters with node:crypto (no external dependencies).
import { createHash, createHmac, createPublicKey, randomBytes, scryptSync, timingSafeEqual, verify as cverify } from 'node:crypto';
import type { Clock, Hasher, KeyVerifier, PasswordVerifier, Random, TotpVerifier } from '../../ports/outbound';

const B64U = /^[A-Za-z0-9_-]*$/;
const MAX_KEY_B64 = 200;      // a P-256 SPKI is 91 bytes (122 characters)
const MAX_SIG_B64 = 100;      // a P-256 DER signature is at most 72 bytes

export class SystemClock implements Clock { now(): number { return Date.now(); } }

export class NodeRandom implements Random {
  bytes(n: number): Buffer { return randomBytes(n); }
  id(): string { return randomBytes(16).toString('base64url'); }
  token(): string { return randomBytes(32).toString('base64url'); }
}

export class NodeHasher implements Hasher {
  sha256(data: string | Buffer): string { return createHash('sha256').update(data).digest('base64url'); }
  sha256Hex(data: Buffer): string { return createHash('sha256').update(data).digest('hex'); }
  equal(a: string, b: string): boolean {
    const x = Buffer.from(a), y = Buffer.from(b);
    return x.length === y.length && timingSafeEqual(x, y);
  }
}

export class NodeKeyVerifier implements KeyVerifier {
  private key(spki: string) {
    if (typeof spki !== 'string' || spki.length === 0 || spki.length > MAX_KEY_B64 || !B64U.test(spki)) return null;
    try {
      const k = createPublicKey({ key: Buffer.from(spki, 'base64url'), format: 'der', type: 'spki' });
      if (k.asymmetricKeyType !== 'ec' || k.asymmetricKeyDetails?.namedCurve !== 'prime256v1') return null;
      // Must re-encode identically: no trailing data and no alternative encodings
      if (k.export({ type: 'spki', format: 'der' }).toString('base64url') !== spki) return null;
      return k;
    } catch {
      return null;
    }
  }
  isValidPublicKey(spki: string): boolean { return this.key(spki) !== null; }
  verify(spki: string, message: string, sig: string): boolean {
    const k = this.key(spki);
    if (!k || typeof sig !== 'string' || sig.length === 0 || sig.length > MAX_SIG_B64 || !B64U.test(sig)) return false;
    try {
      return cverify('sha256', Buffer.from(message, 'utf8'), { key: k, dsaEncoding: 'der' }, Buffer.from(sig, 'base64url'));
    } catch {
      return false;
    }
  }
  fingerprint(spki: string): string {
    const h = createHash('sha256').update(Buffer.from(spki, 'base64url')).digest('hex').toUpperCase().slice(0, 32);
    return h.match(/.{4}/g)!.join(' ');
  }
}

// --- Administrator password: scrypt$logN$r$p$salt$hash ----------------------------------------------
const MIN_LOGN = 10;
export class ScryptPasswordHasher implements PasswordVerifier {
  constructor(private readonly opts: { logN: number } = { logN: 15 }) {}
  hash(password: string): string {
    const salt = randomBytes(16);
    const N = 2 ** this.opts.logN;
    const dk = scryptSync(password.normalize('NFC'), salt, 64, { N, r: 8, p: 1, maxmem: 256 * N * 8 });
    return `scrypt$${this.opts.logN}$8$1$${salt.toString('base64url')}$${dk.toString('base64url')}`;
  }
  verify(password: string, stored: string): boolean {
    const m = /^scrypt\$(\d+)\$(\d+)\$(\d+)\$([A-Za-z0-9_-]+)\$([A-Za-z0-9_-]+)$/.exec(stored ?? '');
    if (!m || typeof password !== 'string') return false;
    const logN = Number(m[1]), r = Number(m[2]), p = Number(m[3]);
    if (logN < MIN_LOGN || logN > 20 || r < 8 || r > 32 || p < 1 || p > 4) return false;
    const expected = Buffer.from(m[5]!, 'base64url');
    if (expected.length < 32) return false;
    const N = 2 ** logN;
    const dk = scryptSync(password.normalize('NFC'), Buffer.from(m[4]!, 'base64url'), expected.length, { N, r, p, maxmem: 256 * N * r });
    return timingSafeEqual(dk, expected);
  }
}

// --- TOTP (RFC 6238, SHA-1, 6 digits, 30 s): works with Aegis and similar apps ----------------------
const B32 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
export function base32Decode(s: string): Buffer {
  const clean = s.toUpperCase().replace(/[\s=-]/g, '');
  let bits = 0, value = 0;
  const out: number[] = [];
  for (const ch of clean) {
    const i = B32.indexOf(ch);
    if (i < 0) throw new Error('invalid base32');
    value = (value << 5) | i;
    bits += 5;
    if (bits >= 8) { out.push((value >>> (bits - 8)) & 0xff); bits -= 8; }
  }
  return Buffer.from(out);
}

export function base32Encode(buf: Buffer): string {
  let bits = 0, value = 0, out = '';
  for (const b of buf) {
    value = (value << 8) | b; bits += 8;
    while (bits >= 5) { out += B32[(value >>> (bits - 5)) & 31]; bits -= 5; }
  }
  if (bits > 0) out += B32[(value << (5 - bits)) & 31];
  return out;
}

function hotp(key: Buffer, counter: number): string {
  const msg = Buffer.alloc(8);
  msg.writeBigUInt64BE(BigInt(counter));
  const h = createHmac('sha1', key).update(msg).digest();
  const off = h[h.length - 1]! & 0x0f;
  const bin = (h.readUInt32BE(off) & 0x7fffffff) % 1_000_000;
  return String(bin).padStart(6, '0');
}

export function totpCode(secret: string, nowMs: number): string {
  return hotp(base32Decode(secret), Math.floor(nowMs / 30000));
}

// Returns the counter of the accepted code (to prevent reuse) or null
export function verifyTotp(secret: string, code: string, nowMs: number): number | null {
  if (typeof code !== 'string' || !/^\d{6}$/.test(code)) return null;
  const key = base32Decode(secret);
  const now = Math.floor(nowMs / 30000);
  let found: number | null = null;
  for (const c of [now - 1, now, now + 1]) {
    // All are compared (constant time regardless of which one matches)
    if (timingSafeEqual(Buffer.from(hotp(key, c)), Buffer.from(code))) found = c;
  }
  return found;
}

export class NodeTotp implements TotpVerifier {
  verify(secret: string, code: string, now: number): number | null { return verifyTotp(secret, code, now); }
}
