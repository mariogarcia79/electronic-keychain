// Generates test-vectors/admin-gift.json: an admin test gift signed with the test release key, built with the same
// browser module the admin panel uses. Usage: node tools/test-vectors/admin-gift-vectors.js
'use strict';
const { createHash, createPrivateKey, sign, randomBytes } = require('node:crypto');
const { readFileSync, writeFileSync } = require('node:fs');
const { join } = require('node:path');
const maker = require('../../server/public/admin/assets/giftmaker.js');

const dir = join(__dirname, '..', '..', 'test-vectors');
const key = createPrivateKey(readFileSync(join(dir, 'release', 'test-release-private.pem')));
const giftId = randomBytes(16).toString('base64url');
const toUserId = randomBytes(16).toString('base64url');
const bits = new Uint8Array(1024).map((_, i) => (i * 37) & 0xff);
const content = Buffer.from(maker.encodeStatic('Prueba', bits));
const hash = createHash('sha256').update(content).digest('hex');
const sig = sign('sha256', Buffer.from(maker.adminGiftMessage(giftId, toUserId, hash), 'utf8'), key);
const envelope = Buffer.from(maker.buildEnvelope(new Uint8Array(sig), new Uint8Array(content)));
writeFileSync(join(dir, 'admin-gift.json'), JSON.stringify({
  giftId, toUserId, name: 'Prueba', bitmapHex: Buffer.from(bits).toString('hex'), envelope: envelope.toString('base64url'),
}, null, 2) + '\n');
console.log('wrote test-vectors/admin-gift.json');
