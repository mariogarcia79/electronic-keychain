// Creates the administrator credentials: password hash (scrypt) and TOTP secret for Aegis.
// Usage (on the VPS):  podman run --rm -it localhost/ojos-api:latest node dist/cli/adminInit.js
// Copy the two printed lines into ~/.env/ojos.env and deploy again. (Prompts are in Spanish: they are for the admin.)
import { randomBytes } from 'node:crypto';
import { createInterface } from 'node:readline';
import { Writable } from 'node:stream';
import { base32Encode, ScryptPasswordHasher, totpCode } from '../adapters/crypto/nodeCrypto';

function ask(question: string, hidden: boolean): Promise<string> {
  let muted = false;
  const out = new Writable({ write(chunk, _enc, cb) { if (!muted) process.stdout.write(chunk); cb(); } });
  const rl = createInterface({ input: process.stdin, output: out, terminal: true });
  return new Promise((resolve) => {
    rl.question(question, (a) => { rl.close(); if (hidden) process.stdout.write('\n'); resolve(a); });
    muted = hidden;
  });
}

async function main() {
  const p1 = await ask('Contraseña del panel (mínimo 12 caracteres): ', true);
  if (p1.length < 12) throw new Error('demasiado corta');
  const p2 = await ask('Repítela: ', true);
  if (p1 !== p2) throw new Error('no coinciden');
  const hash = new ScryptPasswordHasher({ logN: 15 }).hash(p1);
  const secret = base32Encode(randomBytes(20));
  const uri = `otpauth://totp/Ojos:admin?secret=${secret}&issuer=Ojos&algorithm=SHA1&digits=6&period=30`;
  console.log('\nAñade en Aegis una entrada TOTP con este secreto (o el código QR de la dirección de abajo):');
  console.log(`  ${secret.match(/.{1,4}/g)!.join(' ')}`);
  console.log(`  ${uri}`);
  console.log('  (en tu ordenador: qrencode -t ansiutf8 \'<dirección>\')');
  const code = await ask('\nEscribe el código que muestra Aegis para comprobarlo: ', false);
  if (code.trim() !== totpCode(secret, Date.now()) && code.trim() !== totpCode(secret, Date.now() - 30000)) {
    throw new Error('el código no coincide: revisa la hora del móvil y vuelve a empezar');
  }
  console.log('\nCorrecto. Añade estas líneas a ~/.env/ojos.env:\n');
  console.log(`ADMIN_PASSWORD_HASH=${hash}`);
  console.log(`ADMIN_TOTP_SECRET=${secret}`);
}

main().catch((e) => { console.error(`Error: ${e.message}`); process.exit(1); });
