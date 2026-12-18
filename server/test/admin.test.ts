// Copyright © 2026 za7ef
import { test, expect, beforeAll, afterAll } from "bun:test";
import { enrollTokenValid } from "../src/enroll";
import { createServer } from "../src/server";
import { Admin } from "../src/admin";

let srv: ReturnType<typeof createServer>;
let base = "";
let keys: CryptoKeyPair;
let signPub = "";
const boxPub = Buffer.from(crypto.getRandomValues(new Uint8Array(32))).toString("base64");
const b64 = (s: string) => Buffer.from(s).toString("base64");
const tok = (c: string) => c.repeat(43);

const sign = async (k: CryptoKey, msg: string) =>
  Buffer.from(await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, k, new TextEncoder().encode(msg))).toString("base64");

async function adm(method: string, path: string, body?: unknown, k = keys.privateKey, tsShift = 0) {
  const raw = body === undefined ? "" : JSON.stringify(body);
  const ts = Date.now() + tsShift;
  const nonce = Buffer.from(crypto.getRandomValues(new Uint8Array(16))).toString("hex");
  const hash = new Bun.CryptoHasher("sha256").update(raw).digest("hex");
  const u = new URL(base + "/v1/admin" + path);
  const sig = await sign(k, `${method}\n${u.pathname}${u.search}\n${ts}\n${nonce}\n${hash}`);
  return fetch(u, { method, body: raw || undefined, headers: { "x-admin-ts": String(ts), "x-admin-nonce": nonce, "x-admin-sig": sig } });
}

// 2.14: like the apps, every sign-up sends a device id (a stable fake per username); "" sends none
const devFor = (u: string) => new Bun.CryptoHasher("sha256").update("dev|" + u).digest("hex");
function reg(username: string, token: string, invite?: string, device?: string) {
  const d = device === undefined ? devFor(username) : device;
  return fetch(base + "/v1/register", {
    method: "POST", headers: d ? { "x-device": d } : {},
    body: JSON.stringify({ username, token, invite, registrationId: 1, identityKey: b64("id" + username),
      signedPreKey: { id: 1, pub: b64("spk"), sig: b64("sig") }, preKeys: [{ id: 1, pub: b64("pk") }] }),
  });
}
// 2.14: the first enrollment needs the owner's one-time token (here a test token)
const TEST_ENROLL = Buffer.from(new Bun.CryptoHasher("sha256").update("test-enroll").digest());
const H = (t: string) => ({ authorization: "Bearer " + t });
// 2.11: a ban ends sessions; tests sign the user back in after an unban
const relogin = (u: string, t: string) => srv.store.addSession(new Bun.CryptoHasher("sha256").update(t).digest("hex"), u);

beforeAll(async () => {
  srv = createServer({ port: 0, dbPath: ":memory:", hostname: "127.0.0.1", relayPort: 0, registerLimit: 100, loginIpLimit: 1000, allowLegacyRegister: true,
    enrollCheck: (t) => enrollTokenValid(t, TEST_ENROLL) });
  base = `http://127.0.0.1:${srv.server.port}`;
  keys = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]) as CryptoKeyPair;
  signPub = Buffer.from(await crypto.subtle.exportKey("raw", keys.publicKey)).toString("base64");
});
afterAll(() => srv.stop());

test("enroll: proof required, first key wins, info is public", async () => {
  expect((await (await fetch(base + "/v1/admin/info")).json()).enrolled).toBe(false);
  expect((await fetch(base + "/v1/reports", { method: "POST", headers: H(tok("a")), body: "{}" })).status).toBe(401);
  let r = await fetch(base + "/v1/admin/enroll", { method: "POST", body: JSON.stringify({ signPub, boxPub, proof: await sign(keys.privateKey, "wrong") }) });
  expect(r.status).toBe(400);
  // 2.14: a valid proof alone is not enough any more (no trust on first use)
  r = await fetch(base + "/v1/admin/enroll", { method: "POST", body: JSON.stringify({ signPub, boxPub, proof: await sign(keys.privateKey, "enroll\n" + boxPub) }) });
  expect(r.status).toBe(403);
  expect((await r.json()).error).toBe("enroll_token_required");
  r = await fetch(base + "/v1/admin/enroll", { method: "POST", headers: { "x-enroll-token": "wrong" }, body: JSON.stringify({ signPub, boxPub, proof: await sign(keys.privateKey, "enroll\n" + boxPub) }) });
  expect(r.status).toBe(403);
  r = await fetch(base + "/v1/admin/enroll", { method: "POST", headers: { "x-enroll-token": "test-enroll" }, body: JSON.stringify({ signPub, boxPub, proof: await sign(keys.privateKey, "enroll\n" + boxPub) }) });
  expect(r.status).toBe(200);
  r = await fetch(base + "/v1/admin/enroll", { method: "POST", body: JSON.stringify({ signPub, boxPub, proof: await sign(keys.privateKey, "enroll\n" + boxPub) }) });
  expect(r.status).toBe(409);
  const info = await (await fetch(base + "/v1/admin/info")).json();
  expect(info).toEqual({ enrolled: true, boxPub, signFp: Admin.fp(signPub), registration: "open" });
});

test("signatures: wrong key, stale time, replayed nonce, tampered body are rejected", async () => {
  const other = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign"]) as CryptoKeyPair;
  expect((await adm("GET", "/stats", undefined, other.privateKey)).status).toBe(401);
  expect((await adm("GET", "/stats", undefined, keys.privateKey, -10 * 60_000)).status).toBe(401);
  expect((await fetch(base + "/v1/admin/stats")).status).toBe(401);
  // replay
  const ts = Date.now(), nonce = "0".repeat(32), hash = new Bun.CryptoHasher("sha256").update("").digest("hex");
  const sig = await sign(keys.privateKey, `GET\n/v1/admin/stats\n${ts}\n${nonce}\n${hash}`);
  const h = { "x-admin-ts": String(ts), "x-admin-nonce": nonce, "x-admin-sig": sig };
  expect((await fetch(base + "/v1/admin/stats", { headers: h })).status).toBe(200);
  expect((await fetch(base + "/v1/admin/stats", { headers: h })).status).toBe(401);
  // body swapped after signing
  const ts2 = Date.now(), n2 = "1".repeat(32);
  const good = JSON.stringify({ text: "hello" });
  const s2 = await sign(keys.privateKey, `POST\n/v1/admin/announcements\n${ts2}\n${n2}\n${new Bun.CryptoHasher("sha256").update(good).digest("hex")}`);
  expect((await fetch(base + "/v1/admin/announcements", { method: "POST", body: JSON.stringify({ text: "evil" }),
    headers: { "x-admin-ts": String(ts2), "x-admin-nonce": n2, "x-admin-sig": s2 } })).status).toBe(401);
});

test("stats and user search", async () => {
  expect((await reg("alice", tok("a"))).status).toBe(200);
  expect((await reg("bob", tok("b"))).status).toBe(200);
  const s = await (await adm("GET", "/stats")).json();
  expect(s.accounts).toBe(2);
  expect(s.online).toBe(0);
  expect(s.backup.available).toBe(false);
  const u = await (await adm("GET", "/users?q=ali")).json();
  expect(u.users.map((x: any) => x.username)).toEqual(["alice"]);
  expect(u.users[0].uid).toMatch(/^[0-9a-f]{32}$/);
});

test("suspend blocks the account without logging it out; unsuspend restores", async () => {
  const r = await (await adm("POST", "/users/bob/suspend", { days: 3 })).json();
  expect(r.state).toBe("suspended");
  const x = await fetch(base + "/v1/contacts", { headers: H(tok("b")) });
  expect(x.status).toBe(403);
  expect((await x.json()).error).toBe("suspended");
  expect((await adm("POST", "/users/bob/suspend", { days: 0 })).status).toBe(400);
  await adm("POST", "/users/bob/unsuspend");
  expect((await fetch(base + "/v1/contacts", { headers: H(tok("b")) })).status).toBe(200);
  await adm("POST", "/users/bob/ban");
  expect((await (await fetch(base + "/v1/contacts", { headers: H(tok("b")) })).json()).error).toBe("banned");
  await adm("POST", "/users/bob/unban");
  relogin("bob", tok("b"));
});

test("force rename skips the cooldown once", async () => {
  await adm("POST", "/users/alice/force-rename");
  const acc = await (await fetch(base + "/v1/account", { headers: H(tok("a")) })).json();
  expect(acc.mustRename).toBe(true);
  const r = await fetch(base + "/v1/account/handle", { method: "PUT", headers: H(tok("a")), body: JSON.stringify({ handle: "alice2", keyBlob: b64("kb") }) });
  expect(r.status).toBe(200);
  const acc2 = await (await fetch(base + "/v1/account", { headers: H(tok("a")) })).json();
  expect(acc2.mustRename).toBe(false);
  // the normal 14-day cooldown applies again
  const r2 = await fetch(base + "/v1/account/handle", { method: "PUT", headers: H(tok("a")), body: JSON.stringify({ handle: "alice3", keyBlob: b64("kb") }) });
  expect(r2.status).toBe(429);
});

test("reports are stored sealed, follow renames, statuses and sealed replies", async () => {
  const sealed = b64("ciphertext-the-server-cannot-read");
  let r = await fetch(base + "/v1/reports", { method: "POST", headers: H(tok("b")), body: JSON.stringify({ kind: "problem", sealed }) });
  expect(r.status).toBe(200);
  const { id } = await r.json();
  r = await fetch(base + "/v1/reports", { method: "POST", headers: H(tok("b")), body: JSON.stringify({ kind: "user", target: "alice2", sealed }) });
  expect(r.status).toBe(200);
  expect((await fetch(base + "/v1/reports", { method: "POST", headers: H(tok("b")), body: JSON.stringify({ kind: "user", target: "bob", sealed }) })).status).toBe(400);
  const list = await (await adm("GET", "/reports?status=new")).json();
  expect(list.reports.length).toBe(2);
  const one = await (await adm("GET", "/reports/" + id)).json();
  expect(one.sealed).toBe(sealed);
  expect(one.reporterInfo.username).toBe("bob");
  // reply goes to the reporter as a notice and moves the report to "progress"
  expect((await adm("POST", `/reports/${id}/reply`, { sealed: b64("reply") })).status).toBe(200);
  const n = await (await fetch(base + "/v1/notices?since=0", { headers: H(tok("b")) })).json();
  // 2.9.2: the reply, then a status notice (text NULL so older apps skip it), all for this report
  expect(n.notices.map((x: any) => [x.kind, x.reportId, x.status ?? null, x.text])).toEqual([["reply", id, null, null], ["status", id, "progress", null]]);
  expect((await (await fetch(base + "/v1/notices?since=0", { headers: H(tok("a")) })).json()).notices.length).toBe(0);
  expect((await (await adm("GET", "/reports/" + id)).json()).status).toBe("progress");
  expect((await adm("POST", `/reports/${id}/status`, { status: "solved" })).status).toBe(200);
  expect((await adm("POST", `/reports/${id}/status`, { status: "solved" })).status).toBe(200);   // unchanged: no new notice
  expect((await adm("POST", `/reports/${id}/status`, { status: "rejected" })).status).toBe(200);
  expect((await adm("POST", `/reports/${id}/status`, { status: "weird" })).status).toBe(400);
  const n2 = await (await fetch(base + "/v1/notices?since=0", { headers: H(tok("b")) })).json();
  expect(n2.notices.filter((x: any) => x.kind === "status").map((x: any) => x.status)).toEqual(["progress", "solved", "rejected"]);
  // the reporter sees only their own reports' statuses
  const mine = await (await fetch(base + "/v1/reports/mine", { headers: H(tok("b")) })).json();
  expect(mine.reports.length).toBe(2);
  expect(mine.reports.find((x: any) => x.id === id).status).toBe("rejected");
  expect(Object.keys(mine.reports[0]).sort()).toEqual(["id", "status", "updated"]);
  expect((await (await fetch(base + "/v1/reports/mine", { headers: H(tok("a")) })).json()).reports.length).toBe(0);
  expect((await fetch(base + "/v1/reports/mine")).status).toBe(401);
  // the reporter renames: the report follows
  await adm("POST", "/users/bob/force-rename");
  await fetch(base + "/v1/account/handle", { method: "PUT", headers: H(tok("b")), body: JSON.stringify({ handle: "bobby", keyBlob: b64("kb") }) });
  expect((await (await adm("GET", "/reports/" + id)).json()).reporter).toBe("bobby");
});

test("announcements reach everyone live and by polling", async () => {
  const sock = new WebSocket(base.replace("http", "ws") + "/v1/ws", { headers: H(tok("a")) } as any);
  const got = new Promise<any>((res) => { sock.onmessage = (e) => { const m = JSON.parse(String(e.data)); if (m.t === "notice") res(m); }; });
  await new Promise((r) => (sock.onopen = r));
  expect((await adm("POST", "/announcements", { text: "تحديث جديد" })).status).toBe(200);
  const m = await got;
  expect(m.text).toBe("تحديث جديد");
  const n = await (await fetch(base + "/v1/notices?since=0", { headers: H(tok("a")) })).json();
  expect(n.notices.map((x: any) => x.kind)).toEqual(["announce"]);
  sock.close();
});

test("registration: closed, invite-only with single-use codes, open", async () => {
  await adm("POST", "/registration", { mode: "closed" });
  expect((await (await reg("carol", tok("c"))).json()).error).toBe("registration_closed");
  await adm("POST", "/registration", { mode: "invite" });
  expect((await (await reg("carol", tok("c"))).json()).error).toBe("invite_required");
  expect((await (await reg("carol", tok("c"), "AAAAAAAA")).json()).error).toBe("bad_invite");
  const { codes } = await (await adm("POST", "/invites", { count: 2 })).json();
  expect(codes.length).toBe(2);
  expect((await reg("carol", tok("c"), codes[0].toLowerCase())).status).toBe(200);
  expect((await (await reg("dave", tok("d"), codes[0])).json()).error).toBe("bad_invite");
  const inv = await (await adm("GET", "/invites")).json();
  expect(inv.invites.find((i: any) => i.code === codes[0]).usedBy).toBe("carol");
  await adm("POST", "/registration", { mode: "open" });
  expect((await reg("dave", tok("d"))).status).toBe(200);
});

test("bans: reason and list, temporary ban expires, device ban blocks new sign-ups", async () => {
  const dev = "ab".repeat(32);
  expect((await reg("erin", tok("e"), undefined, dev)).status).toBe(200);
  const r = await (await adm("POST", "/users/erin/ban", { reason: "سبام" })).json();
  expect(r.state).toBe("banned");
  expect(r.stateReason).toBe("سبام");
  const x = await (await fetch(base + "/v1/contacts", { headers: H(tok("e")) })).json();
  expect(x).toMatchObject({ error: "banned", reason: "سبام", until: null, loggedOut: true });
  // 2.11: the ban ended the session; the old token still answers "banned" (not a plain 401) for the app
  expect(await srv.store.db.query("SELECT COUNT(*) AS c FROM sessions WHERE username='erin'").get()).toMatchObject({ c: 0 });
  expect((await (await fetch(base + "/v1/account", { headers: H(tok("e")) })).json()).error).toBe("banned");
  const list = await (await adm("GET", "/banned")).json();
  expect(list.banned[0]).toMatchObject({ username: "erin", reason: "سبام" });
  expect((await (await reg("erin2", tok("f"), undefined, dev)).json()).error).toBe("device_banned");
  expect((await reg("erin3", tok("g"), undefined, "cd".repeat(32))).status).toBe(200);
  // 2.14: leaving the device header out can't dodge a device ban
  expect((await (await reg("erin5", tok("z"), undefined, "")).json()).error).toBe("device_required");
  // the handle stays taken while banned
  expect((await reg("erin", tok("h"))).status).toBe(409);
  await adm("POST", "/users/erin/unban");
  relogin("erin", tok("e"));
  expect((await reg("erin4", tok("i"), undefined, dev)).status).toBe(200);
  // temporary ban with an end time in the past lifts itself
  await adm("POST", "/users/erin/ban", { hours: 1 });
  expect((await (await fetch(base + "/v1/contacts", { headers: H(tok("e")) })).json()).until).toBeGreaterThan(Date.now());
  srv.admin.setState("erin", "banned", Date.now() - 1);
  // 2.11: once the ban is over the old session is gone: sign in again
  expect((await fetch(base + "/v1/contacts", { headers: H(tok("e")) })).status).toBe(401);
});

test("partial restrictions block only the chosen actions and expire", async () => {
  expect((await adm("POST", "/users/erin3/restrict", { flags: ["create_groups", "add_contacts", "nope"], hours: 2 })).status).toBe(200);
  const u = await (await adm("GET", "/users/erin3")).json();
  expect(u.restrictions.flags).toEqual(["create_groups", "add_contacts"]);
  const g = await fetch(base + "/v1/groups", { method: "POST", headers: H(tok("g")), body: JSON.stringify({ members: [] }) });
  expect((await g.json())).toMatchObject({ error: "restricted", action: "create_groups" });
  const c = await fetch(base + "/v1/contacts/request", { method: "POST", headers: H(tok("g")), body: JSON.stringify({ username: "erin4" }) });
  expect((await c.json()).action).toBe("add_contacts");
  expect((await fetch(base + "/v1/contacts", { headers: H(tok("g")) })).status).toBe(200);
  expect((await (await fetch(base + "/v1/account", { headers: H(tok("g")) })).json()).restrictions.flags.length).toBe(2);
  await adm("POST", "/users/erin3/unrestrict");
  expect((await (await adm("GET", "/users/erin3")).json()).restrictions).toBeNull();
});

test("admin delete removes the account and reserves the handle", async () => {
  expect((await adm("POST", "/users/dave/delete")).status).toBe(200);
  expect((await adm("GET", "/users/dave")).status).toBe(404);
  expect((await reg("dave", tok("e"))).status).toBe(409);
});

test("host backup snapshot is parsed", async () => {
  const { hostInfo } = await import("../src/admin");
  const dir = "/tmp/pm-hostinfo-test";
  const now = Math.floor(Date.now() / 1000);
  await Bun.write(dir + "/hostinfo.txt", `CRON|0 4 * * * /home/ubuntu/pm-backup.sh\nFILE|/home/ubuntu/backup.log|${now - 3600}|120\nLOG|/home/ubuntu/backup.log|uploaded ok\nDISK|31|1000\n`);
  const h: any = hostInfo(dir);
  expect(h.available).toBe(true);
  expect(h.healthy).toBe(true);
  expect(h.cron[0]).toContain("pm-backup");
  expect(h.log).toEqual(["uploaded ok"]);
  expect(h.disk.usedPercent).toBe(31);
});

async function newPhone() {
  const k = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]) as CryptoKeyPair;
  const sp = Buffer.from(await crypto.subtle.exportKey("raw", k.publicKey)).toString("base64");
  const bp = Buffer.from(crypto.getRandomValues(new Uint8Array(32))).toString("base64");
  return { k, signPub: sp, boxPub: bp, proof: await sign(k.privateKey, "enroll\n" + bp) };
}

test("transfer: staged re-sealed reports move to the new key, the old key stops working", async () => {
  // one report re-sealed by the old phone, one left behind
  await reg("tr1", tok("t"));
  const mk = async () => (await (await fetch(base + "/v1/reports", { method: "POST", headers: H(tok("t")), body: JSON.stringify({ kind: "problem", sealed: b64("old") }) })).json()).id;
  const a = await mk(), c = await mk();
  const list = (await (await adm("GET", "/reports?kind=problem")).json()).reports;
  expect(list.find((x: any) => x.id === a).readable).toBe(true);
  const np = await newPhone();
  const decoy = await newPhone();
  expect((await adm("POST", `/reports/${a}/reseal`, { sealed: b64("new"), to: np.boxPub })).status).toBe(200);
  expect((await adm("POST", `/reports/${c}/reseal`, { sealed: b64("decoy"), to: decoy.boxPub })).status).toBe(200);
  // unsigned or wrong proof is refused
  expect((await fetch(base + "/v1/admin/rekey", { method: "POST", body: JSON.stringify(np) })).status).toBe(401);
  expect((await adm("POST", "/rekey", { ...np, proof: decoy.proof })).status).toBe(400);
  expect((await adm("POST", "/rekey", { signPub, boxPub, proof: await sign(keys.privateKey, "enroll\n" + boxPub) })).status).toBe(400);
  const r = await (await adm("POST", "/rekey", { signPub: np.signPub, boxPub: np.boxPub, proof: np.proof })).json();
  expect(r.ok).toBe(true);
  expect(r.resealed).toBe(1);
  expect((await adm("GET", "/stats")).status).toBe(401);                       // old phone is out
  keys = np.k; signPub = np.signPub;
  const ra = await (await adm("GET", `/reports/${a}`)).json();
  expect(ra.sealed).toBe(b64("new")); expect(ra.readable).toBe(true);
  const rc = await (await adm("GET", `/reports/${c}`)).json();
  expect(rc.sealed).toBe(b64("old")); expect(rc.readable).toBe(false);          // decoy staging was dropped
  const info = await (await fetch(base + "/v1/admin/info")).json();
  expect(info.boxPub).toBe(np.boxPub); expect(info.signFp).toBe(Admin.fp(np.signPub));
  const k = await (await adm("GET", "/keys")).json();
  expect(k.event).toBe("transfer");
});
