import type { NextFunction, Request, Response } from 'express';
import { isIP } from 'node:net';
import { DomainError, ErrorCode } from '../../domain/errors';
import type { Config } from '../../config/env';
import type { RateLimiter } from './rateLimit';

export const STATUS: Record<ErrorCode, number> = {
  BAD_REQUEST: 400, UNAUTHORIZED: 401, FORBIDDEN: 403, PENDING: 403, NOT_FOUND: 404, CONFLICT: 409,
  TOO_LARGE: 413, UNSUPPORTED_MEDIA: 415, RATE_LIMITED: 429, QUOTA: 507,
};

export const HTML_CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; " +
  "frame-ancestors 'none'; base-uri 'none'; form-action 'self'";
const API_CSP = "default-src 'none'; frame-ancestors 'none'; base-uri 'none'";

const LOOPBACK = new Set(['127.0.0.1', '::1', '::ffff:127.0.0.1']);

// Client IP: X-Real-IP (set by nginx) is only trusted with TRUST_PROXY and a connection from this machine
export function clientIp(config: Config) {
  return (req: Request): string => {
    const sock = req.socket.remoteAddress ?? '';
    const real = req.get('x-real-ip');
    if (config.trustProxy && LOOPBACK.has(sock) && real && isIP(real)) return real;
    return sock;
  };
}

export function securityHeaders(_req: Request, res: Response, next: NextFunction) {
  res.set({
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
    'X-Frame-Options': 'DENY',
    'Cross-Origin-Resource-Policy': 'same-origin',
    'Cross-Origin-Opener-Policy': 'same-origin',
    'Permissions-Policy': 'camera=(), microphone=(), geolocation=(), payment=(), usb=(), interest-cohort=()',
    'Content-Security-Policy': API_CSP,
    'Cache-Control': 'no-store',
  });
  next();
}

export function limit(rl: RateLimiter, name: string, max: number, windowMs: number, key: (req: Request, res: Response) => string) {
  return (req: Request, res: Response, next: NextFunction) => {
    const wait = rl.hit(`${name}:${key(req, res)}`, max, windowMs);
    if (wait) return next(new DomainError('RATE_LIMITED', 'limit', wait));
    next();
  };
}

// JSON routes only accept application/json (when they have a body)
export function requireJson(req: Request, _res: Response, next: NextFunction) {
  const hasBody = (req.headers['content-length'] && req.headers['content-length'] !== '0') || req.headers['transfer-encoding'];
  if (hasBody && !req.is('application/json')) return next(new DomainError('UNSUPPORTED_MEDIA'));
  next();
}

export function requireBinary(req: Request, _res: Response, next: NextFunction) {
  if (!req.is('application/octet-stream')) return next(new DomainError('UNSUPPORTED_MEDIA'));
  next();
}

export function errorHandler(log: (msg: string) => void) {
  return (err: unknown, req: Request, res: Response, _next: NextFunction) => {
    if (err instanceof DomainError) {
      if (err.retryAfterS) res.set('Retry-After', String(err.retryAfterS));
      return res.status(STATUS[err.code]).json({ error: err.code });
    }
    const e = err as { status?: number; type?: string };
    if (e && e.type === 'entity.too.large') return res.status(413).json({ error: 'TOO_LARGE' });
    if (e && e.status === 404) return res.status(404).json({ error: 'NOT_FOUND' });
    if (e && typeof e.status === 'number' && e.status >= 400 && e.status < 500) return res.status(e.status).json({ error: 'BAD_REQUEST' });
    log(`error interno en ${req.method} ${req.path}: ${(err as Error)?.stack ?? err}`);
    return res.status(500).json({ error: 'INTERNAL' });
  };
}

export function parseCookies(header: string | undefined): Record<string, string> {
  const out: Record<string, string> = {};
  for (const part of (header ?? '').split(';')) {
    const i = part.indexOf('=');
    if (i > 0) out[part.slice(0, i).trim()] = part.slice(i + 1).trim();
  }
  return out;
}
