"""
PM1 cross-implementation transcripts (X3DH + Double Ratchet), built on spec/pm1_reference.py.

A transcript is a list of events applied in order by the replaying implementation:
  send      {from, id, plaintext, type, wire}          -> must encrypt to exactly `wire`
  send_bulk {from, count, first_id, last_id, wires}     -> count encryptions; first/last wire checked
  recv      {to, id, plaintext}                         -> must decrypt the wire of message `id`
  recv_fail {to, id | wire, reason}                     -> must throw, and leave the session unchanged
After every event `state` holds both parties' ratchet state (root key, chain keys, DH keys, counters and the
sorted skipped-key index), so implementations prove identical X3DH secrets AND identical ratchet chains.

Ratchet DH keys created during the run come from `keysource`, consumed in order (shared by both parties),
exactly like PM1Session.keySource on iOS/Android and Ratchet._det in the reference.

  python3 spec/pm1_transcripts.py                 write spec/pm1_transcripts.json (deterministic)
  python3 spec/pm1_transcripts.py --verify F...   replay transcripts exported by iOS / Android with random keys
Copyright © 2026 za7ef
"""
import base64, json, os, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import pm1_reference as R


def _strict_next(self):
    """Never fall back to a random key: transcripts must be fully deterministic and replayable."""
    if not R.Ratchet._det:
        raise RuntimeError("keysource exhausted")
    return R.Ratchet._det.pop(0)


R.Ratchet._next_dh_priv = _strict_next

b64, ub = R.b64, base64.b64decode


def snap(r):
    if r is None:
        return None
    o = lambda x: None if x is None else b64(x)
    return {"rk": o(r.RK), "cks": o(r.CKs), "ckr": o(r.CKr), "dhs_pub": b64(r.DHs.pub), "dhr": o(r.DHr),
            "ns": r.Ns, "nr": r.Nr, "pn": r.PN,
            "skipped": sorted(f"{b64(k[0])}|{k[1]}" for k in r.skipped)}


class Run:
    """Runs (or replays) a transcript on the reference implementation."""

    def __init__(self, keys, keysource):
        self.k = keys
        self.alice = R.Identity(ub(keys["alice"]["ik_dh_priv"]), ub(keys["alice"]["ik_sig_priv"]))
        self.bob = R.Identity(ub(keys["bob"]["ik_dh_priv"]), ub(keys["bob"]["ik_sig_priv"]))
        bk = keys["bob"]
        self.spk = R.DH(ub(bk["spk_priv"]))
        self.opk = R.DH(ub(bk["opk_priv"])) if bk.get("opk_priv") else None
        R.Ratchet._det = [ub(x) for x in keysource]
        self.used = len(R.Ratchet._det)
        bundle = {"identity": self.bob.blob, "spk_pub": self.spk.pub, "spk_sig": R.sign_spk(self.bob, self.spk.pub),
                  "opk_pub": self.opk.pub if self.opk else None}
        ek = R.DH(ub(keys["alice"]["ek_priv"]))
        sk, ad = R.x3dh_alice(self.alice, ek, bundle)
        self.x3dh_sk, self.ad = sk, ad
        self.A = R.Ratchet.init_alice(sk, self.spk.pub, ad, R.DH(ub(keys["alice"]["first_ratchet_priv"])))
        self.B = None
        self.a_got_reply = False
        self.prekey = (self.alice.blob, ek.pub, bk["spk_id"], bk.get("opk_id"))
        self.wires = {}

    def state(self):
        return {"A": snap(self.A), "B": snap(self.B)}

    def encrypt(self, who, text):
        r = self.A if who == "A" else self.B
        h, ct = r.encrypt(text.encode())
        if who == "A" and not self.a_got_reply:
            return 3, R.wire_prekey(*self.prekey[:2], self.prekey[2], self.prekey[3], h, ct)
        return 2, R.wire_normal(h, ct)

    def decrypt(self, to, wire, typ):
        import copy
        if typ == 3:
            if to != "B": raise ValueError("PreKey message to the initiator")
            body = wire[1 + 64 + 32 + 8:]
            if self.B is None:
                ib, ekp = wire[1:65], wire[65:97]
                sk, ad = R.x3dh_bob(self.bob, self.spk, self.opk, ib, ekp)
                assert sk == self.x3dh_sk
                self.B = R.Ratchet.init_bob(sk, self.spk, ad)
            wire = b"\x01" + body
        r = self.A if to == "A" else self.B
        saved = copy.deepcopy(r.__dict__), list(R.Ratchet._det or [])
        try:
            pt = r.decrypt(wire[1:41], wire[41:])
        except Exception:
            r.__dict__.update(saved[0]); R.Ratchet._det = saved[1]
            raise
        if to == "A":
            self.a_got_reply = True
        return pt


def run_script(name, keys, keysource, script):
    run = Run(keys, keysource)
    events = []
    for op in script:
        kind = op[0]
        if kind == "send":
            _, who, mid, text = op
            t, w = run.encrypt(who, text)
            run.wires[mid] = (w, text, t)
            ev = {"op": "send", "from": who, "id": mid, "plaintext": text, "type": t, "wire": b64(w)}
        elif kind == "send_bulk":
            _, who, first, last, count = op
            ws = []
            for i in range(count):
                t, w = run.encrypt(who, f"bulk {i}")
                ws.append((w, f"bulk {i}", t))
            run.wires[first], run.wires[last] = ws[0], ws[-1]
            ev = {"op": "send_bulk", "from": who, "count": count, "plaintext_format": "bulk {i}",
                  "first_id": first, "first_wire": b64(ws[0][0]), "last_id": last, "last_wire": b64(ws[-1][0])}
        elif kind == "recv":
            _, to, mid = op
            w, text, t = run.wires[mid]
            assert run.decrypt(to, w, t).decode() == text, (name, mid)
            ev = {"op": "recv", "to": to, "id": mid, "type": t, "plaintext": text}
        elif kind == "recv_fail":
            _, to, mid, mode = op
            w, _, t = run.wires[mid]
            if mode == "tamper_tag":
                w = w[:-1] + bytes([w[-1] ^ 1])
            before = json.dumps(run.state(), sort_keys=True)
            try:
                run.decrypt(to, w, t); raise SystemExit(f"{name}: {mid} {mode} accepted")
            except SystemExit:
                raise
            except Exception:
                pass
            assert json.dumps(run.state(), sort_keys=True) == before, "failed decrypt changed state"
            ev = {"op": "recv_fail", "to": to, "id": mid, "type": t, "reason": mode}
            if mode == "tamper_tag":
                ev["wire"] = b64(w)
        else:
            raise ValueError(kind)
        ev["state"] = run.state()
        events.append(ev)
    keysource = keysource[:len(keysource) - len(R.Ratchet._det)]  # only the keys actually consumed
    return {"name": name, "keys": keys, "keysource": keysource, "x3dh_sk": b64(run.x3dh_sk), "ad": b64(run.ad),
            "events": events}


def fixed_keys(base, with_opk=True):
    S = lambda i: b64(bytes([i]) * 32)
    alice = R.Identity(bytes([base]) * 32, bytes([base + 1]) * 32)
    bob = R.Identity(bytes([base + 2]) * 32, bytes([base + 3]) * 32)
    spk = R.DH(bytes([base + 4]) * 32)
    b = {"ik_dh_priv": S(base + 2), "ik_sig_priv": S(base + 3), "identity": b64(bob.blob),
         "spk_id": 5, "spk_priv": S(base + 4), "spk_pub": b64(spk.pub), "spk_sig": b64(R.sign_spk(bob, spk.pub))}
    if with_opk:
        b.update({"opk_id": 9, "opk_priv": S(base + 5), "opk_pub": b64(R.DH(bytes([base + 5]) * 32).pub)})
    return {"alice": {"ik_dh_priv": S(base), "ik_sig_priv": S(base + 1), "identity": b64(alice.blob),
                      "ek_priv": S(base + 6), "first_ratchet_priv": S(base + 7)}, "bob": b}


def scripts():
    ks = lambda base, n: [b64(bytes([base + i]) * 32) for i in range(n)]
    out = []
    # 1. Out-of-order delivery, skipped keys within a chain and across ratchet steps (PN), tamper and replay.
    s = [
        ("send", "A", "a0", "مرحبا 0"), ("send", "A", "a1", "a1"), ("send", "A", "a2", "a2 👋"), ("send", "A", "a3", "a3"),
        ("recv", "B", "a2"),            # first PreKey message seen is #2: session created, #0 and #1 skipped
        ("recv", "B", "a0"), ("recv", "B", "a3"),
        ("send", "B", "b0", "b0"), ("send", "B", "b1", "b1"),
        ("recv", "A", "b1"),            # b0 skipped; A ratchets
        ("send", "A", "a4", "a4"), ("send", "A", "a5", "a5"),
        ("recv", "B", "a5"),            # new chain: a4 skipped; old chain a1 still pending
        ("recv", "B", "a1"),            # key from the previous receiving chain
        ("recv", "B", "a4"),
        ("recv", "A", "b0"),            # skipped key from before A's ratchet step
        ("send", "B", "b2", "b2"),
        ("recv_fail", "A", "b2", "tamper_tag"),
        ("recv", "A", "b2"),
        ("recv_fail", "A", "b2", "replay"),
        ("recv_fail", "B", "a4", "replay"),
    ]
    for i in range(6):  # ping-pong: one DH ratchet step per turn
        who, to = ("A", "B") if i % 2 == 0 else ("B", "A")
        s += [("send", who, f"p{i}", f"ping-pong {i}"), ("recv", to, f"p{i}")]
    out.append(run_script("out_of_order_and_ratchet", fixed_keys(0x21), ks(0x41, 16), s))

    # 2. Skip limit: 1002 messages sent, the last one is too far ahead (MAX_SKIP = 1000), then the first is fine.
    s = [("send", "A", "a0", "hello"), ("recv", "B", "a0"), ("send", "B", "b0", "hi"), ("recv", "A", "b0"),
         ("send_bulk", "A", "bulk_first", "bulk_last", 1002),
         ("recv_fail", "B", "bulk_last", "too_many_skipped"),
         ("recv", "B", "bulk_first")]
    out.append(run_script("skip_limit", fixed_keys(0x61), ks(0x71, 8), s))

    # 3. X3DH without a one-time prekey (bundle had none left).
    s = [("send", "A", "a0", "no opk"), ("recv", "B", "a0"), ("send", "B", "b0", "ok"), ("recv", "A", "b0"),
         ("send", "A", "a1", "after reply"), ("recv", "B", "a1")]
    out.append(run_script("x3dh_without_opk", fixed_keys(0x81, with_opk=False), ks(0x91, 8), s))
    return out


def replay(t):
    """Replays a transcript event by event and compares every wire and every state snapshot."""
    run = Run(t["keys"], t["keysource"])
    assert b64(run.x3dh_sk) == t["x3dh_sk"], "x3dh sk"
    for i, ev in enumerate(t["events"]):
        op = ev["op"]
        if op == "send":
            ty, w = run.encrypt(ev["from"], ev["plaintext"])
            assert b64(w) == ev["wire"] and ty == ev["type"], f"event {i}: wire differs"
            run.wires[ev["id"]] = (w, ev["plaintext"], ty)
        elif op == "send_bulk":
            ws = []
            for j in range(ev["count"]):
                ty, w = run.encrypt(ev["from"], ev["plaintext_format"].format(i=j)); ws.append((w, ty))
            assert b64(ws[0][0]) == ev["first_wire"] and b64(ws[-1][0]) == ev["last_wire"], f"event {i}: bulk wire"
            run.wires[ev["first_id"]] = (ws[0][0], "bulk 0", ws[0][1])
            run.wires[ev["last_id"]] = (ws[-1][0], f"bulk {ev['count'] - 1}", ws[-1][1])
        elif op == "recv":
            w, text, ty = run.wires[ev["id"]]
            assert ev["type"] == ty
            assert run.decrypt(ev["to"], w, ty).decode() == ev["plaintext"], f"event {i}: plaintext"
        elif op == "recv_fail":
            w = ub(ev["wire"]) if "wire" in ev else run.wires[ev["id"]][0]
            try:
                run.decrypt(ev["to"], w, ev["type"]); raise SystemExit(f"event {i}: must fail")
            except SystemExit:
                raise
            except Exception:
                pass
        if "state" in ev:
            assert run.state() == ev["state"], f"event {i} ({op}): ratchet state differs\n{run.state()}\n{ev['state']}"
    return len(t["events"])


if __name__ == "__main__":
    if sys.argv[1:2] == ["--verify"]:
        for f in sys.argv[2:]:
            data = json.load(open(f))
            for t in data if isinstance(data, list) else data["transcripts"]:
                print(f"{f}: {t['name']}: {replay(t)} events OK (reference reproduces every wire and state)")
        sys.exit(0)
    ts = scripts()
    again = scripts()
    assert ts == again, "transcripts must be deterministic"
    for t in ts:
        replay(t)
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "pm1_transcripts.json")
    json.dump({"protocol": "PM1", "transcripts": ts}, open(out, "w"), ensure_ascii=False, indent=1)
    print("transcripts written:", out, "|", ", ".join(f"{t['name']} ({len(t['events'])})" for t in ts))
