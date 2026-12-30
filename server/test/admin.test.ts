import { makeCtx, activeUser, userOf, expectCode, currentTotp, ADMIN_PASSWORD, Identity, linkedCouple } from './helpers';

const IP = '203.0.113.7';

describe('administrator login', () => {
  it('asks for password and TOTP code; gives a token and a different CSRF token', () => {
    const ctx = makeCtx();
    const s = ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock), ip: IP });
    expect(s.token).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(s.csrf).toMatch(/^[A-Za-z0-9_-]{43}$/);
    expect(s.csrf).not.toBe(s.token);
    expect(ctx.c.admin.authenticate(s.token).csrf).toBe(s.csrf);
  });

  it('rejects a bad password or code without saying which one failed', () => {
    const ctx = makeCtx();
    expectCode(() => ctx.c.admin.login({ password: 'mala', totp: currentTotp(ctx.clock), ip: IP }), 'UNAUTHORIZED');
    expectCode(() => ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: '000000', ip: IP }), 'UNAUTHORIZED');
  });

  it('a TOTP code cannot be reused', () => {
    const ctx = makeCtx();
    const code = currentTotp(ctx.clock);
    ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: code, ip: IP });
    expectCode(() => ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: code, ip: IP }), 'UNAUTHORIZED');
  });

  it('locks an IP out for 15 minutes after 5 failures, even if it then gets it right', () => {
    const ctx = makeCtx();
    for (let i = 0; i < 5; i++) expectCode(() => ctx.c.admin.login({ password: 'x', totp: '000000', ip: IP }), 'UNAUTHORIZED');
    expectCode(() => ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock), ip: IP }), 'RATE_LIMITED');
    ctx.clock.advance(15 * 60_000 + 1);
    expect(ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock), ip: IP }).token).toBeTruthy();
  });

  it('locks all logins if there are many failures from different IPs', () => {
    const ctx = makeCtx();
    for (let i = 0; i < 20; i++) expectCode(() => ctx.c.admin.login({ password: 'x', totp: '000000', ip: `198.51.100.${i}` }), 'UNAUTHORIZED');
    expectCode(() => ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock), ip: IP }), 'RATE_LIMITED');
  });

  it('the session expires after 30 minutes idle and after 8 hours in any case', () => {
    const ctx = makeCtx();
    const s = ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock), ip: IP });
    ctx.clock.advance(31 * 60_000);
    expectCode(() => ctx.c.admin.authenticate(s.token), 'UNAUTHORIZED');
    ctx.clock.advance(60_000);
    const s2 = ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock), ip: IP });
    for (let i = 0; i < 16; i++) { ctx.clock.advance(29 * 60_000); ctx.c.admin.authenticate(s2.token); }
    ctx.clock.advance(29 * 60_000);   // 8 h 13 min since login
    expectCode(() => ctx.c.admin.authenticate(s2.token), 'UNAUTHORIZED');
  });

  it('logout and revoking open sessions', () => {
    const ctx = makeCtx();
    const s = ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock), ip: IP });
    ctx.clock.advance(30_000);
    const s2 = ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock), ip: '198.51.100.1' });
    const list = ctx.c.admin.listAdminSessions();
    expect(list.length).toBe(2);
    expect(JSON.stringify(list)).not.toContain(s.token);
    const other = list.find((x) => x.ip === '198.51.100.1')!;
    ctx.c.admin.revokeAdminSession(other.id, 'admin');
    expectCode(() => ctx.c.admin.authenticate(s2.token), 'UNAUTHORIZED');
    ctx.c.admin.logout(s.token);
    expectCode(() => ctx.c.admin.authenticate(s.token), 'UNAUTHORIZED');
  });

  it('without a configured password or TOTP the panel refuses all logins', () => {
    const ctx = makeCtx({ ADMIN_TOTP_SECRET: '' });
    expectCode(() => ctx.c.admin.login({ password: ADMIN_PASSWORD, totp: '123456', ip: IP }), 'FORBIDDEN');
  });
});

describe('account management', () => {
  it('lists people with their public keys and status, without tokens', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    const list = ctx.c.admin.listUsers();
    expect(list[0]).toMatchObject({ id: A.userId, name: 'Ana', status: 'active', signPub: A.signPub, dhPub: A.dhPub, sessions: 1 });
    expect(list[0]!.fingerprint).toMatch(/^[0-9A-F]{4}( [0-9A-F]{4}){7}$/);
    expect(JSON.stringify(list)).not.toContain(A.token);
  });

  it('approving notifies the person; rejecting deletes the request', () => {
    const ctx = makeCtx();
    const id = new Identity('Pepa');
    const ch = ctx.c.auth.createChallenge(IP).challenge;
    const r = ctx.c.accounts.register({ name: 'Pepa', signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: id.registerSignature(ch) });
    ctx.c.admin.rejectUser(r.userId, 'admin');
    expect(ctx.c.users.get(r.userId)).toBeUndefined();
    expectCode(() => ctx.c.admin.rejectUser(r.userId, 'admin'), 'NOT_FOUND');
    const B = activeUser(ctx, 'Beto');
    expect(ctx.c.events.poll(userOf(ctx, B), 0).events.map((e) => e.type)).toContain('account_approved');
  });

  it('only pending requests can be rejected, not active accounts', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    expectCode(() => ctx.c.admin.rejectUser(A.userId, 'admin'), 'CONFLICT');
  });

  it('recovering an account: new keys, sessions closed and the couple must link again', () => {
    const ctx = makeCtx();
    const { A, B } = linkedCouple(ctx);
    const nuevo = new Identity('Ana');
    let ch = ctx.c.auth.createChallenge(IP).challenge;
    const req = ctx.c.accounts.register({ name: 'ana', signPub: nuevo.signPub, dhPub: nuevo.dhPub, challenge: ch, signature: nuevo.registerSignature(ch, 'ana') });
    expect(ctx.c.admin.listUsers().find((u) => u.id === req.userId)).toMatchObject({ status: 'pending', recoveryOf: { id: A.userId, name: 'Ana' } });
    ctx.c.admin.approveUser(req.userId, 'admin');
    expect(ctx.c.users.get(req.userId)).toBeUndefined();
    const ana = ctx.c.users.get(A.userId)!;
    expect(ana.signPub).toBe(nuevo.signPub);
    expect(ana.dhPub).toBe(nuevo.dhPub);
    expectCode(() => userOf(ctx, A), 'UNAUTHORIZED');
    // the new phone logs in with its key as Ana
    nuevo.userId = A.userId;
    ch = ctx.c.auth.createChallenge(IP).challenge;
    expect(ctx.c.auth.createSession({ userId: A.userId, challenge: ch, signature: nuevo.authSignature(ch) }).status).toBe('active');
    // also with the request id, the only one the new phone knows
    ch = ctx.c.auth.createChallenge(IP).challenge;
    expect(ctx.c.auth.createSession({ userId: req.userId, challenge: ch, signature: nuevo.authSignature(ch, req.userId) }).userId).toBe(A.userId);
    // the old phone no longer can
    ch = ctx.c.auth.createChallenge(IP).challenge;
    expectCode(() => ctx.c.auth.createSession({ userId: A.userId, challenge: ch, signature: A.authSignature(ch) }), 'UNAUTHORIZED');
    expect(ctx.c.couples.findByUser(B.userId)).toBeUndefined();
    const ev = ctx.c.events.poll(userOf(ctx, B), 0).events.find((e) => e.type === 'couple_unlinked');
    expect(ev?.data).toEqual({ reason: 'recovery', coupleId: expect.any(String) });
  });

  it('desactivar, reactivar, cerrar sesiones y borrar', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    ctx.c.admin.revokeUserSessions(A.userId, 'admin');
    expectCode(() => userOf(ctx, A), 'UNAUTHORIZED');
    ctx.c.admin.disableUser(A.userId, 'admin');
    expect(ctx.c.users.get(A.userId)?.status).toBe('disabled');
    ctx.c.admin.enableUser(A.userId, 'admin');
    expect(ctx.c.users.get(A.userId)?.status).toBe('active');
    ctx.c.admin.deleteUser(A.userId, 'admin');
    expect(ctx.c.users.get(A.userId)).toBeUndefined();
  });

  it('unlinking a couple from the panel', () => {
    const ctx = makeCtx();
    const { coupleId, A } = linkedCouple(ctx);
    expect(ctx.c.admin.listCouples()).toEqual([expect.objectContaining({ id: coupleId, active: true })]);
    ctx.c.admin.unlinkCouple(coupleId, 'admin');
    expect(ctx.c.links.getCouple(userOf(ctx, A))).toBeNull();
  });

  it('everything ends up in the audit log', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    ctx.c.admin.disableUser(A.userId, 'admin');
    const log = ctx.c.admin.audit(50);
    expect(log.map((e) => e.action)).toEqual(expect.arrayContaining(['user.register', 'user.approve', 'user.disable']));
    expect(log[0]!.at).toBeGreaterThan(0);
  });
});
