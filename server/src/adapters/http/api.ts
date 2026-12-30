// App API: /api/v1
import express, { Request, Response, NextFunction, Router } from 'express';
import type { Container } from '../../container';
import type { Config } from '../../config/env';
import type { User } from '../../domain/model';
import { DomainError } from '../../domain/errors';
import { isId } from '../../domain/ids';
import { limit, requireBinary, requireJson } from './common';
import type { RateLimiter } from './rateLimit';

const MIN = 60_000, HOUR = 3600_000;
type Ip = (req: Request) => string;

const userOf = (res: Response) => res.locals.user as User;

function idParam(name: string) {
  return (req: Request, _res: Response, next: NextFunction) => {
    if (!isId(req.params[name])) return next(new DomainError('BAD_REQUEST'));
    next();
  };
}

function cursor(v: unknown): number {
  if (typeof v === 'number') return v;
  if (typeof v !== 'string' || !/^\d{1,15}$/.test(v)) throw new DomainError('BAD_REQUEST');
  return Number(v);
}

function sendBinary(res: Response, data: Buffer) {
  res.status(200).type('application/octet-stream').set('Content-Disposition', 'attachment').send(data);
}

export function apiRouter(c: Container, config: Config, rl: RateLimiter, ip: Ip): Router {
  const r = Router();
  const json = [requireJson, express.json({ limit: '16kb', strict: true })];
  const byIp = (req: Request) => ip(req);
  const byUser = (_req: Request, res: Response) => userOf(res).id;

  r.get('/health', (_req, res) => { res.json({ ok: true, service: 'ojos', api: 1 }); });

  r.post('/auth/challenge', limit(rl, 'challenge', config.rate.challenges, 10 * MIN, byIp), ...json, (req, res) => {
    res.json(c.auth.createChallenge(ip(req)));
  });

  r.post('/users', limit(rl, 'register', config.rate.registrations, HOUR, byIp), ...json, (req, res) => {
    const b = req.body ?? {};
    res.status(201).json(c.accounts.register({ name: b.name, signPub: b.signPub, dhPub: b.dhPub, challenge: b.challenge, signature: b.signature }));
  });

  r.post('/auth/session', limit(rl, 'session', config.rate.sessions, 10 * MIN, byIp), ...json, (req, res) => {
    const b = req.body ?? {};
    res.json(c.auth.createSession({ userId: b.userId, challenge: b.challenge, signature: b.signature }));
  });

  // --- From here on, a session is required ------------------------------------------------------
  const authed = (req: Request, res: Response, next: NextFunction) => {
    const h = req.get('authorization') ?? '';
    const m = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(h);
    if (!m) return next(new DomainError('UNAUTHORIZED'));
    res.locals.user = c.auth.authenticate(m[1]);
    next();
  };
  const active = (_req: Request, res: Response, next: NextFunction) => { c.auth.requireActive(userOf(res)); next(); };
  r.use(authed, limit(rl, 'api', config.rate.api, 10 * MIN, byUser));

  r.get('/me', (_req, res) => { res.json(c.accounts.me(userOf(res))); });
  r.delete('/me', (_req, res) => { c.accounts.deleteSelf(userOf(res)); res.status(204).end(); });

  r.post('/invites', (_req, res) => { res.status(201).json(c.links.createInvite(userOf(res))); });
  r.post('/invites/:id/accept', idParam('id'), (req, res) => { res.json(c.links.acceptInvite(userOf(res), req.params.id)); });

  r.get('/couple', active, (_req, res) => {
    const v = c.links.getCouple(userOf(res));
    if (!v) throw new DomainError('NOT_FOUND');
    res.json(v);
  });
  r.post('/couple/confirm', ...json, (req, res) => { c.links.confirm(userOf(res), req.body?.tag); res.status(204).end(); });
  r.delete('/couple', (_req, res) => { c.links.unlink(userOf(res)); res.status(204).end(); });

  r.post('/gifts', active, limit(rl, 'gifts', config.rate.gifts, HOUR, byUser), (req, _res, next) => {
    if (!isId(req.get('x-gift-id'))) return next(new DomainError('BAD_REQUEST'));
    next();
  }, requireBinary, express.raw({ type: 'application/octet-stream', limit: config.giftMaxBytes }), async (req, res) => {
    const data = Buffer.isBuffer(req.body) ? req.body : Buffer.alloc(0);
    res.status(201).json(await c.gifts.send(userOf(res), req.get('x-gift-id'), data));
  });
  r.get('/gifts', (_req, res) => { res.json({ gifts: c.gifts.listPending(userOf(res)) }); });
  r.get('/gifts/:id', idParam('id'), async (req, res) => { sendBinary(res, await c.gifts.download(userOf(res), req.params.id)); });
  r.post('/gifts/:id/received', idParam('id'), async (req, res) => {
    await c.gifts.markReceived(userOf(res), req.params.id);
    res.status(204).end();
  });
  r.post('/gifts/:id/result', idParam('id'), ...json, (req, res) => {
    c.gifts.reportResult(userOf(res), req.params.id, req.body?.result);
    res.status(204).end();
  });

  r.get('/events', (req, res) => { res.json(c.events.poll(userOf(res), cursor(req.query.after ?? '0'))); });
  r.post('/events/ack', ...json, (req, res) => { c.events.ack(userOf(res), cursor(req.body?.upTo)); res.status(204).end(); });

  r.get('/releases/latest', active, (_req, res) => { res.json(c.releases.latest()); });
  r.get('/releases/:kind/:code/file', active, async (req, res) => {
    const code = /^\d{1,9}$/.test(String(req.params.code)) ? Number(req.params.code) : -1;
    sendBinary(res, await c.releases.file(String(req.params.kind), code));
  });

  r.use((_req, _res, next) => next(new DomainError('NOT_FOUND')));
  return r;
}
