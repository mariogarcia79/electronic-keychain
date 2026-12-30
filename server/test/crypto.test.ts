import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { generateKeyPairSync } from 'node:crypto';
import { NodeKeyVerifier, ScryptPasswordHasher, totpCode, verifyTotp, base32Decode } from '../src/adapters/crypto/nodeCrypto';
import { VECTORS } from './helpers';

describe('ECDSA P-256 signatures', () => {
  const v = JSON.parse(readFileSync(join(VECTORS, 'jca-ecdsa.json'), 'utf8'));
  const verifier = new NodeKeyVerifier();

  it('accepts signatures made with JCA (like Android) over registration and login', () => {
    const reg = `ojos-register-v1\n${v.host}\n${v.challenge}\n${v.name}\n${v.signPub}\n${v.dhPub}`;
    expect(verifier.verify(v.signPub, reg, v.registerSignature)).toBe(true);
    const auth = `ojos-auth-v1\n${v.host}\n${v.challenge}\n${v.userId}`;
    expect(verifier.verify(v.signPub, auth, v.authSignature)).toBe(true);
  });

  it('rejects a signature of another message or from another key', () => {
    const auth = `ojos-auth-v1\n${v.host}\n${v.challenge}\n${v.userId}`;
    expect(verifier.verify(v.signPub, auth + 'x', v.authSignature)).toBe(false);
    expect(verifier.verify(v.dhPub, auth, v.authSignature)).toBe(false);
  });

  it('does not throw with garbage signatures or keys', () => {
    expect(verifier.verify(v.signPub, 'm', 'AAAA')).toBe(false);
    expect(verifier.verify('basura', 'm', v.authSignature)).toBe(false);
    expect(verifier.verify('', 'm', '')).toBe(false);
  });

  it('only accepts EC P-256 public keys', () => {
    expect(verifier.isValidPublicKey(v.signPub)).toBe(true);
    const p384 = generateKeyPairSync('ec', { namedCurve: 'secp384r1' }).publicKey.export({ type: 'spki', format: 'der' });
    const ed = generateKeyPairSync('ed25519').publicKey.export({ type: 'spki', format: 'der' });
    const rsa = generateKeyPairSync('rsa', { modulusLength: 1024 }).publicKey.export({ type: 'spki', format: 'der' });
    expect(verifier.isValidPublicKey(p384.toString('base64url'))).toBe(false);
    expect(verifier.isValidPublicKey(ed.toString('base64url'))).toBe(false);
    expect(verifier.isValidPublicKey(rsa.toString('base64url'))).toBe(false);
    expect(verifier.isValidPublicKey('a'.repeat(5000))).toBe(false);
  });
});

describe('TOTP (RFC 6238)', () => {
  // RFC secret: "12345678901234567890" in base32
  const secret = 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ';
  it('matches the RFC vectors (last 6 digits, SHA-1)', () => {
    expect(totpCode(secret, 59_000)).toBe('287082');
    expect(totpCode(secret, 1111111109_000)).toBe('081804');
    expect(totpCode(secret, 1234567890_000)).toBe('005924');
    expect(totpCode(secret, 2000000000_000)).toBe('279037');
  });
  it('accepts the previous and next step, returns the counter and rejects the rest', () => {
    const t = 1234567890_000;
    expect(verifyTotp(secret, totpCode(secret, t), t)).toBe(Math.floor(t / 30000));
    expect(verifyTotp(secret, totpCode(secret, t - 30000), t)).toBe(Math.floor(t / 30000) - 1);
    expect(verifyTotp(secret, totpCode(secret, t + 30000), t)).toBe(Math.floor(t / 30000) + 1);
    expect(verifyTotp(secret, totpCode(secret, t - 90000), t)).toBeNull();
    expect(verifyTotp(secret, '12345', t)).toBeNull();
    expect(verifyTotp(secret, 'abcdef', t)).toBeNull();
  });
  it('decodes base32 with or without spaces and lower case', () => {
    expect(base32Decode('GEZD GNBV').toString()).toBe('12345');
    expect(base32Decode('gezdgnbv').toString()).toBe('12345');
  });
});

describe('passwords with scrypt', () => {
  const h = new ScryptPasswordHasher({ logN: 10 });
  it('verifies the right one and rejects the rest', () => {
    const stored = h.hash('una contraseña');
    expect(stored).toMatch(/^scrypt\$10\$8\$1\$[A-Za-z0-9_-]+\$[A-Za-z0-9_-]+$/);
    expect(h.verify('una contraseña', stored)).toBe(true);
    expect(h.verify('una contraseñA', stored)).toBe(false);
    expect(h.verify('', stored)).toBe(false);
  });
  it('two hashes of the same password differ (random salt)', () => {
    expect(h.hash('x')).not.toBe(h.hash('x'));
  });
  it('rejects malformed hashes or weak parameters', () => {
    expect(h.verify('x', 'md5$abc')).toBe(false);
    expect(h.verify('x', 'scrypt$4$8$1$AAAA$AAAA')).toBe(false);
  });
});
