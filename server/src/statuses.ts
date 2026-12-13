// Copyright © 2026 za7ef
// 2.5 statuses («التحديثات»): encrypted 24-hour posts. The server stores ciphertext and an audience list only;
// each status has its own random key, sent to the audience inside PM1 messages.
import type { Database } from "bun:sqlite";
import { randomBytes } from "node:crypto";

export const STATUS_TTL_MS = 24 * 3600_000;
export const MAX_STATUS = 16 * 1024 * 1024;     // ciphertext, a ~30 s compressed video fits
export const MAX_ACTIVE = 30;                   // per owner
export const MAX_AUDIENCE = 1000;
export const STATUS_ID_RE = /^[0-9a-f]{32}$/;

export class Statuses {
  constructor(private db: Database) {
    db.exec(`CREATE TABLE IF NOT EXISTS statuses (
      id TEXT PRIMARY KEY, owner TEXT NOT NULL, created INTEGER NOT NULL, expires INTEGER NOT NULL, data BLOB NOT NULL)`);
    db.exec("CREATE INDEX IF NOT EXISTS statuses_owner ON statuses(owner)");
    db.exec(`CREATE TABLE IF NOT EXISTS status_audience (
      id TEXT NOT NULL, username TEXT NOT NULL, PRIMARY KEY (id, username))`);
  }

  active(owner: string, now = Date.now()): number {
    return (this.db.query("SELECT COUNT(*) AS n FROM statuses WHERE owner = ? AND expires > ?").get(owner, now) as { n: number }).n;
  }

  create(owner: string, data: Uint8Array, audience: string[], now = Date.now()) {
    const id = randomBytes(16).toString("hex");
    const expires = now + STATUS_TTL_MS;
    this.db.transaction(() => {
      this.db.query("INSERT INTO statuses (id, owner, created, expires, data) VALUES (?,?,?,?,?)").run(id, owner, now, expires, data);
      const ins = this.db.query("INSERT OR IGNORE INTO status_audience (id, username) VALUES (?,?)");
      for (const u of audience) ins.run(id, u);
    })();
    return { id, created: now, expires };
  }

  /** The owner of a live status the user may read, or null. */
  readable(id: string, user: string, now = Date.now()): string | null {
    const r = this.db.query("SELECT owner FROM statuses WHERE id = ? AND expires > ?").get(id, now) as { owner: string } | null;
    if (!r) return null;
    if (r.owner === user) return r.owner;
    return this.db.query("SELECT 1 FROM status_audience WHERE id = ? AND username = ?").get(id, user) ? r.owner : null;
  }

  data(id: string): Uint8Array | null {
    return (this.db.query("SELECT data FROM statuses WHERE id = ?").get(id) as { data: Uint8Array } | null)?.data ?? null;
  }

  owner(id: string): string | null {
    return (this.db.query("SELECT owner FROM statuses WHERE id = ?").get(id) as { owner: string } | null)?.owner ?? null;
  }

  remove(id: string) {
    this.db.query("DELETE FROM status_audience WHERE id = ?").run(id);
    this.db.query("DELETE FROM statuses WHERE id = ?").run(id);
  }

  /** Removing or blocking a contact: neither side keeps access to the other's statuses. */
  revokeBetween(a: string, b: string) {
    this.db.query("DELETE FROM status_audience WHERE username = ? AND id IN (SELECT id FROM statuses WHERE owner = ?)").run(b, a);
    this.db.query("DELETE FROM status_audience WHERE username = ? AND id IN (SELECT id FROM statuses WHERE owner = ?)").run(a, b);
  }

  deleteOwner(owner: string) {
    this.db.query("DELETE FROM status_audience WHERE id IN (SELECT id FROM statuses WHERE owner = ?)").run(owner);
    this.db.query("DELETE FROM status_audience WHERE username = ?").run(owner);
    this.db.query("DELETE FROM statuses WHERE owner = ?").run(owner);
  }

  purge(now = Date.now()) {
    this.db.query("DELETE FROM status_audience WHERE id IN (SELECT id FROM statuses WHERE expires <= ?)").run(now);
    this.db.query("DELETE FROM statuses WHERE expires <= ?").run(now);
  }
}
