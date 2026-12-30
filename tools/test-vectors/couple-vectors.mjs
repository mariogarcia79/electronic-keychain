// Reference implementation (Node) of docs/CRYPTO.md. Generates test-vectors/couple.json and test-vectors/release/,
// which the app (Kotlin) and the server check.  Usage: node couple-vectors.mjs
import { createCipheriv, createECDH, createHmac, createPrivateKey, createPublicKey, generateKeyPairSync, hkdfSync, randomBytes, diffieHellman } from 'node:crypto';
import { mkdirSync, writeFileSync } from 'node:fs';
import tool from '../release/sign-release.js';
const { buildManifest, signManifest } = tool;

const b64u = (b) => Buffer.from(b).toString('base64url');
const out = new URL('../../test-vectors/', import.meta.url).pathname;

const kp = () => generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
const A = kp(), B = kp();
const spki = (k) => b64u(k.export({ type: 'spki', format: 'der' }));
const pkcs8 = (k) => b64u(k.export({ type: 'pkcs8', format: 'der' }));

const inviteId = b64u(randomBytes(16)), coupleId = b64u(randomBytes(16)), giftId = b64u(randomBytes(16));
const senderId = b64u(randomBytes(16));
const S = randomBytes(32);
const pubA = spki(A.publicKey), pubB = spki(B.publicKey);

const z = diffieHellman({ privateKey: A.privateKey, publicKey: B.publicKey });
const z2 = diffieHellman({ privateKey: B.privateKey, publicKey: A.publicKey });
if (!z.equals(z2)) throw new Error('ECDH no coincide');
const info = Buffer.from(`ojos-couple-v1\n${inviteId}\n${pubA}\n${pubB}`, 'utf8');
const okm = Buffer.from(hkdfSync('sha256', z, S, info, 64));
const kEnc = okm.subarray(0, 32), kMac = okm.subarray(32);
const tag = (role) => b64u(createHmac('sha256', kMac).update(`ojos-confirm-v1\n${role}\n${inviteId}`, 'utf8').digest());
const codeMac = createHmac('sha256', kMac).update('ojos-code-v1', 'utf8').digest();
const code = String(codeMac.readUInt32BE(0) % 1000000).padStart(6, '0');

const nonce = randomBytes(12);
const plaintext = Buffer.from('OJG1 regalo de prueba ♥', 'utf8');
const aad = Buffer.from(`ojos-gift-v1\n${coupleId}\n${giftId}\n${senderId}`, 'utf8');
const c = createCipheriv('aes-256-gcm', kEnc, nonce);
c.setAAD(aad);
const ct = Buffer.concat([c.update(plaintext), c.final(), c.getAuthTag()]);
const envelope = Buffer.concat([Buffer.from([1]), nonce, ct]);

mkdirSync(out, { recursive: true });
writeFileSync(out + 'couple.json', JSON.stringify({
  inviterDhPriv: pkcs8(A.privateKey), inviterDhPub: pubA,
  inviteeDhPriv: pkcs8(B.privateKey), inviteeDhPub: pubB,
  inviteId, coupleId, giftId, senderId, secret: b64u(S),
  sharedSecretHex: z.toString('hex'), kEncHex: kEnc.toString('hex'), kMacHex: kMac.toString('hex'),
  tagInviter: tag('inviter'), tagInvitee: tag('invitee'), code,
  plaintextHex: plaintext.toString('hex'), envelope: b64u(envelope),
}, null, 2) + '\n');

// Signed test release (test key: not the production one)
const rel = kp();
mkdirSync(out + 'release', { recursive: true });
const data = Buffer.from('firmware de prueba\n'.repeat(50), 'utf8');
writeFileSync(out + 'release/test-firmware.zip', data);
const manifest = buildManifest({ kind: 'firmware', version: '2.0.9', versionCode: 20009, fileName: 'test-firmware.zip', data, createdAt: '2026-12-28T00:00:00.000Z', notes: 'prueba' });
writeFileSync(out + 'release/test-firmware.zip.release.json', JSON.stringify(signManifest(manifest, rel.privateKey.export({ type: 'pkcs8', format: 'pem' })), null, 2) + '\n');
writeFileSync(out + 'release/test-release-public.b64u', spki(rel.publicKey) + '\n');
writeFileSync(out + 'release/test-release-private.pem', rel.privateKey.export({ type: 'pkcs8', format: 'pem' }));
console.log('Vectores escritos en', out);
