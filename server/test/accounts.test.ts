import { makeCtx, Identity, activeUser, expectCode, userOf, linkedCouple } from './helpers';

describe('registration', () => {
  it('stays pending until the administrator approves it', () => {
    const ctx = makeCtx();
    const id = new Identity('Mario');
    const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    const r = ctx.c.accounts.register({ name: ' Mario ', signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: id.registerSignature(ch, ' Mario ') });
    expect(r).toEqual({ userId: expect.stringMatching(/^[A-Za-z0-9_-]{22}$/), status: 'pending', recovery: false });
    expect(ctx.c.users.get(r.userId)?.name).toBe('Mario');
  });

  it('rejects signatures that are not from the submitted key (proof of possession)', () => {
    const ctx = makeCtx();
    const id = new Identity('Mario'), other = new Identity('Otro');
    const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    expectCode(() => ctx.c.accounts.register({ name: 'Mario', signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: other.registerSignature(ch, 'Mario') }), 'UNAUTHORIZED');
  });

  it('each challenge works only once and expires after 2 minutes', () => {
    const ctx = makeCtx();
    const id = new Identity('Mario');
    const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    ctx.c.accounts.register({ name: 'Mario', signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: id.registerSignature(ch) });
    const id2 = new Identity('Luis');
    expectCode(() => ctx.c.accounts.register({ name: 'Luis', signPub: id2.signPub, dhPub: id2.dhPub, challenge: ch, signature: id2.registerSignature(ch) }), 'UNAUTHORIZED');
    const ch2 = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    ctx.clock.advance(121_000);
    expectCode(() => ctx.c.accounts.register({ name: 'Luis', signPub: id2.signPub, dhPub: id2.dhPub, challenge: ch2, signature: id2.registerSignature(ch2) }), 'UNAUTHORIZED');
  });

  it('rejects keys that are not P-256 or that are reused', () => {
    const ctx = makeCtx();
    const id = new Identity('Mario');
    const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    expectCode(() => ctx.c.accounts.register({ name: 'Mario', signPub: id.signPub, dhPub: 'AAAA', challenge: ch, signature: id.registerSignature(ch) }), 'BAD_REQUEST');
    const ch2 = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    const sameSig = id.signText(`ojos-register-v1\ncdn.stealthdebug.org\n${ch2}\nMario\n${id.signPub}\n${id.signPub}`);
    expectCode(() => ctx.c.accounts.register({ name: 'Mario', signPub: id.signPub, dhPub: id.signPub, challenge: ch2, signature: sameSig }), 'BAD_REQUEST');
  });

  it('a name already in use creates a recovery request, not a new account', () => {
    const ctx = makeCtx();
    const mario = activeUser(ctx, 'Mario');
    const nuevo = new Identity('mario');
    const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    const r = ctx.c.accounts.register({ name: 'mario', signPub: nuevo.signPub, dhPub: nuevo.dhPub, challenge: ch, signature: nuevo.registerSignature(ch) });
    expect(r.recovery).toBe(true);
    expect(r.userId).not.toBe(mario.userId);
    expect(ctx.c.users.get(r.userId)?.recoveryOf).toBe(mario.userId);
  });

  it('does not allow the same name twice while it is pending', () => {
    const ctx = makeCtx();
    const a = new Identity('Mario'), b = new Identity('Mario');
    let ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    ctx.c.accounts.register({ name: 'Mario', signPub: a.signPub, dhPub: a.dhPub, challenge: ch, signature: a.registerSignature(ch) });
    ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    expectCode(() => ctx.c.accounts.register({ name: 'Mario', signPub: b.signPub, dhPub: b.dhPub, challenge: ch, signature: b.registerSignature(ch) }), 'CONFLICT');
  });

  it('caps pending accounts so nobody can fill the disk', () => {
    const ctx = makeCtx({ MAX_PENDING_USERS: '3' });
    for (let i = 0; i < 3; i++) {
      const id = new Identity(`U${i}`);
      const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
      ctx.c.accounts.register({ name: id.name, signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: id.registerSignature(ch) });
    }
    const id = new Identity('U9');
    const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    expectCode(() => ctx.c.accounts.register({ name: 'U9', signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: id.registerSignature(ch) }), 'QUOTA');
  });
});

describe('sessions', () => {
  it('are obtained by signing a challenge, and the token identifies the person', () => {
    const ctx = makeCtx();
    const mario = activeUser(ctx, 'Mario');
    expect(mario.token).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(userOf(ctx, mario).id).toBe(mario.userId);
  });

  it('the server does not store the token in clear', () => {
    const ctx = makeCtx();
    const mario = activeUser(ctx, 'Mario');
    expect(JSON.stringify(ctx.c.sessions.list())).not.toContain(mario.token);
  });

  it('rejects signatures from someone else and foreign challenges', () => {
    const ctx = makeCtx();
    const mario = activeUser(ctx, 'Mario'), luis = activeUser(ctx, 'Luis');
    const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    expectCode(() => ctx.c.auth.createSession({ userId: mario.userId, challenge: ch, signature: luis.authSignature(ch, mario.userId) }), 'UNAUTHORIZED');
    expectCode(() => ctx.c.auth.createSession({ userId: 'AAAAAAAAAAAAAAAAAAAAAA', challenge: ch, signature: mario.authSignature(ch) }), 'UNAUTHORIZED');
  });

  it('the token expires', () => {
    const ctx = makeCtx();
    const mario = activeUser(ctx, 'Mario');
    ctx.clock.advance(24 * 3600_000 + 1);
    expectCode(() => userOf(ctx, mario), 'UNAUTHORIZED');
  });

  it('unknown or malformed tokens are not valid', () => {
    const ctx = makeCtx();
    expectCode(() => ctx.c.auth.authenticate('x'.repeat(43)), 'UNAUTHORIZED');
    expectCode(() => ctx.c.auth.authenticate(''), 'UNAUTHORIZED');
  });

  it('a pending account can log in but only to see its status', () => {
    const ctx = makeCtx();
    const id = new Identity('Mario');
    let ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    id.userId = ctx.c.accounts.register({ name: 'Mario', signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: id.registerSignature(ch) }).userId;
    ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    const s = ctx.c.auth.createSession({ userId: id.userId, challenge: ch, signature: id.authSignature(ch) });
    expect(s.status).toBe('pending');
    const u = ctx.c.auth.authenticate(s.token);
    expect(ctx.c.accounts.me(u).status).toBe('pending');
    expectCode(() => ctx.c.auth.requireActive(u), 'PENDING');
  });

  it('a disabled account cannot log in and loses its open sessions', () => {
    const ctx = makeCtx();
    const mario = activeUser(ctx, 'Mario');
    ctx.c.admin.disableUser(mario.userId, 'test');
    expectCode(() => userOf(ctx, mario), 'UNAUTHORIZED');
    const ch = ctx.c.auth.createChallenge('1.1.1.1').challenge;
    expectCode(() => ctx.c.auth.createSession({ userId: mario.userId, challenge: ch, signature: mario.authSignature(ch) }), 'FORBIDDEN');
  });
});

describe('profile', () => {
  it('shows the partner and allows deleting the account, notifying the other person', () => {
    const ctx = makeCtx();
    const { A, B } = linkedCouple(ctx);
    const me = ctx.c.accounts.me(userOf(ctx, A));
    expect(me).toMatchObject({ id: A.userId, name: 'Ana', status: 'active', partner: { id: B.userId, name: 'Beto' } });
    ctx.c.accounts.deleteSelf(userOf(ctx, A));
    expect(ctx.c.users.get(A.userId)).toBeUndefined();
    expect(ctx.c.couples.findByUser(B.userId)).toBeUndefined();
    const evs = ctx.c.events.poll(userOf(ctx, B), 0).events;
    expect(evs.map((e) => e.type)).toContain('couple_unlinked');
  });
});
