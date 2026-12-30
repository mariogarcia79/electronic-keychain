import { mkdtempSync, readdirSync, readFileSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createContainer } from '../src/container';
import { FileBlobStore } from '../src/adapters/persistence/blobStore';
import { JsonTable } from '../src/adapters/persistence/jsonTable';
import { testConfig, FakeClock, activeUser, linkedCouple, userOf, newId, Ctx } from './helpers';

describe('persistence on the volume', () => {
  it('accounts, couples, notices and gifts survive a restart', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'ojos-'));
    const clock = new FakeClock();
    const config = testConfig({ DATA_DIR: dir });
    const ctx: Ctx = { c: createContainer(config, { clock }), clock, config };
    const { A, B, coupleId } = linkedCouple(ctx);
    const giftId = newId();
    await ctx.c.gifts.send(userOf(ctx, A), giftId, Buffer.from('sobre'));

    const ctx2: Ctx = { c: createContainer(config, { clock }), clock, config };
    expect(ctx2.c.users.get(A.userId)?.name).toBe('Ana');
    expect(ctx2.c.couples.findByUser(B.userId)?.id).toBe(coupleId);
    expect(ctx2.c.auth.authenticate(B.token).id).toBe(B.userId);   // app sessions too
    expect(await ctx2.c.gifts.download(userOf(ctx2, B), giftId)).toEqual(Buffer.from('sobre'));
    expect(ctx2.c.events.poll(userOf(ctx2, B), 0).events.length).toBeGreaterThan(0);
  });

  it('writes atomically and with owner-only permissions', () => {
    const dir = mkdtempSync(join(tmpdir(), 'ojos-'));
    const t = new JsonTable<{ v: number }>(join(dir, 't.json'));
    t.set('a', { v: 1 });
    t.set('b', { v: 2 });
    expect(readdirSync(dir)).toEqual(['t.json']);   // no leftover temporary files
    expect(statSync(join(dir, 't.json')).mode & 0o077).toBe(0);
    expect(JSON.parse(readFileSync(join(dir, 't.json'), 'utf8'))).toEqual({ a: { v: 1 }, b: { v: 2 } });
    expect(new JsonTable<{ v: number }>(join(dir, 't.json')).get('b')).toEqual({ v: 2 });
  });

  it('the file store cannot escape its folder', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'ojos-'));
    const b = new FileBlobStore(dir);
    await expect(b.put('gifts', '../../x', Buffer.from('a'))).rejects.toThrow();
    await expect(b.put('../etc' as never, 'AAAAAAAAAAAAAAAAAAAAAA', Buffer.from('a'))).rejects.toThrow();
    await b.put('gifts', 'AAAAAAAAAAAAAAAAAAAAAA', Buffer.from('hola'));
    expect(await b.get('gifts', 'AAAAAAAAAAAAAAAAAAAAAA')).toEqual(Buffer.from('hola'));
    expect(await b.totalBytes()).toBe(4);
    await b.delete('gifts', 'AAAAAAAAAAAAAAAAAAAAAA');
    expect(await b.get('gifts', 'AAAAAAAAAAAAAAAAAAAAAA')).toBeUndefined();
  });
});

// Avoids the unused-import warning
void activeUser;
