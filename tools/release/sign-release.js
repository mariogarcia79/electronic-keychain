#!/usr/bin/env node
// Signs firmware and app releases. Runs on the administrator's computer, NEVER on the server.
//
//   node sign-release.js keygen <folder>
//       Creates release-private.pem (keep it safe, never on the server) and release-public.pem.
//       Prints the public key in b64u for RELEASE_PUBLIC_KEY (server) and for the app.
//
//   node sign-release.js sign --key release-private.pem --kind firmware|app --version 2.0.9 [--code 20009]
//       --file ojos2_ota.zip [--notes "text"]
//       Writes <file>.release.json, uploaded in the panel together with the file.
//       For firmware, --code is derived from the version (2.0.9 → 20009). For the app it is the Android versionCode.
//       (Console messages are in Spanish: they are for the administrator.)
'use strict';
const { createHash, createPrivateKey, createPublicKey, generateKeyPairSync, sign } = require('node:crypto');
const { readFileSync, writeFileSync, mkdirSync, existsSync } = require('node:fs');
const { basename, join } = require('node:path');

const b64u = (buf) => Buffer.from(buf).toString('base64url');

function versionCodeOf(version) {
  const m = /^(\d{1,3})\.(\d{1,2})\.(\d{1,2})$/.exec(version);
  if (!m) throw new Error(`versión no válida: ${version} (formato X.Y.Z)`);
  return Number(m[1]) * 10000 + Number(m[2]) * 100 + Number(m[3]);
}

function buildManifest({ kind, version, versionCode, fileName, data, notes = '', createdAt = new Date().toISOString() }) {
  if (kind !== 'firmware' && kind !== 'app') throw new Error('kind debe ser firmware o app');
  if (!Number.isSafeInteger(versionCode) || versionCode <= 0) throw new Error('versionCode no válido');
  // Fixed field order: what gets signed is exactly this text
  return JSON.stringify({
    v: 1,
    kind,
    version,
    versionCode,
    file: fileName,
    size: data.length,
    sha256: createHash('sha256').update(data).digest('hex'),
    createdAt,
    notes,
  });
}

function signManifest(manifest, privateKeyPem) {
  const key = createPrivateKey(privateKeyPem);
  if (key.asymmetricKeyType !== 'ec' || key.asymmetricKeyDetails?.namedCurve !== 'prime256v1') {
    throw new Error('la clave de publicación debe ser EC P-256');
  }
  return { manifest, signature: b64u(sign('sha256', Buffer.from(manifest, 'utf8'), key)) };
}

function args(list) {
  const out = {};
  for (let i = 0; i < list.length; i++) {
    if (!list[i].startsWith('--')) throw new Error(`argumento inesperado: ${list[i]}`);
    out[list[i].slice(2)] = list[++i];
  }
  return out;
}

function main(argv) {
  const [cmd, ...rest] = argv;
  if (cmd === 'keygen') {
    const dir = rest[0];
    if (!dir) throw new Error('uso: keygen <carpeta>');
    mkdirSync(dir, { recursive: true, mode: 0o700 });
    const priv = join(dir, 'release-private.pem');
    if (existsSync(priv)) throw new Error(`${priv} ya existe: no la sobrescribo`);
    const { privateKey, publicKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
    writeFileSync(priv, privateKey.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600 });
    writeFileSync(join(dir, 'release-public.pem'), publicKey.export({ type: 'spki', format: 'pem' }));
    console.log('Clave pública (RELEASE_PUBLIC_KEY y app):');
    console.log(b64u(publicKey.export({ type: 'spki', format: 'der' })));
    return;
  }
  if (cmd === 'sign') {
    const a = args(rest);
    for (const k of ['key', 'kind', 'version', 'file']) if (!a[k]) throw new Error(`falta --${k}`);
    const data = readFileSync(a.file);
    const versionCode = a.code ? Number(a.code) : versionCodeOf(a.version);
    const manifest = buildManifest({
      kind: a.kind, version: a.version, versionCode, fileName: basename(a.file), data, notes: a.notes ?? '',
    });
    const release = signManifest(manifest, readFileSync(a.key));
    const out = `${a.file}.release.json`;
    writeFileSync(out, JSON.stringify(release, null, 2) + '\n');
    // Final check with the derived public key
    const pub = createPublicKey(createPrivateKey(readFileSync(a.key)));
    console.log(`Firmado ${basename(a.file)} ${a.version} (${versionCode}) → ${out}`);
    console.log(`Clave pública: ${b64u(pub.export({ type: 'spki', format: 'der' }))}`);
    return;
  }
  throw new Error('órdenes: keygen <carpeta> | sign --key ... --kind ... --version ... --file ...');
}

module.exports = { versionCodeOf, buildManifest, signManifest };

if (require.main === module) {
  try { main(process.argv.slice(2)); } catch (e) { console.error(`Error: ${e.message}`); process.exit(1); }
}
