// Copyright © 2026 za7ef
// 2.14: owner-only daily security report. A root timer on the host writes /var/lib/projectm-hostinfo/secreport.txt,
// the hostinfo sidecar copies it into the data volume, and GET /v1/secreport serves it to whoever sends the token.
// Only the SHA-256 of the token is stored here (the repo is public); the token itself never leaves the owner.
import { readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { createHash, timingSafeEqual } from "node:crypto";

const TOKEN_SHA256 = Buffer.from("c61b528949f4dcf0c7fb2baad258295ce995e492a6a4f3c82ac491006171d59a", "hex");

export function secReportAuthorized(token: string | null): boolean {
  if (!token || token.length > 200) return false;
  const h = createHash("sha256").update(token, "utf8").digest();
  return h.length === TOKEN_SHA256.length && timingSafeEqual(h, TOKEN_SHA256);
}

export function readSecReport(dataDir: string): { text: string; at: number } | null {
  const p = join(dataDir, "secreport.txt");
  try { return { text: readFileSync(p, "utf8").slice(0, 200_000), at: statSync(p).mtimeMs }; } catch { return null; }
}
