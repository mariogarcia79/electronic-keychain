// Composition root: wires the use cases to the chosen adapters.
import { join } from 'node:path';
import type { Config } from './config/env';
import type { Clock, Random } from './ports/outbound';
import { NodeHasher, NodeKeyVerifier, NodeRandom, NodeTotp, ScryptPasswordHasher, SystemClock } from './adapters/crypto/nodeCrypto';
import {
  AdminSessionRepo, AuditRepo, CoupleRepo, EventRepo, GiftRepo, InviteRepo, KeyValueRepo, MemoryChallenges, ReleaseRepo, SessionRepo, UserRepo,
} from './adapters/persistence/repositories';
import { FileBlobStore, MemoryBlobStore } from './adapters/persistence/blobStore';
import type { Deps } from './application/deps';
import { AuthService } from './application/auth';
import { AccountService } from './application/accounts';
import { LinkService } from './application/links';
import { GiftService } from './application/gifts';
import { EventService } from './application/events';
import { ReleaseService } from './application/releases';
import { AdminService } from './application/admin';
import { MaintenanceService } from './application/maintenance';

export function createContainer(config: Config, over: { clock?: Clock; random?: Random } = {}) {
  const dir = config.dataDir;
  const clock = over.clock ?? new SystemClock();
  const d: Deps = {
    config,
    clock,
    random: over.random ?? new NodeRandom(),
    hasher: new NodeHasher(),
    verifier: new NodeKeyVerifier(),
    passwords: new ScryptPasswordHasher(),
    totp: new NodeTotp(),
    users: new UserRepo(dir),
    invites: new InviteRepo(dir),
    couples: new CoupleRepo(dir),
    gifts: new GiftRepo(dir),
    events: new EventRepo(clock, dir),
    releases: new ReleaseRepo(dir),
    sessions: new SessionRepo(dir),
    challenges: new MemoryChallenges(),
    adminSessions: new AdminSessionRepo(),
    kv: new KeyValueRepo(dir),
    audit: new AuditRepo(dir),
    blobs: dir ? new FileBlobStore(join(dir, 'blobs')) : new MemoryBlobStore(),
  };
  const auth = new AuthService(d);
  const gifts = new GiftService(d, auth);
  return {
    config,
    users: d.users,
    couples: d.couples,
    sessions: d.sessions,
    eventQueue: d.events,
    blobs: d.blobs,
    verifier: d.verifier,
    auth,
    accounts: new AccountService(d, auth),
    links: new LinkService(d, auth),
    gifts,
    events: new EventService(d),
    releases: new ReleaseService(d),
    admin: new AdminService(d),
    maintenance: new MaintenanceService(d, gifts),
  };
}

export type Container = ReturnType<typeof createContainer>;
