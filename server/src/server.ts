// خادم Project M: تسجيل المفاتيح العامة، توزيع حزم المفاتيح، وتخزين الرسائل المشفّرة وتمريرها.
// مصمَّم ليستوعب المراحل القادمة: نوع "relay" يمرّر إشارات WebRTC (المرحلة 2) ورسائل الألعاب (المرحلة 4) لحظياً دون تخزين.
import { Store, type PreKey, type SignedPreKey } from "./db";
import { makeTicket, startRelay, TICKET_TTL_S, MAX_SIDES, ROOM_SIDES } from "./relay";
import { Accounts, HANDLE_COOLDOWN_MS, LOGIN_RE } from "./accounts";
import { Groups, GID_RE, MAX_MEMBERS } from "./groups";
import { Statuses, MAX_STATUS, MAX_ACTIVE, MAX_AUDIENCE, STATUS_ID_RE } from "./statuses";
import { BlobStore, MAX_BLOB, MAX_RECIPIENTS, USER_QUOTA } from "./blobs";
import { Admin, hostInfo, dirSize, REPORT_KINDS, REPORT_STATUSES, MAX_REPORT_B64, MAX_NOTICE_TEXT, RESTRICTIONS, type Restriction } from "./admin";
import { statSync, statfsSync } from "node:fs";
import { checkHandle, setExtraFile } from "./names";
import { enrollTokenOf, enrollTokenValid } from "./enroll";
import { secReportAuthorized, readSecReport } from "./secreport";
import { loadavg, totalmem, freemem } from "node:os";
import { dirname, join } from "node:path";
import { tmpdir } from "node:os";

export const PROTOCOL_VERSION = 1;
const USERNAME_RE = /^[a-z0-9_]{3,24}$/;
const B64_RE = /^[A-Za-z0-9+/=]+$/;
const MAX_BODY_B64 = 256 * 1024; // حد أقصى لحجم الرسالة المشفّرة (المرحلة 1 نصوص فقط)
const MAX_PREKEYS_PER_UPLOAD = 200;
const MAX_OUTGOING_REQUESTS = 100; // حد للطلبات المعلّقة لمنع الإزعاج
const MAX_BACKUP_B64 = 12 * 1024 * 1024; // النسخة الاحتياطية المشفّرة: حتى 12MB بعد base64 (≈ 9MB مضغوطة)
const MIN_ITER = 100_000, MAX_ITER = 10_000_000;
const MESSAGE_TTL_MS = 30 * 24 * 3600 * 1000; // الرسائل غير المستلمة تُحذف بعد 30 يوماً

export async function sha256Hex(s: string): Promise<string> {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return Buffer.from(d).toString("hex");
}

function isB64(s: unknown, max = 4096): s is string {
  return typeof s === "string" && s.length > 0 && s.length <= max && B64_RE.test(s);
}
function isId(n: unknown): n is number {
  return Number.isInteger(n) && (n as number) >= 0 && (n as number) < 2 ** 31;
}
function validSpk(s: any): s is SignedPreKey {
  return s && isId(s.id) && isB64(s.pub) && isB64(s.sig);
}
function validPreKeys(a: any): a is PreKey[] {
  return Array.isArray(a) && a.length <= MAX_PREKEYS_PER_UPLOAD && a.every((p) => p && isId(p.id) && isB64(p.pub));
}
function newToken(): string {
  return Buffer.from(crypto.getRandomValues(new Uint8Array(32))).toString("base64url");
}
function validAuth(a: any): a is { key: string; salt: string; iterations: number } {
  return (
    a && isB64(a.key, 64) && Buffer.from(a.key, "base64").length === 32 && isB64(a.salt, 64) &&
    Buffer.from(a.salt, "base64").length >= 16 && Number.isInteger(a.iterations) && a.iterations >= MIN_ITER && a.iterations <= MAX_ITER
  );
}
// argon2id فوق مفتاح المصادقة المشتق على الجهاز (الخادم لا يرى كلمة المرور ولا مفتاح التشفير)
const hashAuth = (key: string) => Bun.password.hash(key, { algorithm: "argon2id", memoryCost: 19456, timeCost: 2 });

const PUBLIC_PAGES: Record<string, string> = { "/privacy": "privacy.html", "/privacy.html": "privacy.html", "/delete-account": "delete-account.html" };

function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { "content-type": "application/json" } });
}
/** 2.14: a JSON body that is a plain object, else null (null, arrays, numbers and broken JSON never reach a handler) */
/** 2.14: user input as text without calling its toString (objects like {"toString":null} would throw) */
export const str = (v: unknown): string => (typeof v === "string" ? v : typeof v === "number" && Number.isFinite(v) ? String(v) : "");
export function asObj(v: unknown): Record<string, any> | null {
  return v !== null && typeof v === "object" && !Array.isArray(v) ? (v as Record<string, any>) : null;
}
/** 2.16: largest request body allowed per route (bytes), checked from Content-Length before the body is read.
 *  Caddy enforces the same limits for chunked bodies (deploy/Caddyfile). */
export function bodyCap(method: string, path: string): number {
  const K = 64 * 1024;
  if (method === "GET" || method === "HEAD" || method === "DELETE" || method === "OPTIONS") return K;
  if (path === "/v1/blobs") return MAX_BLOB + K;
  if (path === "/v1/statuses") return MAX_STATUS + K;
  if (path === "/v1/backup") return MAX_BACKUP_B64 + K;
  if (path === "/v1/profile" || path.startsWith("/v1/groups/") || path === "/v1/reports") return 2_200_000 + K;
  if (path.startsWith("/v1/admin/")) return 2 * MAX_REPORT_B64 + K;
  return 1024 * 1024;
}
async function readObj(req: Request): Promise<Record<string, any> | null> {
  try { return asObj(await req.json()); } catch { return null; }
}
/** 2.14: per-user token bucket (WebSocket sends); refills `rate` per second up to `burst` */
export class TokenBucket {
  private b = new Map<string, { t: number; at: number }>();
  constructor(public burst: number, public rate: number) {}
  take(key: string, n = 1): boolean {
    const now = Date.now();
    const e = this.b.get(key) ?? { t: this.burst, at: now };
    e.t = Math.min(this.burst, e.t + ((now - e.at) / 1000) * this.rate); e.at = now;
    if (this.b.size > 50_000) for (const [k, v] of this.b) if (now - v.at > 60_000) this.b.delete(k);
    if (e.t < n) { this.b.set(key, e); return false; }
    e.t -= n; this.b.set(key, e); return true;
  }
}
export const WS_MAX_SOCKETS = 4;                       // per account (one device; extra sockets are stale reconnects)
export const QUEUE_MAX_BYTES = 200 * 1024 * 1024;      // undelivered ciphertext waiting for one recipient
export const QUEUE_MAX_MSGS = 20_000;
export const MAX_PREKEYS_STORED = 1000;

// محدِّد معدل بسيط لكل IP
export class RateLimiter {
  hits = new Map<string, { n: number; reset: number }>();
  private lastSweep = 0;
  constructor(public limit: number, public windowMs: number, public maxKeys = 100_000) {}
  // expired windows are dropped at most once per window; the map never holds more than maxKeys entries
  private sweep(now: number) {
    if (now - this.lastSweep < Math.min(this.windowMs, 60_000) && this.hits.size < this.maxKeys) return;
    this.lastSweep = now;
    for (const [k, v] of this.hits) if (v.reset < now) this.hits.delete(k);
    if (this.hits.size >= this.maxKeys) {
      let drop = this.hits.size - Math.floor(this.maxKeys * 0.9);
      for (const k of this.hits.keys()) { if (drop-- <= 0) break; this.hits.delete(k); }
    }
  }
  allow(key: string) {
    const now = Date.now();
    this.sweep(now);
    const h = this.hits.get(key);
    if (!h || h.reset < now) {
      this.hits.set(key, { n: 1, reset: now + this.windowMs });
      return true;
    }
    h.n++;
    return h.n <= this.limit;
  }
}

type WsData = { username: string; watching?: Set<string>; tokenHash?: string };

export function createServer(opts: { port: number; dbPath: string; hostname?: string; relayPort?: number; relayHost?: string; registerLimit?: number; loginIpLimit?: number; blobDir?: string; dataDir?: string; trustProxy?: boolean; allowLegacyRegister?: boolean; enrollCheck?: (token: string | null) => boolean }) {
  const store = new Store(opts.dbPath);
  // 2.2 profiles: one encrypted blob per user, readable by the owner and accepted contacts only
  // 2.11: sessions ended by a ban, kept only to tell the app "banned" (instead of a plain 401) until the ban ends
  store.db.exec("CREATE TABLE IF NOT EXISTS revoked_sessions (token_hash TEXT PRIMARY KEY, username TEXT NOT NULL, at INTEGER NOT NULL)");
  store.db.exec("CREATE TABLE IF NOT EXISTS profiles (username TEXT PRIMARY KEY, blob BLOB NOT NULL, updated INTEGER NOT NULL)");
  const MAX_PROFILE = 1_500_000;
  const blobs = new BlobStore(store.db, opts.blobDir ??
    (opts.dbPath === ":memory:" ? join(tmpdir(), "pm-blobs-" + crypto.randomUUID()) : join(dirname(opts.dbPath), "blobs")));
  const groups = new Groups(store.db);
  const statuses = new Statuses(store.db);
  const accounts = new Accounts(store.db, store.secret());
  const admin = new Admin(store.db);
  const dataDir = opts.dataDir ?? (opts.dbPath === ":memory:" ? join(tmpdir(), "pm-data-" + crypto.randomUUID()) : dirname(opts.dbPath));
  setExtraFile(join(dataDir, "blocked-words.txt"));   // 2.11: extra blocked/reserved words, editable on the server
  const blobDir = opts.blobDir ?? (opts.dbPath === ":memory:" ? null : join(dirname(opts.dbPath), "blobs"));
  const startedAt = Date.now();
  const adminLimiter = new RateLimiter(120, 60_000);
  const reportLimiter = new RateLimiter(10, 3600_000);
  const handleLimiter = new RateLimiter(60, 60_000);
  const sockets = new Map<string, Set<import("bun").ServerWebSocket<WsData>>>();
  const registerLimiter = new RateLimiter(opts.registerLimit ?? 10, 3600_000);
  const apiLimiter = new RateLimiter(300, 60_000);
  const loginIpLimiter = new RateLimiter(opts.loginIpLimit ?? 20, 15 * 60_000);
  const loginUserLimiter = new RateLimiter(10, 15 * 60_000);
  const pepper = store.secret();
  const relaySecret = pepper + ":relay";
  const relayPort = opts.relayPort ?? 3478;
  // pending calls: callId -> caller/callee, so only the invited contact can join as side 1
  // 1.9.23: a call is a room of up to MAX_SIDES people; side 0 started it. `gid` = a group voice chat (no ringing).
  // 1.9.24: a group voice chat is a space: a host, up to MAX_SIDES speakers, listeners up to ROOM_SIDES
  type Space = { host: string; speakers: Set<string>; hands: Set<string>; invited: Set<string>; muted: Set<string>; banned: Set<string> };
  type Room = { sides: Map<string, number>; at: number; gid?: string; touched: Map<string, number>; sp?: Space };
  const callInvites = new Map<string, Room>();
  const voiceRooms = new Map<string, string>();   // gid -> callIdHex of its live voice chat
  const freeSide = (r: Room) => { const used = new Set(r.sides.values()); for (let i = 1; i < MAX_SIDES; i++) if (!used.has(i)) return i; return -1; };
  /** who is in a group voice chat now: heard on the relay lately, or got a ticket in the last 30 s */
  async function roomPresent(callIdHex: string, r: Room): Promise<string[]> {
    const live = new Set((await relay).live(callIdHex));
    const out: string[] = [];
    for (const [u, s] of r.sides) if (live.has(s) || Date.now() - (r.touched.get(u) ?? 0) < 30_000) out.push(u);
    return out;
  }
  async function voiceState(gid: string) {
    const id = voiceRooms.get(gid), r = id ? callInvites.get(id) : undefined;
    if (!id || !r) return { gid, live: false, members: [] as string[] };
    const members = await roomPresent(id, r);
    if (members.length === 0) { endSpace(gid); return { gid, live: false, members }; }
    const sides: Record<string, number> = {};
    for (const u of members) sides[u] = r.sides.get(u)!;
    const sp = r.sp!, present = new Set(members);
    const only = (s: Set<string>) => [...s].filter((u) => present.has(u));
    return { gid, live: true, callId: id, members, sides, host: sp.host, speakers: only(sp.speakers), hands: only(sp.hands), invited: only(sp.invited), muted: only(sp.muted) };
  }
  /** the relay forwards only speakers who aren't muted by a host */
  async function applySpace(id: string, r: Room) {
    const sp = r.sp; if (!sp) return;
    const s: number[] = [];
    for (const u of sp.speakers) if (!sp.muted.has(u) && r.sides.has(u)) s.push(r.sides.get(u)!);
    (await relay).allow(id, s);
  }
  function endSpace(gid: string) {
    const id = voiceRooms.get(gid); if (!id) return;
    voiceRooms.delete(gid); callInvites.delete(id);
    relay.then((x) => x.allow(id, null));
  }
  /** someone left the space; a host leaving hands it to an admin still in it, or ends it */
  function dropFromSpace(gid: string, r: Room, u: string) {
    r.sides.delete(u); r.touched.delete(u);
    const sp = r.sp; if (!sp) return;
    sp.speakers.delete(u); sp.hands.delete(u); sp.invited.delete(u); sp.muted.delete(u);
    if (sp.host === u) {
      const next = [...r.sides.keys()].find((x) => groups.member(gid, x)?.admin);
      if (next) { sp.host = next; sp.speakers.add(next); } else endSpace(gid);
    }
  }
  async function pushVoice(gid: string) {
    const st = await voiceState(gid);
    for (const m of groups.members(gid)) pushTo(m.username, { t: "vchat", ...st });
  }
  setInterval(async () => {
    for (const gid of [...voiceRooms.keys()]) {
      const id = voiceRooms.get(gid)!, r = callInvites.get(id);
      const before = r?.sides.size ?? 0;
      if (r) for (const u of [...r.sides.keys()]) if (!(await roomPresent(id, r)).includes(u)) dropFromSpace(gid, r, u);
      if (r) await applySpace(id, r);
      if (!r || r.sides.size !== before) await pushVoice(gid);
    }
  }, 10_000).unref?.();

  function bearer(req: Request): string | null {
    const m = /^Bearer ([A-Za-z0-9_-]{32,128})$/.exec(req.headers.get("authorization") || "");
    return m ? m[1] : null;
  }
  async function auth(req: Request): Promise<string | null> {
    const t = bearer(req);
    return t ? store.userByTokenHash(await sha256Hex(t)) : null;
  }
  // live sockets follow their session (logout: that token; password change: every other token)
  function closeSockets(username: string, match: (h: string | undefined) => boolean, reason = "unauthorized") {
    for (const ws of [...(sockets.get(username) ?? [])]) if (match(ws.data.tokenHash)) { try { ws.close(4005, reason); } catch {} }
  }
  async function startSession(username: string): Promise<string> {
    const t = newToken();
    const h = await sha256Hex(t);
    store.addSession(h, username);
    // 2.8.4: one device per account. A new login signs out every other device:
    // their tokens are revoked and their live sockets are closed with 4002 ("replaced").
    store.deleteOtherSessions(username, h);
    for (const ws of [...(sockets.get(username) ?? [])]) { try { ws.close(4002, "replaced"); } catch {} }
    return t;
  }

  function pushTo(username: string, payload: unknown): boolean {
    const set = sockets.get(username);
    if (!set || set.size === 0) return false;
    const s = JSON.stringify(payload);
    for (const ws of set) ws.send(s);
    return true;
  }

  // 1:1 PM1 traffic is allowed between contacts, and between members of a shared group (for sender-key
  // distribution and receipts; clients drop anything else from non-contacts). Blocking always wins.
  const linked = (a: string, b: string) =>
    store.areContacts(a, b) || (groups.sharesGroup(a, b) && !store.isBlocked(a, b) && !store.isBlocked(b, a));

  // 2.8 presence: who is watching whom (a chat open on the watcher's screen). Only accepted contacts,
  // and only when neither side chose «لا أحد» (reciprocal, like WhatsApp). Nothing about it is stored except last_seen.
  const watchers = new Map<string, Set<import("bun").ServerWebSocket<WsData>>>();
  function presenceOf(viewer: string, user: string) {
    if (!store.areContacts(viewer, user)) return null;
    if (store.presenceHidden(viewer) || store.presenceHidden(user)) return { t: "presence", user, hidden: true };
    const online = (sockets.get(user)?.size ?? 0) > 0;
    return { t: "presence", user, online, lastSeen: online ? null : store.lastSeen(user) };
  }
  function pushPresence(user: string) {
    const ws = watchers.get(user);
    if (!ws || ws.size === 0) return;
    // the user's own side is looked up once; only the per-viewer checks run per watcher
    const userHidden = store.presenceHidden(user);
    const online = (sockets.get(user)?.size ?? 0) > 0;
    const shown = JSON.stringify({ t: "presence", user, online, lastSeen: online || userHidden ? null : store.lastSeen(user) });
    const hidden = JSON.stringify({ t: "presence", user, hidden: true });
    const seen = new Map<string, string | null>();
    for (const w of ws) {
      const v = w.data.username;
      let msg = seen.get(v);
      if (msg === undefined) {
        msg = !store.areContacts(v, user) ? null : userHidden || store.presenceHidden(v) ? hidden : shown;
        seen.set(v, msg);
      }
      if (msg) w.send(msg);
    }
  }
  function unwatchAll(ws: import("bun").ServerWebSocket<WsData>) {
    for (const u of ws.data.watching ?? []) watchers.get(u)?.delete(ws);
    ws.data.watching?.clear();
  }

  function pushGroup0(gid: string, extra: Record<string, unknown>) {
    for (const m of groups.members(gid)) pushTo(m.username, { t: "group", gid, ...extra });
  }

  function pushAll(payload: unknown) {
    const s = JSON.stringify(payload);
    for (const set of sockets.values()) for (const ws of set) ws.send(s);
  }
  function kick(username: string, code: number, reason: string) {
    for (const ws of [...(sockets.get(username) ?? [])]) { try { ws.close(code, reason); } catch {} }
  }
  /** 2.11: a ban ends every session at once; the app logs out and shows the ban message. */
  function revokeAll(u: string) {
    store.db.query("INSERT OR REPLACE INTO revoked_sessions (token_hash, username, at) SELECT token_hash, username, ? FROM sessions WHERE username = ?").run(Date.now(), u);
    store.db.query("DELETE FROM sessions WHERE username = ?").run(u);
  }
  /** A revoked token of a still-banned account answers with the ban (reason, end), otherwise null. */
  function bannedByToken(tokenHash: string): Response | null {
    const r = store.db.query("SELECT username FROM revoked_sessions WHERE token_hash = ?").get(tokenHash) as { username: string } | null;
    if (!r) return null;
    const st = admin.stateOf(r.username);
    if (st?.state !== "banned") { store.db.query("DELETE FROM revoked_sessions WHERE username = ?").run(r.username); return null; }
    return json({ error: "banned", until: st.until, reason: st.reason, loggedOut: true }, 403);
  }
  function deleteAccount(u: string) {
    store.db.query("DELETE FROM revoked_sessions WHERE username = ?").run(u);
    blobs.deleteOwner(u);
    statuses.deleteOwner(u);
    store.db.query("DELETE FROM profiles WHERE username=?").run(u);
    const uid = accounts.row(u)?.uid;
    for (const g of groups.leaveAll(u)) pushGroup0(g, { event: "left", by: u, users: [u] });
    store.deleteUser(u);
    if (uid) accounts.reserve(u, uid);   // nobody can take a deleted handle for 14 days
    kick(u, 4001, "deleted");
  }

  function userRow(u: string) {
    const r = store.db.query(`SELECT username, uid, created_at AS createdAt, last_seen AS lastSeen, state, state_until AS stateUntil,
      state_reason AS stateReason, state_at AS stateAt, must_rename AS mustRename, handle_changed_at AS handleChangedAt FROM users WHERE username = ?`).get(u) as any;
    if (!r) return null;
    const count = (sql: string) => (store.db.query(sql).get(u) as { c: number }).c;
    return {
      ...r, mustRename: r.mustRename === 1, restrictions: admin.restrictionsOf(u), deviceKnown: !!admin.deviceOf(u), online: (sockets.get(u)?.size ?? 0) > 0,
      contacts: count("SELECT COUNT(*) AS c FROM contacts WHERE owner = ?"),
      groups: count("SELECT COUNT(*) AS c FROM group_members WHERE username = ?"),
      pending: count("SELECT COUNT(*) AS c FROM messages WHERE recipient = ?"),
      storage: blobs.usedBy(u),
      hasBackup: !!store.getBackup(u),
      reports: count("SELECT COUNT(*) AS c FROM reports WHERE target = ?"),
    };
  }

  function stats() {
    const one = (sql: string, ...a: any[]) => (store.db.query(sql).get(...a) as { c: number }).c;
    let dbBytes = 0;
    if (opts.dbPath !== ":memory:") for (const f of [opts.dbPath, opts.dbPath + "-wal"]) try { dbBytes += statSync(f).size; } catch {}
    let disk: { total: number; free: number } | null = null;
    try { const s = statfsSync(opts.dbPath === ":memory:" ? tmpdir() : dirname(opts.dbPath)); disk = { total: s.blocks * s.bsize, free: s.bavail * s.bsize }; } catch {}
    let online = 0, connections = 0;
    for (const set of sockets.values()) if (set.size) { online++; connections += set.size; }
    const day = Date.now() - 24 * 3600_000;
    return {
      accounts: one("SELECT COUNT(*) AS c FROM users"),
      newToday: one("SELECT COUNT(*) AS c FROM users WHERE created_at > ?", day),
      newWeek: one("SELECT COUNT(*) AS c FROM users WHERE created_at > ?", Date.now() - 7 * 24 * 3600_000),
      activeToday: one("SELECT COUNT(*) AS c FROM users WHERE last_seen > ?", day) + online,
      suspended: one("SELECT COUNT(*) AS c FROM users WHERE state = 'suspended'"),
      banned: one("SELECT COUNT(*) AS c FROM users WHERE state = 'banned'"),
      online, connections,
      groups: one("SELECT COUNT(*) AS c FROM groups"),
      pendingMessages: one("SELECT COUNT(*) AS c FROM messages"),
      storage: {
        db: dbBytes,
        blobs: one("SELECT COALESCE(SUM(size),0) AS c FROM blobs"),
        blobFiles: one("SELECT COUNT(*) AS c FROM blobs"),
        blobDir: blobDir ? dirSize(blobDir) : 0,
        backups: one("SELECT COALESCE(SUM(length(blob)),0) AS c FROM backups"),
        statuses: one("SELECT COALESCE(SUM(length(data)),0) AS c FROM statuses"),
        disk,
      },
      server: {
        uptime: Date.now() - startedAt, rss: process.memoryUsage().rss, load: loadavg(), memTotal: totalmem(), memFree: freemem(),
        bun: Bun.version, protocol: PROTOCOL_VERSION,
      },
      registration: admin.registration(),
      reports: admin.reportCounts(),
      adminKeys: admin.keysInfo(),
      backup: hostInfo(dataDir),
    };
  }

  async function adminRoute(req: Request, url: URL, ip: string): Promise<Response> {
    if (!adminLimiter.allow(ip)) return json({ error: "rate_limited" }, 429);
    const raw = req.method === "GET" || req.method === "DELETE" ? "" : await req.text();
    let b: any = null;
    if (raw) { try { b = asObj(JSON.parse(raw)); } catch { b = null; } if (!b) return json({ error: "bad_json" }, 400); }
    const path = url.pathname.slice("/v1/admin".length);

    // first enrollment: proof of possession of the signing key, and (2.14) the owner's one-time enroll token
    if (path === "/enroll" && req.method === "POST") {
      if (admin.enrolled()) return json({ error: "already_enrolled" }, 409);
      if (!Admin.validKeys(b?.signPub, b?.boxPub) || !(await Admin.verify(b.signPub, "enroll\n" + b.boxPub, str(b?.proof))))
        return json({ error: "bad_keys" }, 400);
      const et = enrollTokenOf(req, url, b);
      if (!(opts.enrollCheck ?? enrollTokenValid)(et) || admin.meta("enroll_token_spent")) return json({ error: "enroll_token_required" }, 403);
      admin.setKeys(b.signPub, b.boxPub, "enroll");
      admin.setMeta("enroll_token_spent", String(Date.now()));
      return json({ ok: true });
    }
    if (!(await admin.check(req, url, raw))) return json({ error: "unauthorized" }, 401);

    // 2.9.1 phone transfer, signed by the current (old) phone; staged re-sealed reports move with it
    if (path === "/rekey" && req.method === "POST") {
      if (!Admin.validKeys(b?.signPub, b?.boxPub) || !(await Admin.verify(b.signPub, "enroll\n" + b.boxPub, str(b?.proof))))
        return json({ error: "bad_keys" }, 400);
      if (b.signPub === admin.signPubRaw()) return json({ error: "same_key" }, 400);
      return json({ ok: true, ...admin.rekey(b.signPub, b.boxPub) });
    }
    if (path === "/keys" && req.method === "GET") return json(admin.keysInfo());
    if (path === "/stats" && req.method === "GET") return json(stats());

    if (path === "/users" && req.method === "GET") {
      const q = (url.searchParams.get("q") ?? "").toLowerCase().replace(/^@/, "").replace(/[^a-z0-9_]/g, "").slice(0, 24);
      const filter = url.searchParams.get("filter") ?? "";
      const where = filter === "online" ? "username IN (" + [...sockets.keys()].filter((k) => sockets.get(k)!.size).map(() => "?").join(",") + ")"
        : filter === "suspended" ? "state = 'suspended'" : filter === "banned" ? "state = 'banned'" : filter === "rename" ? "must_rename = 1" : filter === "restricted" ? "restrict_flags IS NOT NULL" : "1";
      const args = filter === "online" ? [...sockets.keys()].filter((k) => sockets.get(k)!.size) : [];
      if (filter === "online" && args.length === 0) return json({ users: [] });
      const rows = store.db.query(`SELECT username FROM users WHERE ${where} AND username LIKE ? ESCAPE '\\' ORDER BY created_at DESC LIMIT 100`)
        .all(...args, "%" + q.replace(/_/g, "\\_") + "%") as { username: string }[];
      return json({ users: rows.map((r) => userRow(r.username)) });
    }
    const um = /^\/users\/([a-z0-9_]{3,24})(?:\/(suspend|unsuspend|ban|unban|delete|force-rename|restrict|unrestrict))?$/.exec(path);
    if (um) {
      const u = um[1];
      if (!store.userExists(u)) return json({ error: "not_found" }, 404);
      if (!um[2] && req.method === "GET") return json(userRow(u));
      if (req.method !== "POST") return json({ error: "not_found" }, 404);
      switch (um[2]) {
        case "suspend": case "ban": {
          // duration in hours (or the older "days"); a ban without one is permanent, a suspension always has one
          const hours = b?.hours !== undefined ? Number(b.hours) : b?.days !== undefined ? Number(b.days) * 24 : null;
          if (hours !== null && (!Number.isFinite(hours) || hours < 1 || hours > 24 * 3650)) return json({ error: "bad_request" }, 400);
          if (um[2] === "suspend" && hours === null) return json({ error: "bad_request" }, 400);
          const reason = typeof b?.reason === "string" ? b.reason.trim().slice(0, 500) || null : null;
          admin.setState(u, um[2] === "ban" ? "banned" : "suspended", hours === null ? null : Date.now() + Math.round(hours * 3600_000), reason);
          // every socket closes now; a suspension keeps its sessions (every request gets 403),
          // 2.11: a ban also ends every session, so the app logs out (a lifted ban needs a new sign-in)
          kick(u, 4003, um[2] === "ban" ? "banned" : "suspended");
          if (um[2] === "ban") revokeAll(u);
          break;
        }
        case "unsuspend": case "unban":
          admin.setState(u, null, null);
          store.db.query("DELETE FROM revoked_sessions WHERE username = ?").run(u);
          break;
        case "restrict": {
          const flags = Array.isArray(b?.flags) ? b.flags.filter((f: unknown) => (RESTRICTIONS as readonly unknown[]).includes(f)) : null;
          const hours = b?.hours != null ? Number(b.hours) : null;
          if (!flags || (hours !== null && (!Number.isFinite(hours) || hours < 1 || hours > 24 * 3650))) return json({ error: "bad_request" }, 400);
          admin.setRestrictions(u, flags, hours === null ? null : Date.now() + Math.round(hours * 3600_000));
          pushTo(u, { t: "account", event: "restrictions", restrictions: admin.restrictionsOf(u) });
          break;
        }
        case "unrestrict": admin.setRestrictions(u, [], null); pushTo(u, { t: "account", event: "restrictions", restrictions: null }); break;
        case "force-rename": admin.setMustRename(u, true); pushTo(u, { t: "account", event: "must_rename" }); break;
        case "delete": deleteAccount(u); return json({ ok: true });
      }
      return json(userRow(u));
    }

    if (path === "/banned" && req.method === "GET") return json({ banned: admin.banned() });

    if (path === "/reports" && req.method === "GET") {
      const st = url.searchParams.get("status"), kind = url.searchParams.get("kind");
      return json({ reports: admin.reports(st && (REPORT_STATUSES as readonly string[]).includes(st) ? st : null, kind && (REPORT_KINDS as readonly string[]).includes(kind) ? kind : null) });
    }
    const rm = /^\/reports\/([0-9a-f]{32})(?:\/(status|reply|reseal))?$/.exec(path);
    if (rm) {
      const r = admin.report(rm[1]);
      if (!r) return json({ error: "not_found" }, 404);
      if (!rm[2] && req.method === "GET") return json({ ...r, replies: admin.repliesTo(r.id), reporterInfo: userRow(r.reporter) });
      if (!rm[2] && req.method === "DELETE") { admin.deleteReport(r.id); return json({ ok: true }); }
      if (rm[2] === "status" && req.method === "POST") {
        if (!(REPORT_STATUSES as readonly string[]).includes(b?.status)) return json({ error: "bad_request" }, 400);
        const c = admin.changeReportStatus(r.id, b.status);
        if (c) pushTo(c.to, { t: "notice", ...c.notice });
        return json({ ok: true });
      }
      if (rm[2] === "reseal" && req.method === "POST") {
        // the old phone opened it and sealed it again to the new phone's box key; applied only by /rekey to that key
        if (!isB64(b?.sealed, MAX_REPORT_B64) || !Admin.validKeys(admin.signPubRaw(), b?.to)) return json({ error: "bad_request" }, 400);
        admin.stageReseal(r.id, b.sealed, b.to);
        return json({ ok: true });
      }
      if (rm[2] === "reply" && req.method === "POST") {
        // sealed on the admin device to the reporter's one-time reply key (carried inside the sealed report)
        if (!isB64(b?.sealed, 64 * 1024)) return json({ error: "bad_request" }, 400);
        if (!store.userExists(r.reporter)) return json({ error: "not_found" }, 404);
        const n = admin.addNotice(r.reporter, "reply", null, b.sealed, r.id);
        pushTo(r.reporter, { t: "notice", ...n });
        if (r.status === "new") { const c = admin.changeReportStatus(r.id, "progress"); if (c) pushTo(c.to, { t: "notice", ...c.notice }); }
        return json({ ok: true, id: n.id });
      }
      return json({ error: "not_found" }, 404);
    }

    if (path === "/announcements" && req.method === "GET") return json({ announcements: admin.announcements() });
    if (path === "/announcements" && req.method === "POST") {
      const text = typeof b?.text === "string" ? b.text.trim() : "";
      if (!text || text.length > MAX_NOTICE_TEXT) return json({ error: "bad_request" }, 400);
      const n = admin.addNotice(null, "announce", text, null, null);
      pushAll({ t: "notice", ...n });
      return json({ ok: true, id: n.id });
    }
    const am = /^\/announcements\/([0-9]{1,12})$/.exec(path);
    if (am && req.method === "DELETE") return json({ ok: admin.deleteNotice(Number(am[1])) });

    if (path === "/registration" && req.method === "POST") {
      if (!["open", "invite", "closed"].includes(b?.mode)) return json({ error: "bad_request" }, 400);
      admin.setRegistration(b.mode);
      return json({ ok: true, mode: admin.registration() });
    }
    if (path === "/invites" && req.method === "GET") return json({ invites: admin.invites() });
    if (path === "/invites" && req.method === "POST") {
      const n = Number(b?.count ?? 1);
      if (!Number.isInteger(n) || n < 1 || n > 20) return json({ error: "bad_request" }, 400);
      return json({ codes: admin.makeInvites(n) });
    }
    const im = /^\/invites\/([A-Z0-9]{8})$/.exec(path);
    if (im && req.method === "DELETE") return json({ ok: admin.deleteInvite(im[1]) });

    return json({ error: "not_found" }, 404);
  }

  const purgeTimer = setInterval(() => { store.purgeOlderThan(MESSAGE_TTL_MS); store.purgeIdleSessions(); blobs.purge(); accounts.purge(); statuses.purge(); admin.purge(); store.compact(); }, 3600_000);

  const server = Bun.serve<WsData, {}>({
    port: opts.port,
    hostname: opts.hostname ?? "0.0.0.0",
    maxRequestBodySize: Math.max(MAX_BACKUP_B64, MAX_BLOB) + 64 * 1024,
    // 2.14: never show Bun's developer error page (source and stack) to clients
    development: false,
    error(e) {
      console.error("http handler error:", e?.name ?? "error");
      return json({ error: "server_error" }, 500);
    },
    async fetch(req, srv) {
      const url = new URL(req.url);
      // behind Caddy: client address from X-Forwarded-For
      const fwd = opts.trustProxy ? (req.headers.get("x-forwarded-for") ?? "").split(",").map((x) => x.trim()).filter(Boolean).pop() : undefined;
      const ip = fwd ?? srv.requestIP(req)?.address ?? "?";
      if (!apiLimiter.allow(ip)) return json({ error: "rate_limited" }, 429);
      { // 2.16: refuse oversized bodies before reading them (no auth needed to send a body)
        const cl = req.headers.get("content-length");
        if (cl !== null && (!/^[0-9]{1,12}$/.test(cl) || Number(cl) > bodyCap(req.method, url.pathname))) return json({ error: "too_large" }, 413);
      }

      // public store pages (AppGallery needs a reachable privacy policy URL)
      if (req.method === "GET" && PUBLIC_PAGES[url.pathname]) {
        return new Response(Bun.file(join(import.meta.dir, "public", PUBLIC_PAGES[url.pathname])), {
          headers: { "content-type": "text/html; charset=utf-8", "cache-control": "public, max-age=3600", "x-content-type-options": "nosniff" },
        });
      }

      if (url.pathname === "/v1/health") {
        // 2.9: coarse backup health only (age in hours); details are for the signed admin app
        const h = hostInfo(dataDir);
        const backupAgeH = h.available && h.lastBackupActivity ? Math.floor((Date.now() - h.lastBackupActivity) / 3600_000) : null;
        return json({ ok: true, protocol: PROTOCOL_VERSION, backupAgeH });
      }

      if (url.pathname === "/v1/secreport" && req.method === "GET") {
        // 2.14: owner-only security report; anything without the right token looks like an unknown path
        if (!secReportAuthorized(req.headers.get("x-report-token"))) return json({ error: "not_found" }, 404);
        const r = readSecReport(dataDir);
        if (!r) return json({ error: "no_report" }, 503);
        return new Response(r.text, { headers: { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store", "x-report-at": new Date(r.at).toISOString(), "x-content-type-options": "nosniff" } });
      }

      if (url.pathname === "/v1/register" && req.method === "POST") {
        if (!registerLimiter.allow(ip)) return json({ error: "rate_limited" }, 429);
        const b: any = await readObj(req);
        if (!b) return json({ error: "bad_json" }, 400);
        const username = typeof b.username === "string" ? b.username.toLowerCase() : "";
        if (!USERNAME_RE.test(username)) return json({ error: "bad_username" }, 400);
        const nameBad = checkHandle(username);   // 2.11: offensive or reserved handles
        if (nameBad) return json({ error: nameBad }, 400);
        if (!isId(b.registrationId) || !isB64(b.identityKey) || !validSpk(b.signedPreKey) || !validPreKeys(b.preKeys))
          return json({ error: "bad_keys" }, 400);
        // 2.9: the admin can close sign-ups or require an invite code
        const mode = admin.registration();
        if (mode === "closed") return json({ error: "registration_closed" }, 403);
        if (mode === "invite" && !admin.inviteUsable(b.invite)) return json({ error: b.invite ? "bad_invite" : "invite_required" }, 403);
        // 2.9: a device whose account was banned permanently can't make a new one
        const device = req.headers.get("x-device");
        if (admin.deviceBanned(device)) return json({ error: "device_banned" }, 403);
        // 2.14: both apps always send x-device; leaving it out only served to dodge a device ban
        if ((typeof device !== "string" || !/^[a-f0-9]{64}$/.test(device)) && admin.anyDeviceBanned()) return json({ error: "device_required" }, 403);
        // 2.14: the invite is claimed atomically before any await, and given back if the sign-up fails
        const claim = () => mode !== "invite" || admin.claimInvite(b.invite, username);
        const release = () => { if (mode === "invite") admin.releaseInvite(b.invite, username); };
        const useInvite = () => { admin.setDevice(username, device); };
        if (b.auth !== undefined) {
          // الإصدار 1.2+: كلمة مرور. 2.3+: اسم دخول خاص (login) منفصل عن المعرّف العام (username)
          if (!validAuth(b.auth) || !isB64(b.keyBlob, 8192)) return json({ error: "bad_auth" }, 400);
          // 2.11: the password never reaches the server (zero-knowledge), so the app checks the rules and
          // declares it; older apps without the checklist are refused
          if (b.pwPolicy !== 2) return json({ error: "weak_password" }, 400);
          const login = typeof b.login === "string" ? b.login.toLowerCase() : username;
          if (!LOGIN_RE.test(login)) return json({ error: "bad_login" }, 400);
          if (!accounts.handleAvailable(username)) return json({ error: "username_taken" }, 409);
          if (accounts.loginTaken(login)) return json({ error: "login_taken" }, 409);
          if (!claim()) return json({ error: "bad_invite" }, 403);
          let h: string;
          try { h = await hashAuth(b.auth.key); } catch (e) { release(); throw e; }
          if (!accounts.handleAvailable(username) || accounts.loginTaken(login)) { release(); return json({ error: "username_taken" }, 409); }
          try {
            store.createUser(username, "", b.registrationId, b.identityKey, b.signedPreKey, b.preKeys);
          } catch {
            release();
            return json({ error: "username_taken" }, 409);
          }
          store.setAuth(username, h, b.auth.salt, b.auth.iterations, b.keyBlob);
          accounts.setIdentity(username, login);
          useInvite();
          return json({ ok: true, username, uid: accounts.row(username)!.uid, token: await startSession(username) });
        }
        // الإصدار 1.0/1.1: رمز يولّده الجهاز (متاح في الاختبارات فقط)
        if (!opts.allowLegacyRegister) return json({ error: "bad_auth" }, 400);
        if (typeof b.token !== "string" || !/^[A-Za-z0-9_-]{32,128}$/.test(b.token))
          return json({ error: "bad_token" }, 400);
        if (!accounts.handleAvailable(username) || accounts.loginTaken(username)) return json({ error: "username_taken" }, 409);
        if (!claim()) return json({ error: "bad_invite" }, 403);
        const th = await sha256Hex(b.token);
        try { store.createUser(username, th, b.registrationId, b.identityKey, b.signedPreKey, b.preKeys); }
        catch { release(); return json({ error: "username_taken" }, 409); }
        accounts.setIdentity(username, username);
        useInvite();
        store.addSession(th, username);
        return json({ ok: true, username });
      }

      // by LOGIN name (2.3). An unknown name gets a stable fake salt, so this never reveals whether an account exists.
      const loginParams = (raw: string) => {
        const u = raw.toLowerCase();
        const acc = LOGIN_RE.test(u) ? accounts.byLogin(u) : null;
        const a = acc ? store.authOf(acc.username) : null;
        if (a?.auth_hash) return json({ salt: a.kdf_salt, iterations: a.kdf_iter });
        const fake = new Bun.CryptoHasher("sha256", pepper).update("salt:" + u).digest().subarray(0, 16);
        return json({ salt: Buffer.from(fake).toString("base64"), iterations: 600_000 });
      };
      const pm = /^\/v1\/login\/params\/([A-Za-z0-9_.]{1,32})$/.exec(url.pathname);
      if (pm && req.method === "GET") return loginParams(pm[1]);
      if (url.pathname === "/v1/login/params" && req.method === "POST") {
        const b: any = await readObj(req);
        return loginParams(typeof b?.login === "string" ? b.login.slice(0, 32) : "");
      }

      const hm = /^\/v1\/handle\/([a-z0-9_]{3,24})$/.exec(url.pathname);
      if (hm && req.method === "GET") {
        if (!handleLimiter.allow(ip)) return json({ error: "rate_limited" }, 429);
        const mine = await auth(req);
        const uid = mine ? accounts.row(mine)?.uid ?? null : null;
        if (hm[1] !== mine) { const r = checkHandle(hm[1]); if (r) return json({ available: false, reason: r }); }
        return json({ available: hm[1] === mine || accounts.handleAvailable(hm[1], uid) });
      }

      if (url.pathname === "/v1/login" && req.method === "POST") {
        const b: any = await readObj(req);
        // "login" (2.3); older clients send "username", which equals the login name of migrated accounts
        const login = (typeof b?.login === "string" ? b.login : typeof b?.username === "string" ? b.username : "").toLowerCase();
        if (!LOGIN_RE.test(login) || !isB64(b?.authKey, 64)) return json({ error: "bad_credentials" }, 401);
        if (!loginIpLimiter.allow(ip) || !loginUserLimiter.allow(accounts.loginHash(login))) return json({ error: "rate_limited" }, 429);
        const acc = accounts.byLogin(login);
        const username = acc?.username ?? "";
        const a = acc ? store.authOf(username) : null;
        const valid = a?.auth_hash ? await Bun.password.verify(b.authKey, a.auth_hash) : false;
        if (!valid) return json({ error: "bad_credentials" }, 401);
        const st = admin.stateOf(username);
        if (st) return json({ error: st.state, until: st.until, reason: st.reason }, 403);
        admin.setDevice(username, req.headers.get("x-device"));
        return json({ ok: true, username, uid: acc!.uid, token: await startSession(username), keyBlob: a!.key_blob, hasBackup: !!store.getBackup(username) });
      }

      // 2.9: public half of the admin keys, so apps can seal reports to the admin
      if (url.pathname === "/v1/admin/info" && req.method === "GET")
        return json({ enrolled: admin.enrolled(), boxPub: admin.boxPub(), signFp: admin.signFp(), registration: admin.registration() });
      if (url.pathname.startsWith("/v1/admin/")) return adminRoute(req, url, ip);

      const me = await auth(req);
      // 2.9: suspended or banned accounts keep their session (so they are not logged out) but can do nothing
      const meState = me ? admin.stateOf(me) : null;
      if (meState) {
        // 2.11: accounts banned before this version still had sessions: end them now
        if (meState.state === "banned") { revokeAll(me!); kick(me!, 4003, "banned"); }
        return json({ error: meState.state, until: meState.until, reason: meState.reason, loggedOut: meState.state === "banned" }, 403);
      }
      if (!me) { const t = bearer(req); if (t) { const r = bannedByToken(await sha256Hex(t)); if (r) return r; } }
      const restrictedTo = (f: Restriction) => me && admin.restricted(me, f) ? json({ error: "restricted", action: f, until: admin.restrictionsOf(me)?.until ?? null }, 403) : null;

      if (url.pathname === "/v1/ws") {
        if (!me) {
          // بعض العملاء لا ترسل ترويسات في WebSocket؛ يُقبل التوكن في البروتوكول الفرعي
          const proto = req.headers.get("sec-websocket-protocol") || "";
          const tok = proto.split(",").map((s) => s.trim()).find((s) => s.startsWith("tok."));
          if (!tok) return json({ error: "unauthorized" }, 401);
          const tokenHash = await sha256Hex(tok.slice(4));
          const u = store.userByTokenHash(tokenHash);
          if (!u) return bannedByToken(tokenHash) ?? json({ error: "unauthorized" }, 401);
          const st = admin.stateOf(u);
          if (st) return json({ error: st.state, until: st.until, reason: st.reason }, 403);
          return srv.upgrade(req, { data: { username: u, tokenHash }, headers: { "sec-websocket-protocol": tok } })
            ? undefined
            : json({ error: "upgrade_failed" }, 400);
        }
        return srv.upgrade(req, { data: { username: me, tokenHash: await sha256Hex(bearer(req)!) } }) ? undefined : json({ error: "upgrade_failed" }, 400);
      }

      if (!me) return json({ error: "unauthorized" }, 401);

      if (url.pathname === "/v1/logout" && req.method === "POST") {
        const th = await sha256Hex(bearer(req)!);
        store.deleteSession(th);
        closeSockets(me, (h) => h === th);
        return json({ ok: true });
      }

      if (url.pathname === "/v1/account/password" && req.method === "PUT") {
        const b: any = await readObj(req);
        if (!b || !validAuth(b.auth) || !isB64(b.keyBlob, 8192)) return json({ error: "bad_auth" }, 400);
        if (b.pwPolicy !== 2) return json({ error: "weak_password" }, 400);   // 2.11, see register
        const a = store.authOf(me);
        if (a?.auth_hash) {
          if (!loginUserLimiter.allow(me)) return json({ error: "rate_limited" }, 429);
          if (!isB64(b.oldAuthKey, 64) || !(await Bun.password.verify(b.oldAuthKey, a.auth_hash)))
            return json({ error: "bad_credentials" }, 401);
        }
        store.setAuth(me, await hashAuth(b.auth.key), b.auth.salt, b.auth.iterations, b.keyBlob);
        store.deleteBackup(me); // مشفّرة بالمفتاح القديم؛ الجهاز يرفع نسخة جديدة
        const keep = await sha256Hex(bearer(req)!);
        store.deleteOtherSessions(me, keep);
        closeSockets(me, (h) => h !== keep);
        return json({ ok: true });
      }

      if (url.pathname === "/v1/account" && req.method === "GET") {
        const r = accounts.row(me)!;
        const must = admin.mustRename(me);
        return json({ username: me, uid: r.uid, handleChangedAt: r.handle_changed_at, mustRename: must, restrictions: admin.restrictionsOf(me),
                      nextHandleChangeAt: must ? null : r.handle_changed_at ? r.handle_changed_at + HANDLE_COOLDOWN_MS : null });
      }

      if (url.pathname === "/v1/account/handle" && req.method === "PUT") {
        // change the public @handle; relations follow because the rename covers every table in one transaction
        const b: any = await readObj(req);
        const handle = typeof b?.handle === "string" ? b.handle.toLowerCase() : "";
        if (!USERNAME_RE.test(handle)) return json({ error: "bad_username" }, 400);
        if (handle !== me) { const nb = checkHandle(handle); if (nb) return json({ error: nb }, 400); }
        if (!isB64(b?.keyBlob, 8192)) return json({ error: "bad_auth" }, 400);   // identity re-sealed for the new handle
        if (handle === me) return json({ ok: true, username: me });
        const r = accounts.row(me)!;
        const forced = admin.mustRename(me);   // 2.9: an admin-forced change skips the cooldown
        if (!forced && r.handle_changed_at && Date.now() - r.handle_changed_at < HANDLE_COOLDOWN_MS)
          return json({ error: "too_soon", nextHandleChangeAt: r.handle_changed_at + HANDLE_COOLDOWN_MS }, 429);
        if (!accounts.handleAvailable(handle, r.uid)) return json({ error: "username_taken" }, 409);
        const a = store.authOf(me);
        accounts.rename(me, handle, r.uid);
        if (forced) admin.setMustRename(handle, false);
        if (a?.auth_hash) store.setAuth(handle, a.auth_hash, a.kdf_salt!, a.kdf_iter!, b.keyBlob);
        store.deleteBackup(handle);   // sealed for the old handle; the app uploads a new one
        // live sockets follow the new name
        const set = sockets.get(me);
        if (set) { sockets.delete(me); sockets.set(handle, set); for (const ws of set) ws.data.username = handle; }
        const ww = watchers.get(me);
        if (ww) { watchers.delete(me); watchers.set(handle, ww); for (const w of ww) { w.data.watching?.delete(me); w.data.watching?.add(handle); } }
        for (const [k, v] of callInvites) if (v.sides.has(me)) callInvites.delete(k);
        const c = store.contactsOf(handle);
        for (const x of [...c.contacts, ...c.incoming])
          pushTo(x.username, { t: "contact", event: "renamed", username: handle, old: me, uid: r.uid });
        return json({ ok: true, username: handle, uid: r.uid, nextHandleChangeAt: Date.now() + HANDLE_COOLDOWN_MS });
      }

      if (url.pathname === "/v1/backup") {
        if (req.method === "GET") {
          const bk = store.getBackup(me);
          return bk ? json({ blob: bk.blob, updatedAt: bk.updated_at }) : json({ error: "not_found" }, 404);
        }
        if (req.method === "PUT") {
          const b: any = await readObj(req);
          if (!isB64(b?.blob, MAX_BACKUP_B64)) return json({ error: "too_large_or_bad" }, 413);
          store.putBackup(me, b.blob);
          return json({ ok: true });
        }
        if (req.method === "DELETE") {
          store.deleteBackup(me);
          return json({ ok: true });
        }
      }

      if (url.pathname === "/v1/keys" && req.method === "PUT") {
        const b: any = await readObj(req);
        if (!b) return json({ error: "bad_json" }, 400);
        if (b.preKeys !== undefined) {
          if (!validPreKeys(b.preKeys)) return json({ error: "bad_keys" }, 400);
          // replace: بعد تسجيل الدخول على جهاز جديد تُستبدل المفاتيح المسبقة القديمة
          if (b.replace === true) store.replacePreKeys(me, b.preKeys);
          else store.addPreKeys(me, b.preKeys, MAX_PREKEYS_STORED);   // 2.14: capped
        }
        if (b.signedPreKey !== undefined) {
          if (!validSpk(b.signedPreKey)) return json({ error: "bad_keys" }, 400);
          store.setSignedPreKey(me, b.signedPreKey);
        }
        return json({ ok: true, preKeyCount: store.preKeyCount(me) });
      }

      if (url.pathname === "/v1/keys/count" && req.method === "GET") {
        return json({ preKeyCount: store.preKeyCount(me) });
      }

      const um = /^\/v1\/users\/([a-z0-9_]{3,24})$/.exec(url.pathname);
      if (um && req.method === "GET") {
        // فحص وجود مستخدم دون استهلاك مفتاح مسبق
        return store.userExists(um[1]) ? json({ exists: true }) : json({ error: "not_found" }, 404);
      }

      if (url.pathname === "/v1/contacts" && req.method === "GET") {
        return json(store.contactsOf(me));
      }

      const cm = /^\/v1\/contacts\/(request|accept|reject|cancel|remove|block|unblock)$/.exec(url.pathname);
      if (cm && req.method === "POST") {
        const b: any = await readObj(req);
        const peer = typeof b?.username === "string" ? b.username.toLowerCase() : "";
        if (!USERNAME_RE.test(peer)) return json({ error: "bad_username" }, 400);
        if (peer === me) return json({ error: "self" }, 400);
        if (!store.userExists(peer)) return json({ error: "not_found" }, 404);
        const notify = (to: string, event: string, who: string) => pushTo(to, { t: "contact", event, username: who });
        switch (cm[1]) {
          case "request": {
            if (store.areContacts(me, peer)) return json({ ok: true, state: "contact" });
            { const x = restrictedTo("add_contacts"); if (x) return x; }
            if (store.isBlocked(me, peer)) return json({ error: "blocked_by_you" }, 409);
            // طلب متبادل: إذا سبق أن أرسل الطرف الآخر طلبًا، تُقبل العلاقة مباشرة
            if (store.hasRequest(peer, me)) {
              store.makeContacts(me, peer);
              notify(peer, "accepted", me);
              notify(me, "accepted", peer);
              return json({ ok: true, state: "contact" });
            }
            if (store.hasRequest(me, peer)) return json({ ok: true, state: "pending" });
            if (store.outgoingCount(me) >= MAX_OUTGOING_REQUESTS) return json({ error: "too_many_requests" }, 429);
            // إذا حظرك الطرف الآخر: يُحفظ الطلب مخفيًا ويبدو لك معلّقًا، فلا يكشف الحظر
            const hidden = store.isBlocked(peer, me);
            store.addRequest(me, peer, hidden);
            if (!hidden) notify(peer, "request", me);
            return json({ ok: true, state: "pending" });
          }
          case "accept":
            if (!store.hasRequest(peer, me)) return json({ error: "no_request" }, 404);
            store.makeContacts(me, peer);
            notify(peer, "accepted", me);
            return json({ ok: true, state: "contact" });
          case "reject":
            // رفض صامت: لا يُبلَّغ المرسل، ويبقى الطلب معلّقًا من جهته
            store.ignoreRequest(peer, me);
            return json({ ok: true });
          case "cancel":
            if (store.deleteRequest(me, peer)) notify(peer, "cancelled", me);
            return json({ ok: true });
          case "remove":
            if (store.areContacts(me, peer)) {
              store.severe(me, peer);
              blobs.revokeBetween(me, peer);
              statuses.revokeBetween(me, peer);
              notify(peer, "removed", me);
            }
            return json({ ok: true });
          case "block": {
            const wasContact = store.areContacts(me, peer);
            store.block(me, peer);
            blobs.revokeBetween(me, peer);
            statuses.revokeBetween(me, peer);
            if (wasContact) notify(peer, "removed", me);
            return json({ ok: true });
          }
          case "unblock":
            store.unblock(me, peer);
            return json({ ok: true });
        }
      }

      if (url.pathname === "/v1/call/ticket" && req.method === "POST") {
        { const x = restrictedTo("calls"); if (x) return x; }
        // ticket for the UDP media relay; contacts only
        const b: any = await readObj(req);
        const peer = typeof b?.peer === "string" ? b.peer.toLowerCase() : "";
        const callIdHex = typeof b?.callId === "string" ? b.callId : "";
        const inv = callInvites.get(callIdHex);
        if (!/^[0-9a-f]{32}$/.test(callIdHex) || !Number.isInteger(b.side) || b.side < 0 || b.side >= (inv?.gid ? ROOM_SIDES : MAX_SIDES)) return json({ error: "bad_call" }, 400);
        if (inv?.gid) {
          // group voice chat: members of the group only, at the side they were given
          if (!groups.member(inv.gid, me) || inv.sides.get(me) !== b.side) return json({ error: "bad_call" }, 409);
        } else {
          if (!USERNAME_RE.test(peer) || !store.areContacts(me, peer)) return json({ error: "not_contact" }, 403);
          if (b.side === 0) {
            if (inv && inv.sides.get(me) !== 0) return json({ error: "bad_call" }, 409);
            if (!inv) callInvites.set(callIdHex, { sides: new Map([[me, 0], [peer, 1]]), at: Date.now(), touched: new Map() });
          } else if (!inv || inv.sides.get(me) !== b.side || !inv.sides.has(peer)) {
            // `peer` = whoever invited us (already in the call)
            return json({ error: "bad_call" }, 409);
          }
        }
        callInvites.get(callIdHex)!.touched.set(me, Date.now());
        for (const [k, v] of callInvites) if (v.at < Date.now() - TICKET_TTL_S * 1000 && !v.gid) callInvites.delete(k);
        const expiry = Math.floor(Date.now() / 1000) + TICKET_TTL_S;
        const ticket = makeTicket(relaySecret, Buffer.from(callIdHex, "hex"), b.side, expiry);
        if (inv?.gid) queueMicrotask(async () => { await applySpace(callIdHex, inv); await pushVoice(inv.gid!); });
        return json({ host: opts.relayHost ?? url.hostname, port: relayPort, expiry, ticket: ticket.toString("base64") });
      }

      // 1.9.23: add a person to a call you are in (a contact of yours); returns the side they will use
      if (url.pathname === "/v1/call/add" && req.method === "POST") {
        { const x = restrictedTo("calls"); if (x) return x; }
        const b: any = await readObj(req);
        const peer = typeof b?.peer === "string" ? b.peer.toLowerCase() : "";
        const callIdHex = typeof b?.callId === "string" ? b.callId : "";
        const inv = callInvites.get(callIdHex);
        if (!inv || inv.gid || !inv.sides.has(me)) return json({ error: "bad_call" }, 409);
        if (!USERNAME_RE.test(peer) || !store.areContacts(me, peer)) return json({ error: "not_contact" }, 403);
        let side = inv.sides.get(peer);
        if (side === undefined) {
          side = freeSide(inv);
          if (side < 0) return json({ error: "call_full", max: MAX_SIDES }, 409);
          inv.sides.set(peer, side);
        }
        inv.at = Date.now();
        return json({ side, max: MAX_SIDES });
      }

      // 1.9.23: group voice chat: start or join (the secret travels end-to-end in the group, never here)
      const vm = /^\/v1\/groups\/([0-9a-f]{32})\/voice(?:\/(join|leave|hand|speak|role|mute|unmute|remove|end))?$/.exec(url.pathname);
      if (vm) {
        const gid = vm[1];
        if (!groups.member(gid, me)) return json({ error: "not_found" }, 404);
        if (req.method === "GET" && !vm[2]) return json({ ...(await voiceState(gid)), off: groups.voiceOff(gid) });
        if (req.method !== "POST" || !vm[2]) return json({ error: "not_found" }, 404);
        const b: any = ((await readObj(req)) ?? {});
        if (vm[2] === "join") {
          { const x = restrictedTo("calls"); if (x) return x; }
          if (groups.voiceOff(gid)) return json({ error: "voice_off" }, 403);
          let st = await voiceState(gid);
          let id = st.live ? st.callId! : (typeof b?.callId === "string" && /^[0-9a-f]{32}$/.test(b.callId) ? b.callId : "");
          if (!id) return json({ error: "bad_call" }, 400);
          if (!st.live) {
            if (callInvites.has(id)) return json({ error: "bad_call" }, 409);
            // 1.9.24: whoever starts it hosts it and speaks
            callInvites.set(id, { sides: new Map(), at: Date.now(), gid, touched: new Map(),
              sp: { host: me, speakers: new Set([me]), hands: new Set(), invited: new Set(), muted: new Set(), banned: new Set() } });
            voiceRooms.set(gid, id);
          }
          const r = callInvites.get(id)!;
          if (r.sp!.banned.has(me)) return json({ error: "removed" }, 403);
          let side = r.sides.get(me);
          if (side === undefined) {
            const present = new Set(await roomPresent(id, r));
            for (const u of [...r.sides.keys()]) if (!present.has(u)) dropFromSpace(gid, r, u);   // reuse sides of people who left
            const used = new Set(r.sides.values());
            side = -1;
            for (let i = 0; i < ROOM_SIDES; i++) if (!used.has(i)) { side = i; break; }
            if (side < 0) return json({ error: "call_full", max: ROOM_SIDES }, 409);
            r.sides.set(me, side);
          }
          r.touched.set(me, Date.now());
          await applySpace(id, r);
          await pushVoice(gid);
          return json({ callId: id, side, started: !st.live, sides: Object.fromEntries(r.sides), max: ROOM_SIDES, ...(await voiceState(gid)) });
        }
        const id = voiceRooms.get(gid), r = id ? callInvites.get(id) : undefined;
        if (!id || !r?.sp) return vm[2] === "leave" ? json({ ok: true }) : json({ error: "not_live" }, 409);
        const sp = r.sp;
        const host = sp.host === me || !!groups.member(gid, me)?.admin;   // the group's admins co-host
        const target = typeof b?.username === "string" ? b.username.toLowerCase() : "";
        const inRoom = (u: string) => r.sides.has(u);
        switch (vm[2]) {
          case "leave": dropFromSpace(gid, r, me); break;
          case "hand":   // raise / lower our hand (listeners)
            if (!inRoom(me)) return json({ error: "bad_call" }, 409);
            if (b?.up === false) sp.hands.delete(me); else if (!sp.speakers.has(me)) sp.hands.add(me);
            break;
          case "speak":  // take an invite to speak, or step back to listening
            if (!inRoom(me)) return json({ error: "bad_call" }, 409);
            if (b?.on === false) { if (sp.host !== me) { sp.speakers.delete(me); sp.muted.delete(me); } }
            else {
              if (!sp.invited.has(me) && !host) return json({ error: "not_invited" }, 403);
              if (sp.speakers.size >= MAX_SIDES) return json({ error: "speakers_full", max: MAX_SIDES }, 409);
              sp.speakers.add(me); sp.invited.delete(me); sp.hands.delete(me);
            }
            break;
          case "unmute":   // a speaker turns their own mic back on after a host muted it
            sp.muted.delete(me); break;
          case "role": case "mute": case "remove": {
            if (!host) return json({ error: "not_host" }, 403);
            if (!inRoom(target) || target === sp.host && sp.host !== me) return json({ error: "bad_request" }, 400);
            if (vm[2] === "mute") { if (sp.speakers.has(target)) sp.muted.add(target); break; }
            if (vm[2] === "remove") { dropFromSpace(gid, r, target); sp.banned.add(target); pushTo(target, { t: "vchat", gid, removed: true, live: false }); break; }
            if (b?.role === "speaker") {
              // approving a raised hand makes them a speaker; otherwise it's an invite they accept
              if (sp.speakers.size >= MAX_SIDES) return json({ error: "speakers_full", max: MAX_SIDES }, 409);
              if (sp.hands.has(target)) { sp.hands.delete(target); sp.speakers.add(target); } else sp.invited.add(target);
            } else if (b?.role === "listener") { sp.speakers.delete(target); sp.muted.delete(target); sp.invited.delete(target); }
            else return json({ error: "bad_request" }, 400);
            break;
          }
          case "end":
            if (!host) return json({ error: "not_host" }, 403);
            endSpace(gid);
            for (const m of groups.members(gid)) pushTo(m.username, { t: "vchat", gid, live: false, ended: true, members: [] });
            return json({ ok: true });
        }
        if (voiceRooms.get(gid) === id) await applySpace(id, r);
        await pushVoice(gid);
        return json({ ok: true });
      }

      const bm = /^\/v1\/keys\/([a-z0-9_]{3,24})$/.exec(url.pathname);
      if (bm && req.method === "GET") {
        // حزم المفاتيح لجهات الاتصال المقبولة فقط، حتى لا يستنزف الغرباء المفاتيح المسبقة
        if (!linked(me, bm[1])) return json({ error: "not_contact" }, 403);
        const bundle = store.takeBundle(bm[1]);
        if (!bundle) return json({ error: "not_found" }, 404);
        return json(bundle);
      }

      if (url.pathname === "/v1/profile" && req.method === "PUT") {
        const data = new Uint8Array(await req.arrayBuffer());
        if (data.length < 28) return json({ error: "empty" }, 400);
        if (data.length > MAX_PROFILE) return json({ error: "too_large" }, 413);
        store.db.query("INSERT OR REPLACE INTO profiles (username, blob, updated) VALUES (?,?,?)").run(me, data, Date.now());
        return json({ ok: true });
      }
      if (url.pathname === "/v1/profile" && req.method === "DELETE") {
        store.db.query("DELETE FROM profiles WHERE username=?").run(me);
        return json({ ok: true });
      }
      const prm = /^\/v1\/profile\/([a-z0-9_]{3,24})$/.exec(url.pathname);
      if (prm && req.method === "GET") {
        if (prm[1] !== me && !store.areContacts(me, prm[1])) return json({ error: "not_found" }, 404);
        const row = store.db.query("SELECT blob, updated FROM profiles WHERE username=?").get(prm[1]) as any;
        if (!row) return json({ error: "not_found" }, 404);
        return new Response(row.blob, { headers: { "content-type": "application/octet-stream", "x-updated": String(row.updated), "cache-control": "no-store" } });
      }

      // 2.5 statuses: ciphertext + audience; the per-status key travels inside PM1
      if (url.pathname === "/v1/statuses" && req.method === "PUT") {
        { const x = restrictedTo("post_status"); if (x) return x; }
        const to = [...new Set((url.searchParams.get("to") ?? "").split(",").map((x) => x.trim().toLowerCase()).filter(Boolean))];
        if (to.length > MAX_AUDIENCE) return json({ error: "too_many" }, 400);
        if (!to.every((u) => USERNAME_RE.test(u) && store.areContacts(me, u))) return json({ error: "not_contact" }, 403);
        if (statuses.active(me) >= MAX_ACTIVE) return json({ error: "too_many_statuses" }, 429);
        const data = new Uint8Array(await req.arrayBuffer());
        if (data.length < 28) return json({ error: "empty" }, 400);
        if (data.length > MAX_STATUS) return json({ error: "too_large" }, 413);
        return json(statuses.create(me, data, to));
      }
      const stm = /^\/v1\/statuses\/([0-9a-f]{32})$/.exec(url.pathname);
      if (stm && STATUS_ID_RE.test(stm[1])) {
        if (req.method === "DELETE") {
          if (statuses.owner(stm[1]) !== me) return json({ error: "not_found" }, 404);
          statuses.remove(stm[1]);
          return json({ ok: true });
        }
        if (req.method === "GET") {
          const owner = statuses.readable(stm[1], me);
          if (!owner || (owner !== me && !store.areContacts(me, owner))) return json({ error: "not_found" }, 404);
          return new Response(statuses.data(stm[1]), { headers: { "content-type": "application/octet-stream", "cache-control": "no-store" } });
        }
      }

      // 2.4 groups: roster and admin rules only; the name/photo blob is sealed by the clients
      const pushGroup = (gid: string, extra: Record<string, unknown>, also: string[] = []) => {
        const to = new Set([...groups.members(gid).map((m) => m.username), ...also]);
        for (const u of to) pushTo(u, { t: "group", gid, ...extra });
      };
      if (url.pathname === "/v1/groups" && req.method === "GET") return json({ groups: groups.groupsOf(me).map((g) => {
        // 1.9.24: a live space shows on the chats list without opening the group
        const id = voiceRooms.get(g.gid), r = id ? callInvites.get(id) : undefined;
        return r ? { ...g, voiceLive: true, voiceCount: r.sides.size } : g;
      }) });
      if (url.pathname === "/v1/groups" && req.method === "POST") {
        { const x = restrictedTo("create_groups"); if (x) return x; }
        const b: any = await readObj(req);
        const ms = Array.isArray(b?.members) ? [...new Set(b.members.map((x: unknown) => str(x).toLowerCase()))] as string[] : null;
        if (!ms || ms.length + 1 > MAX_MEMBERS) return json({ error: "too_many_members" }, 400);
        if (!ms.every((u) => USERNAME_RE.test(u) && u !== me && store.areContacts(me, u))) return json({ error: "not_contact" }, 403);
        const gid = groups.create(me, ms);
        pushGroup(gid, { event: "created", by: me });
        return json({ gid, members: groups.members(gid) });
      }
      const gm = /^\/v1\/groups\/([0-9a-f]{32})(?:\/(members|remove|admin|settings|state|leave))?$/.exec(url.pathname);
      if (gm) {
        const gid = gm[1];
        const self = groups.member(gid, me);
        if (!self) return json({ error: "not_found" }, 404);
        const b: any = req.method === "GET" ? null : await readObj(req);
        switch (gm[2] ?? "") {
          case "":
            if (req.method === "GET") return json({ gid, adminsOnly: groups.adminsOnly(gid), voiceOff: groups.voiceOff(gid), stateUpdated: groups.state(gid)?.state_updated ?? 0, members: groups.members(gid) });
            break;
          case "state":
            if (req.method === "GET") {
              const st = groups.state(gid);
              if (!st?.state) return json({ error: "not_found" }, 404);
              return new Response(st.state, { headers: { "content-type": "application/octet-stream", "x-updated": String(st.state_updated), "cache-control": "no-store" } });
            }
            if (req.method === "PUT") {
              if (!self.admin) return json({ error: "not_admin" }, 403);
              if (!isB64(b?.blob, 2_100_000) || !groups.putState(gid, Buffer.from(b.blob, "base64"))) return json({ error: "bad_state" }, 400);
              pushGroup(gid, { event: "state", by: me });
              return json({ ok: true });
            }
            break;
          case "members":
            if (req.method === "POST") {
              if (!self.admin) return json({ error: "not_admin" }, 403);
              const add = Array.isArray(b?.add) ? [...new Set(b.add.map((x: unknown) => str(x).toLowerCase()))] as string[] : [];
              if (add.length === 0) return json({ error: "bad_request" }, 400);
              if (!add.every((u) => USERNAME_RE.test(u) && store.areContacts(me, u))) return json({ error: "not_contact" }, 403);
              const fresh = add.filter((u) => !groups.member(gid, u));
              if (groups.count(gid) + fresh.length > MAX_MEMBERS) return json({ error: "too_many_members" }, 400);
              groups.add(gid, fresh);
              if (fresh.length) pushGroup(gid, { event: "added", by: me, users: fresh });
              return json({ ok: true, members: groups.members(gid) });
            }
            break;
          case "remove":
            if (req.method === "POST") {
              if (!self.admin) return json({ error: "not_admin" }, 403);
              const u = str(b?.username).toLowerCase();
              if (!groups.member(gid, u) || u === me) return json({ error: "bad_request" }, 400);
              groups.remove(gid, u);
              pushGroup(gid, { event: "removed", by: me, users: [u] }, [u]);
              return json({ ok: true, members: groups.members(gid) });
            }
            break;
          case "leave":
            if (req.method === "POST") {
              groups.remove(gid, me);
              if (groups.exists(gid)) pushGroup(gid, { event: "left", by: me, users: [me] }, [me]);
              else pushTo(me, { t: "group", gid, event: "left", by: me, users: [me] });
              return json({ ok: true });
            }
            break;
          case "admin":
            if (req.method === "POST") {
              if (!self.admin) return json({ error: "not_admin" }, 403);
              const u = str(b?.username).toLowerCase();
              if (!groups.member(gid, u) || typeof b?.admin !== "boolean") return json({ error: "bad_request" }, 400);
              groups.setAdmin(gid, u, b.admin);
              if (!b.admin && !groups.members(gid).some((m) => m.admin)) groups.setAdmin(gid, u, true);   // never zero admins
              pushGroup(gid, { event: b.admin ? "promoted" : "demoted", by: me, users: [u] });
              return json({ ok: true, members: groups.members(gid) });
            }
            break;
          case "settings":
            if (req.method === "POST") {
              if (!self.admin) return json({ error: "not_admin" }, 403);
              if (typeof b?.voiceOff === "boolean") {
                // 1.9.23: an admin can turn the group voice chat off; a live one ends
                groups.setVoiceOff(gid, b.voiceOff);
                if (b.voiceOff) endSpace(gid);
                pushGroup(gid, { event: "settings", what: "voice", by: me, adminsOnly: groups.adminsOnly(gid), voiceOff: b.voiceOff });
                if (b.voiceOff) await pushVoice(gid);
                return json({ ok: true });
              }
              if (typeof b?.adminsOnly !== "boolean") return json({ error: "bad_request" }, 400);
              groups.setAdminsOnly(gid, b.adminsOnly);
              pushGroup(gid, { event: "settings", by: me, adminsOnly: b.adminsOnly, voiceOff: groups.voiceOff(gid) });
              return json({ ok: true });
            }
            break;
        }
        return json({ error: "not_found" }, 404);
      }

      // encrypted attachments
      if (url.pathname === "/v1/blobs" && req.method === "PUT") {
        { const x = restrictedTo("media"); if (x) return x; }
        const to = [...new Set((url.searchParams.get("to") ?? "").toLowerCase().split(",").filter(Boolean))];
        if (to.length === 0 || to.length > MAX_RECIPIENTS || !to.every((u) => USERNAME_RE.test(u)))
          return json({ error: "bad_recipients" }, 400);
        // 1:1 attachments go to contacts; group attachments (?gid=) to fellow members of that group
        const bgid = url.searchParams.get("gid") ?? "";
        if (bgid) {
          if (!GID_RE.test(bgid) || !groups.member(bgid, me) || !to.every((u) => groups.member(bgid, u))) return json({ error: "not_member" }, 403);
        } else if (!to.every((u) => store.areContacts(me, u))) return json({ error: "not_contact" }, 403);
        const len = Number(req.headers.get("content-length") ?? "0");
        if (len > MAX_BLOB) return json({ error: "too_large" }, 413);
        const data = new Uint8Array(await req.arrayBuffer());
        if (data.length === 0) return json({ error: "empty" }, 400);
        if (data.length > MAX_BLOB) return json({ error: "too_large" }, 413);
        if (blobs.usedBy(me) + data.length > USER_QUOTA) return json({ error: "quota" }, 507);
        const bid = await blobs.put(me, to, data, USER_QUOTA);   // 2.14: re-checked atomically
        if (!bid) return json({ error: "quota" }, 507);
        return json({ id: bid, size: data.length, maxAgeDays: 30 });
      }
      const blm = /^\/v1\/blobs\/([0-9a-f]{32})(\/done)?$/.exec(url.pathname);
      if (blm && !blm[2] && req.method === "DELETE") {
        // 2.4 delete for everyone: the sender drops an attachment nobody has fetched yet
        const row = store.db.query("SELECT owner FROM blobs WHERE id=?").get(blm[1]) as { owner: string } | null;
        if (row?.owner !== me) return json({ error: "not_found" }, 404);
        blobs.remove(blm[1]);
        return json({ ok: true });
      }
      if (blm) {
        const owner = blobs.access(blm[1], me);
        // also re-checked here: removing or blocking a contact cuts access
        if (!owner || !(store.areContacts(me, owner) || groups.sharesGroup(me, owner)) || !blobs.exists(blm[1])) return json({ error: "not_found" }, 404);
        if (blm[2] && req.method === "POST") { blobs.done(blm[1], me); return json({ ok: true }); }
        if (!blm[2] && req.method === "GET")
          return new Response(blobs.file(blm[1]), { headers: { "content-type": "application/octet-stream", "cache-control": "no-store" } });
      }

      if (url.pathname === "/v1/account" && req.method === "DELETE") {
        deleteAccount(me);
        return json({ ok: true });
      }

      // 2.9 reports: sealed on the device to the admin key; the server stores ciphertext and routing only
      if (url.pathname === "/v1/reports" && req.method === "POST") {
        if (!admin.enrolled()) return json({ error: "reports_unavailable" }, 503);
        if (!reportLimiter.allow(me)) return json({ error: "rate_limited" }, 429);
        const b: any = await readObj(req);
        const kind = str(b?.kind);
        if (!(REPORT_KINDS as readonly string[]).includes(kind) || !isB64(b?.sealed, MAX_REPORT_B64)) return json({ error: "bad_report" }, 400);
        let target: string | null = null;
        if (kind === "user") {
          target = typeof b?.target === "string" ? b.target.toLowerCase() : "";
          if (!USERNAME_RE.test(target) || target === me || !store.userExists(target)) return json({ error: "bad_report" }, 400);
        }
        return json({ ok: true, id: admin.addReport(kind, me, target, b.sealed) });
      }
      // 2.9.2: statuses of my own reports (never anyone else's)
      if (url.pathname === "/v1/reports/mine" && req.method === "GET") return json({ reports: admin.reportStatusesOf(me) });
      // 2.9 official notices: announcements to everyone and sealed replies to a reporter
      if (url.pathname === "/v1/notices" && req.method === "GET") {
        const since = Math.max(0, Number(url.searchParams.get("since") ?? "0") || 0);
        return json({ notices: admin.noticesFor(me, since) });
      }

      return json({ error: "not_found" }, 404);
    },
    websocket: {
      idleTimeout: 120,
      maxPayloadLength: MAX_BODY_B64 + 4096,
      open(ws) {
        const u = ws.data.username;
        if (!sockets.has(u)) sockets.set(u, new Set());
        const wasOffline = sockets.get(u)!.size === 0;
        sockets.get(u)!.add(ws);
        // 2.14: at most WS_MAX_SOCKETS per account; the oldest (stale) ones are closed and the app simply reconnects
        while (sockets.get(u)!.size > WS_MAX_SOCKETS) {
          const old = sockets.get(u)!.values().next().value!;
          sockets.get(u)!.delete(old);
          try { old.close(1013, "too_many_sockets"); } catch {}
        }
        if (wasOffline) pushPresence(u);
        const pending = store.pendingFor(u);
        ws.send(JSON.stringify({ t: "hello", protocol: PROTOCOL_VERSION, pending: pending.length }));
        for (const m of pending) ws.send(JSON.stringify({ t: "msg", ...m }));
      },
      message(ws, raw) {
        // 2.14: one bad frame must never take the whole server down
        try { wsMessage(ws, raw); } catch (e) {
          console.error("ws handler error:", (e as Error)?.name ?? "error");
          try { ws.send(JSON.stringify({ t: "error", error: "server_error" })); } catch {}
        }
      },
      close(ws) {
        const u = ws.data.username;
        sockets.get(u)?.delete(ws);
        unwatchAll(ws);
        if ((sockets.get(u)?.size ?? 0) === 0) { store.setLastSeen(u, Date.now()); pushPresence(u); }
      },
    },
  });

  // 2.14 limits per account: stored messages, live signals (typing, calls), everything else
  const wsStored = new TokenBucket(300, 20);   // room for an outbox flush after a reconnect
  const wsSignal = new TokenBucket(400, 60);
  const wsOther = new TokenBucket(600, 100);
  const queueFull = (s: { n: number; bytes: number } | undefined, add: number) => !!s && (s.n + 1 > QUEUE_MAX_MSGS || s.bytes + add > QUEUE_MAX_BYTES);
  function wsMessage(ws: import("bun").ServerWebSocket<WsData>, raw: string | Buffer) {
        const me = ws.data.username;
        let m: any;
        try {
          m = asObj(JSON.parse(String(raw)));
        } catch {
          m = null;
        }
        if (!m) return ws.send(JSON.stringify({ t: "error", error: "bad_json" }));
        if (admin.stateOf(me)) { ws.close(4003, "suspended"); return; }
        const kindOf = m.t === "send" || m.t === "gsend" ? wsStored : m.t === "relay" || m.t === "grelay" ? wsSignal : wsOther;
        if (!kindOf.take(me)) {
          if (m.ref !== undefined) ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "rate_limited" }));
          return;
        }
        switch (m.t) {
          case "ping":
            return ws.send(JSON.stringify({ t: "pong" }));
          case "send": {
            // رسالة مشفّرة (Signal) تُخزَّن حتى يؤكد المستلم الاستلام
            const to = typeof m.to === "string" ? m.to.toLowerCase() : "";
            if (!USERNAME_RE.test(to) || !store.userExists(to))
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "no_such_user" }));
            if (!linked(me, to))
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "not_contact" }));
            if (!store.areContacts(me, to) && admin.restricted(me, "dm_strangers"))
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "restricted", action: "dm_strangers" }));
            if (!(m.type === 2 || m.type === 3) || !isB64(m.body, MAX_BODY_B64))
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "bad_message" }));
            if (queueFull(store.queueStats([to]).get(to), m.body.length))
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "recipient_full" }));
            const id = crypto.randomUUID();
            const ts = Date.now();
            store.queueMessage(id, to, me, m.type, m.body, ts);
            pushTo(to, { t: "msg", id, sender: me, type: m.type, body: m.body, ts });
            return ws.send(JSON.stringify({ t: "sent", ref: m.ref, id, ts }));
          }
          case "gsend": {
            // 2.4: one Sender-Key ciphertext, stored and delivered to every other member (type 4)
            const gid = typeof m.gid === "string" ? m.gid : "";
            const self = GID_RE.test(gid) ? groups.member(gid, me) : null;
            if (!self) return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "not_member" }));
            if (groups.adminsOnly(gid) && !self.admin)
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "admins_only" }));
            if (!isB64(m.body, MAX_BODY_B64)) return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "bad_message" }));
            const ts = Date.now();
            const others = groups.members(gid).filter((x) => x.username !== me).map((x) => x.username);
            const qs = store.queueStats(others);   // 2.14: members whose queue is full miss this copy
            const rows = others.filter((u) => !queueFull(qs.get(u), m.body.length)).map((u) => ({ id: crypto.randomUUID(), recipient: u }));
            store.queueMany(rows, me, 4, m.body, ts);
            const ids = rows.map((r) => r.id);
            for (const r of rows) pushTo(r.recipient, { t: "msg", id: r.id, sender: me, type: 4, body: m.body, ts });
            return ws.send(JSON.stringify({ t: "sent", ref: m.ref, ids, ts }));
          }
          case "unsend": {
            // 2.4 delete for everyone: drop copies not yet delivered (only the sender's own messages)
            if (!Array.isArray(m.ids) || m.ids.length > 500 || !m.ids.every((x: unknown) => typeof x === "string")) return;
            store.unsend(me, m.ids);
            return;
          }
          case "grelay": {
            // 2.4: ephemeral group signal (typing), not stored; content encrypted by the client
            const gid = typeof m.gid === "string" ? m.gid : "";
            if (!GID_RE.test(gid) || !groups.member(gid, me) || !isB64(m.body, 8 * 1024)) return;
            for (const mem of groups.members(gid)) if (mem.username !== me)
              pushTo(mem.username, { t: "relay", sender: me, gid, kind: str(m.kind).slice(0, 32), body: m.body });
            return;
          }
          case "ack": {
            if (!Array.isArray(m.ids) || m.ids.length > 500 || !m.ids.every((x: unknown) => typeof x === "string")) return;
            store.ack(me, m.ids);
            return;
          }
          case "relay": {
            // تمرير لحظي بدون تخزين: إشارات المكالمات والألعاب (المراحل 2-4). المحتوى مشفّر من العميل.
            const to = typeof m.to === "string" ? m.to.toLowerCase() : "";
            if (!USERNAME_RE.test(to) || !isB64(m.body, 64 * 1024)) return;
            if (!store.areContacts(me, to))
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "not_contact" }));
            if (str(m.kind).startsWith("call") && admin.restricted(me, "calls"))
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "restricted", action: "calls" }));
            const ok = pushTo(to, { t: "relay", sender: me, kind: str(m.kind).slice(0, 32), body: m.body });
            return ws.send(JSON.stringify({ t: "relayed", ref: m.ref, online: ok }));
          }
          case "presence": {
            // 2.8: watch one contact while their chat is open (sub: handle), stop with sub: null
            unwatchAll(ws);
            const sub = typeof m.sub === "string" ? m.sub.toLowerCase() : "";
            if (!USERNAME_RE.test(sub)) return;
            const p = presenceOf(me, sub);
            if (!p) return;
            if (!watchers.has(sub)) watchers.set(sub, new Set());
            watchers.get(sub)!.add(ws);
            (ws.data.watching ??= new Set()).add(sub);
            return ws.send(JSON.stringify(p));
          }
          case "presence_cfg": {
            // 2.8: «آخر ظهور والاتصال»: contacts (default) or nobody
            store.setPresenceHidden(me, m.hidden === true);
            pushPresence(me);
            for (const w of sockets.get(me) ?? []) for (const u of w.data.watching ?? []) {
              const p = presenceOf(me, u);
              if (p) w.send(JSON.stringify(p));
            }
            return;
          }
          default:
            return ws.send(JSON.stringify({ t: "error", error: "unknown_type" }));
        }
  }

  const relay = startRelay({ port: relayPort, secret: relaySecret, hostname: opts.hostname });

  return {
    server,
    store,
    admin,
    blobs,
    relay,
    stop() {
      relay.then((r) => r.stop());
      clearInterval(purgeTimer);
      server.stop(true);
      store.close();
    },
  };
}

if (import.meta.main) {
  const port = Number(process.env.PORT ?? 8080);
  const dbPath = process.env.DB_PATH ?? "./data/projectm.db";
  await Bun.write(dbPath + ".keep", "");
  createServer({ port, dbPath, trustProxy: process.env.TRUST_PROXY === "1", relayPort: Number(process.env.RELAY_PORT ?? 3478), relayHost: process.env.RELAY_HOST });
  console.log(`Project M server listening on :${port}`);
}
