// Key → object table in memory, saved as JSON on the volume with atomic writes
// (temporary file + fsync + rename) and 0600 permissions. Without a file, memory only (tests).
import { closeSync, existsSync, fsyncSync, mkdirSync, openSync, readFileSync, renameSync, writeSync } from 'node:fs';
import { dirname } from 'node:path';

export function atomicWrite(file: string, content: string): void {
  mkdirSync(dirname(file), { recursive: true, mode: 0o700 });
  const tmp = `${file}.tmp-${process.pid}`;
  const fd = openSync(tmp, 'w', 0o600);
  try {
    writeSync(fd, content);
    fsyncSync(fd);
  } finally {
    closeSync(fd);
  }
  renameSync(tmp, file);
}

export class JsonTable<T> {
  private readonly rows = new Map<string, T>();

  constructor(private readonly file?: string) {
    if (file && existsSync(file)) {
      const data = JSON.parse(readFileSync(file, 'utf8')) as Record<string, T>;
      for (const [k, v] of Object.entries(data)) this.rows.set(k, v);
    }
  }

  get(key: string): T | undefined {
    const v = this.rows.get(key);
    return v === undefined ? undefined : structuredClone(v);   // copies: nobody changes the table by accident
  }
  values(): T[] { return [...this.rows.values()].map((v) => structuredClone(v)); }
  has(key: string): boolean { return this.rows.has(key); }
  set(key: string, value: T): void { this.rows.set(key, structuredClone(value)); this.flush(); }
  delete(key: string): void { if (this.rows.delete(key)) this.flush(); }
  update(mutate: (rows: Map<string, T>) => boolean): void { if (mutate(this.rows)) this.flush(); }

  private flush(): void {
    if (!this.file) return;
    atomicWrite(this.file, JSON.stringify(Object.fromEntries(this.rows)));
  }
}
