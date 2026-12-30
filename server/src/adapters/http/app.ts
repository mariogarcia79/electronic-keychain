import express from 'express';
import { join } from 'node:path';
import type { Container } from '../../container';
import type { Config } from '../../config/env';
import { DomainError } from '../../domain/errors';
import { isId } from '../../domain/ids';
import { clientIp, errorHandler, HTML_CSP, securityHeaders } from './common';
import { RateLimiter } from './rateLimit';
import { apiRouter } from './api';
import { adminRouter } from './admin';

export const PUBLIC_DIR = join(__dirname, '..', '..', '..', 'public');

export function createHttpApp(c: Container, config: Config, log: (m: string) => void = (m) => console.error(m),
  access: (m: string) => void = () => undefined) {
  const app = express();
  app.disable('x-powered-by');
  app.set('etag', false);
  app.set('query parser', 'simple');
  const ip = clientIp(config);
  const rl = new RateLimiter(() => Date.now());

  app.use(securityHeaders);
  // Access log without query strings, headers or bodies (never tokens)
  app.use((req, res, next) => {
    const t0 = process.hrtime.bigint();
    res.on('finish', () => {
      const ms = Number(process.hrtime.bigint() - t0) / 1e6;
      access(`${ip(req)} ${req.method} ${req.originalUrl.split('?')[0]} ${res.statusCode} ${ms.toFixed(1)}ms`);
    });
    next();
  });

  app.use('/api/v1', apiRouter(c, config, rl, ip));
  app.use('/admin', adminRouter(c, config, ip, PUBLIC_DIR));

  // Page opened when tapping a pairing link if the app does not catch it. What follows # never reaches us.
  app.get('/link/:id', (req, res, next) => {
    if (!isId(req.params.id)) return next(new DomainError('NOT_FOUND'));
    res.set('Content-Security-Policy', HTML_CSP).sendFile(join(PUBLIC_DIR, 'link', 'index.html'));
  });
  app.use('/static', express.static(join(PUBLIC_DIR, 'static'), { dotfiles: 'deny', index: false, fallthrough: false }));

  // App Links: Android opens pairing links directly in the app
  app.get('/.well-known/assetlinks.json', (_req, res) => {
    res.set('Cache-Control', 'public, max-age=3600').json([{
      relation: ['delegate_permission/common.handle_all_urls'],
      target: { namespace: 'android_app', package_name: config.androidPackage, sha256_cert_fingerprints: config.androidCertSha256 },
    }]);
  });

  app.use((_req, _res, next) => next(new DomainError('NOT_FOUND')));
  app.use(errorHandler(log));
  return app;
}
