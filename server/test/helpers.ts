// Test helpers: full server in memory, fake clock and test identities with real keys.
import { generateKeyPairSync, KeyObject, sign } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { createContainer, Container } from '../src/container';
import { Config, loadConfig } from '../src/config/env';
import { ScryptPasswordHasher, totpCode } from '../src/adapters/crypto/nodeCrypto';

export const HOST = 'cdn.stealthdebug.org';
export const ADMIN_PASSWORD = 'contraseña-de-prueba-larga';
export const TOTP_SECRET = 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP';
export const VECTORS = join(__dirname, '..', '..', 'test-vectors');
export const RELEASE_PUBLIC_KEY = readFileSync(join(VECTORS, 'release', 'test-release-public.b64u'), 'utf8').trim();
export const RELEASE_PRIVATE_PEM = readFileSync(join(VECTORS, 'release', 'test-release-private.pem'), 'utf8');

const passwordHash = new ScryptPasswordHasher({ logN: 10 }).hash(ADMIN_PASSWORD);   // fast for tests

export class FakeClock {
  t = Date.parse('2026-12-28T12:00:00Z');
  now(): number { return this.t; }
  advance(ms: number): void { this.t += ms; }
}

export function testConfig(over: Partial<Record<string, string>> = {}): Config {
  return loadConfig({
    PUBLIC_HOST: HOST,
    ADMIN_PASSWORD_HASH: passwordHash,
    ADMIN_TOTP_SECRET: TOTP_SECRET,
    RELEASE_PUBLIC_KEY,
    TRUST_PROXY: 'true',
    ...over,
  });
}

export interface Ctx { c: Container; clock: FakeClock; config: Config }

export function makeCtx(over: Partial<Record<string, string>> = {}): Ctx {
  const clock = new FakeClock();
  const config = testConfig(over);
  const c = createContainer(config, { clock });   // no DATA_DIR: everything in memory
  return { c, clock, config };
}

const b64u = (b: Buffer) => b.toString('base64url');

export class Identity {
  readonly sign: { privateKey: KeyObject; publicKey: KeyObject };
  readonly dh: { privateKey: KeyObject; publicKey: KeyObject };
  userId = '';
  token = '';
  constructor(readonly name: string) {
    this.sign = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
    this.dh = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  }
  get signPub(): string { return b64u(this.sign.publicKey.export({ type: 'spki', format: 'der' })); }
  get dhPub(): string { return b64u(this.dh.publicKey.export({ type: 'spki', format: 'der' })); }
  signText(text: string): string { return b64u(sign('sha256', Buffer.from(text, 'utf8'), this.sign.privateKey)); }
  registerSignature(challenge: string, name = this.name): string {
    return this.signText(`ojos-register-v1\n${HOST}\n${challenge}\n${name}\n${this.signPub}\n${this.dhPub}`);
  }
  authSignature(challenge: string, userId = this.userId): string {
    return this.signText(`ojos-auth-v1\n${HOST}\n${challenge}\n${userId}`);
  }
}

export function currentTotp(clock: FakeClock): string { return totpCode(TOTP_SECRET, clock.now()); }

// Registration + approval + session, at service level
export function activeUser(ctx: Ctx, name: string): Identity {
  const id = new Identity(name);
  const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
  const r = ctx.c.accounts.register({ name, signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: id.registerSignature(ch) });
  id.userId = r.userId;
  ctx.c.admin.approveUser(r.userId, 'test');
  const ch2 = ctx.c.auth.createChallenge('1.1.1.1').challenge;
  id.token = ctx.c.auth.createSession({ userId: id.userId, challenge: ch2, signature: id.authSignature(ch2) }).token;
  return id;
}

export function userOf(ctx: Ctx, id: Identity) { return ctx.c.auth.authenticate(id.token); }

// Linked and confirmed couple (the tags here are fake: the server cannot check them)
export function linkedCouple(ctx: Ctx, a = 'Ana', b = 'Beto') {
  const A = activeUser(ctx, a), B = activeUser(ctx, b);
  const inv = ctx.c.links.createInvite(userOf(ctx, A));
  const acc = ctx.c.links.acceptInvite(userOf(ctx, B), inv.inviteId);
  ctx.c.links.confirm(userOf(ctx, A), 'a'.repeat(43));
  ctx.c.links.confirm(userOf(ctx, B), 'b'.repeat(43));
  return { A, B, coupleId: acc.coupleId, inviteId: inv.inviteId };
}

export const newId = () => b64u(Buffer.from(Array.from({ length: 16 }, () => Math.floor(Math.random() * 256))));

export function expectCode(fn: () => unknown, code: string): void {
  try {
    fn();
  } catch (e) {
    expect((e as { code?: string }).code).toBe(code);
    return;
  }
  throw new Error(`expected error ${code}`);
}

export async function expectCodeAsync(p: Promise<unknown>, code: string): Promise<void> {
  try {
    await p;
  } catch (e) {
    expect((e as { code?: string }).code).toBe(code);
    return;
  }
  throw new Error(`expected error ${code}`);
}
