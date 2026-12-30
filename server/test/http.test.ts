import request from 'supertest';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { createHttpApp } from '../src/adapters/http/app';
import { makeCtx, Identity, ADMIN_PASSWORD, currentTotp, VECTORS, Ctx, newId } from './helpers';

function app(ctx: Ctx) { return createHttpApp(ctx.c, ctx.config, () => undefined); }
type Agent = ReturnType<typeof request>;

async function register(ctx: Ctx, a: Agent, name: string) {
  const id = new Identity(name);
  let ch = (await a.post('/api/v1/auth/challenge').expect(200)).body.challenge;
  const r = await a.post('/api/v1/users').send({ name, signPub: id.signPub, dhPub: id.dhPub, challenge: ch, signature: id.registerSignature(ch) }).expect(201);
  id.userId = r.body.userId;
  ch = (await a.post('/api/v1/auth/challenge').expect(200)).body.challenge;
  id.token = (await a.post('/api/v1/auth/session').send({ userId: id.userId, challenge: ch, signature: id.authSignature(ch) }).expect(200)).body.token;
  return id;
}

async function adminLogin(ctx: Ctx, a: Agent) {
  const r = await a.post('/admin/api/login').set('Origin', 'https://cdn.stealthdebug.org').send({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock) }).expect(200);
  const cookie = (r.headers['set-cookie'] as unknown as string[])[0]!.split(';')[0]!;
  return { cookie, csrf: r.body.csrf as string };
}

describe('public API', () => {
  it('health says it is the Ojos server (the app uses it to know whether it exists)', async () => {
    const ctx = makeCtx();
    const r = await request(app(ctx)).get('/api/v1/health').expect(200);
    expect(r.body).toEqual({ ok: true, service: 'ojos', api: 1 });
  });

  it('sets security headers and does not reveal the technology', async () => {
    const ctx = makeCtx();
    const r = await request(app(ctx)).get('/api/v1/health');
    expect(r.headers['x-powered-by']).toBeUndefined();
    expect(r.headers['x-content-type-options']).toBe('nosniff');
    expect(r.headers['referrer-policy']).toBe('no-referrer');
    expect(r.headers['x-frame-options']).toBe('DENY');
    expect(r.headers['cache-control']).toBe('no-store');
    expect(r.headers['content-security-policy']).toContain("default-src 'none'");
    expect(r.headers['cross-origin-resource-policy']).toBe('same-origin');
  });

  it('unknown routes: JSON 404 without details; in the API, without a session you cannot tell whether they exist', async () => {
    const ctx = makeCtx();
    expect((await request(app(ctx)).get('/nada').expect(404)).body).toEqual({ error: 'NOT_FOUND' });
    expect((await request(app(ctx)).get('/api/v1/nada').expect(401)).body).toEqual({ error: 'UNAUTHORIZED' });
  });

  it('malformed JSON: 400 without a stack trace', async () => {
    const ctx = makeCtx();
    const r = await request(app(ctx)).post('/api/v1/users').set('Content-Type', 'application/json').send('{"name":').expect(400);
    expect(JSON.stringify(r.body)).not.toMatch(/at |\.ts|node_modules/);
  });

  it('JSON routes only accept JSON and limit the size', async () => {
    const ctx = makeCtx();
    await request(app(ctx)).post('/api/v1/users').set('Content-Type', 'text/plain').send('hola').expect(415);
    await request(app(ctx)).post('/api/v1/users').send({ name: 'x'.repeat(20000) }).expect(413);
  });

  it('registration, session and profile of a pending account', async () => {
    const ctx = makeCtx();
    const a = request(app(ctx));
    const id = await register(ctx, a, 'Mario');
    const me = await a.get('/api/v1/me').set('Authorization', `Bearer ${id.token}`).expect(200);
    expect(me.body).toMatchObject({ id: id.userId, name: 'Mario', status: 'pending' });
    const r = await a.post('/api/v1/invites').set('Authorization', `Bearer ${id.token}`).expect(403);
    expect(r.body).toEqual({ error: 'PENDING' });
  });

  it('without a token or with a bad one: 401', async () => {
    const ctx = makeCtx();
    await request(app(ctx)).get('/api/v1/me').expect(401);
    await request(app(ctx)).get('/api/v1/me').set('Authorization', 'Bearer ' + 'x'.repeat(43)).expect(401);
    await request(app(ctx)).get('/api/v1/me').set('Authorization', 'Basic abc').expect(401);
  });

  it('limits challenges per IP', async () => {
    const ctx = makeCtx({ RATE_CHALLENGES: '3' });
    const a = request(app(ctx));
    for (let i = 0; i < 3; i++) await a.post('/api/v1/auth/challenge').set('X-Real-IP', '203.0.113.9').expect(200);
    const r = await a.post('/api/v1/auth/challenge').set('X-Real-IP', '203.0.113.9').expect(429);
    expect(r.headers['retry-after']).toBeDefined();
    await a.post('/api/v1/auth/challenge').set('X-Real-IP', '203.0.113.10').expect(200);
  });

  it('couple, binary gift round trip, notices and result', async () => {
    const ctx = makeCtx();
    const a = request(app(ctx));
    const A = await register(ctx, a, 'Ana'), B = await register(ctx, a, 'Beto');
    ctx.c.admin.approveUser(A.userId, 't'); ctx.c.admin.approveUser(B.userId, 't');
    const auth = (x: Identity) => ({ Authorization: `Bearer ${x.token}` });
    const inv = (await a.post('/api/v1/invites').set(auth(A)).expect(201)).body;
    const acc = (await a.post(`/api/v1/invites/${inv.inviteId}/accept`).set(auth(B)).expect(200)).body;
    expect(acc.partner.dhPub).toBe(A.dhPub);
    await a.post('/api/v1/couple/confirm').set(auth(A)).send({ tag: 'a'.repeat(43) }).expect(204);
    await a.post('/api/v1/couple/confirm').set(auth(B)).send({ tag: 'b'.repeat(43) }).expect(204);
    expect((await a.get('/api/v1/couple').set(auth(A)).expect(200)).body).toMatchObject({ active: true, partnerTag: 'b'.repeat(43) });

    const giftId = newId();
    const blob = Buffer.from([0, 1, 2, 250, 255]);
    await a.post('/api/v1/gifts').set(auth(A)).set('X-Gift-Id', giftId).set('Content-Type', 'application/octet-stream').send(blob).expect(201);
    const evs = (await a.get('/api/v1/events?after=0').set(auth(B)).expect(200)).body;
    expect(evs.events.some((e: { type: string }) => e.type === 'gift_received')).toBe(true);
    const dl = await a.get(`/api/v1/gifts/${giftId}`).set(auth(B)).buffer(true).parse((res, cb) => {
      const chunks: Buffer[] = []; res.on('data', (c: Buffer) => chunks.push(c)); res.on('end', () => cb(null, Buffer.concat(chunks)));
    }).expect(200);
    expect(dl.headers['content-type']).toBe('application/octet-stream');
    expect(dl.body).toEqual(blob);
    await a.post(`/api/v1/gifts/${giftId}/received`).set(auth(B)).expect(204);
    await a.post(`/api/v1/gifts/${giftId}/result`).set(auth(B)).send({ result: 'no_space' }).expect(204);
    const evA = (await a.get('/api/v1/events?after=0').set(auth(A)).expect(200)).body.events;
    expect(evA.find((e: { type: string }) => e.type === 'gift_result').data).toEqual({ giftId, result: 'no_space' });
    await a.post('/api/v1/events/ack').set(auth(A)).send({ upTo: (await a.get('/api/v1/events?after=0').set(auth(A))).body.last }).expect(204);
  });

  it('identifiers with odd characters in the path: 400', async () => {
    const ctx = makeCtx();
    const a = request(app(ctx));
    const A = await register(ctx, a, 'Ana');
    ctx.c.admin.approveUser(A.userId, 't');
    await a.get('/api/v1/gifts/..%2F..%2Fetc').set('Authorization', `Bearer ${A.token}`).expect(400);
    await a.post('/api/v1/gifts').set('Authorization', `Bearer ${A.token}`).set('X-Gift-Id', '../x').set('Content-Type', 'application/octet-stream').send(Buffer.from('a')).expect(400);
  });

  it('an oversized gift is cut off during upload', async () => {
    const ctx = makeCtx({ GIFT_MAX_BYTES: '100' });
    const a = request(app(ctx));
    const A = await register(ctx, a, 'Ana');
    ctx.c.admin.approveUser(A.userId, 't');
    await a.post('/api/v1/gifts').set('Authorization', `Bearer ${A.token}`).set('X-Gift-Id', newId()).set('Content-Type', 'application/octet-stream').send(Buffer.alloc(200)).expect(413);
  });

  it('only trusts X-Real-IP when TRUST_PROXY is on', async () => {
    const ctx = makeCtx({ RATE_CHALLENGES: '1', TRUST_PROXY: 'false' });
    const a = request(app(ctx));
    await a.post('/api/v1/auth/challenge').set('X-Real-IP', '203.0.113.1').expect(200);
    await a.post('/api/v1/auth/challenge').set('X-Real-IP', '203.0.113.2').expect(429);
  });
});

describe('pairing link page and App Links', () => {
  it('serves the page without cache, without referrer and with a strict CSP', async () => {
    const ctx = makeCtx();
    const r = await request(app(ctx)).get(`/link/${newId()}`).expect(200);
    expect(r.headers['content-type']).toContain('text/html');
    expect(r.headers['cache-control']).toBe('no-store');
    expect(r.headers['content-security-policy']).toContain("script-src 'self'");
    expect(r.headers['content-security-policy']).not.toContain('unsafe-inline');
    expect(r.text).toContain('link.js');
    await request(app(ctx)).get('/link/no-valido').expect(404);
  });

  it('assetlinks.json with the app certificate fingerprint', async () => {
    const ctx = makeCtx({ ANDROID_CERT_SHA256: 'AA:BB:CC' });
    const r = await request(app(ctx)).get('/.well-known/assetlinks.json').expect(200);
    expect(r.body[0].target).toEqual({ namespace: 'android_app', package_name: 'io.github.mariogarcia79.oledlink', sha256_cert_fingerprints: ['AA:BB:CC'] });
  });
});

describe('admin panel over HTTP', () => {
  it('the panel page has a CSP without inline scripts', async () => {
    const ctx = makeCtx();
    const r = await request(app(ctx)).get('/admin/').expect(200);
    expect(r.headers['content-security-policy']).toContain("script-src 'self'");
    expect(r.headers['content-security-policy']).toContain("frame-ancestors 'none'");
    expect(r.text).toContain('admin.js');
  });

  it('the cookie is __Host-, Secure, HttpOnly and SameSite=Strict', async () => {
    const ctx = makeCtx();
    const r = await request(app(ctx)).post('/admin/api/login').send({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock) }).expect(200);
    const c = (r.headers['set-cookie'] as unknown as string[])[0]!;
    expect(c).toMatch(/^__Host-ojos_admin=/);
    for (const f of ['Secure', 'HttpOnly', 'SameSite=Strict', 'Path=/']) expect(c).toContain(f);
    expect(c).not.toContain('Domain=');
  });

  it('without cookie: 401; with cookie but no CSRF on a change: 403', async () => {
    const ctx = makeCtx();
    const a = request(app(ctx));
    await a.get('/admin/api/users').expect(401);
    const { cookie, csrf } = await adminLogin(ctx, a as never);
    await a.get('/admin/api/users').set('Cookie', cookie).expect(200);
    await a.post('/admin/api/users/AAAAAAAAAAAAAAAAAAAAAA/approve').set('Cookie', cookie).expect(403);
    await a.post('/admin/api/users/AAAAAAAAAAAAAAAAAAAAAA/approve').set('Cookie', cookie).set('X-CSRF-Token', 'x'.repeat(43)).expect(403);
    await a.post('/admin/api/users/AAAAAAAAAAAAAAAAAAAAAA/approve').set('Cookie', cookie).set('X-CSRF-Token', csrf).expect(404);
  });

  it('rejects requests from another origin', async () => {
    const ctx = makeCtx();
    const a = request(app(ctx));
    const { cookie, csrf } = await adminLogin(ctx, a as never);
    await a.post('/admin/api/logout').set('Cookie', cookie).set('X-CSRF-Token', csrf).set('Origin', 'https://malo.example').expect(403);
  });

  it('with an IP list, the panel does not exist for anyone else', async () => {
    const ctx = makeCtx({ ADMIN_ALLOWED_IPS: '198.51.100.5' });
    const a = request(app(ctx));
    await a.get('/admin/').set('X-Real-IP', '203.0.113.1').expect(404);
    await a.post('/admin/api/login').set('X-Real-IP', '203.0.113.1').send({ password: ADMIN_PASSWORD, totp: currentTotp(ctx.clock) }).expect(404);
    await a.get('/admin/').set('X-Real-IP', '198.51.100.5').expect(200);
  });

  it('uploading a signed release that the app can see and download', async () => {
    const ctx = makeCtx();
    const a = request(app(ctx));
    const { cookie, csrf } = await adminLogin(ctx, a as never);
    const rel = readFileSync(join(VECTORS, 'release', 'test-firmware.zip.release.json'), 'utf8');
    const data = readFileSync(join(VECTORS, 'release', 'test-firmware.zip'));
    await a.put('/admin/api/releases').set('Cookie', cookie).set('X-CSRF-Token', csrf)
      .set('X-Release', Buffer.from(rel).toString('base64')).set('Content-Type', 'application/octet-stream').send(data).expect(201);
    const U = await register(ctx, a, 'Ana');
    ctx.c.admin.approveUser(U.userId, 't');
    const latest = (await a.get('/api/v1/releases/latest').set('Authorization', `Bearer ${U.token}`).expect(200)).body;
    expect(latest.firmware).toEqual(JSON.parse(rel));
    const f = await a.get('/api/v1/releases/firmware/20009/file').set('Authorization', `Bearer ${U.token}`).buffer(true).parse((res, cb) => {
      const chunks: Buffer[] = []; res.on('data', (c: Buffer) => chunks.push(c)); res.on('end', () => cb(null, Buffer.concat(chunks)));
    }).expect(200);
    expect(f.body).toEqual(data);
    await a.get('/api/v1/releases/latest').expect(401);
  });

  it('panel error responses leak nothing', async () => {
    const ctx = makeCtx();
    const r = await request(app(ctx)).post('/admin/api/login').send({ password: 'x', totp: '1' }).expect(401);
    expect(r.body).toEqual({ error: 'UNAUTHORIZED' });
  });
});
