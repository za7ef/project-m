import { test, expect, beforeAll, afterAll } from "bun:test";
import { createServer } from "../src/server";

let srv: ReturnType<typeof createServer>;
let base = "";
const b64 = (s: string) => Buffer.from(s).toString("base64");
const tokA = "a".repeat(43);
const tokB = "b".repeat(43);

function reg(username: string, token: string, n = 3) {
  return fetch(base + "/v1/register", {
    method: "POST",
    body: JSON.stringify({
      username,
      token,
      registrationId: 42,
      identityKey: b64("idkey-" + username),
      signedPreKey: { id: 1, pub: b64("spk"), sig: b64("sig") },
      preKeys: Array.from({ length: n }, (_, i) => ({ id: i + 1, pub: b64("pk" + i) })),
    }),
  });
}

function ws(token: string): Promise<{ sock: WebSocket; msgs: any[]; next: (t: string) => Promise<any> }> {
  return new Promise((res, rej) => {
    const sock = new WebSocket(base.replace("http", "ws") + "/v1/ws", { headers: { authorization: "Bearer " + token } } as any);
    const msgs: any[] = [];
    const waiters: [string, (m: any) => void][] = [];
    sock.onmessage = (e) => {
      const m = JSON.parse(String(e.data));
      const i = waiters.findIndex(([t]) => t === m.t);
      if (i >= 0) waiters.splice(i, 1)[0][1](m);
      else msgs.push(m);
    };
    const next = (t: string) =>
      new Promise<any>((r) => {
        const i = msgs.findIndex((m) => m.t === t);
        if (i >= 0) return r(msgs.splice(i, 1)[0]);
        waiters.push([t, r]);
      });
    sock.onopen = () => res({ sock, msgs, next });
    sock.onerror = rej;
  });
}

beforeAll(() => {
  srv = createServer({ port: 0, dbPath: ":memory:", hostname: "127.0.0.1", relayPort: 0, registerLimit: 100, loginIpLimit: 1000, allowLegacyRegister: true });
  base = `http://127.0.0.1:${srv.server.port}`;
});
afterAll(() => srv.stop());

test("health", async () => {
  const r = await (await fetch(base + "/v1/health")).json();
  expect(r.ok).toBe(true);
});

test("register validates and rejects duplicates", async () => {
  expect((await reg("alice", tokA)).status).toBe(200);
  expect((await reg("alice", tokA)).status).toBe(409);
  expect((await reg("Bad Name!", tokA)).status).toBe(400);
  expect((await reg("bob", tokB)).status).toBe(200);
});

test("auth required", async () => {
  expect((await fetch(base + "/v1/keys/bob")).status).toBe(401);
});

const post = (tok: string, path: string, username: string) =>
  fetch(base + "/v1/contacts/" + path, { method: "POST", headers: { authorization: "Bearer " + tok }, body: JSON.stringify({ username }) });
const list = async (tok: string) => (await fetch(base + "/v1/contacts", { headers: { authorization: "Bearer " + tok } })).json();
const tokC = "c".repeat(43);

test("strangers cannot fetch keys or message", async () => {
  const h = { authorization: "Bearer " + tokA };
  expect((await fetch(base + "/v1/keys/bob", { headers: h })).status).toBe(403);
  const a = await ws(tokA);
  await a.next("hello");
  a.sock.send(JSON.stringify({ t: "send", ref: "s1", to: "bob", type: 3, body: b64("x") }));
  expect((await a.next("error")).error).toBe("not_contact");
  a.sock.send(JSON.stringify({ t: "relay", ref: "s2", to: "bob", kind: "call", body: b64("x") }));
  expect((await a.next("error")).error).toBe("not_contact");
  a.sock.close();
  expect(srv.store.pendingCount("bob")).toBe(0);
});

test("request, live event, accept", async () => {
  const b = await ws(tokB);
  await b.next("hello");
  expect((await (await post(tokA, "request", "Bob")).json()).state).toBe("pending");
  const ev = await b.next("contact");
  expect(ev).toEqual({ t: "contact", event: "request", username: "alice" });
  expect((await list(tokA)).outgoing.map((x: any) => x.username)).toEqual(["bob"]);
  expect((await list(tokB)).incoming.map((x: any) => x.username)).toEqual(["alice"]);
  expect((await post(tokB, "accept", "alice")).status).toBe(200);
  expect((await list(tokA)).contacts.map((x: any) => x.username)).toEqual(["bob"]);
  expect((await list(tokB)).contacts.map((x: any) => x.username)).toEqual(["alice"]);
  expect((await list(tokA)).outgoing).toEqual([]);
  b.sock.close();
  expect((await post(tokA, "accept", "bob")).status).toBe(404); // لا يوجد طلب
  expect((await post(tokA, "request", "alice")).status).toBe(400); // النفس
  expect((await post(tokA, "request", "nobody")).status).toBe(404);
});

test("reject is silent, block hides, mutual request auto-accepts, remove cuts", async () => {
  expect((await reg("carol", tokC)).status).toBe(200);
  // رفض صامت
  await post(tokC, "request", "alice");
  await post(tokA, "reject", "carol");
  expect((await list(tokA)).incoming).toEqual([]);
  expect((await list(tokC)).outgoing.map((x: any) => x.username)).toEqual(["alice"]);
  // إلغاء ثم طلب متبادل
  await post(tokC, "cancel", "alice");
  expect((await list(tokC)).outgoing).toEqual([]);
  await post(tokA, "request", "carol");
  expect((await (await post(tokC, "request", "alice")).json()).state).toBe("contact");
  expect(srv.store.areContacts("alice", "carol")).toBe(true);
  // إزالة
  await post(tokC, "remove", "alice");
  expect(srv.store.areContacts("alice", "carol")).toBe(false);
  expect(srv.store.areContacts("carol", "alice")).toBe(false);
  // الحظر: طلب carol يبدو معلّقًا لها ولا يظهر عند alice
  await post(tokA, "block", "carol");
  expect((await (await post(tokC, "request", "alice")).json()).state).toBe("pending");
  expect((await list(tokA)).incoming).toEqual([]);
  expect((await list(tokA)).blocked.map((x: any) => x.username)).toEqual(["carol"]);
  expect((await post(tokA, "request", "carol")).status).toBe(409);
  await post(tokA, "unblock", "carol");
  expect((await list(tokA)).blocked).toEqual([]);
  await post(tokC, "cancel", "alice");
});

test("bundle consumes one-time prekeys", async () => {
  const h = { authorization: "Bearer " + tokA };
  const b1 = await (await fetch(base + "/v1/keys/bob", { headers: h })).json();
  expect(b1.preKey.id).toBe(1);
  const b2 = await (await fetch(base + "/v1/keys/bob", { headers: h })).json();
  expect(b2.preKey.id).toBe(2);
  const c = await (await fetch(base + "/v1/keys/count", { headers: { authorization: "Bearer " + tokB } })).json();
  expect(c.preKeyCount).toBe(1);
});

test("offline store-and-forward then ack", async () => {
  const a = await ws(tokA);
  await a.next("hello");
  a.sock.send(JSON.stringify({ t: "send", ref: "r1", to: "bob", type: 3, body: b64("cipher1") }));
  const sent = await a.next("sent");
  expect(sent.ref).toBe("r1");

  const b = await ws(tokB);
  const hello = await b.next("hello");
  expect(hello.pending).toBe(1);
  const m = await b.next("msg");
  expect(m.sender).toBe("alice");
  expect(m.body).toBe(b64("cipher1"));
  b.sock.send(JSON.stringify({ t: "ack", ids: [m.id] }));
  await Bun.sleep(50);
  expect(srv.store.pendingCount("bob")).toBe(0);

  // تسليم لحظي عندما يكون المستلم متصلاً
  a.sock.send(JSON.stringify({ t: "send", ref: "r2", to: "bob", type: 2, body: b64("cipher2") }));
  const live = await b.next("msg");
  expect(live.body).toBe(b64("cipher2"));

  // relay بدون تخزين
  a.sock.send(JSON.stringify({ t: "relay", ref: "r3", to: "bob", kind: "call", body: b64("sdp") }));
  const rl = await b.next("relay");
  expect(rl.kind).toBe("call");
  expect((await a.next("relayed")).online).toBe(true);

  a.sock.send(JSON.stringify({ t: "send", ref: "r4", to: "nobody", type: 3, body: b64("x") }));
  expect((await a.next("error")).error).toBe("no_such_user");
  // بعد الإزالة يُرفض الإرسال من الخادم
  await post(tokB, "remove", "alice");
  a.sock.send(JSON.stringify({ t: "send", ref: "r5", to: "bob", type: 2, body: b64("x") }));
  expect((await a.next("error")).error).toBe("not_contact");
  expect((await a.next("contact")).event).toBe("removed");
  a.sock.close();
  b.sock.close();
});

test("user exists check does not consume prekeys", async () => {
  const h = { authorization: "Bearer " + tokA };
  expect((await fetch(base + "/v1/users/bob", { headers: h })).status).toBe(200);
  expect((await fetch(base + "/v1/users/nobody", { headers: h })).status).toBe(404);
});

test("ws rejects bad token", async () => {
  const r = await fetch(base + "/v1/ws", { headers: { authorization: "Bearer " + "z".repeat(43), upgrade: "websocket" } });
  expect(r.status).toBe(401);
});

// ---- كلمة المرور والجلسات والنسخ الاحتياطي (1.2) ----
const key32 = (c: string) => Buffer.alloc(32, c).toString("base64");
const salt16 = Buffer.alloc(16, 7).toString("base64");
function regPw(username: string, key: string) {
  return fetch(base + "/v1/register", {
    method: "POST",
    body: JSON.stringify({
      username, registrationId: 0, identityKey: b64("id-" + username),
      signedPreKey: { id: 1, pub: b64("spk"), sig: b64("sig") }, preKeys: [{ id: 1, pub: b64("pk") }],
      auth: { key, salt: salt16, iterations: 600000 }, keyBlob: b64("sealed-identity"), pwPolicy: 2,
    }),
  });
}
const login = (username: string, authKey: string) =>
  fetch(base + "/v1/login", { method: "POST", body: JSON.stringify({ username, authKey }) });
const authed = (tok: string, path: string, method = "GET", body?: unknown) =>
  fetch(base + path, { method, headers: { authorization: "Bearer " + tok }, body: body ? JSON.stringify(body) : undefined });

test("password sign-up, login, logout, contacts survive", async () => {
  const r = await (await regPw("dave", key32("d"))).json();
  expect(r.token.length).toBeGreaterThan(30);
  expect((await regPw("dave", key32("d"))).status).toBe(409);
  // المعاملات: ملح حقيقي للحساب، وملح مزيّف ثابت لغير الموجود
  const p = await (await fetch(base + "/v1/login/params/dave")).json();
  expect(p).toEqual({ salt: salt16, iterations: 600000 });
  const f1 = await (await fetch(base + "/v1/login/params/ghost")).json();
  const f2 = await (await fetch(base + "/v1/login/params/ghost")).json();
  expect(f1.salt).toBe(f2.salt);
  expect(f1.iterations).toBe(600000);
  // جهة اتصال قبل الخروج
  await post(r.token, "request", "alice");
  await post(tokA, "accept", "dave");
  // الخروج يبطل الرمز
  expect((await authed(r.token, "/v1/logout", "POST")).status).toBe(200);
  expect((await authed(r.token, "/v1/contacts")).status).toBe(401);
  // كلمة مرور خاطئة
  expect((await login("dave", key32("x"))).status).toBe(401);
  expect((await login("ghost", key32("x"))).status).toBe(401);
  // دخول صحيح يعيد المفتاح المختوم وجهات الاتصال
  const l = await (await login("Dave", key32("d"))).json();
  expect(l.keyBlob).toBe(b64("sealed-identity"));
  expect(l.hasBackup).toBe(false);
  expect((await (await authed(l.token, "/v1/contacts")).json()).contacts.map((x: any) => x.username)).toEqual(["alice"]);
  // المفاتيح المسبقة تُستبدل بعد الدخول
  await authed(l.token, "/v1/keys", "PUT", { preKeys: [{ id: 50, pub: b64("n1") }, { id: 51, pub: b64("n2") }], replace: true });
  expect((await (await authed(l.token, "/v1/keys/count")).json()).preKeyCount).toBe(2);
});

test("backup put/get/delete and size limit", async () => {
  const l = await (await login("dave", key32("d"))).json();
  expect((await authed(l.token, "/v1/backup")).status).toBe(404);
  expect((await authed(l.token, "/v1/backup", "PUT", { blob: b64("enc-chats") })).status).toBe(200);
  expect((await (await authed(l.token, "/v1/backup")).json()).blob).toBe(b64("enc-chats"));
  const l2 = await (await login("dave", key32("d"))).json();
  expect(l2.hasBackup).toBe(true);
  l.token = l2.token; // 2.8.4: a new login signs out the older session
  const big = "A".repeat(12 * 1024 * 1024 + 4);
  expect((await authed(l.token, "/v1/backup", "PUT", { blob: big })).status).toBe(413);
  expect((await authed(l.token, "/v1/backup", "DELETE")).status).toBe(200);
  expect((await authed(l.token, "/v1/backup")).status).toBe(404);
});

test("password change requires old key, kills other sessions and backup", async () => {
  // 2.8.4: one device per account, the newest login wins
  const s2 = (await (await login("dave", key32("d"))).json()).token;
  const s1 = (await (await login("dave", key32("d"))).json()).token;
  await authed(s1, "/v1/backup", "PUT", { blob: b64("old") });
  const body = { auth: { key: key32("n"), salt: Buffer.alloc(16, 9).toString("base64"), iterations: 600000 }, keyBlob: b64("resealed"), pwPolicy: 2 };
  expect((await authed(s1, "/v1/account/password", "PUT", { ...body, oldAuthKey: key32("x") })).status).toBe(401);
  expect((await authed(s1, "/v1/account/password", "PUT", { ...body, oldAuthKey: key32("d") })).status).toBe(200);
  expect((await authed(s1, "/v1/contacts")).status).toBe(200);
  expect((await authed(s2, "/v1/contacts")).status).toBe(401);
  expect((await authed(s1, "/v1/backup")).status).toBe(404);
  expect((await login("dave", key32("d"))).status).toBe(401);
  expect((await (await login("dave", key32("n"))).json()).keyBlob).toBe(b64("resealed"));
});

test("legacy 1.1 token accounts still work and can set a password", async () => {
  const tok = "e".repeat(43);
  expect((await reg("erin", tok)).status).toBe(200);
  expect((await authed(tok, "/v1/contacts")).status).toBe(200);
  const body = { auth: { key: key32("e"), salt: salt16, iterations: 600000 }, keyBlob: b64("k"), pwPolicy: 2 };
  const pr = await authed(tok, "/v1/account/password", "PUT", body);
  expect(pr.status).toBe(200);
  expect((await login("erin", key32("e"))).status).toBe(200);
});

test("old database is migrated", async () => {
  const { Database } = await import("bun:sqlite");
  const path = "/tmp/pm-migrate-" + Date.now() + ".db";
  const old = new Database(path);
  old.exec(`CREATE TABLE users (username TEXT PRIMARY KEY, token_hash TEXT NOT NULL, registration_id INTEGER NOT NULL,
    identity_key TEXT NOT NULL, spk_id INTEGER NOT NULL, spk_pub TEXT NOT NULL, spk_sig TEXT NOT NULL, created_at INTEGER NOT NULL);
    INSERT INTO users VALUES ('olduser','abc',0,'k',1,'p','s',1);`);
  old.close();
  const { Store } = await import("../src/db");
  const st = new Store(path);
  expect(st.userByTokenHash("abc")).toBe("olduser");
  expect(st.authOf("olduser")!.auth_hash).toBeNull();
  st.close();
  for (const x of ["", "-wal", "-shm"]) await Bun.file(path + x).exists() && (await import("fs")).unlinkSync(path + x);
});

test("login is rate limited per username", async () => {
  let last = 0;
  for (let i = 0; i < 12; i++) last = (await login("dave", key32("z"))).status;
  expect(last).toBe(429);
});


test("call tickets: contacts only, callee must be invited; relay forwards sealed packets", async () => {
  const f = "f".repeat(43), g = "g".repeat(43), h = "h".repeat(43);
  await reg("frank", f); await reg("gina", g); await reg("hank", h);
  await post(f, "request", "gina"); await post(g, "accept", "frank");
  const callId = "ab".repeat(16);
  const t = (tok: string, peer: string, side: number) =>
    fetch(base + "/v1/call/ticket", { method: "POST", headers: { authorization: "Bearer " + tok }, body: JSON.stringify({ peer, callId, side }) });
  expect((await t(h, "frank", 0)).status).toBe(403);           // not a contact
  expect((await t(g, "frank", 1)).status).toBe(409);           // no invite yet
  const ta = await (await t(f, "gina", 0)).json();
  const tb = await (await t(g, "frank", 1)).json();
  expect(ta.ticket.length).toBeGreaterThan(10);

  const r = await srv.relay;
  const pkt = (side: number, tk: any, payload: string) => {
    const hdr = Buffer.alloc(38);
    hdr[0] = 0x50; Buffer.from(callId, "hex").copy(hdr, 1); hdr[17] = side; hdr.writeUInt32BE(tk.expiry, 18);
    Buffer.from(tk.ticket, "base64").copy(hdr, 22);
    return Buffer.concat([hdr, Buffer.from(payload)]);
  };
  const got: string[] = [];
  const A = await Bun.udpSocket({ hostname: "127.0.0.1", socket: { data() {} } });
  const B = await Bun.udpSocket({ hostname: "127.0.0.1", socket: { data(_s, buf) { got.push(Buffer.from(buf).subarray(38).toString()); } } });
  B.send(pkt(1, tb, ""), r.port, "127.0.0.1");                  // callee registers
  await Bun.sleep(50);
  A.send(pkt(0, ta, "sealed-audio-1"), r.port, "127.0.0.1");
  const forged = pkt(0, { ...ta, ticket: Buffer.alloc(16).toString("base64") }, "forged");
  A.send(forged, r.port, "127.0.0.1");
  await Bun.sleep(100);
  expect(got).toEqual(["sealed-audio-1"]);
  A.close(); B.close();
});

test("encrypted attachments: contacts only, recipients only, deleted after download, cut on remove", async () => {
  const i = "i".repeat(43), j = "j".repeat(43), k = "k".repeat(43);
  await reg("ivan", i); await reg("jane", j); await reg("kim", k);
  await post(i, "request", "jane"); await post(j, "accept", "ivan");
  const H = (t: string) => ({ authorization: "Bearer " + t });
  const data = crypto.getRandomValues(new Uint8Array(200_000));
  expect((await fetch(base + "/v1/blobs?to=kim", { method: "PUT", headers: H(i), body: data })).status).toBe(403);
  const up = await (await fetch(base + "/v1/blobs?to=jane", { method: "PUT", headers: H(i), body: data })).json();
  expect(up.id).toMatch(/^[0-9a-f]{32}$/);
  expect((await fetch(base + "/v1/blobs/" + up.id, { headers: H(k) })).status).toBe(404);   // not a recipient
  const got = new Uint8Array(await (await fetch(base + "/v1/blobs/" + up.id, { headers: H(j) })).arrayBuffer());
  expect(Buffer.from(got).equals(Buffer.from(data))).toBe(true);
  await fetch(base + "/v1/blobs/" + up.id + "/done", { method: "POST", headers: H(j) });
  expect((await fetch(base + "/v1/blobs/" + up.id, { headers: H(j) })).status).toBe(404);   // gone after download
  const up2 = await (await fetch(base + "/v1/blobs?to=jane", { method: "PUT", headers: H(i), body: data })).json();
  await post(j, "remove", "ivan");
  expect((await fetch(base + "/v1/blobs/" + up2.id, { headers: H(j) })).status).toBe(404);  // removed contact
  expect(srv.blobs.usedBy("ivan")).toBe(0);
});

test("profiles: encrypted blob readable by self and contacts only", async () => {
  const l = "l".repeat(43), m = "m".repeat(43), n = "n".repeat(43);
  await reg("lina", l); await reg("maha", m); await reg("noor", n);
  await post(l, "request", "maha"); await post(m, "accept", "lina");
  const H = (t: string) => ({ authorization: "Bearer " + t });
  const blob = crypto.getRandomValues(new Uint8Array(5000));
  expect((await fetch(base + "/v1/profile", { method: "PUT", headers: H(l), body: blob })).status).toBe(200);
  expect((await fetch(base + "/v1/profile", { method: "PUT", headers: H(l), body: new Uint8Array(2_000_000) })).status).toBe(413);
  const got = new Uint8Array(await (await fetch(base + "/v1/profile/lina", { headers: H(m) })).arrayBuffer());
  expect(Buffer.from(got).equals(Buffer.from(blob))).toBe(true);
  expect((await fetch(base + "/v1/profile/lina", { headers: H(l) })).status).toBe(200);
  expect((await fetch(base + "/v1/profile/lina", { headers: H(n) })).status).toBe(404);   // stranger
  await post(m, "remove", "lina");
  expect((await fetch(base + "/v1/profile/lina", { headers: H(m) })).status).toBe(404);   // after remove
});

// ---- 2.3: private login name + public @handle ----
function regLogin(handle: string, loginName: string, key: string) {
  return fetch(base + "/v1/register", { method: "POST", body: JSON.stringify({
    username: handle, login: loginName, registrationId: 1, identityKey: b64("id-" + handle),
    signedPreKey: { id: 1, pub: b64("spk"), sig: b64("sig") }, preKeys: [{ id: 1, pub: b64("pk") }],
    auth: { key, salt: salt16, iterations: 600000 }, keyBlob: b64("kb-" + handle), pwPolicy: 2 }) });
}
const loginBy = (loginName: string, authKey: string) =>
  fetch(base + "/v1/login", { method: "POST", body: JSON.stringify({ login: loginName, authKey }) });
const params = async (loginName: string) =>
  (await fetch(base + "/v1/login/params", { method: "POST", body: JSON.stringify({ login: loginName }) })).json();

test("login name is private and separate from the handle", async () => {
  const k = key32("q");
  expect((await regLogin("rami", "secret.rami9", k)).status).toBe(200);
  expect((await regLogin("rami2", "secret.rami9", k)).status).toBe(409);        // login name taken
  expect((await (await regLogin("rami", "other.one", k)).json()).error).toBe("username_taken");
  // login by login name, not by handle
  const ok = await (await loginBy("secret.rami9", k)).json();
  expect(ok.username).toBe("rami"); expect(ok.uid).toMatch(/^[0-9a-f]{32}$/);
  expect((await loginBy("rami", k)).status).toBe(401);
  // params: real salt by login name; the handle and unknown names get stable fake salts
  expect((await params("secret.rami9")).salt).toBe(salt16);
  const f1 = await params("rami"), f2 = await params("rami");
  expect(f1.salt).not.toBe(salt16); expect(f1.salt).toBe(f2.salt); expect(f1.iterations).toBe(600000);
  expect((await fetch(base + "/v1/login/params/secret.rami9")).status).toBe(200);
  // the database never holds the login name in clear
  const dump = JSON.stringify(srv.store.db.query("SELECT * FROM users").all());
  expect(dump.includes("secret.rami9")).toBe(false);
});

test("handle change: contacts, messages and profile follow; cooldown and reservation", async () => {
  const k1 = key32("x"), k2 = key32("y"), k3 = key32("z");
  const t1 = (await (await regLogin("hadi", "hadi.login", k1)).json()).token;
  const t2 = (await (await regLogin("wael", "wael.login", k2)).json()).token;
  const t3 = (await (await regLogin("sami", "sami.login", k3)).json()).token;
  await post(t1, "request", "wael"); await post(t2, "accept", "hadi");
  const uid = (await (await authed(t1, "/v1/account")).json()).uid;
  // a message waiting for hadi from wael
  const w = await ws(t2); await w.next("hello");
  w.sock.send(JSON.stringify({ t: "send", ref: "m1", to: "hadi", type: 2, body: b64("x") })); await w.next("sent");
  await fetch(base + "/v1/profile", { method: "PUT", headers: { authorization: "Bearer " + t1 }, body: new Uint8Array(100) });
  expect((await (await fetch(base + "/v1/handle/wael")).json()).available).toBe(false);
  expect((await (await fetch(base + "/v1/handle/hadi_new")).json()).available).toBe(true);
  // rename
  const r = await authed(t1, "/v1/account/handle", "PUT", { handle: "hadi_new", keyBlob: b64("kb2") });
  expect(r.status).toBe(200);
  const ev = await w.next("contact");
  expect(ev.event).toBe("renamed"); expect(ev.old).toBe("hadi"); expect(ev.username).toBe("hadi_new"); expect(ev.uid).toBe(uid);
  const l2 = await list(t2);
  expect(l2.contacts.map((c: any) => c.username)).toEqual(["hadi_new"]);
  expect(l2.contacts[0].uid).toBe(uid);
  expect((await authed(t2, "/v1/profile/hadi_new")).status).toBe(200);
  expect(srv.store.pendingCount("hadi_new")).toBe(1);
  // session token, login name and new keyBlob still work
  expect((await (await authed(t1, "/v1/account")).json()).username).toBe("hadi_new");
  const li = await (await loginBy("hadi.login", k1)).json();
  expect(li.username).toBe("hadi_new"); expect(li.keyBlob).toBe(b64("kb2"));
  // cooldown
  expect((await authed(li.token, "/v1/account/handle", "PUT", { handle: "hadi3", keyBlob: b64("kb3") })).status).toBe(429);
  // the old handle is reserved: others can't register or rename to it
  expect((await regLogin("hadi", "thief.login", k3)).status).toBe(409);
  expect((await authed(t3, "/v1/account/handle", "PUT", { handle: "hadi", keyBlob: b64("kb") })).status).toBe(409);
  expect((await (await fetch(base + "/v1/handle/hadi")).json()).available).toBe(false);
  // relationships work under the new name
  w.sock.send(JSON.stringify({ t: "send", ref: "m2", to: "hadi_new", type: 2, body: b64("y") }));
  expect((await w.next("sent")).ref).toBe("m2");
  w.sock.send(JSON.stringify({ t: "send", ref: "m3", to: "hadi", type: 2, body: b64("y") }));
  expect((await w.next("error")).error).toBe("no_such_user");
  w.sock.close();
});

test("2.2 accounts are migrated: username becomes the login name, uid assigned", async () => {
  // a 2.2-style sign-up (no login field) logs in with the legacy "username" field
  expect((await regPw("omar22", key32("o"))).status).toBe(200);
  const lj = await (await login("omar22", key32("o"))).json();
  expect(lj.username).toBe("omar22"); expect(lj.uid).toMatch(/^[0-9a-f]{32}$/);
  // migration on an existing database without the new columns
  const { Database } = await import("bun:sqlite");
  const { Accounts } = await import("../src/accounts");
  const db = new Database(":memory:");
  db.exec("CREATE TABLE users (username TEXT PRIMARY KEY); INSERT INTO users VALUES ('legacy1'), ('legacy2');");
  const acc = new Accounts(db, "pepper");
  expect(acc.byLogin("legacy1")!.username).toBe("legacy1");
  expect(acc.row("legacy2")!.uid).toMatch(/^[0-9a-f]{32}$/);
  expect(acc.row("legacy1")!.uid).not.toBe(acc.row("legacy2")!.uid);
  db.close();
});

test("2.4 groups: contacts-only create, admin rules, fan-out, admins-only, leave, blobs", async () => {
  const tg = ["Gq", "Hq", "Iq", "Jq"].map((p) => p.repeat(22));
  const names = ["gadmin", "gbob", "gcat", "gdan"];
  for (let i = 0; i < 4; i++) expect((await reg(names[i], tg[i])).status).toBe(200);
  // gadmin is a contact of gbob and gcat; gdan is a stranger
  for (const n of ["gbob", "gcat"]) {
    await post(tg[0], "request", n);
    await post(tg[names.indexOf(n)], "accept", "gadmin");
  }
  const H = (t: string) => ({ authorization: "Bearer " + t, "content-type": "application/json" });
  const api = (t: string, method: string, path: string, body?: unknown) =>
    fetch(base + path, { method, headers: H(t), body: body === undefined ? undefined : JSON.stringify(body) });

  expect((await api(tg[0], "POST", "/v1/groups", { members: ["gbob", "gdan"] })).status).toBe(403);
  const cr = await (await api(tg[0], "POST", "/v1/groups", { members: ["gbob"] })).json();
  const gid = cr.gid;
  expect(cr.members).toEqual([{ username: "gadmin", admin: true }, { username: "gbob", admin: false }]);
  expect((await api(tg[3], "GET", "/v1/groups/" + gid)).status).toBe(404);
  // only admins change the roster
  expect((await api(tg[1], "POST", `/v1/groups/${gid}/members`, { add: ["gcat"] })).status).toBe(403);
  expect((await api(tg[0], "POST", `/v1/groups/${gid}/members`, { add: ["gcat"] })).status).toBe(200);
  expect((await api(tg[0], "POST", `/v1/groups/${gid}/members`, { add: ["gdan"] })).status).toBe(403);

  // fan-out: one ciphertext, delivered to everyone else
  const a = await ws(tg[0]), b = await ws(tg[1]), c = await ws(tg[2]);
  await Promise.all([a.next("hello"), b.next("hello"), c.next("hello")]);
  a.sock.send(JSON.stringify({ t: "gsend", ref: "g1", gid, body: b64("sealed") }));
  await a.next("sent");
  const mb = await b.next("msg"), mc = await c.next("msg");
  expect([mb.type, mb.sender, mb.body, mc.body]).toEqual([4, "gadmin", b64("sealed"), b64("sealed")]);
  // gbob and gcat are not contacts, but share the group: group blobs work, plain ones don't
  const put = (t: string, q: string) => fetch(base + "/v1/blobs?" + q, { method: "PUT", headers: { authorization: "Bearer " + t }, body: "xyz" });
  expect((await put(tg[1], "to=gcat")).status).toBe(403);
  const bl = await (await put(tg[1], `to=gcat,gadmin&gid=${gid}`)).json();
  expect((await fetch(base + "/v1/blobs/" + bl.id, { headers: { authorization: "Bearer " + tg[2] } })).status).toBe(200);

  // admins-only messaging
  expect((await api(tg[1], "POST", `/v1/groups/${gid}/settings`, { adminsOnly: true })).status).toBe(403);
  expect((await api(tg[0], "POST", `/v1/groups/${gid}/settings`, { adminsOnly: true })).status).toBe(200);
  b.sock.send(JSON.stringify({ t: "gsend", ref: "g2", gid, body: b64("x") }));
  expect((await b.next("error")).error).toBe("admins_only");

  // promote, remove, leave; the last admin leaving hands admin to the oldest member
  expect((await api(tg[0], "POST", `/v1/groups/${gid}/admin`, { username: "gbob", admin: true })).status).toBe(200);
  expect((await api(tg[1], "POST", `/v1/groups/${gid}/remove`, { username: "gcat" })).status).toBe(200);
  expect((await api(tg[2], "GET", "/v1/groups/" + gid)).status).toBe(404);
  expect((await api(tg[0], "POST", `/v1/groups/${gid}/admin`, { username: "gbob", admin: false })).status).toBe(200);
  expect((await api(tg[0], "POST", `/v1/groups/${gid}/leave`)).status).toBe(200);
  const g = await (await api(tg[1], "GET", "/v1/groups/" + gid)).json();
  expect(g.members).toEqual([{ username: "gbob", admin: true }]);

  // encrypted state: admins write, members read
  expect((await api(tg[1], "PUT", `/v1/groups/${gid}/state`, { blob: b64("sealed-state") })).status).toBe(200);
  expect(await (await api(tg[1], "GET", `/v1/groups/${gid}/state`)).text()).toBe("sealed-state");
  const lst = await (await api(tg[1], "GET", "/v1/groups")).json();
  expect(lst.groups.length).toBe(1);
  for (const x of [a, b, c]) x.sock.close();
});

test("2.4 group members can exchange 1:1 key messages; unsend drops queued copies; owner deletes blob", async () => {
  const t = ["Kq", "Lq", "Mq"].map((p) => p.repeat(22));
  const n = ["uadmin", "ubob", "ucat"];
  for (let i = 0; i < 3; i++) expect((await reg(n[i], t[i])).status).toBe(200);
  for (const x of ["ubob", "ucat"]) { await post(t[0], "request", x); await post(t[n.indexOf(x)], "accept", "uadmin"); }
  const H = (k: string) => ({ authorization: "Bearer " + k, "content-type": "application/json" });
  // bob and cat are strangers: no keys until they share a group
  expect((await fetch(base + "/v1/keys/ucat", { headers: H(t[1]) })).status).toBe(403);
  await fetch(base + "/v1/groups", { method: "POST", headers: H(t[0]), body: JSON.stringify({ members: ["ubob", "ucat"] }) });
  expect((await fetch(base + "/v1/keys/ucat", { headers: H(t[1]) })).status).toBe(200);
  // blocking still wins
  await post(t[2], "block", "ubob");
  expect((await fetch(base + "/v1/keys/ucat", { headers: H(t[1]) })).status).toBe(403);
  await post(t[2], "unblock", "ubob");

  const a = await ws(t[0]);
  await a.next("hello");
  a.sock.send(JSON.stringify({ t: "send", ref: "u1", to: "ubob", type: 2, body: b64("x") }));
  const sent = await a.next("sent");
  a.sock.send(JSON.stringify({ t: "unsend", ids: [sent.id] }));
  a.sock.send(JSON.stringify({ t: "ping" }));
  await a.next("pong");
  const b = await ws(t[1]);
  const hb = await b.next("hello");
  expect(hb.pending).toBe(0);

  const bl = await (await fetch(base + "/v1/blobs?to=ubob", { method: "PUT", headers: { authorization: "Bearer " + t[0] }, body: "abc" })).json();
  expect((await fetch(base + "/v1/blobs/" + bl.id, { method: "DELETE", headers: H(t[1]) })).status).toBe(404);
  expect((await fetch(base + "/v1/blobs/" + bl.id, { method: "DELETE", headers: H(t[0]) })).status).toBe(200);
  expect((await fetch(base + "/v1/blobs/" + bl.id, { headers: H(t[1]) })).status).toBe(404);
  a.sock.close(); b.sock.close();
});

test("2.5 statuses: audience only, contacts only, delete, revoke on remove, expiry purge", async () => {
  const ts = ["Sq", "Tq", "Uq"].map((p) => p.repeat(22));
  const names = ["sowner", "sfan", "sother"];
  for (let i = 0; i < 3; i++) expect((await reg(names[i], ts[i])).status).toBe(200);
  for (const n of ["sfan", "sother"]) {
    await post(ts[0], "request", n);
    await post(ts[names.indexOf(n)], "accept", "sowner");
  }
  const put = (t: string, to: string, body: Uint8Array) =>
    fetch(base + "/v1/statuses?to=" + to, { method: "PUT", headers: { authorization: "Bearer " + t }, body });
  const get = (t: string, id: string) => fetch(base + "/v1/statuses/" + id, { headers: { authorization: "Bearer " + t } });
  const blob = new Uint8Array(64).fill(7);

  expect((await put(ts[1], "sother", blob)).status).toBe(403);            // sfan and sother are not contacts
  expect((await put(ts[0], "sowner", new Uint8Array(4))).status).toBe(403);
  expect((await put(ts[0], "", new Uint8Array(4))).status).toBe(400);
  const r = await (await put(ts[0], "sfan", blob)).json();
  expect(r.id).toMatch(/^[0-9a-f]{32}$/);
  expect(r.expires - r.created).toBe(24 * 3600_000);

  expect((await get(ts[1], r.id)).status).toBe(200);                     // in the audience
  expect(new Uint8Array(await (await get(ts[0], r.id)).arrayBuffer())).toEqual(blob);   // owner
  expect((await get(ts[2], r.id)).status).toBe(404);                     // contact, but hidden from

  // someone else can't delete it
  expect((await fetch(base + "/v1/statuses/" + r.id, { method: "DELETE", headers: { authorization: "Bearer " + ts[1] } })).status).toBe(404);

  // removing the contact cuts access
  await post(ts[1], "remove", "sowner");
  expect((await get(ts[1], r.id)).status).toBe(404);

  const r2 = await (await put(ts[0], "sother", blob)).json();
  expect((await fetch(base + "/v1/statuses/" + r2.id, { method: "DELETE", headers: { authorization: "Bearer " + ts[0] } })).status).toBe(200);
  expect((await get(ts[2], r2.id)).status).toBe(404);
});

test("2.8 presence: contacts only, online/last seen, reciprocal hiding", async () => {
  const tP = "p".repeat(43), tQ = "q".repeat(43), tR = "r".repeat(43);
  await reg("pres_p", tP); await reg("pres_q", tQ); await reg("pres_r", tR);
  const rq = (tok: string, action: string, u: string) => fetch(base + "/v1/contacts/" + action, { method: "POST", headers: { authorization: "Bearer " + tok }, body: JSON.stringify({ username: u }) });
  await rq(tP, "request", "pres_q"); await rq(tQ, "accept", "pres_p");
  const p = await ws(tP); await p.next("hello");
  // a stranger gets nothing
  p.sock.send(JSON.stringify({ t: "presence", sub: "pres_r" }));
  p.sock.send(JSON.stringify({ t: "presence", sub: "pres_q" }));
  const first = await p.next("presence");
  expect(first).toEqual({ t: "presence", user: "pres_q", online: false, lastSeen: null });
  const q = await ws(tQ); await q.next("hello");
  expect((await p.next("presence")).online).toBe(true);
  q.sock.close();
  const off = await p.next("presence");
  expect(off.online).toBe(false);
  expect(typeof off.lastSeen).toBe("number");
  // P hides: P can't see Q either
  p.sock.send(JSON.stringify({ t: "presence_cfg", hidden: true }));
  expect((await p.next("presence")).hidden).toBe(true);
  p.sock.send(JSON.stringify({ t: "presence_cfg", hidden: false }));
  expect((await p.next("presence")).online).toBe(false);
  p.sock.close();
});


test("logout closes that token's live socket", async () => {
  const sign = await fetch(base + "/v1/register", { method: "POST", body: JSON.stringify({ username: "sockclose1", login: "sockclose1", registrationId: 1,
    identityKey: b64("id"), signedPreKey: { id: 1, pub: b64("spk"), sig: b64("sig") }, preKeys: [],
    auth: { key: b64("k".repeat(32)), salt: b64("s".repeat(16)), iterations: 600000 }, keyBlob: b64("blob"), pwPolicy: 2 }) }).then((r) => r.json());
  expect(sign.token).toBeTruthy();
  const c = await ws(sign.token);
  const closed = new Promise<number>((r) => (c.sock.onclose = (e) => r(e.code)));
  await fetch(base + "/v1/logout", { method: "POST", headers: { authorization: "Bearer " + sign.token } });
  expect(await closed).toBe(4005);
});

test("legacy session migration runs once", () => {
  const { Store } = require("../src/db");
  const s = new Store(":memory:");
  s.db.exec("INSERT INTO users (username, token_hash, registration_id, identity_key, spk_id, spk_pub, spk_sig, created_at) VALUES ('old', 'h1', 1, 'x', 1, 'x', 'x', 1)");
  (s as any).migrate();
  expect(s.userByTokenHash("h1")).toBe(null);
});

test("rate limiter keeps a bounded number of keys", () => {
  const { RateLimiter } = require("../src/server");
  if (!RateLimiter) return;
  const r = new RateLimiter(5, 60_000, 1000);
  for (let i = 0; i < 5000; i++) r.allow("k" + i);
  expect(r.hits.size).toBeLessThanOrEqual(1000);
});

test("1.9.23 multi-party calls: add a person, 8 max; group voice chat join/leave and admin switch", async () => {
  const tk = ["Mz", "Nz", "Oz", "Pz"].map((p) => p.repeat(22));
  const nm = ["mara", "nour", "omar", "pete"];
  for (let i = 0; i < 4; i++) expect((await reg(nm[i], tk[i])).status).toBe(200);
  for (const n of ["nour", "omar"]) { await post(tk[0], "request", n); await post(tk[nm.indexOf(n)], "accept", "mara"); }
  const H = (t: string) => ({ authorization: "Bearer " + t, "content-type": "application/json" });
  const api = (t: string, method: string, path: string, body?: unknown) =>
    fetch(base + path, { method, headers: H(t), body: body === undefined ? undefined : JSON.stringify(body) });
  const callId = "cd".repeat(16);
  expect((await api(tk[0], "POST", "/v1/call/ticket", { peer: "nour", callId, side: 0 })).status).toBe(200);
  expect((await api(tk[1], "POST", "/v1/call/ticket", { peer: "mara", callId, side: 1 })).status).toBe(200);
  expect((await api(tk[2], "POST", "/v1/call/ticket", { peer: "mara", callId, side: 2 })).status).toBe(409);   // not added yet
  expect((await api(tk[3], "POST", "/v1/call/add", { peer: "omar", callId })).status).toBe(409);              // not in the call
  const ad = await (await api(tk[0], "POST", "/v1/call/add", { peer: "omar", callId })).json();
  expect(ad.side).toBe(2);
  expect((await api(tk[2], "POST", "/v1/call/ticket", { peer: "mara", callId, side: 2 })).status).toBe(200);
  // relay fans out to every other side
  const r = await srv.relay;
  const tick = async (t: string, peer: string, side: number) => (await api(t, "POST", "/v1/call/ticket", { peer, callId, side })).json();
  const ts = [await tick(tk[0], "nour", 0), await tick(tk[1], "mara", 1), await tick(tk[2], "mara", 2)];
  const pkt = (side: number, t: any, payload: string) => {
    const h = Buffer.alloc(38); h[0] = 0x50; Buffer.from(callId, "hex").copy(h, 1); h[17] = side; h.writeUInt32BE(t.expiry, 18);
    Buffer.from(t.ticket, "base64").copy(h, 22); return Buffer.concat([h, Buffer.from(payload)]);
  };
  const got: string[][] = [[], [], []];
  const socks = await Promise.all([0, 1, 2].map((i) => Bun.udpSocket({ hostname: "127.0.0.1", socket: { data(_s, buf) { got[i].push(Buffer.from(buf).subarray(38).toString()); } } })));
  for (let i = 0; i < 3; i++) socks[i].send(pkt(i, ts[i], ""), r.port, "127.0.0.1");
  await Bun.sleep(50);
  socks[1].send(pkt(1, ts[1], "x"), r.port, "127.0.0.1");
  await Bun.sleep(100);
  expect(got).toEqual([["x"], [], ["x"]]);
  socks.forEach((s) => s.close());

  // group voice chat
  const g = await (await api(tk[0], "POST", "/v1/groups", { members: ["nour", "omar"] })).json();
  const vid = "ef".repeat(16);
  expect((await api(tk[3], "POST", `/v1/groups/${g.gid}/voice/join`, { callId: vid })).status).toBe(404);   // not a member
  const j0 = await (await api(tk[1], "POST", `/v1/groups/${g.gid}/voice/join`, { callId: vid })).json();
  expect(j0).toMatchObject({ callId: vid, side: 0, started: true });
  const j1 = await (await api(tk[2], "POST", `/v1/groups/${g.gid}/voice/join`, { callId: "aa".repeat(16) })).json();
  expect(j1).toMatchObject({ callId: vid, side: 1, started: false });   // joins the live one
  expect((await api(tk[2], "POST", "/v1/call/ticket", { peer: "", callId: vid, side: 1 })).status).toBe(200);
  expect((await api(tk[2], "POST", "/v1/call/ticket", { peer: "", callId: vid, side: 0 })).status).toBe(409);
  const st = await (await api(tk[0], "GET", `/v1/groups/${g.gid}/voice`)).json();
  expect(st.live).toBe(true); expect(st.members.sort()).toEqual(["nour", "omar"]);
  expect((await api(tk[1], "POST", `/v1/groups/${g.gid}/settings`, { voiceOff: true })).status).toBe(403);  // not admin
  expect((await api(tk[0], "POST", `/v1/groups/${g.gid}/settings`, { voiceOff: true })).status).toBe(200);
  expect((await (await api(tk[0], "GET", `/v1/groups/${g.gid}/voice`)).json())).toMatchObject({ live: false, off: true });
  expect((await api(tk[0], "POST", `/v1/groups/${g.gid}/voice/join`, { callId: vid })).status).toBe(403);
  expect((await api(tk[0], "POST", `/v1/groups/${g.gid}/settings`, { voiceOff: false })).status).toBe(200);

  // 1.9.24 spaces: host, speakers, listeners
  const V = (t: string, act: string, body: unknown = {}) => api(t, "POST", `/v1/groups/${g.gid}/voice/${act}`, body);
  const s0 = await (await V(tk[1], "join", { callId: "5a".repeat(16) })).json();
  expect(s0).toMatchObject({ started: true, host: "nour", speakers: ["nour"] });
  const s1 = await (await V(tk[2], "join")).json();
  expect(s1.speakers).toEqual(["nour"]);                                   // joins listening
  expect((await V(tk[2], "speak")).status).toBe(403);                      // not invited
  expect((await V(tk[2], "role", { username: "nour", role: "listener" })).status).toBe(403);   // not a host
  await V(tk[2], "hand");
  let vs = await (await api(tk[0], "GET", `/v1/groups/${g.gid}/voice`)).json();
  expect(vs.hands).toEqual(["omar"]);
  await V(tk[1], "role", { username: "omar", role: "speaker" });             // approve the hand
  vs = await (await api(tk[0], "GET", `/v1/groups/${g.gid}/voice`)).json();
  expect(vs.speakers.sort()).toEqual(["nour", "omar"]); expect(vs.hands).toEqual([]);
  await V(tk[0], "join");                                                   // admin co-host, listening
  await V(tk[0], "mute", { username: "omar" });
  vs = await (await api(tk[0], "GET", `/v1/groups/${g.gid}/voice`)).json();
  expect(vs.muted).toEqual(["omar"]);
  await V(tk[2], "unmute");
  await V(tk[0], "remove", { username: "omar" });
  expect((await V(tk[2], "join")).status).toBe(403);                        // removed from this space
  expect((await (await api(tk[1], "GET", "/v1/groups")).json()).groups.find((x: any) => x.gid === g.gid).voiceLive).toBe(true);
  expect((await V(tk[1], "leave")).status).toBe(200);                       // host leaves: the admin takes over
  vs = await (await api(tk[0], "GET", `/v1/groups/${g.gid}/voice`)).json();
  expect(vs.host).toBe("mara");
  expect((await V(tk[0], "end")).status).toBe(200);
  expect((await (await api(tk[0], "GET", `/v1/groups/${g.gid}/voice`)).json()).live).toBe(false);
});

test("2.11: weak password flag, offensive and reserved handles", async () => {
  const body = (username: string, extra: any = {}) => JSON.stringify({ username, login: username + "x", registrationId: 0,
    identityKey: b64("id-" + username), signedPreKey: { id: 1, pub: b64("spk"), sig: b64("sig") }, preKeys: [{ id: 1, pub: b64("pk") }],
    auth: { key: b64("k".repeat(32)), salt: b64("s".repeat(16)), iterations: 600000 }, keyBlob: b64("blob"), ...extra });
  const post = (b: string) => fetch(base + "/v1/register", { method: "POST", body: b });
  let r = await post(body("goodname211"));
  expect(r.status).toBe(400); expect((await r.json()).error).toBe("weak_password");
  r = await post(body("sh1t_lord", { pwPolicy: 2 }));
  expect((await r.json()).error).toBe("name_not_allowed");
  r = await post(body("wasm_admin", { pwPolicy: 2 }));
  expect((await r.json()).error).toBe("name_reserved");
  const h = await fetch(base + "/v1/handle/kosomak").then((x) => x.json());
  expect(h.available).toBe(false);
  r = await post(body("grape_essex", { pwPolicy: 2 }));
  expect(r.status).toBe(200);
});
