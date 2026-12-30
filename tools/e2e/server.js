// Ojos server for the app's end-to-end tests (CloudEndToEndTest).
// Everything in memory; accounts are approved automatically. Prints "PORT <n>" on start.
// Commands on stdin: "publish" publishes the test firmware from test-vectors/release; "admingift <userId>" sends a test gift.
// NOT for production.
'use strict';
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const dist = join(__dirname, '..', '..', 'server', 'dist');
const { loadConfig } = require(join(dist, 'config', 'env'));
const { createContainer } = require(join(dist, 'container'));
const { createHttpApp } = require(join(dist, 'adapters', 'http', 'app'));

const vectors = join(__dirname, '..', '..', 'test-vectors', 'release');
const config = loadConfig({
  PUBLIC_HOST: 'cdn.stealthdebug.org',
  RELEASE_PUBLIC_KEY: readFileSync(join(vectors, 'test-release-public.b64u'), 'utf8').trim(),
  RATE_CHALLENGES: '10000', RATE_SESSIONS: '10000', RATE_REGISTRATIONS: '10000', RATE_API: '100000',
});
const c = createContainer(config);
const register = c.accounts.register.bind(c.accounts);
c.accounts.register = (input) => {
  const r = register(input);
  c.admin.approveUser(r.userId, 'e2e');
  return r;
};
const server = createHttpApp(c, config, (m) => process.stderr.write(m + '\n')).listen(0, '127.0.0.1', () => {
  process.stdout.write(`PORT ${server.address().port}\n`);
});
process.stdin.setEncoding('utf8');
process.stdin.on('data', async (chunk) => {
  for (const cmd of chunk.split('\n').map((s) => s.trim()).filter(Boolean)) {
    if (cmd.startsWith('admingift ')) {
      const to = cmd.split(' ')[1];
      const { createHash, createPrivateKey, sign, randomBytes } = require('node:crypto');
      const maker = require(join(__dirname, '..', '..', 'server', 'public', 'admin', 'assets', 'giftmaker.js'));
      const key = createPrivateKey(readFileSync(join(vectors, 'test-release-private.pem')));
      const giftId = randomBytes(16).toString('base64url');
      const content = Buffer.from(maker.encodeStatic('Prueba', new Uint8Array(1024).fill(0x0f)));
      const hash = createHash('sha256').update(content).digest('hex');
      const sig = sign('sha256', Buffer.from(maker.adminGiftMessage(giftId, to, hash)), key);
      await c.gifts.sendAdminGift(to, giftId, Buffer.from(maker.buildEnvelope(new Uint8Array(sig), new Uint8Array(content))), 'e2e');
    }
    if (cmd === 'publish') {
      await c.releases.publish(readFileSync(join(vectors, 'test-firmware.zip.release.json'), 'utf8'),
        readFileSync(join(vectors, 'test-firmware.zip')), 'e2e');
    }
  }
});
process.stdin.on('end', () => process.exit(0));
