// Encrypted attachment store (Phase 1.5): the server keeps only ciphertext. The key, file type and name
// travel inside the PM1 end-to-end message. Blobs are deleted once every recipient has downloaded them,
// or after 30 days at most.
import { Database } from "bun:sqlite";
import { mkdirSync, rmSync, existsSync } from "node:fs";
import { join } from "node:path";

export const MAX_BLOB = 100 * 1024 * 1024;            // 100 MB of ciphertext per attachment
export const USER_QUOTA = 1024 * 1024 * 1024;         // 1 GB of undelivered attachments per sender
export const BLOB_TTL_MS = 30 * 24 * 3600 * 1000;
export const MAX_RECIPIENTS = 256; // 2.4: a whole group (max 256 members)

export class BlobStore {
  constructor(private db: Database, private dir: string) {
    mkdirSync(dir, { recursive: true });
    db.exec(`
      CREATE TABLE IF NOT EXISTS blobs (
        id TEXT PRIMARY KEY, owner TEXT NOT NULL, size INTEGER NOT NULL, created INTEGER NOT NULL
      );
      CREATE TABLE IF NOT EXISTS blob_access (
        blob TEXT NOT NULL REFERENCES blobs(id) ON DELETE CASCADE,
        username TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (blob, username)
      );
      CREATE INDEX IF NOT EXISTS blobs_owner ON blobs(owner);
      CREATE INDEX IF NOT EXISTS blob_access_user ON blob_access(username, blob);
    `);
  }

  private path(id: string) { return join(this.dir, id); }

  usedBy(owner: string): number {
    return (this.db.query("SELECT COALESCE(SUM(size),0) AS s FROM blobs WHERE owner=?").get(owner) as any).s;
  }

  /** 2.14: the quota check and the row are one transaction (parallel uploads can't overshoot the quota).
   *  Returns null when the upload would pass `quota`. The file is written after the row is reserved. */
  async put(owner: string, recipients: string[], data: Uint8Array, quota = USER_QUOTA): Promise<string | null> {
    const id = Buffer.from(crypto.getRandomValues(new Uint8Array(16))).toString("hex");
    const ok = this.db.transaction(() => {
      const used = (this.db.query("SELECT COALESCE(SUM(size),0) AS s FROM blobs WHERE owner=?").get(owner) as any).s as number;
      if (used + data.length > quota) return false;
      this.db.query("INSERT INTO blobs (id, owner, size, created) VALUES (?,?,?,?)").run(id, owner, data.length, Date.now());
      for (const r of recipients) this.db.query("INSERT OR IGNORE INTO blob_access (blob, username) VALUES (?,?)").run(id, r);
      return true;
    }).immediate();
    if (!ok) return null;
    try { await Bun.write(this.path(id), data); } catch (e) { this.remove(id); throw e; }
    return id;
  }

  /** Owner of the blob if `user` may download it, else null. */
  access(id: string, user: string): string | null {
    const r = this.db.query("SELECT b.owner FROM blobs b JOIN blob_access a ON a.blob=b.id WHERE b.id=? AND a.username=?").get(id, user) as any;
    return r ? r.owner : null;
  }

  file(id: string) { return Bun.file(this.path(id)); }

  /** Recipient confirms the download; the blob is removed when nobody is left. */
  done(id: string, user: string) {
    this.db.query("UPDATE blob_access SET done=1 WHERE blob=? AND username=?").run(id, user);
    const left = (this.db.query("SELECT COUNT(*) AS n FROM blob_access WHERE blob=? AND done=0").get(id) as any).n;
    if (left === 0) this.remove(id);
  }

  remove(id: string) {
    this.db.query("DELETE FROM blobs WHERE id=?").run(id);
    rmSync(this.path(id), { force: true });
  }

  /** Access between two users ends (remove, block): drop pending blobs sent between them. */
  revokeBetween(a: string, b: string) {
    for (const [o, u] of [[a, b], [b, a]]) {
      const rows = this.db.query("SELECT a.blob FROM blob_access a JOIN blobs b ON b.id=a.blob WHERE b.owner=? AND a.username=?").all(o, u) as any[];
      for (const r of rows) this.done(r.blob, u);
    }
  }

  deleteOwner(owner: string) {
    for (const r of this.db.query("SELECT id FROM blobs WHERE owner=?").all(owner) as any[]) this.remove(r.id);
    for (const r of this.db.query("SELECT blob FROM blob_access WHERE username=?").all(owner) as any[]) this.done(r.blob, owner);
  }

  purge(now = Date.now()) {
    for (const r of this.db.query("SELECT id FROM blobs WHERE created < ?").all(now - BLOB_TTL_MS) as any[]) this.remove(r.id);
  }

  exists(id: string) { return existsSync(this.path(id)); }
}
