import { fail } from '../domain/errors';
import { isId, TOKEN_RE } from '../domain/ids';
import type { AdminSession } from '../domain/model';
import type { Deps } from './deps';
import { dissolveCouple, partnerOf, purgeUser } from './couples';

const WINDOW_MS = 15 * 60_000;
const MAX_FAILS_PER_IP = 5;
const MAX_FAILS_GLOBAL = 20;
const IDLE_MS = 30 * 60_000;
const ABSOLUTE_MS = 8 * 3600_000;
const ALIAS_MS = 30 * 24 * 3600_000;

// A single administrator: password (scrypt) + TOTP (Aegis). Sessions only in memory.
export class AdminService {
  private failures = new Map<string, number[]>();
  private globalFailures: number[] = [];

  constructor(private readonly d: Deps) {}

  private recent(list: number[], now: number) { return list.filter((t) => t > now - WINDOW_MS); }

  login(input: { password: unknown; totp: unknown; ip: string }): { token: string; csrf: string; expiresAt: number } {
    const { config, clock } = this.d;
    if (!config.adminPasswordHash || !config.adminTotpSecret) return fail('FORBIDDEN', 'admin panel not configured');
    const now = clock.now();
    const ipFails = this.recent(this.failures.get(input.ip) ?? [], now);
    this.globalFailures = this.recent(this.globalFailures, now);
    if (ipFails.length >= MAX_FAILS_PER_IP) return fail('RATE_LIMITED', 'demasiados intentos', Math.ceil((ipFails[0]! + WINDOW_MS - now) / 1000));
    if (this.globalFailures.length >= MAX_FAILS_GLOBAL) return fail('RATE_LIMITED', 'demasiados intentos', Math.ceil((this.globalFailures[0]! + WINDOW_MS - now) / 1000));

    const password = typeof input.password === 'string' && input.password.length <= 256 ? input.password : '';
    const passOk = this.d.passwords.verify(password, config.adminPasswordHash);   // always computed
    const counter = typeof input.totp === 'string' ? this.d.totp.verify(config.adminTotpSecret, input.totp, now) : null;
    const last = this.d.kv.get<number>('totp.lastCounter') ?? -1;
    if (!passOk || counter === null || counter <= last) {
      ipFails.push(now);
      this.failures.set(input.ip, ipFails);
      this.globalFailures.push(now);
      this.d.audit.append({ at: now, actor: 'anon', action: 'admin.login_failed', detail: input.ip });
      return fail('UNAUTHORIZED');
    }
    this.d.kv.set('totp.lastCounter', counter);
    this.failures.delete(input.ip);
    const token = this.d.random.token();
    const s: AdminSession = {
      id: this.d.random.id(), hash: this.d.hasher.sha256(token), csrf: this.d.random.token(), ip: input.ip,
      createdAt: now, lastUsedAt: now, expiresAt: now + ABSOLUTE_MS,
    };
    this.d.adminSessions.save(s);
    this.d.audit.append({ at: now, actor: 'admin', action: 'admin.login', detail: input.ip });
    return { token, csrf: s.csrf, expiresAt: s.expiresAt };
  }

  authenticate(token: unknown): AdminSession {
    if (typeof token !== 'string' || !TOKEN_RE.test(token)) return fail('UNAUTHORIZED');
    const s = this.d.adminSessions.getByHash(this.d.hasher.sha256(token));
    const now = this.d.clock.now();
    if (!s) return fail('UNAUTHORIZED');
    if (now >= s.expiresAt || now - s.lastUsedAt > IDLE_MS) {
      this.d.adminSessions.delete(s.id);
      return fail('UNAUTHORIZED');
    }
    s.lastUsedAt = now;
    this.d.adminSessions.save(s);
    return s;
  }

  logout(token: string): void {
    if (typeof token !== 'string' || !TOKEN_RE.test(token)) return;
    const s = this.d.adminSessions.getByHash(this.d.hasher.sha256(token));
    if (s) {
      this.d.adminSessions.delete(s.id);
      this.d.audit.append({ at: this.d.clock.now(), actor: 'admin', action: 'admin.logout' });
    }
  }

  listAdminSessions() {
    return this.d.adminSessions.list().map(({ id, ip, createdAt, lastUsedAt, expiresAt }) => ({ id, ip, createdAt, lastUsedAt, expiresAt }));
  }

  revokeAdminSession(id: unknown, actor: string): void {
    if (!isId(id)) return fail('BAD_REQUEST');
    if (!this.d.adminSessions.get(id)) return fail('NOT_FOUND');
    this.d.adminSessions.delete(id);
    this.log(actor, 'admin.revoke_session', id);
  }

  // --- Cuentas ------------------------------------------------------------------------------
  listUsers() {
    const now = this.d.clock.now();
    const sessions = this.d.sessions.list().filter((s) => s.expiresAt > now);
    return this.d.users.list().map((u) => {
      const c = this.d.couples.findByUser(u.id);
      const partner = c ? this.d.users.get(partnerOf(c, u.id)) : undefined;
      const target = u.recoveryOf ? this.d.users.get(u.recoveryOf) : undefined;
      return {
        id: u.id, name: u.name, status: u.status, createdAt: u.createdAt, approvedAt: u.approvedAt ?? null, lastSeenAt: u.lastSeenAt ?? null,
        signPub: u.signPub, dhPub: u.dhPub, fingerprint: this.d.verifier.fingerprint(u.signPub),
        sessions: sessions.filter((s) => s.userId === u.id).length,
        partner: partner ? { id: partner.id, name: partner.name } : null,
        ...(u.recoveryOf ? { recoveryOf: { id: u.recoveryOf, name: target?.name ?? '?' } } : {}),
      };
    });
  }

  private user(id: unknown) {
    if (!isId(id)) return fail('BAD_REQUEST');
    return this.d.users.get(id) ?? fail('NOT_FOUND');
  }

  approveUser(id: unknown, actor: string): void {
    const u = this.user(id);
    if (u.status !== 'pending') return fail('CONFLICT');
    const now = this.d.clock.now();
    const target = u.recoveryOf ? this.d.users.get(u.recoveryOf) : undefined;
    if (target) {
      // Phone change: the existing account switches to the new keys
      this.d.users.delete(u.id);
      this.d.sessions.deleteByUser(u.id);
      this.d.events.deleteUser(u.id);
      target.signPub = u.signPub;
      target.dhPub = u.dhPub;
      target.status = 'active';
      this.d.users.save(target);
      this.d.sessions.deleteByUser(target.id);
      const c = this.d.couples.findByUser(target.id);
      if (c) dissolveCouple(this.d, c, 'recovery', [partnerOf(c, target.id)]);
      for (const i of this.d.invites.byInviter(target.id)) this.d.invites.delete(i.id);
      this.d.kv.set(`alias:${u.id}`, { userId: target.id, until: now + ALIAS_MS });
      this.d.events.append(target.id, 'account_recovered', {});
      this.log(actor, 'user.recover', target.id, u.id);
      return;
    }
    delete u.recoveryOf;
    u.status = 'active';
    u.approvedAt = now;
    this.d.users.save(u);
    this.d.events.append(u.id, 'account_approved', {});
    this.log(actor, 'user.approve', u.id);
  }

  rejectUser(id: unknown, actor: string): void {
    const u = this.user(id);
    if (u.status !== 'pending') return fail('CONFLICT', 'only pending requests can be rejected');
    purgeUser(this.d, u.id, 'rejected');
    this.log(actor, 'user.reject', u.id);
  }

  disableUser(id: unknown, actor: string): void {
    const u = this.user(id);
    u.status = 'disabled';
    this.d.users.save(u);
    this.d.sessions.deleteByUser(u.id);
    this.log(actor, 'user.disable', u.id);
  }

  enableUser(id: unknown, actor: string): void {
    const u = this.user(id);
    if (u.status !== 'disabled') return fail('CONFLICT');
    u.status = 'active';
    this.d.users.save(u);
    this.log(actor, 'user.enable', u.id);
  }

  revokeUserSessions(id: unknown, actor: string): void {
    const u = this.user(id);
    this.d.sessions.deleteByUser(u.id);
    this.log(actor, 'user.revoke_sessions', u.id);
  }

  deleteUser(id: unknown, actor: string): void {
    const u = this.user(id);
    purgeUser(this.d, u.id, 'deleted');
    this.log(actor, 'user.delete', u.id);
  }

  // --- Parejas ------------------------------------------------------------------------------
  listCouples() {
    const name = (id: string) => this.d.users.get(id)?.name ?? '?';
    return this.d.couples.list().map((c) => ({
      id: c.id, active: !!c.activeAt, createdAt: c.createdAt, activeAt: c.activeAt ?? null,
      inviter: { id: c.inviterId, name: name(c.inviterId) }, invitee: { id: c.inviteeId, name: name(c.inviteeId) },
      pendingGifts: this.d.gifts.forCouple(c.id).length,
    }));
  }

  unlinkCouple(id: unknown, actor: string): void {
    if (!isId(id)) return fail('BAD_REQUEST');
    const c = this.d.couples.get(id) ?? fail('NOT_FOUND');
    dissolveCouple(this.d, c, 'admin', [c.inviterId, c.inviteeId]);
    this.log(actor, 'couple.unlink', c.id);
  }

  audit(limit: number) { return this.d.audit.recent(Math.min(Math.max(1, limit | 0), 500)); }

  async stats() {
    const users = this.d.users.list();
    return {
      users: users.filter((u) => u.status !== 'pending').length,
      pending: users.filter((u) => u.status === 'pending').length,
      couples: this.d.couples.list().length,
      gifts: this.d.gifts.list().length,
      storageBytes: await this.d.blobs.totalBytes(),
      storageMaxBytes: this.d.config.storageMaxBytes,
    };
  }

  private log(actor: string, action: string, target?: string, detail?: string) {
    this.d.audit.append({ at: this.d.clock.now(), actor, action, ...(target ? { target } : {}), ...(detail ? { detail } : {}) });
  }
}
