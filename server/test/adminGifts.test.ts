import { createHash, createPrivateKey, sign } from 'node:crypto';
import request from 'supertest';
import { createHttpApp } from '../src/adapters/http/app';
import { makeCtx, activeUser, userOf, expectCodeAsync, newId, RELEASE_PRIVATE_PEM, ADMIN_PASSWORD, currentTotp, Identity } from './helpers';
// Browser module used by the admin panel (also loadable from Node)
// eslint-disable-next-line @typescript-eslint/no-require-imports
const maker = require('../public/admin/assets/giftmaker.js');

const key = createPrivateKey(RELEASE_PRIVATE_PEM);

function content(): Buffer {
  return Buffer.from(maker.encodeStatic('Prueba', new Uint8Array(1024).fill(0x55)));
}

function envelope(giftId: string, toUserId: string, body = content(), signer = key): Buffer {
  const hash = createHash('sha256').update(body).digest('hex');
  const sig = sign('sha256', Buffer.from(maker.adminGiftMessage(giftId, toUserId, hash), 'utf8'), signer);
  return Buffer.from(maker.buildEnvelope(new Uint8Array(sig), new Uint8Array(body)));
}

describe('admin test gifts', () => {
  it('accepts a gift signed with the release key and notifies the recipient', async () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    const giftId = newId();
    await ctx.c.gifts.sendAdminGift(A.userId, giftId, envelope(giftId, A.userId), 'admin');
    const ev = ctx.c.events.poll(userOf(ctx, A), 0).events.find((e) => e.type === 'gift_received');
    expect(ev?.data).toEqual({ giftId, from: { id: 'admin', name: 'Ojos' }, size: expect.any(Number), admin: true });
    expect(ctx.c.gifts.listPending(userOf(ctx, A))[0]).toMatchObject({ giftId, admin: true });
    expect((await ctx.c.gifts.download(userOf(ctx, A), giftId))[0]).toBe(2);
  });

  it('does not need a couple, and the result does not break without a sender account', async () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    const giftId = newId();
    await ctx.c.gifts.sendAdminGift(A.userId, giftId, envelope(giftId, A.userId), 'admin');
    await ctx.c.gifts.markReceived(userOf(ctx, A), giftId);
    ctx.c.gifts.reportResult(userOf(ctx, A), giftId, 'no_space');
    expect(ctx.c.admin.audit(10).map((e) => e.action)).toEqual(expect.arrayContaining(['gift.admin_send', 'gift.admin_result']));
  });

  it('rejects a signature bound to another gift, another person or other content', async () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana'), B = activeUser(ctx, 'Beto');
    const giftId = newId();
    await expectCodeAsync(ctx.c.gifts.sendAdminGift(A.userId, giftId, envelope(newId(), A.userId), 'admin'), 'BAD_REQUEST');
    await expectCodeAsync(ctx.c.gifts.sendAdminGift(A.userId, giftId, envelope(giftId, B.userId), 'admin'), 'BAD_REQUEST');
    const env = envelope(giftId, A.userId);
    env[env.length - 1] = env[env.length - 1]! ^ 1;
    await expectCodeAsync(ctx.c.gifts.sendAdminGift(A.userId, giftId, env, 'admin'), 'BAD_REQUEST');
    const other = new Identity('x').sign.privateKey;
    await expectCodeAsync(ctx.c.gifts.sendAdminGift(A.userId, giftId, envelope(giftId, A.userId, content(), other), 'admin'), 'BAD_REQUEST');
  });

  it('rejects malformed envelopes, unknown or inactive people, and works only with a release key', async () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    const giftId = newId();
    for (const bad of [Buffer.alloc(0), Buffer.from([2]), Buffer.from([1, 0, 0]), Buffer.from([2, 0xff, 0xff, 1])]) {
      await expectCodeAsync(ctx.c.gifts.sendAdminGift(A.userId, giftId, bad, 'admin'), 'BAD_REQUEST');
    }
    await expectCodeAsync(ctx.c.gifts.sendAdminGift(newId(), giftId, envelope(giftId, A.userId), 'admin'), 'NOT_FOUND');
    ctx.c.admin.disableUser(A.userId, 'admin');
    await expectCodeAsync(ctx.c.gifts.sendAdminGift(A.userId, giftId, envelope(giftId, A.userId), 'admin'), 'NOT_FOUND');
    const ctx2 = makeCtx({ RELEASE_PUBLIC_KEY: '' });
    const B = activeUser(ctx2, 'Beto');
    await expectCodeAsync(ctx2.c.gifts.sendAdminGift(B.userId, giftId, envelope(giftId, B.userId), 'admin'), 'FORBIDDEN');
  });

  it('a deleted account takes its pending admin gifts with it', async () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    const giftId = newId();
    await ctx.c.gifts.sendAdminGift(A.userId, giftId, envelope(giftId, A.userId), 'admin');
    ctx.c.admin.deleteUser(A.userId, 'admin');
    expect(await ctx.c.blobs.get('gifts', giftId)).toBeUndefined();
  });

  it('over HTTP: needs the admin session and CSRF token', async () => {
    const ctx = makeCtx();
    const app = request(createHttpApp(ctx.c, ctx.config, () => undefined));
    const A = activeUser(ctx, 'Ana');
    const giftId = newId();
    const body = envelope(giftId, A.userId);
    await app.post(`/admin/api/users/${A.userId}/gifts`).set('X-Gift-Id', giftId).set('Content-Type', 'application/octet-stream').send(body).expect(401);
    const login = await app.post('/admin/api/login').send({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock) }).expect(200);
    const cookie = (login.headers['set-cookie'] as unknown as string[])[0]!.split(';')[0]!;
    await app.post(`/admin/api/users/${A.userId}/gifts`).set('Cookie', cookie).set('X-Gift-Id', giftId)
      .set('Content-Type', 'application/octet-stream').send(body).expect(403);
    await app.post(`/admin/api/users/${A.userId}/gifts`).set('Cookie', cookie).set('X-CSRF-Token', login.body.csrf).set('X-Gift-Id', giftId)
      .set('Content-Type', 'application/octet-stream').send(body).expect(201);
  });
});

describe('panel gift maker (browser code)', () => {
  it('converts WebCrypto signatures (r||s) into DER that Node and Java accept', () => {
    const msg = Buffer.from('hello');
    for (let i = 0; i < 50; i++) {
      const p1363 = sign('sha256', msg, { key, dsaEncoding: 'ieee-p1363' });
      const der = Buffer.from(maker.p1363ToDer(new Uint8Array(p1363)));
      // eslint-disable-next-line @typescript-eslint/no-require-imports
      expect(require('node:crypto').verify('sha256', msg, { key, dsaEncoding: 'der' }, der)).toBe(true);
    }
  });

  it('packs a 128x64 image MSB-first, row by row, like the keychain', () => {
    const gray = new Float32Array(128 * 64);
    gray[0] = 1; gray[9] = 1; gray[128 * 63 + 127] = 1;
    const bits = maker.toMono(gray, 'threshold', false);
    expect(bits.length).toBe(1024);
    expect(bits[0]).toBe(0x80);
    expect(bits[1]).toBe(0x40);
    expect(bits[1023]).toBe(0x01);
    expect(maker.toMono(gray, 'threshold', true)[0]).toBe(0x7f);
  });

  it('dithers mid-grey to about half the pixels', () => {
    const bits = maker.toMono(new Float32Array(128 * 64).fill(0.5), 'dither', false);
    let on = 0;
    for (const b of bits) for (let i = 0; i < 8; i++) on += (b >> i) & 1;
    expect(on / 8192).toBeGreaterThan(0.4);
    expect(on / 8192).toBeLessThan(0.6);
  });

  it('encodes a static gift in the OJG1 format', () => {
    const c = Buffer.from(maker.encodeStatic('Hola', new Uint8Array(1024)));
    expect(c.subarray(0, 4).toString()).toBe('OJG1');
    expect([...c.subarray(4, 14)]).toEqual([0, 128, 0, 64, 0, 1, 0, 0, 0, 4]);
    expect(c.length).toBe(4 + 10 + 4 + 1024);
  });
});
