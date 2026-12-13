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
  srv = createServer({ port: 0, dbPath: ":memory:", hostname: "127.0.0.1" });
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
