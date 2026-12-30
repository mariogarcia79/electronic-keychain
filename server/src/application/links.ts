import { fail } from '../domain/errors';
import { isId, TAG_RE } from '../domain/ids';
import type { Couple, User } from '../domain/model';
import type { Deps } from './deps';
import type { AuthService } from './auth';
import { dissolveCouple, partnerOf } from './couples';

export interface CoupleView {
  coupleId: string;
  inviteId: string;
  role: 'inviter' | 'invitee';
  active: boolean;
  partner: { id: string; name: string; dhPub: string };
  myTag: string | null;
  partnerTag: string | null;
}

export class LinkService {
  constructor(private readonly d: Deps, private readonly auth: AuthService) {}

  createInvite(user: User): { inviteId: string; expiresAt: number } {
    this.auth.requireActive(user);
    if (this.d.couples.findByUser(user.id)) fail('CONFLICT', 'already in a couple');
    for (const old of this.d.invites.byInviter(user.id)) this.d.invites.delete(old.id);
    const now = this.d.clock.now();
    const inv = { id: this.d.random.id(), inviterId: user.id, createdAt: now, expiresAt: now + this.d.config.inviteTtlMs };
    this.d.invites.save(inv);
    return { inviteId: inv.id, expiresAt: inv.expiresAt };
  }

  acceptInvite(user: User, inviteId: unknown) {
    this.auth.requireActive(user);
    if (!isId(inviteId)) return fail('BAD_REQUEST');
    const inv = this.d.invites.get(inviteId);
    const now = this.d.clock.now();
    if (!inv) return fail('NOT_FOUND');
    if (inv.expiresAt <= now) {
      this.d.invites.delete(inv.id);
      return fail('NOT_FOUND');
    }
    if (inv.inviterId === user.id) return fail('BAD_REQUEST', 'cannot accept your own invite');
    const inviter = this.d.users.get(inv.inviterId);
    if (!inviter || inviter.status !== 'active') return fail('NOT_FOUND');
    if (this.d.couples.findByUser(user.id) || this.d.couples.findByUser(inviter.id)) return fail('CONFLICT', 'already in a couple');

    const couple: Couple = { id: this.d.random.id(), inviteId: inv.id, inviterId: inviter.id, inviteeId: user.id, createdAt: now };
    this.d.couples.save(couple);
    for (const i of [...this.d.invites.byInviter(inviter.id), ...this.d.invites.byInviter(user.id)]) this.d.invites.delete(i.id);
    this.d.events.append(inviter.id, 'couple_linked', { coupleId: couple.id });
    this.d.audit.append({ at: now, actor: `user:${user.id}`, action: 'couple.link', target: couple.id });
    return {
      coupleId: couple.id, inviteId: inv.id, role: 'invitee' as const,
      partner: { id: inviter.id, name: inviter.name, dhPub: inviter.dhPub },
    };
  }

  getCouple(user: User): CoupleView | null {
    const c = this.d.couples.findByUser(user.id);
    if (!c) return null;
    const partner = this.d.users.get(partnerOf(c, user.id));
    if (!partner) return null;
    const inviter = c.inviterId === user.id;
    return {
      coupleId: c.id, inviteId: c.inviteId, role: inviter ? 'inviter' : 'invitee', active: !!c.activeAt,
      partner: { id: partner.id, name: partner.name, dhPub: partner.dhPub },
      myTag: (inviter ? c.inviterTag : c.inviteeTag) ?? null,
      partnerTag: (inviter ? c.inviteeTag : c.inviterTag) ?? null,
    };
  }

  confirm(user: User, tag: unknown): void {
    this.auth.requireActive(user);
    if (typeof tag !== 'string' || !TAG_RE.test(tag)) return fail('BAD_REQUEST');
    const c = this.d.couples.findByUser(user.id);
    if (!c) return fail('NOT_FOUND');
    const field = c.inviterId === user.id ? 'inviterTag' : 'inviteeTag';
    if (c[field]) return fail('CONFLICT', 'already confirmed');
    c[field] = tag;
    if (c.inviterTag && c.inviteeTag) c.activeAt = this.d.clock.now();
    this.d.couples.save(c);
    this.d.events.append(partnerOf(c, user.id), 'couple_updated', { coupleId: c.id, active: !!c.activeAt });
  }

  unlink(user: User): void {
    const c = this.d.couples.findByUser(user.id);
    if (!c) return fail('NOT_FOUND');
    dissolveCouple(this.d, c, 'partner', [partnerOf(c, user.id)]);
    this.d.audit.append({ at: this.d.clock.now(), actor: `user:${user.id}`, action: 'couple.unlink', target: c.id });
  }
}
