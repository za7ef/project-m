// Copyright © 2026 za7ef
// 2.3 accounts: a private login name (only its keyed hash is stored), a public @handle that can change,
// and an immutable internal user id so contacts survive handle changes.
import type { Database } from "bun:sqlite";

export const HANDLE_COOLDOWN_MS = 14 * 24 * 3600_000;
export const HANDLE_RESERVE_MS = 14 * 24 * 3600_000;
export const LOGIN_RE = /^[a-z0-9_.]{3,32}$/;

// every table/column that holds a handle (see rename)
const USERNAME_COLUMNS: [string, string][] = [
  ["users", "username"], ["prekeys", "username"], ["messages", "recipient"], ["messages", "sender"],
  ["contacts", "owner"], ["contacts", "peer"], ["requests", "sender"], ["requests", "recipient"],
  ["sessions", "username"], ["backups", "username"], ["blocks", "owner"], ["blocks", "peer"],
  ["profiles", "username"], ["blobs", "owner"], ["blob_access", "username"], ["group_members", "username"],
  ["statuses", "owner"], ["status_audience", "username"],
  ["reports", "reporter"], ["reports", "target"], ["notices", "recipient"], ["invites", "used_by"],
];

export const newUid = () => Buffer.from(crypto.getRandomValues(new Uint8Array(16))).toString("hex");

export class Accounts {
  constructor(private db: Database, private pepper: string) {
    db.exec("CREATE TABLE IF NOT EXISTS reserved_handles (handle TEXT PRIMARY KEY, uid TEXT NOT NULL, until INTEGER NOT NULL)");
    const cols = (db.query("PRAGMA table_info(users)").all() as { name: string }[]).map((c) => c.name);
    for (const [c, t] of [["uid", "TEXT"], ["login_hash", "TEXT"], ["handle_changed_at", "INTEGER"]])
      if (!cols.includes(c)) db.exec(`ALTER TABLE users ADD COLUMN ${c} ${t}`);
    // migration: existing accounts get an id, and their current username becomes their login name too
    const q = db.query("UPDATE users SET uid = COALESCE(uid, ?), login_hash = COALESCE(login_hash, ?) WHERE username = ?");
    for (const r of db.query("SELECT username FROM users WHERE uid IS NULL OR login_hash IS NULL").all() as { username: string }[])
      q.run(newUid(), this.loginHash(r.username), r.username);
    db.exec("CREATE UNIQUE INDEX IF NOT EXISTS users_uid ON users(uid)");
    db.exec("CREATE UNIQUE INDEX IF NOT EXISTS users_login ON users(login_hash)");
  }

  /** Keyed hash: the server never stores the login name itself. */
  loginHash(login: string) { return new Bun.CryptoHasher("sha256", this.pepper).update("login:" + login.toLowerCase()).digest("hex"); }

  byLogin(login: string) {
    return this.db.query("SELECT username, uid FROM users WHERE login_hash = ?").get(this.loginHash(login)) as { username: string; uid: string } | null;
  }
  loginTaken(login: string) { return !!this.byLogin(login); }
  row(username: string) {
    return this.db.query("SELECT uid, handle_changed_at FROM users WHERE username = ?").get(username) as { uid: string; handle_changed_at: number | null } | null;
  }
  setIdentity(username: string, login: string) {
    this.db.query("UPDATE users SET uid = ?, login_hash = ? WHERE username = ?").run(newUid(), this.loginHash(login), username);
  }

  /** Free for this uid: no live account, and not reserved by somebody else. */
  handleAvailable(handle: string, uid: string | null = null): boolean {
    if (this.db.query("SELECT 1 FROM users WHERE username = ?").get(handle)) return false;
    const r = this.db.query("SELECT uid, until FROM reserved_handles WHERE handle = ?").get(handle) as { uid: string; until: number } | null;
    if (!r || r.until < Date.now()) return true;
    return uid !== null && r.uid === uid;
  }
  reserve(handle: string, uid: string) {
    this.db.query("INSERT OR REPLACE INTO reserved_handles (handle, uid, until) VALUES (?, ?, ?)").run(handle, uid, Date.now() + HANDLE_RESERVE_MS);
  }
  purge() { this.db.query("DELETE FROM reserved_handles WHERE until < ?").run(Date.now()); }

  /** Renames everywhere in one transaction; the uid never changes. The old handle is reserved for its owner. */
  rename(oldName: string, newName: string, uid: string) {
    const tables = new Set((this.db.query("SELECT name FROM sqlite_master WHERE type = 'table'").all() as { name: string }[]).map((r) => r.name));
    this.db.transaction(() => {
      this.db.exec("PRAGMA defer_foreign_keys = ON");
      for (const [t, c] of USERNAME_COLUMNS) if (tables.has(t)) this.db.query(`UPDATE ${t} SET ${c} = ? WHERE ${c} = ?`).run(newName, oldName);
      this.db.query("UPDATE users SET handle_changed_at = ? WHERE username = ?").run(Date.now(), newName);
      this.db.query("DELETE FROM reserved_handles WHERE handle = ?").run(newName);
      this.reserve(oldName, uid);
    })();
  }
}
