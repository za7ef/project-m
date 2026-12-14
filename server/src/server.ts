// خادم Project M: تسجيل المفاتيح العامة، توزيع حزم المفاتيح، وتخزين الرسائل المشفّرة وتمريرها.
// مصمَّم ليستوعب المراحل القادمة: نوع "relay" يمرّر إشارات WebRTC (المرحلة 2) ورسائل الألعاب (المرحلة 4) لحظياً دون تخزين.
import { Store, type PreKey, type SignedPreKey } from "./db";
import { makeTicket, startRelay, TICKET_TTL_S } from "./relay";
import { Accounts, HANDLE_COOLDOWN_MS, LOGIN_RE } from "./accounts";
import { Groups, GID_RE, MAX_MEMBERS } from "./groups";
import { Statuses, MAX_STATUS, MAX_ACTIVE, MAX_AUDIENCE, STATUS_ID_RE } from "./statuses";
import { BlobStore, MAX_BLOB, MAX_RECIPIENTS, USER_QUOTA } from "./blobs";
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

function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { "content-type": "application/json" } });
}

// محدِّد معدل بسيط لكل IP
class RateLimiter {
  hits = new Map<string, { n: number; reset: number }>();
  constructor(public limit: number, public windowMs: number) {}
  allow(key: string) {
    const now = Date.now();
    const h = this.hits.get(key);
    if (!h || h.reset < now) {
      this.hits.set(key, { n: 1, reset: now + this.windowMs });
      return true;
    }
    h.n++;
    return h.n <= this.limit;
  }
}

type WsData = { username: string; watching?: Set<string> };

export function createServer(opts: { port: number; dbPath: string; hostname?: string; relayPort?: number; relayHost?: string; registerLimit?: number; loginIpLimit?: number; blobDir?: string }) {
  const store = new Store(opts.dbPath);
  // 2.2 profiles: one encrypted blob per user, readable by the owner and accepted contacts only
  store.db.exec("CREATE TABLE IF NOT EXISTS profiles (username TEXT PRIMARY KEY, blob BLOB NOT NULL, updated INTEGER NOT NULL)");
  const MAX_PROFILE = 1_500_000;
  const blobs = new BlobStore(store.db, opts.blobDir ??
    (opts.dbPath === ":memory:" ? join(tmpdir(), "pm-blobs-" + crypto.randomUUID()) : join(dirname(opts.dbPath), "blobs")));
  const groups = new Groups(store.db);
  const statuses = new Statuses(store.db);
  const accounts = new Accounts(store.db, store.secret());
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
  const callInvites = new Map<string, { caller: string; callee: string; at: number }>();

  function bearer(req: Request): string | null {
    const m = /^Bearer ([A-Za-z0-9_-]{32,128})$/.exec(req.headers.get("authorization") || "");
    return m ? m[1] : null;
  }
  async function auth(req: Request): Promise<string | null> {
    const t = bearer(req);
    return t ? store.userByTokenHash(await sha256Hex(t)) : null;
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
    for (const w of watchers.get(user) ?? []) {
      const p = presenceOf(w.data.username, user);
      if (p) w.send(JSON.stringify(p));
    }
  }
  function unwatchAll(ws: import("bun").ServerWebSocket<WsData>) {
    for (const u of ws.data.watching ?? []) watchers.get(u)?.delete(ws);
    ws.data.watching?.clear();
  }

  function pushGroup0(gid: string, extra: Record<string, unknown>) {
    for (const m of groups.members(gid)) pushTo(m.username, { t: "group", gid, ...extra });
  }

  const purgeTimer = setInterval(() => { store.purgeOlderThan(MESSAGE_TTL_MS); blobs.purge(); accounts.purge(); statuses.purge(); }, 3600_000);

  const server = Bun.serve<WsData, {}>({
    port: opts.port,
    hostname: opts.hostname ?? "0.0.0.0",
    maxRequestBodySize: Math.max(MAX_BACKUP_B64, MAX_BLOB) + 64 * 1024,
    async fetch(req, srv) {
      const url = new URL(req.url);
      const ip = srv.requestIP(req)?.address ?? "?";
      if (!apiLimiter.allow(ip)) return json({ error: "rate_limited" }, 429);

      if (url.pathname === "/v1/health") {
        return json({ ok: true, protocol: PROTOCOL_VERSION });
      }

      if (url.pathname === "/v1/register" && req.method === "POST") {
        if (!registerLimiter.allow(ip)) return json({ error: "rate_limited" }, 429);
        let b: any;
        try {
          b = await req.json();
        } catch {
          return json({ error: "bad_json" }, 400);
        }
        const username = typeof b.username === "string" ? b.username.toLowerCase() : "";
        if (!USERNAME_RE.test(username)) return json({ error: "bad_username" }, 400);
        if (!isId(b.registrationId) || !isB64(b.identityKey) || !validSpk(b.signedPreKey) || !validPreKeys(b.preKeys))
          return json({ error: "bad_keys" }, 400);
        if (b.auth !== undefined) {
          // الإصدار 1.2+: كلمة مرور. 2.3+: اسم دخول خاص (login) منفصل عن المعرّف العام (username)
          if (!validAuth(b.auth) || !isB64(b.keyBlob, 8192)) return json({ error: "bad_auth" }, 400);
          const login = typeof b.login === "string" ? b.login.toLowerCase() : username;
          if (!LOGIN_RE.test(login)) return json({ error: "bad_login" }, 400);
          if (!accounts.handleAvailable(username)) return json({ error: "username_taken" }, 409);
          if (accounts.loginTaken(login)) return json({ error: "login_taken" }, 409);
          const h = await hashAuth(b.auth.key);
          try {
            store.createUser(username, "", b.registrationId, b.identityKey, b.signedPreKey, b.preKeys);
          } catch {
            return json({ error: "username_taken" }, 409);
          }
          store.setAuth(username, h, b.auth.salt, b.auth.iterations, b.keyBlob);
          accounts.setIdentity(username, login);
          return json({ ok: true, username, uid: accounts.row(username)!.uid, token: await startSession(username) });
        }
        // الإصدار 1.0/1.1: رمز يولّده الجهاز، بلا كلمة مرور
        if (typeof b.token !== "string" || !/^[A-Za-z0-9_-]{32,128}$/.test(b.token))
          return json({ error: "bad_token" }, 400);
        if (!accounts.handleAvailable(username) || accounts.loginTaken(username)) return json({ error: "username_taken" }, 409);
        const th = await sha256Hex(b.token);
        store.createUser(username, th, b.registrationId, b.identityKey, b.signedPreKey, b.preKeys);
        accounts.setIdentity(username, username);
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
        const b: any = await req.json().catch(() => null);
        return loginParams(typeof b?.login === "string" ? b.login.slice(0, 32) : "");
      }

      const hm = /^\/v1\/handle\/([a-z0-9_]{3,24})$/.exec(url.pathname);
      if (hm && req.method === "GET") {
        if (!handleLimiter.allow(ip)) return json({ error: "rate_limited" }, 429);
        const mine = await auth(req);
        const uid = mine ? accounts.row(mine)?.uid ?? null : null;
        return json({ available: hm[1] === mine || accounts.handleAvailable(hm[1], uid) });
      }

      if (url.pathname === "/v1/login" && req.method === "POST") {
        const b: any = await req.json().catch(() => null);
        // "login" (2.3); older clients send "username", which equals the login name of migrated accounts
        const login = (typeof b?.login === "string" ? b.login : typeof b?.username === "string" ? b.username : "").toLowerCase();
        if (!LOGIN_RE.test(login) || !isB64(b?.authKey, 64)) return json({ error: "bad_credentials" }, 401);
        if (!loginIpLimiter.allow(ip) || !loginUserLimiter.allow(accounts.loginHash(login))) return json({ error: "rate_limited" }, 429);
        const acc = accounts.byLogin(login);
        const username = acc?.username ?? "";
        const a = acc ? store.authOf(username) : null;
        const valid = a?.auth_hash ? await Bun.password.verify(b.authKey, a.auth_hash) : false;
        if (!valid) return json({ error: "bad_credentials" }, 401);
        return json({ ok: true, username, uid: acc!.uid, token: await startSession(username), keyBlob: a!.key_blob, hasBackup: !!store.getBackup(username) });
      }

      const me = await auth(req);

      if (url.pathname === "/v1/ws") {
        if (!me) {
          // بعض العملاء لا ترسل ترويسات في WebSocket؛ يُقبل التوكن في البروتوكول الفرعي
          const proto = req.headers.get("sec-websocket-protocol") || "";
          const tok = proto.split(",").map((s) => s.trim()).find((s) => s.startsWith("tok."));
          const u = tok ? store.userByTokenHash(await sha256Hex(tok.slice(4))) : null;
          if (!u) return json({ error: "unauthorized" }, 401);
          return srv.upgrade(req, { data: { username: u }, headers: { "sec-websocket-protocol": tok! } })
            ? undefined
            : json({ error: "upgrade_failed" }, 400);
        }
        return srv.upgrade(req, { data: { username: me } }) ? undefined : json({ error: "upgrade_failed" }, 400);
      }

      if (!me) return json({ error: "unauthorized" }, 401);

      if (url.pathname === "/v1/logout" && req.method === "POST") {
        store.deleteSession(await sha256Hex(bearer(req)!));
        return json({ ok: true });
      }

      if (url.pathname === "/v1/account/password" && req.method === "PUT") {
        const b: any = await req.json().catch(() => null);
        if (!b || !validAuth(b.auth) || !isB64(b.keyBlob, 8192)) return json({ error: "bad_auth" }, 400);
        const a = store.authOf(me);
        if (a?.auth_hash) {
          if (!loginUserLimiter.allow(me)) return json({ error: "rate_limited" }, 429);
          if (!isB64(b.oldAuthKey, 64) || !(await Bun.password.verify(b.oldAuthKey, a.auth_hash)))
            return json({ error: "bad_credentials" }, 401);
        }
        store.setAuth(me, await hashAuth(b.auth.key), b.auth.salt, b.auth.iterations, b.keyBlob);
        store.deleteBackup(me); // مشفّرة بالمفتاح القديم؛ الجهاز يرفع نسخة جديدة
        store.deleteOtherSessions(me, await sha256Hex(bearer(req)!));
        return json({ ok: true });
      }

      if (url.pathname === "/v1/account" && req.method === "GET") {
        const r = accounts.row(me)!;
        return json({ username: me, uid: r.uid, handleChangedAt: r.handle_changed_at,
                      nextHandleChangeAt: r.handle_changed_at ? r.handle_changed_at + HANDLE_COOLDOWN_MS : null });
      }

      if (url.pathname === "/v1/account/handle" && req.method === "PUT") {
        // change the public @handle; relations follow because the rename covers every table in one transaction
        const b: any = await req.json().catch(() => null);
        const handle = typeof b?.handle === "string" ? b.handle.toLowerCase() : "";
        if (!USERNAME_RE.test(handle)) return json({ error: "bad_username" }, 400);
        if (!isB64(b?.keyBlob, 8192)) return json({ error: "bad_auth" }, 400);   // identity re-sealed for the new handle
        if (handle === me) return json({ ok: true, username: me });
        const r = accounts.row(me)!;
        if (r.handle_changed_at && Date.now() - r.handle_changed_at < HANDLE_COOLDOWN_MS)
          return json({ error: "too_soon", nextHandleChangeAt: r.handle_changed_at + HANDLE_COOLDOWN_MS }, 429);
        if (!accounts.handleAvailable(handle, r.uid)) return json({ error: "username_taken" }, 409);
        const a = store.authOf(me);
        accounts.rename(me, handle, r.uid);
        if (a?.auth_hash) store.setAuth(handle, a.auth_hash, a.kdf_salt!, a.kdf_iter!, b.keyBlob);
        store.deleteBackup(handle);   // sealed for the old handle; the app uploads a new one
        // live sockets follow the new name
        const set = sockets.get(me);
        if (set) { sockets.delete(me); sockets.set(handle, set); for (const ws of set) ws.data.username = handle; }
        const ww = watchers.get(me);
        if (ww) { watchers.delete(me); watchers.set(handle, ww); for (const w of ww) { w.data.watching?.delete(me); w.data.watching?.add(handle); } }
        for (const [k, v] of callInvites) if (v.caller === me || v.callee === me) callInvites.delete(k);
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
          const b: any = await req.json().catch(() => null);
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
        const b: any = await req.json().catch(() => null);
        if (!b) return json({ error: "bad_json" }, 400);
        if (b.preKeys !== undefined) {
          if (!validPreKeys(b.preKeys)) return json({ error: "bad_keys" }, 400);
          // replace: بعد تسجيل الدخول على جهاز جديد تُستبدل المفاتيح المسبقة القديمة
          if (b.replace === true) store.replacePreKeys(me, b.preKeys);
          else store.addPreKeys(me, b.preKeys);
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
        const b: any = await req.json().catch(() => null);
        const peer = typeof b?.username === "string" ? b.username.toLowerCase() : "";
        if (!USERNAME_RE.test(peer)) return json({ error: "bad_username" }, 400);
        if (peer === me) return json({ error: "self" }, 400);
        if (!store.userExists(peer)) return json({ error: "not_found" }, 404);
        const notify = (to: string, event: string, who: string) => pushTo(to, { t: "contact", event, username: who });
        switch (cm[1]) {
          case "request": {
            if (store.areContacts(me, peer)) return json({ ok: true, state: "contact" });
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
        // ticket for the UDP media relay; contacts only
        const b: any = await req.json().catch(() => null);
        const peer = typeof b?.peer === "string" ? b.peer.toLowerCase() : "";
        const callIdHex = typeof b?.callId === "string" ? b.callId : "";
        if (!/^[0-9a-f]{32}$/.test(callIdHex) || !(b.side === 0 || b.side === 1)) return json({ error: "bad_call" }, 400);
        if (!USERNAME_RE.test(peer) || !store.areContacts(me, peer)) return json({ error: "not_contact" }, 403);
        const inv = callInvites.get(callIdHex);
        if (b.side === 0) {
          if (inv && inv.caller !== me) return json({ error: "bad_call" }, 409);
          callInvites.set(callIdHex, { caller: me, callee: peer, at: Date.now() });
        } else if (!inv || inv.caller !== peer || inv.callee !== me) {
          return json({ error: "bad_call" }, 409);
        }
        for (const [k, v] of callInvites) if (v.at < Date.now() - TICKET_TTL_S * 1000) callInvites.delete(k);
        const expiry = Math.floor(Date.now() / 1000) + TICKET_TTL_S;
        const ticket = makeTicket(relaySecret, Buffer.from(callIdHex, "hex"), b.side, expiry);
        return json({ host: opts.relayHost ?? url.hostname, port: relayPort, expiry, ticket: ticket.toString("base64") });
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
      if (url.pathname === "/v1/groups" && req.method === "GET") return json({ groups: groups.groupsOf(me) });
      if (url.pathname === "/v1/groups" && req.method === "POST") {
        const b: any = await req.json().catch(() => null);
        const ms = Array.isArray(b?.members) ? [...new Set(b.members.map((x: unknown) => String(x).toLowerCase()))] as string[] : null;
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
        const b: any = req.method === "GET" ? null : await req.json().catch(() => null);
        switch (gm[2] ?? "") {
          case "":
            if (req.method === "GET") return json({ gid, adminsOnly: groups.adminsOnly(gid), stateUpdated: groups.state(gid)?.state_updated ?? 0, members: groups.members(gid) });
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
              const add = Array.isArray(b?.add) ? [...new Set(b.add.map((x: unknown) => String(x).toLowerCase()))] as string[] : [];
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
              const u = String(b?.username ?? "").toLowerCase();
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
              const u = String(b?.username ?? "").toLowerCase();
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
              if (typeof b?.adminsOnly !== "boolean") return json({ error: "bad_request" }, 400);
              groups.setAdminsOnly(gid, b.adminsOnly);
              pushGroup(gid, { event: "settings", by: me, adminsOnly: b.adminsOnly });
              return json({ ok: true });
            }
            break;
        }
        return json({ error: "not_found" }, 404);
      }

      // encrypted attachments
      if (url.pathname === "/v1/blobs" && req.method === "PUT") {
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
        return json({ id: await blobs.put(me, to, data), size: data.length, maxAgeDays: 30 });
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
        blobs.deleteOwner(me);
        statuses.deleteOwner(me);
        store.db.query("DELETE FROM profiles WHERE username=?").run(me);
        const uid = accounts.row(me)?.uid;
        for (const g of groups.leaveAll(me)) pushGroup0(g, { event: "left", by: me, users: [me] });
        store.deleteUser(me);
        if (uid) accounts.reserve(me, uid);   // nobody can take a deleted handle for 14 days
        for (const ws of sockets.get(me) ?? []) ws.close(4001, "deleted");
        return json({ ok: true });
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
        if (wasOffline) pushPresence(u);
        const pending = store.pendingFor(u);
        ws.send(JSON.stringify({ t: "hello", protocol: PROTOCOL_VERSION, pending: pending.length }));
        for (const m of pending) ws.send(JSON.stringify({ t: "msg", ...m }));
      },
      message(ws, raw) {
        const me = ws.data.username;
        let m: any;
        try {
          m = JSON.parse(String(raw));
        } catch {
          return ws.send(JSON.stringify({ t: "error", error: "bad_json" }));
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
            if (!(m.type === 2 || m.type === 3) || !isB64(m.body, MAX_BODY_B64))
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "bad_message" }));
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
            const ids: string[] = [];
            for (const mem of groups.members(gid)) {
              if (mem.username === me) continue;
              const id = crypto.randomUUID();
              ids.push(id);
              store.queueMessage(id, mem.username, me, 4, m.body, ts);
              pushTo(mem.username, { t: "msg", id, sender: me, type: 4, body: m.body, ts });
            }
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
              pushTo(mem.username, { t: "relay", sender: me, gid, kind: String(m.kind ?? "").slice(0, 32), body: m.body });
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
            const ok = pushTo(to, { t: "relay", sender: me, kind: String(m.kind ?? "").slice(0, 32), body: m.body });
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
      },
      close(ws) {
        const u = ws.data.username;
        sockets.get(u)?.delete(ws);
        unwatchAll(ws);
        if ((sockets.get(u)?.size ?? 0) === 0) { store.setLastSeen(u, Date.now()); pushPresence(u); }
      },
    },
  });

  const relay = startRelay({ port: relayPort, secret: relaySecret, hostname: opts.hostname });

  return {
    server,
    store,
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
  createServer({ port, dbPath, relayPort: Number(process.env.RELAY_PORT ?? 3478), relayHost: process.env.RELAY_HOST });
  console.log(`Project M server listening on :${port}`);
}
