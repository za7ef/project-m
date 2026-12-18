// Copyright © 2026 za7ef
// 2.14: the first admin enrollment is no longer "trust on first use". Whoever enrolls must also present a one-time
// enroll token. Only its SHA-256 is stored here (the repo is public); the owner keeps the token. Once a key is
// enrolled the token is spent for good; a new phone moves admin with the signed transfer (/rekey) instead.
import { createHash, timingSafeEqual } from "node:crypto";

const ENROLL_SHA256 = Buffer.from("c3758e901ce48beb231440f72a5e188d860cf799e880ead4769dfed3759be94b", "hex");

/** token from the x-enroll-token header, the enrollToken body field, or ?enroll= */
export function enrollTokenOf(req: Request, url: URL, body: any): string | null {
  const t = req.headers.get("x-enroll-token") ?? (typeof body?.enrollToken === "string" ? body.enrollToken : null) ?? url.searchParams.get("enroll");
  return typeof t === "string" && t.length > 0 && t.length <= 200 ? t : null;
}

export function enrollTokenValid(token: string | null, expected: Buffer = ENROLL_SHA256): boolean {
  if (!token) return false;
  const h = createHash("sha256").update(token, "utf8").digest();
  return h.length === expected.length && timingSafeEqual(h, expected);
}
