// Admin panel: /admin (page) and /admin/api (JSON). __Host- cookie + CSRF token + origin check.
import express, { NextFunction, Request, Response, Router } from 'express';
import { join } from 'node:path';
import { timingSafeEqual } from 'node:crypto';
import type { Container } from '../../container';
import type { Config } from '../../config/env';
import type { AdminSession } from '../../domain/model';
import { DomainError } from '../../domain/errors';
import { HTML_CSP, parseCookies, requireBinary, requireJson } from './common';

const COOKIE = '__Host-ojos_admin';
const SAFE = new Set(['GET', 'HEAD']);

const eq = (a: string, b: string) => {
  const x = Buffer.from(a), y = Buffer.from(b);
  return x.length === y.length && timingSafeEqual(x, y);
};

export function adminRouter(c: Container, config: Config, ip: (req: Request) => string, publicDir: string): Router {
  const r = Router();
  const origin = `https://${config.publicHost}`;

  // With an IP list, the panel does not exist for anyone else
  r.use((req, _res, next) => {
    if (config.adminAllowedIps.length && !config.adminAllowedIps.includes(ip(req))) return next(new DomainError('NOT_FOUND'));
    next();
  });

  const page = (_req: Request, res: Response) => {
    res.set('Content-Security-Policy', HTML_CSP).sendFile(join(publicDir, 'admin', 'index.html'));
  };
  r.get('/', (req, res) => {
    if (!(req.originalUrl.split('?')[0] ?? '').endsWith('/')) return res.redirect(301, '/admin/');
    page(req, res);
  });
  r.use('/assets', express.static(join(publicDir, 'admin', 'assets'), { dotfiles: 'deny', index: false, fallthrough: false }));

  const api = Router();
  // Origin and Sec-Fetch-Site: set by the browser, a foreign site cannot forge them
  api.use((req, _res, next) => {
    const o = req.get('origin');
    const site = req.get('sec-fetch-site');
    if ((o && o !== origin) || (site && site !== 'same-origin' && site !== 'none')) return next(new DomainError('FORBIDDEN'));
    next();
  });
  const json = [requireJson, express.json({ limit: '4kb', strict: true })];

  api.post('/login', ...json, (req, res) => {
    const s = c.admin.login({ password: req.body?.password, totp: req.body?.totp, ip: ip(req) });
    res.cookie(COOKIE, s.token, { httpOnly: true, secure: true, sameSite: 'strict', path: '/', maxAge: 8 * 3600_000 });
    res.json({ csrf: s.csrf, expiresAt: s.expiresAt });
  });

  const session = (res: Response) => res.locals.admin as AdminSession;
  api.use((req, res, next) => {
    const token = parseCookies(req.get('cookie'))[COOKIE];
    res.locals.admin = c.admin.authenticate(token);
    res.locals.token = token;
    if (!SAFE.has(req.method)) {
      const csrf = req.get('x-csrf-token') ?? '';
      if (!eq(csrf, session(res).csrf)) return next(new DomainError('FORBIDDEN'));
    }
    next();
  });

  api.get('/session', (_req, res) => { res.json({ csrf: session(res).csrf, expiresAt: session(res).expiresAt }); });
  api.post('/logout', (_req, res) => {
    c.admin.logout(res.locals.token as string);
    res.clearCookie(COOKIE, { httpOnly: true, secure: true, sameSite: 'strict', path: '/' }).status(204).end();
  });
  api.get('/stats', async (_req, res) => { res.json(await c.admin.stats()); });

  api.get('/users', (_req, res) => { res.json({ users: c.admin.listUsers() }); });
  // Signed test gift (built and signed in the browser: see public/admin/assets/giftmaker.js)
  api.post('/users/:id/gifts', requireBinary, express.raw({ type: 'application/octet-stream', limit: config.giftMaxBytes }), async (req, res) => {
    const body = Buffer.isBuffer(req.body) ? req.body : Buffer.alloc(0);
    res.status(201).json(await c.gifts.sendAdminGift(req.params.id, req.get('x-gift-id'), body, 'admin'));
  });
  const actions: Record<string, (id: string) => void> = {
    approve: (id) => c.admin.approveUser(id, 'admin'),
    reject: (id) => c.admin.rejectUser(id, 'admin'),
    disable: (id) => c.admin.disableUser(id, 'admin'),
    enable: (id) => c.admin.enableUser(id, 'admin'),
    'revoke-sessions': (id) => c.admin.revokeUserSessions(id, 'admin'),
  };
  api.post('/users/:id/:action', (req, res) => {
    const fn = actions[req.params.action ?? ''];
    if (!fn) throw new DomainError('NOT_FOUND');
    fn(req.params.id ?? '');
    res.status(204).end();
  });
  api.delete('/users/:id', (req, res) => { c.admin.deleteUser(req.params.id, 'admin'); res.status(204).end(); });

  api.get('/couples', (_req, res) => { res.json({ couples: c.admin.listCouples() }); });
  api.delete('/couples/:id', (req, res) => { c.admin.unlinkCouple(req.params.id, 'admin'); res.status(204).end(); });

  api.get('/releases', (_req, res) => { res.json({ releases: c.releases.list() }); });
  api.put('/releases', (req: Request, _res: Response, next: NextFunction) => {
    const h = req.get('x-release');
    if (!h || h.length > 8192 || !/^[A-Za-z0-9+/=]+$/.test(h)) return next(new DomainError('BAD_REQUEST'));
    next();
  }, requireBinary, express.raw({ type: 'application/octet-stream', limit: config.releaseMaxBytes }), async (req, res) => {
    const rel = Buffer.from(req.get('x-release')!, 'base64').toString('utf8');
    res.status(201).json(await c.releases.publish(rel, Buffer.isBuffer(req.body) ? req.body : Buffer.alloc(0), 'admin'));
  });
  api.delete('/releases/:kind/:code', async (req, res) => {
    const code = /^\d{1,9}$/.test(String(req.params.code)) ? Number(req.params.code) : -1;
    await c.releases.remove(String(req.params.kind), code, 'admin');
    res.status(204).end();
  });

  api.get('/sessions', (_req, res) => { res.json({ sessions: c.admin.listAdminSessions(), current: session(res).id }); });
  api.delete('/sessions/:id', (req, res) => { c.admin.revokeAdminSession(req.params.id, 'admin'); res.status(204).end(); });

  api.get('/audit', (req, res) => {
    const n = /^\d{1,3}$/.test(String(req.query.limit ?? '')) ? Number(req.query.limit) : 200;
    res.json({ entries: c.admin.audit(n) });
  });

  api.use((_req, _res, next) => next(new DomainError('NOT_FOUND')));
  r.use('/api', api);
  return r;
}
