// File store (gift envelopes and releases). Names are checked against an allow-list
// and the final path is checked again so it can never leave its folder.
import { mkdir, readFile, rename, rm, readdir, stat, writeFile } from 'node:fs/promises';
import { join, resolve, sep } from 'node:path';
import type { BlobNamespace, BlobStore } from '../../ports/outbound';
import { ID_RE } from '../../domain/ids';

const NAMES: Record<BlobNamespace, RegExp> = { gifts: ID_RE, releases: /^(firmware|app)-\d{1,9}$/ };

function check(ns: BlobNamespace, id: string): void {
  const re = NAMES[ns];
  if (!re || typeof id !== 'string' || !re.test(id)) throw new Error('invalid file name');
}

export class FileBlobStore implements BlobStore {
  private readonly root: string;
  constructor(dir: string) { this.root = resolve(dir); }

  private path(ns: BlobNamespace, id: string): string {
    check(ns, id);
    const p = resolve(join(this.root, ns, id));
    if (!p.startsWith(this.root + sep)) throw new Error('path outside the store');
    return p;
  }

  async put(ns: BlobNamespace, id: string, data: Buffer) {
    const p = this.path(ns, id);
    await mkdir(join(this.root, ns), { recursive: true, mode: 0o700 });
    const tmp = `${p}.tmp`;
    await writeFile(tmp, data, { mode: 0o600, flush: true });
    await rename(tmp, p);
  }
  async get(ns: BlobNamespace, id: string) {
    try { return await readFile(this.path(ns, id)); } catch (e) {
      if ((e as NodeJS.ErrnoException).code === 'ENOENT') return undefined;
      throw e;
    }
  }
  async delete(ns: BlobNamespace, id: string) { await rm(this.path(ns, id), { force: true }); }
  async totalBytes() {
    let total = 0;
    for (const ns of Object.keys(NAMES)) {
      const dir = join(this.root, ns);
      let names: string[] = [];
      try { names = await readdir(dir); } catch { continue; }
      for (const n of names) total += (await stat(join(dir, n))).size;
    }
    return total;
  }
}

export class MemoryBlobStore implements BlobStore {
  private m = new Map<string, Buffer>();
  async put(ns: BlobNamespace, id: string, data: Buffer) { check(ns, id); this.m.set(`${ns}/${id}`, Buffer.from(data)); }
  async get(ns: BlobNamespace, id: string) { check(ns, id); const v = this.m.get(`${ns}/${id}`); return v ? Buffer.from(v) : undefined; }
  async delete(ns: BlobNamespace, id: string) { check(ns, id); this.m.delete(`${ns}/${id}`); }
  async totalBytes() { let t = 0; for (const v of this.m.values()) t += v.length; return t; }
}
