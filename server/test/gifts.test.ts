import { makeCtx, activeUser, expectCode, expectCodeAsync, userOf, linkedCouple, newId } from './helpers';

describe('gifts', () => {
  it('A sends, B is notified, downloads the envelope as is and the server deletes it on confirmation', async () => {
    const ctx = makeCtx();
    const { A, B } = linkedCouple(ctx);
    const giftId = newId();
    const body = Buffer.from([1, 2, 3, 4, 5]);
    expect(await ctx.c.gifts.send(userOf(ctx, A), giftId, body)).toEqual({ giftId });
    const ev = ctx.c.events.poll(userOf(ctx, B), 0).events.find((e) => e.type === 'gift_received');
    expect(ev?.data).toEqual({ giftId, from: { id: A.userId, name: 'Ana' }, size: 5 });
    expect(ctx.c.gifts.listPending(userOf(ctx, B))).toEqual([{ giftId, from: { id: A.userId, name: 'Ana' }, size: 5, createdAt: expect.any(Number) }]);
    expect(await ctx.c.gifts.download(userOf(ctx, B), giftId)).toEqual(body);
    await ctx.c.gifts.markReceived(userOf(ctx, B), giftId);
    expect(await ctx.c.blobs.get('gifts', giftId)).toBeUndefined();
    await expectCodeAsync(ctx.c.gifts.download(userOf(ctx, B), giftId), 'NOT_FOUND');
  });

  it('only the recipient can download it', async () => {
    const ctx = makeCtx();
    const { A } = linkedCouple(ctx);
    const giftId = newId();
    await ctx.c.gifts.send(userOf(ctx, A), giftId, Buffer.alloc(10));
    const other = linkedCouple(ctx, 'Carla', 'Dani');
    await expectCodeAsync(ctx.c.gifts.download(userOf(ctx, A), giftId), 'NOT_FOUND');
    await expectCodeAsync(ctx.c.gifts.download(userOf(ctx, other.B), giftId), 'NOT_FOUND');
    expectCode(() => ctx.c.gifts.reportResult(userOf(ctx, other.A), giftId, 'delivered'), 'NOT_FOUND');
  });

  it('if it did not fit on the keychain, the sender is notified', async () => {
    const ctx = makeCtx();
    const { A, B } = linkedCouple(ctx);
    const giftId = newId();
    await ctx.c.gifts.send(userOf(ctx, A), giftId, Buffer.alloc(10));
    await ctx.c.gifts.markReceived(userOf(ctx, B), giftId);
    ctx.c.gifts.reportResult(userOf(ctx, B), giftId, 'no_space');
    const ev = ctx.c.events.poll(userOf(ctx, A), 0).events.find((e) => e.type === 'gift_result');
    expect(ev?.data).toEqual({ giftId, result: 'no_space' });
    expectCode(() => ctx.c.gifts.reportResult(userOf(ctx, B), giftId, 'delivered'), 'NOT_FOUND');
  });

  it('also notifies when it has been shown on the keychain', async () => {
    const ctx = makeCtx();
    const { A, B } = linkedCouple(ctx);
    const giftId = newId();
    await ctx.c.gifts.send(userOf(ctx, A), giftId, Buffer.alloc(10));
    ctx.c.gifts.reportResult(userOf(ctx, B), giftId, 'delivered');
    expect(ctx.c.events.poll(userOf(ctx, A), 0).events.find((e) => e.type === 'gift_result')?.data).toEqual({ giftId, result: 'delivered' });
    expect(await ctx.c.blobs.get('gifts', giftId)).toBeUndefined();
  });

  it('rejects results that do not exist', async () => {
    const ctx = makeCtx();
    const { A, B } = linkedCouple(ctx);
    const giftId = newId();
    await ctx.c.gifts.send(userOf(ctx, A), giftId, Buffer.alloc(10));
    expectCode(() => ctx.c.gifts.reportResult(userOf(ctx, B), giftId, 'hackeado' as never), 'BAD_REQUEST');
  });

  it('requires a couple confirmed by both people', async () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana'), B = activeUser(ctx, 'Beto');
    await expectCodeAsync(ctx.c.gifts.send(userOf(ctx, A), newId(), Buffer.alloc(10)), 'FORBIDDEN');
    ctx.c.links.acceptInvite(userOf(ctx, B), ctx.c.links.createInvite(userOf(ctx, A)).inviteId);
    ctx.c.links.confirm(userOf(ctx, A), 'a'.repeat(43));
    await expectCodeAsync(ctx.c.gifts.send(userOf(ctx, A), newId(), Buffer.alloc(10)), 'FORBIDDEN');
  });

  it('limits size, number of pending gifts and identifiers', async () => {
    const ctx = makeCtx({ GIFT_MAX_BYTES: '1000', GIFT_MAX_PENDING: '2' });
    const { A } = linkedCouple(ctx);
    await expectCodeAsync(ctx.c.gifts.send(userOf(ctx, A), newId(), Buffer.alloc(1001)), 'TOO_LARGE');
    await expectCodeAsync(ctx.c.gifts.send(userOf(ctx, A), newId(), Buffer.alloc(0)), 'BAD_REQUEST');
    await expectCodeAsync(ctx.c.gifts.send(userOf(ctx, A), '../../etc/passwd', Buffer.alloc(10)), 'BAD_REQUEST');
    const id = newId();
    await ctx.c.gifts.send(userOf(ctx, A), id, Buffer.alloc(10));
    await expectCodeAsync(ctx.c.gifts.send(userOf(ctx, A), id, Buffer.alloc(10)), 'CONFLICT');
    await ctx.c.gifts.send(userOf(ctx, A), newId(), Buffer.alloc(10));
    await expectCodeAsync(ctx.c.gifts.send(userOf(ctx, A), newId(), Buffer.alloc(10)), 'QUOTA');
  });

  it('respects the total storage limit', async () => {
    const ctx = makeCtx({ STORAGE_MAX_BYTES: '50' });
    const { A } = linkedCouple(ctx);
    await ctx.c.gifts.send(userOf(ctx, A), newId(), Buffer.alloc(40));
    await expectCodeAsync(ctx.c.gifts.send(userOf(ctx, A), newId(), Buffer.alloc(20)), 'QUOTA');
  });

  it('undownloaded gifts expire after 30 days and the sender is notified', async () => {
    const ctx = makeCtx();
    const { A, B } = linkedCouple(ctx);
    const giftId = newId();
    await ctx.c.gifts.send(userOf(ctx, A), giftId, Buffer.alloc(10));
    ctx.clock.advance(31 * 24 * 3600_000);
    await ctx.c.maintenance.run();
    expect(await ctx.c.blobs.get('gifts', giftId)).toBeUndefined();
    expect(ctx.c.gifts.listPending(userOfFresh(ctx, B))).toEqual([]);
    expect(ctx.c.events.poll(userOfFresh(ctx, A), 0).events.find((e) => e.type === 'gift_result')?.data).toEqual({ giftId, result: 'expired' });
  });
});

// After 31 days the token has expired: open a new session
import { Identity, Ctx } from './helpers';
function userOfFresh(ctx: Ctx, id: Identity) {
  const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
  const t = ctx.c.auth.createSession({ userId: id.userId, challenge: ch, signature: id.authSignature(ch) }).token;
  return ctx.c.auth.authenticate(t);
}
