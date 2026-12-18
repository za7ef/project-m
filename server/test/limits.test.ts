// Copyright © 2026 za7ef
// 2.16: request body caps and reserved-name normalization
import { test, expect, beforeAll, afterAll } from "bun:test";
import { createServer, bodyCap } from "../src/server";
import { checkHandle } from "../src/names";

let base = "";
let srv: any;
beforeAll(() => {
  srv = createServer({ port: 0, dbPath: ":memory:", hostname: "127.0.0.1", relayPort: 0, registerLimit: 1000, loginIpLimit: 1000 });
  base = `http://127.0.0.1:${srv.server.port}`;
});
afterAll(() => srv.stop());

test("2.16: body caps per route", () => {
  expect(bodyCap("POST", "/v1/register")).toBe(1024 * 1024);
  expect(bodyCap("POST", "/v1/login")).toBe(1024 * 1024);
  expect(bodyCap("GET", "/v1/blobs")).toBe(64 * 1024);
  expect(bodyCap("PUT", "/v1/blobs")).toBeGreaterThan(100 * 1024 * 1024);
  expect(bodyCap("PUT", "/v1/statuses")).toBeGreaterThan(16 * 1024 * 1024);
  expect(bodyCap("PUT", "/v1/backup")).toBeGreaterThan(12 * 1024 * 1024);
  expect(bodyCap("PUT", "/v1/groups/abc/state")).toBeGreaterThan(2_100_000);
});

test("2.16: oversized register/login is refused before reading", async () => {
  for (const p of ["/v1/register", "/v1/login", "/v1/login/params"]) {
    const r = await fetch(base + p, { method: "POST", headers: { "content-length": String(5 * 1024 * 1024) }, body: "x".repeat(5 * 1024 * 1024) });
    expect(r.status).toBe(413);
  }
  const ok = await fetch(base + "/v1/login", { method: "POST", body: "{}" });
  expect(ok.status).not.toBe(413);
});

test("2.16: reserved names with digits and leet", () => {
  for (const h of ["za7ef", "za7ef_fan", "adm1n", "supp0rt", "0fficial", "r00t", "wasm_admin"]) expect(checkHandle(h)).toBe("name_reserved");
  for (const h of ["deathgun", "hamida", "umayan", "grape_essex", "mohammed_99", "ali_7", "rootbeer", "modern"]) expect(checkHandle(h)).toBeNull();
});
