import type { Config } from '../config/env';
import type {
  AdminSessionRepository, AuditLog, BlobStore, ChallengeStore, Clock, CoupleRepository, EventQueue, GiftRepository,
  Hasher, InviteRepository, KeyValueStore, KeyVerifier, PasswordVerifier, Random, ReleaseRepository,
  SessionRepository, TotpVerifier, UserRepository,
} from '../ports/outbound';

// Everything the use cases need, through ports.
export interface Deps {
  config: Config;
  clock: Clock;
  random: Random;
  hasher: Hasher;
  verifier: KeyVerifier;
  passwords: PasswordVerifier;
  totp: TotpVerifier;
  users: UserRepository;
  invites: InviteRepository;
  couples: CoupleRepository;
  gifts: GiftRepository;
  events: EventQueue;
  releases: ReleaseRepository;
  sessions: SessionRepository;
  challenges: ChallengeStore;
  adminSessions: AdminSessionRepository;
  kv: KeyValueStore;
  audit: AuditLog;
  blobs: BlobStore;
}
