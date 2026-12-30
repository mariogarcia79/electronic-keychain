import { fail } from '../domain/errors';
import { isChallenge, isId, TOKEN_RE } from '../domain/ids';
import type { User } from '../domain/model';
import type { Deps } from './deps';

const MAX_CHALLENGES = 10_000;
const SEEN_EVERY_MS = 3600_000;

export const authMessage = (host: string, challenge: string, userId: string) => `ojos-auth-v1\n${host}\n${challenge}\n${userId}`;

export class AuthService {
  constructor(private readonly d: Deps) {}

  createChallenge(_ip: string): { challenge: string; expiresAt: number } {
    const now = this.d.clock.now();
    if (this.d.challenges.size() >= MAX_CHALLENGES) {
      this.d.challenges.purge(now);
      if (this.d.challenges.size() >= MAX_CHALLENGES) fail('RATE_LIMITED', 'demasiados retos', 60);
    }
    const challenge = this.d.random.token();
    const expiresAt = now + this.d.config.challengeTtlMs;
    this.d.challenges.save(challenge, expiresAt);
    return { challenge, expiresAt };
  }

  // Spends the challenge (valid once even if the signature fails)
  takeChallenge(challenge: unknown): void {
    if (!isChallenge(challenge)) fail('UNAUTHORIZED', 'invalid challenge');
    const exp = this.d.challenges.take(challenge as string);
    if (exp === undefined || exp <= this.d.clock.now()) fail('UNAUTHORIZED', 'reto caducado o usado');
  }

  createSession(input: { userId: unknown; challenge: unknown; signature: unknown }): { token: string; expiresAt: number; status: string; userId: string } {
    const { userId, challenge, signature } = input;
    if (!isId(userId) || typeof signature !== 'string') fail('UNAUTHORIZED');
    this.takeChallenge(challenge);
    const uid = userId as string;
    // After a recovery, the new phone only knows the id of its request
    const user = this.d.users.get(uid) ?? this.aliasTarget(uid);
    if (!user) return fail('UNAUTHORIZED');
    if (!this.d.verifier.verify(user.signPub, authMessage(this.d.config.publicHost, challenge as string, uid), signature as string)) {
      return fail('UNAUTHORIZED');
    }
    if (user.status === 'disabled') fail('FORBIDDEN', 'account disabled');
    const token = this.d.random.token();
    const now = this.d.clock.now();
    const expiresAt = now + this.d.config.sessionTtlMs;
    this.d.sessions.save({ hash: this.d.hasher.sha256(token), userId: user.id, createdAt: now, expiresAt });
    return { token, expiresAt, status: user.status, userId: user.id };
  }

  private aliasTarget(requestId: string): User | undefined {
    const target = this.d.kv.get<{ userId: string; until: number }>(`alias:${requestId}`);
    if (!target || target.until < this.d.clock.now()) return undefined;
    return this.d.users.get(target.userId);
  }

  authenticate(token: unknown): User {
    if (typeof token !== 'string' || !TOKEN_RE.test(token)) return fail('UNAUTHORIZED');
    const hash = this.d.hasher.sha256(token);
    const s = this.d.sessions.get(hash);
    const now = this.d.clock.now();
    if (!s) return fail('UNAUTHORIZED');
    if (s.expiresAt <= now) {
      this.d.sessions.delete(hash);
      return fail('UNAUTHORIZED');
    }
    const user = this.d.users.get(s.userId);
    if (!user || user.status === 'disabled') return fail('UNAUTHORIZED');
    if (!user.lastSeenAt || now - user.lastSeenAt > SEEN_EVERY_MS) {
      user.lastSeenAt = now;
      this.d.users.save(user);
    }
    return user;
  }

  requireActive(user: User): void {
    if (user.status === 'pending') fail('PENDING', 'account awaiting approval');
    if (user.status !== 'active') fail('FORBIDDEN');
  }
}
