// Outbound ports: what the application needs from the outside. The adapters in src/adapters implement them;
// replacing the storage with a database only requires new adapters.
import type { AdminSession, AuditEntry, Couple, Gift, Invite, QueuedEvent, Release, ReleaseKind, Session, User } from '../domain/model';

export interface Clock { now(): number }

export interface Random {
  bytes(n: number): Buffer;
  id(): string;          // 16 bytes in b64u
  token(): string;       // 32 bytes in b64u
}

export interface KeyVerifier {
  isValidPublicKey(spkiB64u: string): boolean;
  verify(spkiB64u: string, message: string, signatureB64u: string): boolean;
  fingerprint(spkiB64u: string): string;
}

export interface Hasher {
  sha256(data: string | Buffer): string;     // b64u
  sha256Hex(data: Buffer): string;
  equal(a: string, b: string): boolean;      // tiempo constante
}

export interface PasswordVerifier { verify(password: string, stored: string): boolean }

export interface TotpVerifier { verify(secretBase32: string, code: string, now: number): number | null }

export interface UserRepository {
  get(id: string): User | undefined;
  findByNameKey(key: string): User[];
  list(): User[];
  save(u: User): void;
  delete(id: string): void;
}

export interface InviteRepository {
  get(id: string): Invite | undefined;
  byInviter(userId: string): Invite[];
  list(): Invite[];
  save(i: Invite): void;
  delete(id: string): void;
}

export interface CoupleRepository {
  get(id: string): Couple | undefined;
  findByUser(userId: string): Couple | undefined;
  list(): Couple[];
  save(c: Couple): void;
  delete(id: string): void;
}

export interface GiftRepository {
  get(id: string): Gift | undefined;
  forRecipient(userId: string): Gift[];
  forCouple(coupleId: string): Gift[];
  list(): Gift[];
  save(g: Gift): void;
  delete(id: string): void;
}

export interface EventQueue {
  append(userId: string, type: string, data: unknown): QueuedEvent;
  list(userId: string, after: number, limit: number): QueuedEvent[];
  ack(userId: string, upTo: number): void;
  purgeOlderThan(at: number): void;
  deleteUser(userId: string): void;
}

export interface ReleaseRepository {
  latest(kind: ReleaseKind): Release | undefined;
  get(kind: ReleaseKind, versionCode: number): Release | undefined;
  list(): Release[];
  save(r: Release): void;
  delete(kind: ReleaseKind, versionCode: number): void;
}

export interface SessionRepository {
  get(hash: string): Session | undefined;
  list(): Session[];
  save(s: Session): void;
  delete(hash: string): void;
  deleteByUser(userId: string): void;
}

export interface ChallengeStore {
  save(challenge: string, expiresAt: number): void;
  take(challenge: string): number | undefined;   // single use
  purge(now: number): void;
  size(): number;
}

export interface AdminSessionRepository {
  getByHash(hash: string): AdminSession | undefined;
  get(id: string): AdminSession | undefined;
  list(): AdminSession[];
  save(s: AdminSession): void;
  delete(id: string): void;
}

export interface KeyValueStore {
  get<T>(key: string): T | undefined;
  set<T>(key: string, value: T): void;
}

export interface AuditLog { append(e: AuditEntry): void; recent(limit: number): AuditEntry[] }

export type BlobNamespace = 'gifts' | 'releases';
export interface BlobStore {
  put(ns: BlobNamespace, id: string, data: Buffer): Promise<void>;
  get(ns: BlobNamespace, id: string): Promise<Buffer | undefined>;
  delete(ns: BlobNamespace, id: string): Promise<void>;
  totalBytes(): Promise<number>;
}
