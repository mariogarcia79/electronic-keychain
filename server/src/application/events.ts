import { fail } from '../domain/errors';
import type { QueuedEvent, User } from '../domain/model';
import type { Deps } from './deps';

const PAGE = 100;
const isCursor = (n: unknown): n is number => typeof n === 'number' && Number.isSafeInteger(n) && n >= 0;

// Notice queue per person. The app polls it now and then (no push) and acknowledges what it has read.
export class EventService {
  constructor(private readonly d: Deps) {}

  poll(user: User, after: number): { events: QueuedEvent[]; last: number } {
    if (!isCursor(after)) return fail('BAD_REQUEST');
    const events = this.d.events.list(user.id, after, PAGE);
    return { events, last: events.length ? events[events.length - 1]!.seq : after };
  }

  ack(user: User, upTo: number): void {
    if (!isCursor(upTo)) return fail('BAD_REQUEST');
    this.d.events.ack(user.id, upTo);
  }
}
