// In-memory fixed-window request limiter. Enough for a single process.
export class RateLimiter {
  private hits = new Map<string, { start: number; count: number }>();
  constructor(private readonly now: () => number) {}

  // Returns 0 if allowed, or the seconds left before trying again
  hit(key: string, limit: number, windowMs: number): number {
    const t = this.now();
    if (this.hits.size > 50_000) for (const [k, v] of this.hits) if (t - v.start >= windowMs) this.hits.delete(k);
    const cur = this.hits.get(key);
    if (!cur || t - cur.start >= windowMs) {
      this.hits.set(key, { start: t, count: 1 });
      return 0;
    }
    cur.count++;
    return cur.count > limit ? Math.max(1, Math.ceil((cur.start + windowMs - t) / 1000)) : 0;
  }
}
