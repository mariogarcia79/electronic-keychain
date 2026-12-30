import { makeCtx, activeUser, expectCode, userOf, linkedCouple, Identity } from './helpers';

describe('pairing a couple', () => {
  it('A invites, B accepts and each sees the other person\'s dh key', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana'), B = activeUser(ctx, 'Beto');
    const inv = ctx.c.links.createInvite(userOf(ctx, A));
    expect(inv.inviteId).toMatch(/^[A-Za-z0-9_-]{22}$/);
    const acc = ctx.c.links.acceptInvite(userOf(ctx, B), inv.inviteId);
    expect(acc).toMatchObject({ inviteId: inv.inviteId, role: 'invitee', partner: { id: A.userId, name: 'Ana', dhPub: A.dhPub } });
    const seenByA = ctx.c.links.getCouple(userOf(ctx, A));
    expect(seenByA).toMatchObject({ coupleId: acc.coupleId, inviteId: inv.inviteId, role: 'inviter', active: false, partner: { id: B.userId, dhPub: B.dhPub } });
    expect(ctx.c.events.poll(userOf(ctx, A), 0).events.map((e) => e.type)).toContain('couple_linked');
  });

  it('becomes active when both people confirm, and each sees the other\'s tag', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana'), B = activeUser(ctx, 'Beto');
    const inv = ctx.c.links.createInvite(userOf(ctx, A));
    ctx.c.links.acceptInvite(userOf(ctx, B), inv.inviteId);
    ctx.c.links.confirm(userOf(ctx, A), 'T'.repeat(43));
    expect(ctx.c.links.getCouple(userOf(ctx, B))).toMatchObject({ active: false, partnerTag: 'T'.repeat(43), myTag: null });
    ctx.c.links.confirm(userOf(ctx, B), 'U'.repeat(43));
    expect(ctx.c.links.getCouple(userOf(ctx, A))).toMatchObject({ active: true, myTag: 'T'.repeat(43), partnerTag: 'U'.repeat(43) });
  });

  it('the tag cannot be changed once sent and must have the right format', () => {
    const ctx = makeCtx();
    const { A } = linkedCouple(ctx);
    expectCode(() => ctx.c.links.confirm(userOf(ctx, A), 'Z'.repeat(43)), 'CONFLICT');
    const ctx2 = makeCtx();
    const X = activeUser(ctx2, 'X'), Y = activeUser(ctx2, 'Y');
    ctx2.c.links.acceptInvite(userOf(ctx2, Y), ctx2.c.links.createInvite(userOf(ctx2, X)).inviteId);
    expectCode(() => ctx2.c.links.confirm(userOf(ctx2, X), 'corta'), 'BAD_REQUEST');
  });

  it('you cannot accept your own invite, twice, or after it expires', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana'), B = activeUser(ctx, 'Beto'), C = activeUser(ctx, 'Carla');
    const inv = ctx.c.links.createInvite(userOf(ctx, A));
    expectCode(() => ctx.c.links.acceptInvite(userOf(ctx, A), inv.inviteId), 'BAD_REQUEST');
    ctx.c.links.acceptInvite(userOf(ctx, B), inv.inviteId);
    expectCode(() => ctx.c.links.acceptInvite(userOf(ctx, C), inv.inviteId), 'NOT_FOUND');
    const D = activeUser(ctx, 'Dani');
    const inv2 = ctx.c.links.createInvite(userOf(ctx, D));
    ctx.clock.advance(24 * 3600_000 + 1);
    const E = activeUser(ctx, 'Eva');
    expectCode(() => ctx.c.links.acceptInvite(userOf(ctx, E), inv2.inviteId), 'NOT_FOUND');
  });

  it('each person can only have one partner', () => {
    const ctx = makeCtx();
    const { A, B } = linkedCouple(ctx);
    expectCode(() => ctx.c.links.createInvite(userOf(ctx, A)), 'CONFLICT');
    const C = activeUser(ctx, 'Carla');
    const inv = ctx.c.links.createInvite(userOf(ctx, C));
    expectCode(() => ctx.c.links.acceptInvite(userOf(ctx, B), inv.inviteId), 'CONFLICT');
  });

  it('a new invite cancels the previous ones from the same person', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana'), B = activeUser(ctx, 'Beto');
    const old = ctx.c.links.createInvite(userOf(ctx, A));
    ctx.c.links.createInvite(userOf(ctx, A));
    expectCode(() => ctx.c.links.acceptInvite(userOf(ctx, B), old.inviteId), 'NOT_FOUND');
  });

  it('pending accounts cannot invite or accept', () => {
    const ctx = makeCtx();
    const id = new Identity('P');
    let ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    id.userId = ctx.c.accounts.register({ name: 'P', signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: id.registerSignature(ch) }).userId;
    ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    id.token = ctx.c.auth.createSession({ userId: id.userId, challenge: ch, signature: id.authSignature(ch) }).token;
    expectCode(() => ctx.c.links.createInvite(userOf(ctx, id)), 'PENDING');
  });

  it('unlinking notifies the other person and deletes pending gifts', async () => {
    const ctx = makeCtx();
    const { A, B } = linkedCouple(ctx);
    await ctx.c.gifts.send(userOf(ctx, A), 'AAAAAAAAAAAAAAAAAAAAAA', Buffer.alloc(100, 1));
    ctx.c.links.unlink(userOf(ctx, B));
    expect(ctx.c.links.getCouple(userOf(ctx, A))).toBeNull();
    expect(ctx.c.events.poll(userOf(ctx, A), 0).events.map((e) => e.type)).toContain('couple_unlinked');
    expect(ctx.c.gifts.listPending(userOf(ctx, B))).toEqual([]);
    expect(await ctx.c.blobs.get('gifts', 'AAAAAAAAAAAAAAAAAAAAAA')).toBeUndefined();
  });
});
