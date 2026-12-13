// خادم «سِرّ»: تسجيل المفاتيح العامة، توزيع حزم المفاتيح، وتخزين الرسائل المشفّرة وتمريرها.
// مصمَّم ليستوعب المراحل القادمة: نوع "relay" يمرّر إشارات WebRTC (المرحلة 2) ورسائل الألعاب (المرحلة 4) لحظياً دون تخزين.
import { Store, type PreKey, type SignedPreKey } from "./db";

export const PROTOCOL_VERSION = 1;
const USERNAME_RE = /^[a-z0-9_]{3,24}$/;
const B64_RE = /^[A-Za-z0-9+/=]+$/;
const MAX_BODY_B64 = 256 * 1024; // حد أقصى لحجم الرسالة المشفّرة (المرحلة 1 نصوص فقط)
const MAX_PREKEYS_PER_UPLOAD = 200;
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

type WsData = { username: string };

export function createServer(opts: { port: number; dbPath: string; hostname?: string }) {
  const store = new Store(opts.dbPath);
  const sockets = new Map<string, Set<import("bun").ServerWebSocket<WsData>>>();
  const registerLimiter = new RateLimiter(10, 3600_000);
  const apiLimiter = new RateLimiter(300, 60_000);

  async function auth(req: Request): Promise<string | null> {
    const h = req.headers.get("authorization") || "";
    const m = /^Bearer ([A-Za-z0-9_-]{32,128})$/.exec(h);
    if (!m) return null;
    return store.userByTokenHash(await sha256Hex(m[1]));
  }

  function pushTo(username: string, payload: unknown): boolean {
    const set = sockets.get(username);
    if (!set || set.size === 0) return false;
    const s = JSON.stringify(payload);
    for (const ws of set) ws.send(s);
    return true;
  }

  const purgeTimer = setInterval(() => store.purgeOlderThan(MESSAGE_TTL_MS), 3600_000);

  const server = Bun.serve<WsData, {}>({
    port: opts.port,
    hostname: opts.hostname ?? "0.0.0.0",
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
        if (typeof b.token !== "string" || !/^[A-Za-z0-9_-]{32,128}$/.test(b.token))
          return json({ error: "bad_token" }, 400);
        if (!isId(b.registrationId) || !isB64(b.identityKey) || !validSpk(b.signedPreKey) || !validPreKeys(b.preKeys))
          return json({ error: "bad_keys" }, 400);
        if (store.userExists(username)) return json({ error: "username_taken" }, 409);
        store.createUser(username, await sha256Hex(b.token), b.registrationId, b.identityKey, b.signedPreKey, b.preKeys);
        return json({ ok: true, username });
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

      if (url.pathname === "/v1/keys" && req.method === "PUT") {
        const b: any = await req.json().catch(() => null);
        if (!b) return json({ error: "bad_json" }, 400);
        if (b.preKeys !== undefined) {
          if (!validPreKeys(b.preKeys)) return json({ error: "bad_keys" }, 400);
          store.addPreKeys(me, b.preKeys);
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

      const bm = /^\/v1\/keys\/([a-z0-9_]{3,24})$/.exec(url.pathname);
      if (bm && req.method === "GET") {
        const bundle = store.takeBundle(bm[1]);
        if (!bundle) return json({ error: "not_found" }, 404);
        return json(bundle);
      }

      if (url.pathname === "/v1/account" && req.method === "DELETE") {
        store.deleteUser(me);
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
        sockets.get(u)!.add(ws);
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
            if (!(m.type === 2 || m.type === 3) || !isB64(m.body, MAX_BODY_B64))
              return ws.send(JSON.stringify({ t: "error", ref: m.ref, error: "bad_message" }));
            const id = crypto.randomUUID();
            const ts = Date.now();
            store.queueMessage(id, to, me, m.type, m.body, ts);
            pushTo(to, { t: "msg", id, sender: me, type: m.type, body: m.body, ts });
            return ws.send(JSON.stringify({ t: "sent", ref: m.ref, id, ts }));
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
            const ok = pushTo(to, { t: "relay", sender: me, kind: String(m.kind ?? "").slice(0, 32), body: m.body });
            return ws.send(JSON.stringify({ t: "relayed", ref: m.ref, online: ok }));
          }
          default:
            return ws.send(JSON.stringify({ t: "error", error: "unknown_type" }));
        }
      },
      close(ws) {
        sockets.get(ws.data.username)?.delete(ws);
      },
    },
  });

  return {
    server,
    store,
    stop() {
      clearInterval(purgeTimer);
      server.stop(true);
      store.close();
    },
  };
}

if (import.meta.main) {
  const port = Number(process.env.PORT ?? 8080);
  const dbPath = process.env.DB_PATH ?? "./data/sirr.db";
  await Bun.write(dbPath + ".keep", "");
  createServer({ port, dbPath });
  console.log(`sirr server listening on :${port}`);
}
