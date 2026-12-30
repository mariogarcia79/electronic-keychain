import { fail } from '../domain/errors';
import { isId } from '../domain/ids';
import type { Gift, User } from '../domain/model';
import type { Deps } from './deps';
import type { AuthService } from './auth';

export const ADMIN_SENDER = { id: 'admin', name: 'Ojos' } as const;
const ENVELOPE_ADMIN = 2;

export const adminGiftMessage = (giftId: string, toUserId: string, contentSha256Hex: string) =>
  `ojos-admin-gift-v1\n${giftId}\n${toUserId}\n${contentSha256Hex}`;
import { partnerOf } from './couples';

export type GiftResult = 'delivered' | 'no_space';
const RESULTS: readonly string[] = ['delivered', 'no_space'];

// Gifts are end-to-end encrypted envelopes: the server only stores opaque bytes.
export class GiftService {
  constructor(private readonly d: Deps, private readonly auth: AuthService) {}

  async send(user: User, giftId: unknown, data: Buffer): Promise<{ giftId: string }> {
    this.auth.requireActive(user);
    if (!isId(giftId)) return fail('BAD_REQUEST', 'invalid id');
    if (!Buffer.isBuffer(data) || data.length === 0) return fail('BAD_REQUEST', 'empty gift');
    if (data.length > this.d.config.giftMaxBytes) return fail('TOO_LARGE');
    const c = this.d.couples.findByUser(user.id);
    if (!c || !c.activeAt) return fail('FORBIDDEN', 'a confirmed couple is required');
    if (this.d.gifts.get(giftId)) return fail('CONFLICT');
    const to = partnerOf(c, user.id);
    if (this.d.gifts.forRecipient(to).filter((g) => g.state === 'pending').length >= this.d.config.giftMaxPending) {
      return fail('QUOTA', 'too many pending gifts');
    }
    if ((await this.d.blobs.totalBytes()) + data.length > this.d.config.storageMaxBytes) return fail('QUOTA', 'almacenamiento lleno');

    await this.d.blobs.put('gifts', giftId, data);
    const gift: Gift = { id: giftId, coupleId: c.id, fromId: user.id, toId: to, size: data.length, state: 'pending', createdAt: this.d.clock.now() };
    this.d.gifts.save(gift);
    this.d.events.append(to, 'gift_received', { giftId, from: { id: user.id, name: user.name }, size: data.length });
    return { giftId };
  }

  /**
   * Test gift sent from the admin panel. It is not end-to-end encrypted (the server has no couple key), so the
   * browser signs it with the offline release key; both the server and the app verify that signature.
   */
  async sendAdminGift(toUserId: unknown, giftId: unknown, envelope: Buffer, actor: string): Promise<{ giftId: string }> {
    if (!this.d.config.releasePublicKey) return fail('FORBIDDEN', 'RELEASE_PUBLIC_KEY is missing');
    if (!isId(toUserId) || !isId(giftId)) return fail('BAD_REQUEST');
    const to = this.d.users.get(toUserId);
    if (!to || to.status !== 'active') return fail('NOT_FOUND');
    if (!Buffer.isBuffer(envelope) || envelope.length < 3 || envelope[0] !== ENVELOPE_ADMIN) return fail('BAD_REQUEST', 'bad envelope');
    if (envelope.length > this.d.config.giftMaxBytes) return fail('TOO_LARGE');
    const sigLen = envelope.readUInt16BE(1);
    if (sigLen < 8 || sigLen > 80 || envelope.length < 3 + sigLen + 4) return fail('BAD_REQUEST', 'bad envelope');
    const sig = envelope.subarray(3, 3 + sigLen);
    const content = envelope.subarray(3 + sigLen);
    if (content.subarray(0, 4).toString('latin1') !== 'OJG1') return fail('BAD_REQUEST', 'bad content');
    const message = adminGiftMessage(giftId, toUserId, this.d.hasher.sha256Hex(content));
    if (!this.d.verifier.verify(this.d.config.releasePublicKey, message, sig.toString('base64url'))) return fail('BAD_REQUEST', 'bad signature');
    if (this.d.gifts.get(giftId)) return fail('CONFLICT');
    if (this.d.gifts.forRecipient(to.id).filter((g) => g.state === 'pending').length >= this.d.config.giftMaxPending) return fail('QUOTA');
    if ((await this.d.blobs.totalBytes()) + envelope.length > this.d.config.storageMaxBytes) return fail('QUOTA');

    await this.d.blobs.put('gifts', giftId, envelope);
    this.d.gifts.save({
      id: giftId, coupleId: 'admin', fromId: ADMIN_SENDER.id, toId: to.id, size: envelope.length, state: 'pending',
      createdAt: this.d.clock.now(), admin: true,
    });
    this.d.events.append(to.id, 'gift_received', { giftId, from: { ...ADMIN_SENDER }, size: envelope.length, admin: true });
    this.d.audit.append({ at: this.d.clock.now(), actor, action: 'gift.admin_send', target: to.id, detail: giftId });
    return { giftId };
  }

  listPending(user: User) {
    this.auth.requireActive(user);
    return this.d.gifts.forRecipient(user.id).filter((g) => g.state === 'pending').map((g) => ({
      giftId: g.id,
      from: g.admin ? { ...ADMIN_SENDER } : { id: g.fromId, name: this.d.users.get(g.fromId)?.name ?? '' },
      size: g.size, createdAt: g.createdAt, ...(g.admin ? { admin: true } : {}),
    }));
  }

  private mine(user: User, giftId: unknown, state?: Gift['state']): Gift {
    this.auth.requireActive(user);
    if (!isId(giftId)) return fail('BAD_REQUEST');
    const g = this.d.gifts.get(giftId);
    if (!g || g.toId !== user.id || (state && g.state !== state)) return fail('NOT_FOUND');
    return g;
  }

  async download(user: User, giftId: unknown): Promise<Buffer> {
    const g = this.mine(user, giftId, 'pending');
    const data = await this.d.blobs.get('gifts', g.id);
    if (!data) return fail('NOT_FOUND');
    return data;
  }

  // The app has its own copy now: the server deletes the envelope
  async markReceived(user: User, giftId: unknown): Promise<void> {
    const g = this.mine(user, giftId, 'pending');
    await this.d.blobs.delete('gifts', g.id);
    g.state = 'downloaded';
    this.d.gifts.save(g);
  }

  reportResult(user: User, giftId: unknown, result: GiftResult): void {
    if (typeof result !== 'string' || !RESULTS.includes(result)) return fail('BAD_REQUEST');
    const g = this.mine(user, giftId);
    void this.d.blobs.delete('gifts', g.id).catch(() => undefined);
    this.d.gifts.delete(g.id);
    if (g.admin) {
      this.d.audit.append({ at: this.d.clock.now(), actor: `user:${user.id}`, action: 'gift.admin_result', target: g.id, detail: result });
    } else if (this.d.users.get(g.fromId)) {
      this.d.events.append(g.fromId, 'gift_result', { giftId: g.id, result });
    }
  }

  async purgeExpired(): Promise<void> {
    const now = this.d.clock.now(), ttl = this.d.config.giftTtlMs;
    for (const g of this.d.gifts.list()) {
      const expired = g.state === 'pending' ? g.createdAt + ttl <= now : g.createdAt + 2 * ttl <= now;
      if (!expired) continue;
      await this.d.blobs.delete('gifts', g.id);
      this.d.gifts.delete(g.id);
      if (g.state === 'pending' && this.d.users.get(g.fromId)) {
        this.d.events.append(g.fromId, 'gift_result', { giftId: g.id, result: 'expired' });
      }
    }
  }
}
