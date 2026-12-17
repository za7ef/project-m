// Copyright © 2026 za7ef
// 2.12 data minimization: what the server deletes, and when.
import { test, expect } from "bun:test";
import { Store } from "../src/db";
import { Admin, RESOLVED_TTL_MS } from "../src/admin";
import { BlobStore } from "../src/blobs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const spk = { id: 1, pub: "cA==", sig: "cw==" };

test("resolved reports, personal notices and used invites expire; open reports and announcements stay", () => {
  const store = new Store(":memory:");
  const admin = new Admin(store.db);
  const db = store.db;
  const old = Date.now() - RESOLVED_TTL_MS - 1000;
  const ins = db.query("INSERT INTO reports (id, kind, reporter, sealed, status, ts, updated) VALUES (?, 'problem', 'a', 'x', ?, ?, ?)");
  ins.run("r1", "solved", old, old);
  ins.run("r2", "new", old, old);
  ins.run("r3", "closed", Date.now(), Date.now());
  db.query("INSERT INTO notices (recipient, kind, report_id, ts) VALUES ('a', 'reply', 'r1', ?)").run(Date.now());
  db.query("INSERT INTO notices (recipient, kind, ts) VALUES ('a', 'status', ?)").run(old);
  db.query("INSERT INTO notices (recipient, kind, text, ts) VALUES (NULL, 'announce', 'hi', ?)").run(old);
  db.query("INSERT INTO invites (code, created, used_by, used_at) VALUES ('A', ?, 'a', ?)").run(old, old);
  db.query("INSERT INTO invites (code, created) VALUES ('B', ?)").run(old);
  admin.purge();
  const ids = (db.query("SELECT id FROM reports ORDER BY id").all() as any[]).map((r) => r.id);
  expect(ids).toEqual(["r2", "r3"]);
  expect((db.query("SELECT COUNT(*) AS c FROM notices WHERE recipient IS NOT NULL").get() as any).c).toBe(0);
  expect((db.query("SELECT COUNT(*) AS c FROM notices WHERE recipient IS NULL").get() as any).c).toBe(1);
  expect((db.query("SELECT code FROM invites").all() as any[]).map((r) => r.code)).toEqual(["B"]);
});

test("messages are deleted on ack and after the 30-day TTL; blobs once every recipient downloaded", async () => {
  const store = new Store(":memory:");
  for (const u of ["a", "b", "c"]) store.createUser(u, "", 1, "aWQ=", spk, []);
  store.queueMessage("m1", "b", "a", 1, "Ym9keQ==", Date.now());
  store.queueMany([{ id: "g1", recipient: "b" }, { id: "g2", recipient: "c" }], "a", 1, "Zw==", Date.now());
  store.queueMessage("m2", "b", "a", 1, "b2xk", Date.now() - 31 * 24 * 3600 * 1000);
  store.ack("b", ["m1", "g1"]);
  expect(store.pendingFor("b").map((m) => m.id)).toEqual(["m2"]);
  expect(store.pendingFor("c").map((m) => m.id)).toEqual(["g2"]);
  store.purgeOlderThan(30 * 24 * 3600 * 1000);
  expect(store.pendingFor("b")).toEqual([]);
  store.ack("c", ["g2"]);
  expect((store.db.query("SELECT COUNT(*) AS c FROM messages").get() as any).c).toBe(0);

  const blobs = new BlobStore(store.db, join(tmpdir(), "pm-ret-" + crypto.randomUUID()));
  const id = await blobs.put("a", ["b", "c"], new Uint8Array([1, 2, 3]));
  blobs.done(id, "b");
  expect(blobs.exists(id)).toBe(true);
  blobs.done(id, "c");
  expect(blobs.exists(id)).toBe(false);
});

test("secure_delete, incremental auto-vacuum and compaction", () => {
  const path = join(tmpdir(), "pm-sd-" + crypto.randomUUID() + ".db");
  const store = new Store(path);
  expect((store.db.query("PRAGMA secure_delete").get() as any).secure_delete).toBe(1);
  expect((store.db.query("PRAGMA auto_vacuum").get() as any).auto_vacuum).toBe(2);
  store.createUser("a", "", 1, "aWQ=", spk, []);
  for (let i = 0; i < 200; i++) store.queueMessage("m" + i, "a", "b", 1, "x".repeat(4000), Date.now());
  store.ack("a", Array.from({ length: 200 }, (_, i) => "m" + i));
  store.compact();
  expect((store.db.query("PRAGMA freelist_count").get() as any).freelist_count).toBe(0);
  store.close();
  const again = new Store(path);   // reopening an already-converted database skips the VACUUM
  expect((again.db.query("PRAGMA auto_vacuum").get() as any).auto_vacuum).toBe(2);
  again.close();
});
