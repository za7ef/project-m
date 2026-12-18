// Copyright © 2026 za7ef
// 2.9 administration: an owner-only admin app signs every request with a device key (P-256, Secure Enclave, Face ID).
// The server stores only the admin's public keys. Problem/abuse reports are sealed on the reporter's device to the
// admin's X25519 key (HPKE), so the server keeps ciphertext it cannot read.
import type { Database } from "bun:sqlite";
import { readFileSync, statSync, readdirSync } from "node:fs";
import { join } from "node:path";

export const REPORT_KINDS = ["problem", "user"] as const;
export const REPORT_STATUSES = ["new", "progress", "solved", "rejected", "closed"] as const;
export const MAX_REPORT_B64 = 2 * 1024 * 1024;   // sealed report incl. an optional screenshot
export const MAX_NOTICE_TEXT = 2000;
const SIG_WINDOW_MS = 5 * 60_000;
export const RESOLVED_TTL_MS = 30 * 24 * 3600 * 1000;

const b64 = /^[A-Za-z0-9+/=]+$/;
export const isB64 = (s: unknown, max: number): s is string => typeof s === "string" && s.length > 0 && s.length <= max && b64.test(s);

/** What a restricted account can't do. */
export const RESTRICTIONS = ["dm_strangers", "add_contacts", "create_groups", "post_status", "calls", "media"] as const;
export type Restriction = (typeof RESTRICTIONS)[number];

export class Admin {
  private nonces = new Map<string, number>();

  constructor(private db: Database) {
    db.exec(`
      CREATE TABLE IF NOT EXISTS reports (
        id TEXT PRIMARY KEY, kind TEXT NOT NULL, reporter TEXT NOT NULL, target TEXT,
        sealed TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'new', ts INTEGER NOT NULL, updated INTEGER NOT NULL
      );
      CREATE INDEX IF NOT EXISTS reports_status ON reports(status, ts);
      CREATE TABLE IF NOT EXISTS notices (
        id INTEGER PRIMARY KEY AUTOINCREMENT, recipient TEXT, kind TEXT NOT NULL,
        text TEXT, sealed TEXT, report_id TEXT, ts INTEGER NOT NULL
      );
      CREATE INDEX IF NOT EXISTS notices_recipient ON notices(recipient, id);
      CREATE TABLE IF NOT EXISTS invites (code TEXT PRIMARY KEY, created INTEGER NOT NULL, used_by TEXT, used_at INTEGER);
      CREATE TABLE IF NOT EXISTS banned_devices (hash TEXT PRIMARY KEY, username TEXT NOT NULL, ts INTEGER NOT NULL);
    `);
    const cols = (db.query("PRAGMA table_info(users)").all() as { name: string }[]).map((c) => c.name);
    for (const [c, t] of [["state", "TEXT"], ["state_until", "INTEGER"], ["must_rename", "INTEGER"],
      ["state_reason", "TEXT"], ["state_at", "INTEGER"], ["restrict_flags", "TEXT"], ["restrict_until", "INTEGER"], ["device", "TEXT"]])
      if (!cols.includes(c)) db.exec(`ALTER TABLE users ADD COLUMN ${c} ${t}`);
    // 2.9.1: which admin box key each report is sealed to, and a staged copy re-sealed for a phone transfer
    const rcols = (db.query("PRAGMA table_info(reports)").all() as { name: string }[]).map((c) => c.name);
    for (const c of ["box", "sealed_next", "next_box"]) if (!rcols.includes(c)) db.exec(`ALTER TABLE reports ADD COLUMN ${c} TEXT`);
    // 2.9.2: a status-change notice carries the new status (text stays NULL so 2.9/1.8 clients skip it)
    const ncols = (db.query("PRAGMA table_info(notices)").all() as { name: string }[]).map((c) => c.name);
    if (!ncols.includes("status")) db.exec("ALTER TABLE notices ADD COLUMN status TEXT");
    const cur = this.boxFp();
    if (cur) db.query("UPDATE reports SET box = ? WHERE box IS NULL").run(cur);
  }

  meta(k: string): string | null {
    return (this.db.query("SELECT v FROM meta WHERE k = ?").get(k) as { v: string } | null)?.v ?? null;
  }
  setMeta(k: string, v: string) { this.db.query("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)").run(k, v); }

  // ---- keys ----
  enrolled() { return !!this.meta("admin_sign_pub"); }
  boxPub() { return this.meta("admin_box_pub"); }
  /** Trust on first use: only while no admin key exists. Later changes must be signed by the current key. */
  setKeys(signPub: string, boxPub: string, event: "enroll" | "transfer" = "enroll") {
    this.setMeta("admin_sign_pub", signPub); this.setMeta("admin_box_pub", boxPub)
    this.setMeta("admin_keys_at", String(Date.now())); this.setMeta("admin_keys_event", event)
    this.nonces.clear()
  }
  static fp(pubB64: string | null) {
    if (!pubB64) return null;
    return new Bun.CryptoHasher("sha256").update(Buffer.from(pubB64, "base64")).digest("hex").slice(0, 16);
  }
  signPubRaw() { return this.meta("admin_sign_pub"); }
  signFp() { return Admin.fp(this.meta("admin_sign_pub")); }
  boxFp() { return Admin.fp(this.meta("admin_box_pub")); }
  keysInfo() { return { at: Number(this.meta("admin_keys_at") ?? 0) || null, event: this.meta("admin_keys_event"), signFp: this.signFp(), boxFp: this.boxFp() } }

  // ---- phone transfer: stage reports re-sealed to the new box key, swap them in at /rekey ----
  stageReseal(id: string, sealed: string, nextBox: string) {
    return this.db.query("UPDATE reports SET sealed_next = ?, next_box = ? WHERE id = ?").run(sealed, Admin.fp(nextBox), id).changes > 0;
  }
  /** Atomically: staged copies for this new key replace the old ciphertext; other staged copies are dropped. */
  rekey(signPub: string, boxPub: string) {
    const nfp = Admin.fp(boxPub);
    let moved = 0;
    this.db.transaction(() => {
      moved = this.db.query("UPDATE reports SET sealed = sealed_next, box = next_box WHERE next_box = ? AND sealed_next IS NOT NULL").run(nfp).changes;
      this.db.exec("UPDATE reports SET sealed_next = NULL, next_box = NULL");
      this.setKeys(signPub, boxPub, "transfer");
    })();
    const left = (this.db.query("SELECT COUNT(*) AS c FROM reports WHERE box IS NOT ? ").get(nfp) as { c: number }).c;
    return { resealed: moved, unreadable: left };
  }

  static validKeys(signPub: unknown, boxPub: unknown) {
    return isB64(signPub, 200) && Buffer.from(signPub, "base64").length === 65 && Buffer.from(signPub, "base64")[0] === 4 &&
      isB64(boxPub, 100) && Buffer.from(boxPub, "base64").length === 32;
  }

  static async verify(pubB64: string, message: string, sigB64: string): Promise<boolean> {
    try {
      const key = await crypto.subtle.importKey("raw", Buffer.from(pubB64, "base64"), { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
      const sig = Buffer.from(sigB64, "base64");
      if (sig.length !== 64) return false;
      return await crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, sig, new TextEncoder().encode(message));
    } catch { return false; }
  }

  /** Signed request: METHOD \n path?query \n ts \n nonce \n sha256(body). Fresh timestamp, single-use nonce. */
  async check(req: Request, url: URL, body: string): Promise<boolean> {
    const pub = this.meta("admin_sign_pub");
    const ts = Number(req.headers.get("x-admin-ts"));
    const nonce = req.headers.get("x-admin-nonce") ?? "";
    const sig = req.headers.get("x-admin-sig") ?? "";
    if (!pub || !Number.isFinite(ts) || Math.abs(Date.now() - ts) > SIG_WINDOW_MS || !/^[0-9a-f]{32}$/.test(nonce) || !isB64(sig, 100)) return false;
    for (const [n, t] of this.nonces) if (t < Date.now() - 2 * SIG_WINDOW_MS) this.nonces.delete(n);
    if (this.nonces.has(nonce)) return false;
    const hash = new Bun.CryptoHasher("sha256").update(body).digest("hex");
    const ok = await Admin.verify(pub, `${req.method}\n${url.pathname}${url.search}\n${ts}\n${nonce}\n${hash}`, sig);
    if (ok) this.nonces.set(nonce, Date.now());
    return ok;
  }

  // ---- registration ----
  registration(): "open" | "invite" | "closed" {
    const m = this.meta("registration");
    return m === "invite" || m === "closed" ? m : "open";
  }
  setRegistration(m: "open" | "invite" | "closed") { this.setMeta("registration", m); }
  makeInvites(n: number): string[] {
    const codes: string[] = [];
    const alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    for (let i = 0; i < n; i++) {
      const r = crypto.getRandomValues(new Uint8Array(8));
      const code = Array.from(r, (x) => alphabet[x % alphabet.length]).join("");
      this.db.query("INSERT INTO invites (code, created) VALUES (?, ?)").run(code, Date.now());
      codes.push(code);
    }
    return codes;
  }
  invites() { return this.db.query("SELECT code, created, used_by AS usedBy, used_at AS usedAt FROM invites ORDER BY created DESC LIMIT 200").all(); }
  deleteInvite(code: string) { return this.db.query("DELETE FROM invites WHERE code = ? AND used_by IS NULL").run(code).changes > 0; }
  inviteUsable(code: unknown): code is string {
    return typeof code === "string" && /^[A-Z0-9]{8}$/.test(code.toUpperCase()) &&
      !!this.db.query("SELECT 1 FROM invites WHERE code = ? AND used_by IS NULL").get(code.toUpperCase());
  }
  useInvite(code: string, by: string) { this.db.query("UPDATE invites SET used_by = ?, used_at = ? WHERE code = ?").run(by, Date.now(), code.toUpperCase()); }
  /** 2.14: take an unused code in one atomic step (two sign-ups can never share a code) */
  claimInvite(code: unknown, by: string): boolean {
    return typeof code === "string" && /^[A-Z0-9]{8}$/.test(code.toUpperCase()) &&
      this.db.query("UPDATE invites SET used_by = ?, used_at = ? WHERE code = ? AND used_by IS NULL").run(by, Date.now(), code.toUpperCase()).changes === 1;
  }
  /** give a claimed code back when the sign-up failed after claiming it */
  releaseInvite(code: unknown, by: string) {
    if (typeof code === "string") this.db.query("UPDATE invites SET used_by = NULL, used_at = NULL WHERE code = ? AND used_by = ?").run(code.toUpperCase(), by);
  }

  // ---- account state ----
  /** null = active. Expired suspensions are lifted on read. */
  stateOf(username: string): { state: "suspended" | "banned"; until: number | null; reason: string | null } | null {
    const r = this.db.query("SELECT state, state_until, state_reason FROM users WHERE username = ?").get(username) as { state: string | null; state_until: number | null; state_reason: string | null } | null;
    if (!r?.state) return null;
    // a ban with an end date is a temporary ban; both lift themselves on read once the time passes
    if (r.state_until && r.state_until < Date.now()) { this.setState(username, null, null); return null; }
    return { state: r.state as "suspended" | "banned", until: r.state_until, reason: r.state_reason };
  }
  setState(username: string, state: "suspended" | "banned" | null, until: number | null, reason: string | null = null) {
    this.db.query("UPDATE users SET state = ?, state_until = ?, state_reason = ?, state_at = ? WHERE username = ?")
      .run(state, until, state ? reason : null, state ? Date.now() : null, username);
    // a permanent ban also bans the account's device, so it can't just sign up again
    if (state === "banned" && until === null) {
      const d = this.deviceOf(username);
      if (d) this.db.query("INSERT OR REPLACE INTO banned_devices (hash, username, ts) VALUES (?,?,?)").run(d, username, Date.now());
    }
    if (state === null) this.db.query("DELETE FROM banned_devices WHERE username = ?").run(username);
  }
  banned() {
    return this.db.query(`SELECT username, state_until AS until, state_reason AS reason, state_at AS at FROM users
      WHERE state = 'banned' ORDER BY state_at DESC`).all() as { username: string; until: number | null; reason: string | null; at: number | null }[];
  }

  // ---- device (a hash of a random id the app keeps in its Keychain; survives reinstall, not a hardware id) ----
  setDevice(username: string, hash: unknown) {
    if (typeof hash === "string" && /^[a-f0-9]{64}$/.test(hash)) this.db.query("UPDATE users SET device = ? WHERE username = ?").run(hash, username);
  }
  deviceOf(username: string) { return (this.db.query("SELECT device FROM users WHERE username = ?").get(username) as { device: string | null } | null)?.device ?? null; }
  /** 2.14: true when at least one device is banned (then sign-ups must say which device they come from) */
  anyDeviceBanned() { return !!this.db.query("SELECT 1 FROM banned_devices LIMIT 1").get(); }
  deviceBanned(hash: unknown) { return typeof hash === "string" && !!this.db.query("SELECT 1 FROM banned_devices WHERE hash = ?").get(hash); }

  // ---- partial restrictions ----
  restrictionsOf(username: string): { flags: string[]; until: number | null } | null {
    const r = this.db.query("SELECT restrict_flags AS f, restrict_until AS u FROM users WHERE username = ?").get(username) as { f: string | null; u: number | null } | null;
    if (!r?.f) return null;
    if (r.u && r.u < Date.now()) { this.setRestrictions(username, [], null); return null; }
    return { flags: r.f.split(","), until: r.u };
  }
  restricted(username: string, flag: Restriction) { return this.restrictionsOf(username)?.flags.includes(flag) ?? false; }
  setRestrictions(username: string, flags: string[], until: number | null) {
    const f = flags.filter((x) => (RESTRICTIONS as readonly string[]).includes(x));
    this.db.query("UPDATE users SET restrict_flags = ?, restrict_until = ? WHERE username = ?").run(f.length ? f.join(",") : null, f.length ? until : null, username);
  }
  mustRename(username: string) {
    return ((this.db.query("SELECT must_rename FROM users WHERE username = ?").get(username) as { must_rename: number | null } | null)?.must_rename ?? 0) === 1;
  }
  setMustRename(username: string, v: boolean) { this.db.query("UPDATE users SET must_rename = ? WHERE username = ?").run(v ? 1 : 0, username); }

  // ---- reports ----
  addReport(kind: string, reporter: string, target: string | null, sealed: string) {
    const id = Buffer.from(crypto.getRandomValues(new Uint8Array(16))).toString("hex");
    this.db.query("INSERT INTO reports (id, kind, reporter, target, sealed, status, ts, updated, box) VALUES (?,?,?,?,?,'new',?,?,?)")
      .run(id, kind, reporter, target, sealed, Date.now(), Date.now(), this.boxFp());
    return id;
  }
  reportsSince(reporter: string, ms: number) {
    return (this.db.query("SELECT COUNT(*) AS c FROM reports WHERE reporter = ? AND ts > ?").get(reporter, Date.now() - ms) as { c: number }).c;
  }
  reports(status: string | null, kind: string | null) {
    return this.db.query(`SELECT id, kind, reporter, target, status, ts, updated, length(sealed) AS size, (box IS ?3) AS readable FROM reports
      WHERE (?1 IS NULL OR status = ?1) AND (?2 IS NULL OR kind = ?2) ORDER BY ts DESC LIMIT 300`).all(status, kind, this.boxFp())
      .map((r: any) => ({ ...r, readable: r.readable === 1 }));
  }
  report(id: string) {
    const r = this.db.query("SELECT id, kind, reporter, target, sealed, status, ts, updated, box FROM reports WHERE id = ?").get(id) as any;
    if (!r) return null;
    const { box, ...rest } = r;
    return { ...rest, readable: box === this.boxFp() };
  }
  setReportStatus(id: string, status: string) {
    return this.db.query("UPDATE reports SET status = ?, updated = ? WHERE id = ?").run(status, Date.now(), id).changes > 0;
  }
  deleteReport(id: string) { return this.db.query("DELETE FROM reports WHERE id = ?").run(id).changes > 0; }
  reportCounts() {
    return Object.fromEntries((this.db.query("SELECT status, COUNT(*) AS c FROM reports GROUP BY status").all() as { status: string; c: number }[]).map((r) => [r.status, r.c]));
  }

  /** 2.12 data minimization: resolved reports (solved/rejected/closed) and their replies are deleted 30 days after the
   *  last status change; personal notices after 30 days; used invite codes after 30 days. Open reports stay. */
  purge(now = Date.now()) {
    const cut = now - RESOLVED_TTL_MS;
    this.db.transaction(() => {
      this.db.query(`DELETE FROM notices WHERE report_id IN (SELECT id FROM reports WHERE status IN ('solved','rejected','closed') AND updated < ?)`).run(cut);
      this.db.query("DELETE FROM reports WHERE status IN ('solved','rejected','closed') AND updated < ?").run(cut);
      this.db.query("DELETE FROM notices WHERE recipient IS NOT NULL AND ts < ?").run(cut);
      this.db.query("DELETE FROM invites WHERE used_by IS NOT NULL AND used_at < ?").run(cut);
    })();
  }

  // ---- notices (announcements to everyone, sealed replies to one reporter) ----
  addNotice(recipient: string | null, kind: "announce" | "reply" | "status", text: string | null, sealed: string | null, reportId: string | null, status: string | null = null) {
    const ts = Date.now();
    const r = this.db.query("INSERT INTO notices (recipient, kind, text, sealed, report_id, ts, status) VALUES (?,?,?,?,?,?,?)").run(recipient, kind, text, sealed, reportId, ts, status);
    return { id: Number(r.lastInsertRowid), kind, text, sealed, reportId, ts, status };
  }
  /** 2.9.2: changes the status and, if it really changed, tells the reporter (only them). Returns the notice or null. */
  changeReportStatus(id: string, status: string) {
    const r = this.db.query("SELECT reporter, status FROM reports WHERE id = ?").get(id) as { reporter: string; status: string } | null;
    if (!r || r.status === status) return null;
    this.setReportStatus(id, status);
    return { to: r.reporter, notice: this.addNotice(r.reporter, "status", null, null, id, status) };
  }
  /** 2.9.2: the reporter's own reports only, for refreshing the status pills. */
  reportStatusesOf(username: string) {
    return this.db.query("SELECT id, status, updated FROM reports WHERE reporter = ? ORDER BY ts DESC LIMIT 500").all(username);
  }
  noticesFor(username: string, since: number) {
    return this.db.query(`SELECT id, kind, text, sealed, report_id AS reportId, ts, status FROM notices
      WHERE id > ? AND (recipient IS NULL OR recipient = ?) ORDER BY id LIMIT 200`).all(since, username);
  }
  announcements() {
    return this.db.query("SELECT id, text, ts FROM notices WHERE recipient IS NULL ORDER BY id DESC LIMIT 100").all();
  }
  deleteNotice(id: number) { return this.db.query("DELETE FROM notices WHERE id = ? AND recipient IS NULL").run(id).changes > 0; }
  repliesTo(reportId: string) {
    return this.db.query("SELECT id, sealed, ts FROM notices WHERE report_id = ? ORDER BY id").all(reportId);
  }
}

// ---- host and backup status ----
// The «hostinfo» sidecar (deploy/hostinfo.sh) writes a plain-text snapshot of the host's backup jobs into the data
// volume every 10 minutes. Lines: CRON|<entry>  TIMER|<name>  FILE|<path>|<mtime s>|<size>  LOG|<path>|<line>  DISK|<used%>|<avail KB>
export function hostInfo(dataDir: string) {
  const path = join(dataDir, "hostinfo.txt");
  let text = "";
  let at: number | null = null;
  try { text = readFileSync(path, "utf8"); at = statSync(path).mtimeMs; } catch { return { available: false } as const; }
  const cron: string[] = [], timers: string[] = [], files: { path: string; mtime: number; size: number }[] = [], log: string[] = [];
  let disk: { usedPercent: number; availKB: number } | null = null;
  for (const line of text.split("\n")) {
    const p = line.split("|");
    if (p[0] === "CRON" && p[1]) cron.push(p.slice(1).join("|").slice(0, 400));
    else if (p[0] === "TIMER" && p[1]) timers.push(p[1].slice(0, 200));
    else if (p[0] === "FILE" && p.length >= 4) files.push({ path: p[1].slice(0, 300), mtime: Number(p[2]) * 1000, size: Number(p[3]) });
    else if (p[0] === "LOG" && p.length >= 3) log.push(p.slice(2).join("|").slice(0, 400));
    else if (p[0] === "DISK" && p.length >= 3) disk = { usedPercent: Number(p[1]), availKB: Number(p[2]) };
  }
  files.sort((a, b) => b.mtime - a.mtime);
  const newest = files[0]?.mtime ?? null;
  return {
    available: true, snapshotAt: at, cron, timers, files: files.slice(0, 30), log: log.slice(-40), disk,
    lastBackupActivity: newest,
    // daily job: anything backup-related touched in the last 26 hours counts as healthy
    healthy: !!newest && Date.now() - newest < 26 * 3600_000,
  };
}

export function dirSize(dir: string): number {
  let total = 0;
  try {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      const p = join(dir, e.name);
      if (e.isDirectory()) total += dirSize(p);
      else if (e.isFile()) try { total += statSync(p).size; } catch {}
    }
  } catch {}
  return total;
}
