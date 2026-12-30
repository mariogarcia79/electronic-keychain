import { fail } from '../domain/errors';
import { normalizeName } from '../domain/names';
import type { User } from '../domain/model';
import type { Deps } from './deps';
import type { AuthService } from './auth';
import { partnerOf, purgeUser } from './couples';

export const registerMessage = (host: string, challenge: string, name: string, signPub: string, dhPub: string) =>
  `ojos-register-v1\n${host}\n${challenge}\n${name}\n${signPub}\n${dhPub}`;

export interface RegisterInput { name: unknown; signPub: unknown; dhPub: unknown; challenge: unknown; signature: unknown }

export class AccountService {
  constructor(private readonly d: Deps, private readonly auth: AuthService) {}

  register(input: RegisterInput): { userId: string; status: 'pending'; recovery: boolean } {
    const name = normalizeName(input.name);
    const { signPub, dhPub, signature } = input;
    if (typeof signPub !== 'string' || typeof dhPub !== 'string' || typeof signature !== 'string') return fail('BAD_REQUEST');
    if (!this.d.verifier.isValidPublicKey(signPub) || !this.d.verifier.isValidPublicKey(dhPub) || signPub === dhPub) {
      return fail('BAD_REQUEST', 'invalid keys');
    }
    this.auth.takeChallenge(input.challenge);
    const msg = registerMessage(this.d.config.publicHost, input.challenge as string, input.name as string, signPub, dhPub);
    if (!this.d.verifier.verify(signPub, msg, signature)) fail('UNAUTHORIZED', 'signature does not match the key');

    const all = this.d.users.list();
    if (all.some((u) => u.signPub === signPub || u.dhPub === dhPub || u.signPub === dhPub || u.dhPub === signPub)) {
      fail('CONFLICT', 'key already registered');
    }
    if (all.filter((u) => u.status === 'pending').length >= this.d.config.maxPendingUsers) fail('QUOTA', 'demasiadas solicitudes');

    const sameName = this.d.users.findByNameKey(name.key).filter((u) => !u.recoveryOf);
    let recoveryOf: string | undefined;
    if (sameName.length > 0) {
      const owner = sameName[0]!;
      if (owner.status === 'pending') fail('CONFLICT', 'nombre pendiente de aprobar');
      recoveryOf = owner.id;
      // Only one open recovery request per account
      for (const old of all.filter((u) => u.recoveryOf === owner.id)) purgeUser(this.d, old.id, 'recovery');
    }

    const now = this.d.clock.now();
    const user: User = {
      id: this.d.random.id(), name: name.display, nameKey: name.key, signPub, dhPub, status: 'pending', createdAt: now,
      ...(recoveryOf ? { recoveryOf } : {}),
    };
    this.d.users.save(user);
    this.d.audit.append({ at: now, actor: `user:${user.id}`, action: recoveryOf ? 'user.recovery_request' : 'user.register', target: user.id, detail: name.display });
    return { userId: user.id, status: 'pending', recovery: !!recoveryOf };
  }

  me(user: User) {
    const c = this.d.couples.findByUser(user.id);
    const partner = c ? this.d.users.get(partnerOf(c, user.id)) : undefined;
    return {
      id: user.id, name: user.name, status: user.status, createdAt: user.createdAt,
      partner: partner ? { id: partner.id, name: partner.name } : null,
      coupleActive: !!c?.activeAt,
    };
  }

  deleteSelf(user: User): void {
    purgeUser(this.d, user.id, 'deleted');
    this.d.audit.append({ at: this.d.clock.now(), actor: `user:${user.id}`, action: 'user.delete_self', target: user.id });
  }
}
