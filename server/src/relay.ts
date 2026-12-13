// Project M media relay (Phase 2): forwards encrypted call packets between the two sides of a call over UDP.
// The relay never holds call keys: payloads are AES-GCM sealed on the phones. It only checks a short-lived ticket.
//
// Packet: 'P'(1) | callId(16) | side(1: 0 caller, 1 callee) | expiry(u32 BE, unix seconds) | ticket(16) | payload
// ticket = HMAC-SHA256(secret, "PMRelay1" | callId | side | expiry)[0..16]
import { createHmac, timingSafeEqual } from "node:crypto";

export const HEADER = 1 + 16 + 1 + 4 + 16;
export const MAX_PACKET = 1400;
export const TICKET_TTL_S = 3 * 3600;

export function makeTicket(secret: string, callId: Buffer, side: number, expiry: number): Buffer {
  const e = Buffer.alloc(4);
  e.writeUInt32BE(expiry);
  return createHmac("sha256", secret).update(Buffer.from("PMRelay1")).update(callId).update(Buffer.from([side])).update(e).digest().subarray(0, 16);
}

type Peer = { addr: string; port: number; seen: number };

export async function startRelay(opts: { port: number; secret: string; hostname?: string }) {
  const calls = new Map<string, [Peer | null, Peer | null]>();
  let forwarded = 0;

  const sock = await Bun.udpSocket({
    port: opts.port,
    hostname: opts.hostname ?? "0.0.0.0",
    socket: {
      data(s, buf, port, addr) {
        const b = Buffer.from(buf);
        if (b.length < HEADER || b.length > MAX_PACKET || b[0] !== 0x50) return;
        const callId = b.subarray(1, 17);
        const side = b[17];
        const expiry = b.readUInt32BE(18);
        if (side > 1 || expiry < Date.now() / 1000) return;
        const t = makeTicket(opts.secret, callId, side, expiry);
        if (!timingSafeEqual(t, b.subarray(22, 38))) return;
        const key = callId.toString("hex");
        let c = calls.get(key);
        if (!c) {
          if (calls.size > 10_000) return; // basic flood guard
          c = [null, null];
          calls.set(key, c);
        }
        c[side] = { addr, port, seen: Date.now() };
        const other = c[1 - side];
        // forward the whole packet (the receiver ignores the header) when there is a payload
        if (other && b.length > HEADER) {
          s.send(b, other.port, other.addr);
          forwarded++;
        }
      },
    },
  });

  const gc = setInterval(() => {
    const cutoff = Date.now() - 120_000;
    for (const [k, c] of calls) if (!c.some((p) => p && p.seen > cutoff)) calls.delete(k);
  }, 30_000);

  return {
    port: sock.port,
    stats: () => ({ calls: calls.size, forwarded }),
    stop() {
      clearInterval(gc);
      sock.close();
    },
  };
}
