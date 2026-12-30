import type { Deps } from './deps';
import type { GiftService } from './gifts';

// Periodic cleanup: expired challenges, sessions and invites, old notices and uncollected gifts.
export class MaintenanceService {
  constructor(private readonly d: Deps, private readonly gifts: GiftService) {}

  async run(): Promise<void> {
    const now = this.d.clock.now();
    this.d.challenges.purge(now);
    for (const s of this.d.sessions.list()) if (s.expiresAt <= now) this.d.sessions.delete(s.hash);
    for (const s of this.d.adminSessions.list()) if (s.expiresAt <= now) this.d.adminSessions.delete(s.id);
    for (const i of this.d.invites.list()) if (i.expiresAt <= now) this.d.invites.delete(i.id);
    this.d.events.purgeOlderThan(now - this.d.config.eventTtlMs);
    await this.gifts.purgeExpired();
  }
}
