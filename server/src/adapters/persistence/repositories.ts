// Repositories on top of JsonTable. One file per collection inside DATA_DIR/db.
import { join } from 'node:path';
import type {
  AdminSessionRepository, AuditLog, ChallengeStore, Clock, CoupleRepository, EventQueue, GiftRepository,
  InviteRepository, KeyValueStore, ReleaseRepository, SessionRepository, UserRepository,
} from '../../ports/outbound';
import type { AdminSession, AuditEntry, Couple, Gift, Invite, QueuedEvent, Release, ReleaseKind, Session, User } from '../../domain/model';
import { JsonTable } from './jsonTable';

const file = (dir: string | undefined, name: string) => (dir ? join(dir, 'db', `${name}.json`) : undefined);

export class UserRepo implements UserRepository {
  private t: JsonTable<User>;
  constructor(dir?: string) { this.t = new JsonTable(file(dir, 'users')); }
  get(id: string) { return this.t.get(id); }
  findByNameKey(key: string) { return this.t.values().filter((u) => u.nameKey === key); }
  list() { return this.t.values().sort((a, b) => a.createdAt - b.createdAt); }
  save(u: User) { this.t.set(u.id, u); }
  delete(id: string) { this.t.delete(id); }
}

export class InviteRepo implements InviteRepository {
  private t: JsonTable<Invite>;
  constructor(dir?: string) { this.t = new JsonTable(file(dir, 'invites')); }
  get(id: string) { return this.t.get(id); }
  byInviter(userId: string) { return this.t.values().filter((i) => i.inviterId === userId); }
  list() { return this.t.values(); }
  save(i: Invite) { this.t.set(i.id, i); }
  delete(id: string) { this.t.delete(id); }
}

export class CoupleRepo implements CoupleRepository {
  private t: JsonTable<Couple>;
  constructor(dir?: string) { this.t = new JsonTable(file(dir, 'couples')); }
  get(id: string) { return this.t.get(id); }
  findByUser(userId: string) { return this.t.values().find((c) => c.inviterId === userId || c.inviteeId === userId); }
  list() { return this.t.values().sort((a, b) => a.createdAt - b.createdAt); }
  save(c: Couple) { this.t.set(c.id, c); }
  delete(id: string) { this.t.delete(id); }
}

export class GiftRepo implements GiftRepository {
  private t: JsonTable<Gift>;
  constructor(dir?: string) { this.t = new JsonTable(file(dir, 'gifts')); }
  get(id: string) { return this.t.get(id); }
  forRecipient(userId: string) { return this.t.values().filter((g) => g.toId === userId).sort((a, b) => a.createdAt - b.createdAt); }
  forCouple(coupleId: string) { return this.t.values().filter((g) => g.coupleId === coupleId); }
  list() { return this.t.values(); }
  save(g: Gift) { this.t.set(g.id, g); }
  delete(id: string) { this.t.delete(id); }
}

interface Inbox { next: number; events: QueuedEvent[] }
export class EventRepo implements EventQueue {
  static readonly MAX_PER_USER = 500;
  private t: JsonTable<Inbox>;
  constructor(private readonly clock: Clock, dir?: string) { this.t = new JsonTable(file(dir, 'events')); }
  append(userId: string, type: string, data: unknown): QueuedEvent {
    const box = this.t.get(userId) ?? { next: 1, events: [] };
    const ev: QueuedEvent = { seq: box.next++, type, at: this.clock.now(), data };
    box.events.push(ev);
    if (box.events.length > EventRepo.MAX_PER_USER) box.events.splice(0, box.events.length - EventRepo.MAX_PER_USER);
    this.t.set(userId, box);
    return ev;
  }
  list(userId: string, after: number, limit: number) {
    return (this.t.get(userId)?.events ?? []).filter((e) => e.seq > after).slice(0, limit);
  }
  ack(userId: string, upTo: number) {
    const box = this.t.get(userId);
    if (!box) return;
    const kept = box.events.filter((e) => e.seq > upTo);
    if (kept.length !== box.events.length) this.t.set(userId, { ...box, events: kept });
  }
  purgeOlderThan(at: number) {
    this.t.update((rows) => {
      let changed = false;
      for (const box of rows.values()) {
        const n = box.events.length;
        box.events = box.events.filter((e) => e.at >= at);
        changed ||= box.events.length !== n;
      }
      return changed;
    });
  }
  deleteUser(userId: string) { this.t.delete(userId); }
}

const rkey = (kind: ReleaseKind, code: number) => `${kind}-${code}`;
export class ReleaseRepo implements ReleaseRepository {
  private t: JsonTable<Release>;
  constructor(dir?: string) { this.t = new JsonTable(file(dir, 'releases')); }
  latest(kind: ReleaseKind) { return this.list().filter((r) => r.kind === kind).sort((a, b) => b.versionCode - a.versionCode)[0]; }
  get(kind: ReleaseKind, code: number) { return this.t.get(rkey(kind, code)); }
  list() { return this.t.values().sort((a, b) => b.publishedAt - a.publishedAt); }
  save(r: Release) { this.t.set(rkey(r.kind, r.versionCode), r); }
  delete(kind: ReleaseKind, code: number) { this.t.delete(rkey(kind, code)); }
}

export class SessionRepo implements SessionRepository {
  private t: JsonTable<Session>;
  constructor(dir?: string) { this.t = new JsonTable(file(dir, 'sessions')); }
  get(hash: string) { return this.t.get(hash); }
  list() { return this.t.values(); }
  save(s: Session) { this.t.set(s.hash, s); }
  delete(hash: string) { this.t.delete(hash); }
  deleteByUser(userId: string) { this.t.update((rows) => {
    let changed = false;
    for (const [k, s] of rows) if (s.userId === userId) { rows.delete(k); changed = true; }
    return changed;
  }); }
}

// Admin sessions and challenges live only in memory: a restart means logging in again.
export class AdminSessionRepo implements AdminSessionRepository {
  private t = new JsonTable<AdminSession>();
  getByHash(hash: string) { return this.t.values().find((s) => s.hash === hash); }
  get(id: string) { return this.t.get(id); }
  list() { return this.t.values().sort((a, b) => b.lastUsedAt - a.lastUsedAt); }
  save(s: AdminSession) { this.t.set(s.id, s); }
  delete(id: string) { this.t.delete(id); }
}

export class MemoryChallenges implements ChallengeStore {
  private m = new Map<string, number>();
  save(c: string, exp: number) { this.m.set(c, exp); }
  take(c: string) { const v = this.m.get(c); this.m.delete(c); return v; }
  purge(now: number) { for (const [k, v] of this.m) if (v <= now) this.m.delete(k); }
  size() { return this.m.size; }
}

export class KeyValueRepo implements KeyValueStore {
  private t: JsonTable<unknown>;
  constructor(dir?: string) { this.t = new JsonTable(file(dir, 'state')); }
  get<T>(key: string) { return this.t.get(key) as T | undefined; }
  set<T>(key: string, value: T) { this.t.set(key, value); }
}

export class AuditRepo implements AuditLog {
  static readonly MAX = 2000;
  private t: JsonTable<AuditEntry[]>;
  constructor(dir?: string) { this.t = new JsonTable(file(dir, 'audit')); }
  append(e: AuditEntry) {
    const all = this.t.get('log') ?? [];
    all.push(e);
    if (all.length > AuditRepo.MAX) all.splice(0, all.length - AuditRepo.MAX);
    this.t.set('log', all);
  }
  recent(limit: number) { return (this.t.get('log') ?? []).slice(-limit).reverse(); }
}
