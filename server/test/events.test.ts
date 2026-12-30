import { makeCtx, activeUser, userOf, expectCode } from './helpers';

describe('notice queue', () => {
  it('each person only sees their own notices, in order and from the last one read', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana'), B = activeUser(ctx, 'Beto');
    const q = ctx.c.eventQueue;
    q.append(A.userId, 'test', { n: 1 });
    q.append(A.userId, 'test', { n: 2 });
    q.append(B.userId, 'test', { n: 99 });
    const all = ctx.c.events.poll(userOf(ctx, A), 0);
    const mine = all.events.filter((e) => e.type === 'test');
    expect(mine.map((e) => e.data)).toEqual([{ n: 1 }, { n: 2 }]);
    const after = ctx.c.events.poll(userOf(ctx, A), mine[0]!.seq).events.filter((e) => e.type === 'test');
    expect(after.map((e) => e.data)).toEqual([{ n: 2 }]);
    expect(all.last).toBe(mine[1]!.seq);
  });

  it('acknowledged notices are deleted from the server', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    ctx.c.eventQueue.append(A.userId, 'test', {});
    const { last } = ctx.c.events.poll(userOf(ctx, A), 0);
    ctx.c.events.ack(userOf(ctx, A), last);
    expect(ctx.c.events.poll(userOf(ctx, A), 0).events).toEqual([]);
  });

  it('keeps at most 500 notices per person', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    for (let i = 0; i < 600; i++) ctx.c.eventQueue.append(A.userId, 'test', { i });
    const evs = ctx.c.eventQueue.list(A.userId, 0, 1000);
    expect(evs.length).toBe(500);
    expect(evs[evs.length - 1]!.data).toEqual({ i: 599 });
  });

  it('returns at most 100 per request', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    for (let i = 0; i < 150; i++) ctx.c.eventQueue.append(A.userId, 'test', { i });
    expect(ctx.c.events.poll(userOf(ctx, A), 0).events.length).toBe(100);
  });

  it('rejects invalid cursors', () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana');
    expectCode(() => ctx.c.events.poll(userOf(ctx, A), -1), 'BAD_REQUEST');
    expectCode(() => ctx.c.events.ack(userOf(ctx, A), 1.5), 'BAD_REQUEST');
  });
});
