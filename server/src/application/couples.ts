import type { Couple } from '../domain/model';
import type { Deps } from './deps';

export const partnerOf = (c: Couple, userId: string) => (c.inviterId === userId ? c.inviteeId : c.inviterId);

// Dissolves a couple: deletes its gifts (envelopes included) and notifies whoever needs to know.
export function dissolveCouple(d: Deps, c: Couple, reason: string, notify: string[]): void {
  for (const g of d.gifts.forCouple(c.id)) {
    void d.blobs.delete('gifts', g.id).catch(() => undefined);
    d.gifts.delete(g.id);
  }
  d.couples.delete(c.id);
  for (const uid of notify) if (d.users.get(uid)) d.events.append(uid, 'couple_unlinked', { reason, coupleId: c.id });
}

// Deletes everything about a person (account, sessions, notices, invites, couple and gifts to them)
export function purgeUser(d: Deps, userId: string, reason: string): void {
  const c = d.couples.findByUser(userId);
  if (c) dissolveCouple(d, c, reason, [partnerOf(c, userId)]);
  for (const i of d.invites.byInviter(userId)) d.invites.delete(i.id);
  for (const g of d.gifts.forRecipient(userId)) {
    void d.blobs.delete('gifts', g.id).catch(() => undefined);
    d.gifts.delete(g.id);
  }
  d.sessions.deleteByUser(userId);
  d.events.deleteUser(userId);
  d.users.delete(userId);
}
