import { fail } from '../domain/errors';
import type { Release, ReleaseKind } from '../domain/model';
import type { Deps } from './deps';

const KINDS: readonly string[] = ['firmware', 'app'];
const isKind = (k: unknown): k is ReleaseKind => typeof k === 'string' && KINDS.includes(k);
const isCode = (n: unknown): n is number => typeof n === 'number' && Number.isSafeInteger(n) && n > 0 && n <= 999_999_999;

interface Manifest {
  v: number; kind: ReleaseKind; version: string; versionCode: number; file: string; size: number;
  sha256: string; createdAt: string; notes: string;
}

// Firmware and app releases signed outside the server (tools/release). Everything is checked before accepting them.
export class ReleaseService {
  constructor(private readonly d: Deps) {}

  private parse(releaseJson: string): { manifest: string; signature: string; m: Manifest } {
    let outer: unknown;
    try { outer = JSON.parse(releaseJson); } catch { return fail('BAD_REQUEST', 'invalid release.json'); }
    const o = outer as { manifest?: unknown; signature?: unknown };
    if (!o || typeof o.manifest !== 'string' || typeof o.signature !== 'string' || o.manifest.length > 4096) return fail('BAD_REQUEST');
    if (!this.d.verifier.verify(this.d.config.releasePublicKey, o.manifest, o.signature)) return fail('BAD_REQUEST', 'invalid signature');
    let m: Manifest;
    try { m = JSON.parse(o.manifest) as Manifest; } catch { return fail('BAD_REQUEST'); }
    const ok = m && m.v === 1 && isKind(m.kind)
      && typeof m.version === 'string' && /^\d{1,3}\.\d{1,3}\.\d{1,3}$/.test(m.version)
      && isCode(m.versionCode)
      && typeof m.file === 'string' && /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(m.file)
      && Number.isSafeInteger(m.size) && m.size > 0
      && typeof m.sha256 === 'string' && /^[0-9a-f]{64}$/.test(m.sha256)
      && typeof m.createdAt === 'string' && m.createdAt.length <= 40
      && typeof m.notes === 'string' && m.notes.length <= 500;
    if (!ok) return fail('BAD_REQUEST', 'invalid manifest');
    return { manifest: o.manifest, signature: o.signature, m };
  }

  async publish(releaseJson: string, data: Buffer, actor: string) {
    if (!this.d.config.releasePublicKey) return fail('FORBIDDEN', 'falta RELEASE_PUBLIC_KEY');
    if (data.length > this.d.config.releaseMaxBytes) return fail('TOO_LARGE');
    const { manifest, signature, m } = this.parse(releaseJson);
    if (m.size !== data.length || m.sha256 !== this.d.hasher.sha256Hex(data)) return fail('BAD_REQUEST', 'file does not match the manifest');
    const latest = this.d.releases.latest(m.kind);
    if ((latest && m.versionCode <= latest.versionCode) || this.d.releases.get(m.kind, m.versionCode)) {
      return fail('CONFLICT', 'version must be greater than the latest published');
    }
    if ((await this.d.blobs.totalBytes()) + data.length > this.d.config.storageMaxBytes) return fail('QUOTA');

    await this.d.blobs.put('releases', `${m.kind}-${m.versionCode}`, data);
    const now = this.d.clock.now();
    const r: Release = {
      kind: m.kind, version: m.version, versionCode: m.versionCode, file: m.file, size: m.size, sha256: m.sha256,
      manifest, signature, publishedAt: now,
    };
    this.d.releases.save(r);
    this.d.audit.append({ at: now, actor, action: 'release.publish', target: `${m.kind}-${m.versionCode}`, detail: m.version });
    for (const u of this.d.users.list()) {
      if (u.status === 'active') this.d.events.append(u.id, 'release', { kind: m.kind, version: m.version, versionCode: m.versionCode });
    }
    return { kind: m.kind, version: m.version, versionCode: m.versionCode, size: m.size, sha256: m.sha256 };
  }

  latest() {
    const view = (r?: Release) => (r ? { manifest: r.manifest, signature: r.signature } : null);
    return { firmware: view(this.d.releases.latest('firmware')), app: view(this.d.releases.latest('app')) };
  }

  async file(kind: unknown, code: unknown): Promise<Buffer> {
    if (!isKind(kind) || !isCode(code)) return fail('BAD_REQUEST');
    if (!this.d.releases.get(kind, code)) return fail('NOT_FOUND');
    const data = await this.d.blobs.get('releases', `${kind}-${code}`);
    if (!data) return fail('NOT_FOUND');
    return data;
  }

  list() {
    return this.d.releases.list().map(({ manifest: _m, signature: _s, ...r }) => r);
  }

  async remove(kind: unknown, code: unknown, actor: string): Promise<void> {
    if (!isKind(kind) || !isCode(code)) return fail('BAD_REQUEST');
    if (!this.d.releases.get(kind, code)) return fail('NOT_FOUND');
    await this.d.blobs.delete('releases', `${kind}-${code}`);
    this.d.releases.delete(kind, code);
    this.d.audit.append({ at: this.d.clock.now(), actor, action: 'release.delete', target: `${kind}-${code}` });
  }
}
