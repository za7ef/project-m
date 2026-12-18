// 2.14 security fixes: each test reproduces a bug found in the December 2026 review and checks the fix.
import { test, expect, beforeAll, afterAll } from "bun:test";
import { createServer, TokenBucket, asObj, str } from "../src/server";
import { Database } from "bun:sqlite";
import { BlobStore } from "../src/blobs";
import { Store, SESSION_IDLE_MS } from "../src/db";
import { mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

let srv: ReturnType<typeof createServer>;
let base = "";
const b64 = (s: string) => Buffer.from(s).toString("base64");
const tok = (c: string) => c.repeat(43);
const H = (t: string) => ({ authorization: "Bearer " + t });
const dev = (u: string) => new Bun.CryptoHasher("sha256").update("dev|" + u).digest("hex");

function reg(username: string, token: string, invite?: string) {
  return fetch(base + "/v1/register", {
    method: "POST", headers: { "x-device": dev(username) },
    body: JSON.stringify({ username, token, invite, registrationId: 1, identityKey: b64("id" + username),
      signedPreKey: { id: 1, pub: b64("spk"), sig: b64("sig") }, preKeys: [{ id: 1, pub: b64("pk") }] }),
  });
}
function ws(token: string): Promise<{ sock: WebSocket; msgs: any[]; closed: Promise<number> }> {
  return new Promise((res, rej) => {
    const sock = new WebSocket(base.replace("http", "ws") + "/v1/ws", { headers: H(token) } as any);
    const msgs: any[] = [];
    let onClose: (c: number) => void = () => {};
    const closed = new Promise<number>((r) => (onClose = r));
    sock.onmessage = (e) => msgs.push(JSON.parse(String(e.data)));
    sock.onclose = (e) => onClose(e.code);
    sock.onopen = () => res({ sock, msgs, closed });
    sock.onerror = rej;
  });
}
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));

beforeAll(async () => {
  srv = createServer({ port: 0, dbPath: ":memory:", hostname: "127.0.0.1", relayPort: 0, registerLimit: 1000, loginIpLimit: 1000, allowLegacyRegister: true });
  base = `http://127.0.0.1:${srv.server.port}`;
  expect((await reg("sam", tok("s"))).status).toBe(200);
  expect((await reg("tia", tok("t"))).status).toBe(200);
  await fetch(base + "/v1/contacts/request", { method: "POST", headers: H(tok("s")), body: JSON.stringify({ username: "tia" }) });
  await fetch(base + "/v1/contacts/accept", { method: "POST", headers: H(tok("t")), body: JSON.stringify({ username: "sam" }) });
});
afterAll(() => srv.stop());

test("helpers: asObj accepts only plain objects, str never calls toString", () => {
  for (const v of [null, 1, "x", [], true]) expect(asObj(v)).toBeNull();
  expect(asObj({ a: 1 })).toEqual({ a: 1 });
  expect(str({ toString: null })).toBe("");
  expect(str(5)).toBe("5");
  expect(str("ok")).toBe("ok");
});

test("WebSocket: null, array, number and hostile frames don't crash the server", async () => {
  const a = await ws(tok("s"));
  for (const f of ["null", "[]", "7", '"x"', "{", '{"t":"relay","to":"tia","kind":{"toString":null},"body":"eA=="}',
                   '{"t":"send","to":{"toString":null},"type":3,"body":"eA=="}'])
    a.sock.send(f);
  await sleep(150);
  expect(a.msgs.filter((m) => m.error === "bad_json").length).toBeGreaterThanOrEqual(5);
  // still alive and answering
  expect((await (await fetch(base + "/v1/health")).json()).ok).toBe(true);
  a.sock.send(JSON.stringify({ t: "send", ref: "ok1", to: "tia", type: 3, body: b64("hi") }));
  await sleep(100);
  expect(a.msgs.some((m) => m.t === "sent" || m.ref === "ok1")).toBe(true);
  a.sock.close();
});

test("HTTP: null and non-object JSON bodies get 400, never a 500 or a stack trace", async () => {
  for (const [path, method] of [["/v1/register", "POST"], ["/v1/keys", "PUT"], ["/v1/contacts/request", "POST"], ["/v1/groups", "POST"], ["/v1/reports", "POST"]]) {
    for (const body of ["null", "[]", "5", "{bad"]) {
      const r = await fetch(base + path, { method, headers: H(tok("s")), body });
      const t = await r.text();
      // reports answer 503 "reports_unavailable" in this test server (no admin enrolled); anything else is a 4xx
      if (r.status === 503) expect(t).toContain("reports_unavailable"); else expect(r.status).toBeLessThan(500);
      expect(t).not.toContain("at ");
      expect(t).not.toContain(".ts:");
    }
  }
  const r = await fetch(base + "/v1/register", { method: "POST", body: "null" });
  expect((await r.json()).error).toBe("bad_json");
});

test("WebSocket: a flood of stored messages is cut by the per-account rate limit", async () => {
  const a = await ws(tok("s"));
  for (let i = 0; i < 600; i++) a.sock.send(JSON.stringify({ t: "send", ref: "f" + i, to: "tia", type: 3, body: b64("x") }));
  await sleep(400);
  const limited = a.msgs.filter((m) => m.error === "rate_limited");
  expect(limited.length).toBeGreaterThan(100);
  expect(limited[0].ref).toMatch(/^f\d+$/);   // the app marks that one message failed
  a.sock.close();
});

test("token bucket refills over time", async () => {
  const b = new TokenBucket(2, 20);
  expect(b.take("u")).toBe(true);
  expect(b.take("u")).toBe(true);
  expect(b.take("u")).toBe(false);
  await sleep(120);
  expect(b.take("u")).toBe(true);
});

test("WebSocket: one account can hold at most 4 sockets, the oldest is closed with a normal reconnect code", async () => {
  const socks = [];
  for (let i = 0; i < 5; i++) socks.push(await ws(tok("t")));
  const code = await Promise.race([socks[0].closed, sleep(1000).then(() => -1)]);
  expect(code).toBe(1013);   // not 4002/4003/4005, so the app just reconnects
  for (const s of socks.slice(1)) expect(s.sock.readyState).toBe(WebSocket.OPEN);
  for (const s of socks) s.sock.close();
});

test("queue stats count messages and bytes per recipient", () => {
  srv.store.queueMessage("q1", "tia", "sam", 3, "abcd", Date.now());
  const s = srv.store.queueStats(["tia", "nobody"]);
  expect(s.get("tia")!.n).toBeGreaterThanOrEqual(1);
  expect(s.get("tia")!.bytes).toBeGreaterThanOrEqual(4);
  expect(s.get("nobody")).toEqual({ n: 0, bytes: 0 });
});

test("invite codes: two parallel sign-ups can't both use one code", async () => {
  const k = srv as any;
  k.admin.setRegistration("invite");
  const [code] = k.admin.makeInvites(1);
  const rs = await Promise.all(["race1", "race2", "race3", "race4"].map((u, i) => reg(u, tok(String.fromCharCode(100 + i)), code)));
  const ok = rs.filter((r) => r.status === 200).length;
  expect(ok).toBe(1);
  expect(k.admin.claimInvite(code, "late")).toBe(false);
  k.admin.setRegistration("open");
});

test("blob quota: parallel uploads can't pass the quota", async () => {
  const db = new Database(":memory:");
  const bs = new BlobStore(db, mkdtempSync(join(tmpdir(), "pm-blob-")));
  const data = new Uint8Array(40);
  const ids = await Promise.all(Array.from({ length: 5 }, () => bs.put("u", ["v"], data, 100)));
  expect(ids.filter(Boolean).length).toBe(2);
  expect(bs.usedBy("u")).toBe(80);
});

test("prekeys: an account can't store more than the cap", async () => {
  const keys = (from: number) => Array.from({ length: 200 }, (_, i) => ({ id: from + i, pub: b64("p" + (from + i)) }));
  let last: any;
  for (let n = 0; n < 7; n++)
    last = await (await fetch(base + "/v1/keys", { method: "PUT", headers: H(tok("s")), body: JSON.stringify({ preKeys: keys(10_000 + n * 200) }) })).json();
  expect(last.preKeyCount).toBe(1000);
});

test("sessions: sliding 90-day expiry; old sessions are kept and only idle ones end", () => {
  const st = new Store(":memory:");
  (st as any).db.exec("INSERT INTO users (username, token_hash, registration_id, identity_key, spk_id, spk_pub, spk_sig, created_at) VALUES ('x','',1,'a',1,'a','a',0)");
  st.addSession("h1", "x");
  const now = Date.now();
  expect(st.userByTokenHash("h1", now + SESSION_IDLE_MS - 1000)).toBe("x");          // used: clock restarts
  expect(st.userByTokenHash("h1", now + 2 * SESSION_IDLE_MS - 5000)).toBe("x");
  expect(st.userByTokenHash("h1", now + 4 * SESSION_IDLE_MS)).toBeNull();            // idle 90+ days: signed out
  expect(st.userByTokenHash("h1", now)).toBeNull();
});
