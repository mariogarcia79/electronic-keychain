import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { createHash } from 'node:crypto';
import { makeCtx, activeUser, userOf, VECTORS, RELEASE_PRIVATE_PEM, expectCodeAsync } from './helpers';
// The same tool the administrator signs with
// eslint-disable-next-line @typescript-eslint/no-require-imports
const tool = require('../../tools/release/sign-release.js');

const fixtureJson = readFileSync(join(VECTORS, 'release', 'test-firmware.zip.release.json'), 'utf8');
const fixtureData = readFileSync(join(VECTORS, 'release', 'test-firmware.zip'));

async function signed(kind: 'firmware' | 'app', version: string, versionCode: number, data: Buffer) {
  const t = await tool;
  const manifest = t.buildManifest({ kind, version, versionCode, fileName: kind === 'app' ? 'ojos-app.apk' : 'ojos2_ota.zip', data });
  return JSON.stringify(t.signManifest(manifest, RELEASE_PRIVATE_PEM));
}

describe('signed releases', () => {
  it('accepts a release signed with the release key and notifies everyone', async () => {
    const ctx = makeCtx();
    const A = activeUser(ctx, 'Ana'), B = activeUser(ctx, 'Beto');
    const r = await ctx.c.releases.publish(fixtureJson, fixtureData, 'admin');
    expect(r).toMatchObject({ kind: 'firmware', version: '2.0.9', versionCode: 20009, size: fixtureData.length });
    for (const who of [A, B]) {
      const ev = ctx.c.events.poll(userOf(ctx, who), 0).events.find((e) => e.type === 'release');
      expect(ev?.data).toEqual({ kind: 'firmware', version: '2.0.9', versionCode: 20009 });
    }
    const latest = ctx.c.releases.latest();
    expect(latest.firmware).toEqual(JSON.parse(fixtureJson));
    expect(latest.app).toBeNull();
    expect(await ctx.c.releases.file('firmware', 20009)).toEqual(fixtureData);
  });

  it('rejects signatures not made with the release key', async () => {
    const ctx = makeCtx();
    const rel = JSON.parse(fixtureJson);
    rel.manifest = rel.manifest.replace('2.0.9', '2.0.8');
    await expectCodeAsync(ctx.c.releases.publish(JSON.stringify(rel), fixtureData, 'admin'), 'BAD_REQUEST');
  });

  it('rejects a file that does not match the signed hash or size', async () => {
    const ctx = makeCtx();
    const tampered = Buffer.from(fixtureData);
    tampered[0] = tampered[0]! ^ 1;
    await expectCodeAsync(ctx.c.releases.publish(fixtureJson, tampered, 'admin'), 'BAD_REQUEST');
    await expectCodeAsync(ctx.c.releases.publish(fixtureJson, fixtureData.subarray(1), 'admin'), 'BAD_REQUEST');
  });

  it('does not allow going back to an older or equal version (anti-rollback)', async () => {
    const ctx = makeCtx();
    await ctx.c.releases.publish(fixtureJson, fixtureData, 'admin');
    await expectCodeAsync(ctx.c.releases.publish(fixtureJson, fixtureData, 'admin'), 'CONFLICT');
    const older = Buffer.from('viejo');
    await expectCodeAsync(ctx.c.releases.publish(await signed('firmware', '2.0.1', 20001, older), older, 'admin'), 'CONFLICT');
  });

  it('firmware y app llevan cuentas separadas', async () => {
    const ctx = makeCtx();
    const apk = Buffer.from('PK apk de prueba');
    await ctx.c.releases.publish(await signed('app', '2.2.0', 9, apk), apk, 'admin');
    await ctx.c.releases.publish(fixtureJson, fixtureData, 'admin');
    const latest = ctx.c.releases.latest();
    expect(JSON.parse(latest.app!.manifest).sha256).toBe(createHash('sha256').update(apk).digest('hex'));
    expect(JSON.parse(latest.firmware!.manifest).versionCode).toBe(20009);
  });

  it('rejects manifests with odd fields or dangerous file names', async () => {
    const ctx = makeCtx();
    const t = await tool;
    const data = Buffer.from('x');
    const bad = [
      JSON.stringify({ v: 2, kind: 'firmware', version: '1.0.0', versionCode: 1, file: 'a.zip', size: 1, sha256: createHash('sha256').update(data).digest('hex'), createdAt: 'x', notes: '' }),
      JSON.stringify({ v: 1, kind: 'virus', version: '1.0.0', versionCode: 1, file: 'a.zip', size: 1, sha256: createHash('sha256').update(data).digest('hex'), createdAt: 'x', notes: '' }),
      JSON.stringify({ v: 1, kind: 'firmware', version: '1.0.0', versionCode: 1, file: '../a.zip', size: 1, sha256: createHash('sha256').update(data).digest('hex'), createdAt: 'x', notes: '' }),
      JSON.stringify({ v: 1, kind: 'firmware', version: '1.0.0', versionCode: -1, file: 'a.zip', size: 1, sha256: createHash('sha256').update(data).digest('hex'), createdAt: 'x', notes: '' }),
    ];
    for (const m of bad) {
      await expectCodeAsync(ctx.c.releases.publish(JSON.stringify(t.signManifest(m, RELEASE_PRIVATE_PEM)), data, 'admin'), 'BAD_REQUEST');
    }
    await expectCodeAsync(ctx.c.releases.publish('no es json', data, 'admin'), 'BAD_REQUEST');
  });

  it('without RELEASE_PUBLIC_KEY nothing can be published', async () => {
    const ctx = makeCtx({ RELEASE_PUBLIC_KEY: '' });
    await expectCodeAsync(ctx.c.releases.publish(fixtureJson, fixtureData, 'admin'), 'FORBIDDEN');
  });

  it('deleting a release makes the previous one the latest', async () => {
    const ctx = makeCtx();
    const v1 = Buffer.from('uno'), v2 = Buffer.from('dos');
    await ctx.c.releases.publish(await signed('firmware', '2.0.1', 20001, v1), v1, 'admin');
    await ctx.c.releases.publish(await signed('firmware', '2.0.2', 20002, v2), v2, 'admin');
    await ctx.c.releases.remove('firmware', 20002, 'admin');
    expect(JSON.parse(ctx.c.releases.latest().firmware!.manifest).versionCode).toBe(20001);
    await expectCodeAsync(ctx.c.releases.file('firmware', 20002), 'NOT_FOUND');
  });
});
