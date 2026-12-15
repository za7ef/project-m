// Project M media relay (Phase 2): forwards encrypted call packets between the two sides of a call over UDP.
// The relay never holds call keys: payloads are AES-GCM sealed on the phones. It only checks a short-lived ticket.
//
// Packet: 'P'(1) | callId(16) | side(1: 0 caller, 1 callee, 2…7 added people) | expiry(u32 BE, unix seconds) | ticket(16) | payload
// ticket = HMAC-SHA256(secret, "PMRelay1" | callId | side | expiry)[0..16]
import { createHmac, timingSafeEqual } from "node:crypto";

export const HEADER = 1 + 16 + 1 + 4 + 16;
export const MAX_PACKET = 1400;
export const TICKET_TTL_S = 3 * 3600;
export const MAX_SIDES = 8;        // a call: up to 8 people
export const ROOM_SIDES = 64;      // a group voice chat: speakers + listeners

export function makeTicket(secret: string, callId: Buffer, side: number, expiry: number): Buffer {
  const e = Buffer.alloc(4);
  e.writeUInt32BE(expiry);
  return createHmac("sha256", secret).update(Buffer.from("PMRelay1")).update(callId).update(Buffer.from([side])).update(e).digest().subarray(0, 16);
}

type Peer = { addr: string; port: number; seen: number };

export async function startRelay(opts: { port: number; secret: string; hostname?: string }) {
  const calls = new Map<string, (Peer | null)[]>();
  const allowed = new Map<string, Set<number>>();   // voice chats: only these sides are forwarded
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
        if (side >= ROOM_SIDES || expiry < Date.now() / 1000) return;
        const t = makeTicket(opts.secret, callId, side, expiry);
        if (!timingSafeEqual(t, b.subarray(22, 38))) return;
        const key = callId.toString("hex");
        let c = calls.get(key);
        if (!c) {
          if (calls.size > 10_000) return; // basic flood guard
          c = new Array(ROOM_SIDES).fill(null);
          calls.set(key, c);
        }
        c[side] = { addr, port, seen: Date.now() };
        // forward the whole packet (the receiver ignores the header) to every other side, when there is a payload
        const ok = allowed.get(key);
        if (b.length > HEADER && (!ok || ok.has(side))) for (let i = 0; i < ROOM_SIDES; i++) {
          const o = c[i];
          if (i === side || !o) continue;
          s.send(b, o.port, o.addr);
          forwarded++;
        }
      },
    },
  });

  const gc = setInterval(() => {
    const cutoff = Date.now() - 120_000;
    for (const [k, c] of calls) if (!c.some((p) => p && p.seen > cutoff)) { calls.delete(k); allowed.delete(k); }
  }, 30_000);

  return {
    port: sock.port,
    stats: () => ({ calls: calls.size, forwarded }),
    /** sides heard from in the last `ms` */
    live(callIdHex: string, ms = 15_000): number[] {
      const c = calls.get(callIdHex), cut = Date.now() - ms, out: number[] = [];
      c?.forEach((p, i) => { if (p && p.seen > cut) out.push(i); });
      return out;
    },
    /** voice chats: who may be heard (null = everyone, as in a call) */
    allow(callIdHex: string, sides: number[] | null) { if (sides) allowed.set(callIdHex, new Set(sides)); else allowed.delete(callIdHex); },
    stop() {
      clearInterval(gc);
      sock.close();
    },
  };
}
