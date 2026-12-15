// Copyright © 2026 za7ef
// 2.4 group chats. The server knows only an opaque group id, the member list and roles (needed for fan-out
// and admin rules). Name, photo and every message are end-to-end encrypted on the devices (Sender Keys).
import type { Database } from "bun:sqlite";

export const MAX_MEMBERS = 256;
export const GID_RE = /^[0-9a-f]{32}$/;
const MAX_STATE = 1_500_000;

export type Member = { username: string; admin: boolean };

export class Groups {
  constructor(public db: Database) {
    db.exec(`CREATE TABLE IF NOT EXISTS groups (
      gid TEXT PRIMARY KEY, created INTEGER NOT NULL, admins_only INTEGER NOT NULL DEFAULT 0,
      state BLOB, state_updated INTEGER)`);
    db.exec(`CREATE TABLE IF NOT EXISTS group_members (
      gid TEXT NOT NULL, username TEXT NOT NULL, admin INTEGER NOT NULL DEFAULT 0, joined INTEGER NOT NULL,
      PRIMARY KEY (gid, username))`);
    db.exec("CREATE INDEX IF NOT EXISTS group_members_user ON group_members(username)");
    try { db.exec("ALTER TABLE groups ADD COLUMN voice_off INTEGER NOT NULL DEFAULT 0"); } catch {}
  }

  create(owner: string, members: string[]): string {
    const gid = Buffer.from(crypto.getRandomValues(new Uint8Array(16))).toString("hex");
    const now = Date.now();
    this.db.transaction(() => {
      this.db.query("INSERT INTO groups (gid, created) VALUES (?, ?)").run(gid, now);
      this.db.query("INSERT INTO group_members (gid, username, admin, joined) VALUES (?, ?, 1, ?)").run(gid, owner, now);
      for (const m of members) if (m !== owner)
        this.db.query("INSERT OR IGNORE INTO group_members (gid, username, admin, joined) VALUES (?, ?, 0, ?)").run(gid, m, now);
    })();
    return gid;
  }

  exists(gid: string) { return !!this.db.query("SELECT 1 FROM groups WHERE gid = ?").get(gid); }

  members(gid: string): Member[] {
    return (this.db.query("SELECT username, admin FROM group_members WHERE gid = ? ORDER BY joined, username").all(gid) as { username: string; admin: number }[])
      .map((r) => ({ username: r.username, admin: r.admin === 1 }));
  }

  member(gid: string, u: string): Member | null {
    const r = this.db.query("SELECT username, admin FROM group_members WHERE gid = ? AND username = ?").get(gid, u) as { username: string; admin: number } | null;
    return r ? { username: r.username, admin: r.admin === 1 } : null;
  }

  count(gid: string) { return (this.db.query("SELECT COUNT(*) AS n FROM group_members WHERE gid = ?").get(gid) as { n: number }).n; }

  add(gid: string, users: string[]) {
    const now = Date.now();
    for (const u of users) this.db.query("INSERT OR IGNORE INTO group_members (gid, username, admin, joined) VALUES (?, ?, 0, ?)").run(gid, u, now);
  }

  /** Removes a member. If no admin is left, the longest-standing member becomes admin. Deletes empty groups. */
  remove(gid: string, u: string) {
    this.db.query("DELETE FROM group_members WHERE gid = ? AND username = ?").run(gid, u);
    if (this.count(gid) === 0) { this.db.query("DELETE FROM groups WHERE gid = ?").run(gid); return; }
    if (!this.db.query("SELECT 1 FROM group_members WHERE gid = ? AND admin = 1").get(gid))
      this.db.query("UPDATE group_members SET admin = 1 WHERE gid = ? AND username = (SELECT username FROM group_members WHERE gid = ? ORDER BY joined, username LIMIT 1)").run(gid, gid);
  }

  setAdmin(gid: string, u: string, admin: boolean) {
    this.db.query("UPDATE group_members SET admin = ? WHERE gid = ? AND username = ?").run(admin ? 1 : 0, gid, u);
  }

  adminsOnly(gid: string) { return (this.db.query("SELECT admins_only FROM groups WHERE gid = ?").get(gid) as { admins_only: number } | null)?.admins_only === 1; }
  voiceOff(gid: string) { return (this.db.query("SELECT voice_off FROM groups WHERE gid = ?").get(gid) as { voice_off: number } | null)?.voice_off === 1; }
  setVoiceOff(gid: string, on: boolean) { this.db.query("UPDATE groups SET voice_off = ? WHERE gid = ?").run(on ? 1 : 0, gid); }
  setAdminsOnly(gid: string, on: boolean) { this.db.query("UPDATE groups SET admins_only = ? WHERE gid = ?").run(on ? 1 : 0, gid); }

  putState(gid: string, blob: Uint8Array): boolean {
    if (blob.length === 0 || blob.length > MAX_STATE) return false;
    this.db.query("UPDATE groups SET state = ?, state_updated = ? WHERE gid = ?").run(blob, Date.now(), gid);
    return true;
  }
  state(gid: string) {
    return this.db.query("SELECT state, state_updated FROM groups WHERE gid = ?").get(gid) as { state: Uint8Array | null; state_updated: number | null } | null;
  }

  groupsOf(u: string) {
    const rows = this.db.query("SELECT g.gid, g.admins_only, g.voice_off, g.state_updated FROM groups g JOIN group_members m ON m.gid = g.gid WHERE m.username = ?").all(u) as { gid: string; admins_only: number; voice_off: number; state_updated: number | null }[];
    if (rows.length === 0) return [];
    // all members of all these groups in one query, same order as members()
    const all = this.db.query("SELECT gm.gid, gm.username, gm.admin FROM group_members gm WHERE gm.gid IN (SELECT gid FROM group_members WHERE username = ?) ORDER BY gm.gid, gm.joined, gm.username").all(u) as { gid: string; username: string; admin: number }[];
    const by = new Map<string, Member[]>();
    for (const r of all) { let l = by.get(r.gid); if (!l) by.set(r.gid, (l = [])); l.push({ username: r.username, admin: r.admin === 1 }); }
    return rows.map((r) => ({ gid: r.gid, adminsOnly: r.admins_only === 1, voiceOff: r.voice_off === 1, stateUpdated: r.state_updated ?? 0, members: by.get(r.gid) ?? [] }));
  }

  sharesGroup(a: string, b: string): boolean {
    return !!this.db.query("SELECT 1 FROM group_members x JOIN group_members y ON x.gid = y.gid WHERE x.username = ? AND y.username = ? LIMIT 1").get(a, b);
  }

  /** On account deletion: leave every group. Returns the groups that changed. */
  leaveAll(u: string): string[] {
    const gids = (this.db.query("SELECT gid FROM group_members WHERE username = ?").all(u) as { gid: string }[]).map((r) => r.gid);
    for (const g of gids) this.remove(g, u);
    return gids;
  }
}

export { MAX_STATE };
