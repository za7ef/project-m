// Copyright © 2026 za7ef
// CI-only: compares PM1 with libsignal (@signalapp/libsignal-client, AGPL-3.0) where the algorithms are MEANT to match.
// libsignal is installed only inside this folder at test time; it is never a dependency of the apps or the server.
// Intentional differences are asserted too (they must stay different), see README.md here.
import { PrivateKey, PublicKey, hkdf } from "@signalapp/libsignal-client";
import { readFileSync } from "node:fs";
import { createHmac, createHash, createDecipheriv } from "node:crypto";

const here = new URL(".", import.meta.url).pathname;
const V = JSON.parse(readFileSync(here + "../pm1_vectors.json", "utf8"));
const T = JSON.parse(readFileSync(here + "../pm1_transcripts.json", "utf8"));
const KAT = JSON.parse(readFileSync(here + "../crypto_kat.json", "utf8"));
const b = (s) => Buffer.from(s, "base64");
const h = (s) => Buffer.from(s, "hex");
const enc = (s) => Buffer.from(s, "utf8");
let checks = 0;
const eq = (got, want, what) => {
  if (!Buffer.from(got).equals(Buffer.from(want))) throw new Error(`MISMATCH ${what}\n got  ${Buffer.from(got).toString("hex")}\n want ${Buffer.from(want).toString("hex")}`);
  checks++;
};
const ne = (got, want, what) => {
  if (Buffer.from(got).equals(Buffer.from(want))) throw new Error(`expected an intentional difference: ${what}`);
  checks++;
};

// libsignal serialises Curve25519 public keys with a 0x05 type byte.
const priv = (raw) => PrivateKey.deserialize(Buffer.from(raw));
const pubOf = (raw) => Buffer.from(priv(raw).getPublicKey().getPublicKeyBytes());
const pub = (raw32) => PublicKey.deserialize(Buffer.concat([Buffer.from([5]), Buffer.from(raw32)]));
const agree = (a, B) => Buffer.from(priv(a).agree(pub(B)));
const lhkdf = (n, ikm, info, salt) => Buffer.from(hkdf(n, Buffer.from(ikm), Buffer.from(info), Buffer.from(salt)));
const hmac = (k, d) => createHmac("sha256", k).update(d).digest();

// 1. X25519 (RFC 7748 vectors through libsignal)
const dh = KAT.x25519.dh;
eq(pubOf(h(dh.alice_priv)), h(dh.alice_pub), "RFC 7748 alice pub");
eq(pubOf(h(dh.bob_priv)), h(dh.bob_pub), "RFC 7748 bob pub");
eq(agree(h(dh.alice_priv), h(dh.bob_pub)), h(dh.shared), "RFC 7748 shared");

// 2. HKDF-SHA256 (RFC 5869) through libsignal
for (const c of KAT.hkdf_sha256) eq(lhkdf(c.length, h(c.ikm), h(c.info), h(c.salt)), h(c.okm), "RFC 5869 " + c.name);

// 3. X3DH: same DH1..DH4 and same KDF construction (0xFF*32 prefix, zero salt) as Signal; only the info label differs.
function x3dh(t) {
  const a = t.keys.alice, B = t.keys.bob;
  const ikA = b(a.ik_dh_priv), ek = b(a.ek_priv), ikB = pubOf(b(B.ik_dh_priv)), spk = pubOf(b(B.spk_priv));
  const parts = [agree(ikA, spk), agree(ek, ikB), agree(ek, spk)];
  if (B.opk_priv) parts.push(agree(ek, pubOf(b(B.opk_priv))));
  // the responder side, through libsignal as well
  const bParts = [agree(b(B.spk_priv), pubOf(ikA)), agree(b(B.ik_dh_priv), pubOf(ek)), agree(b(B.spk_priv), pubOf(ek))];
  if (B.opk_priv) bParts.push(agree(b(B.opk_priv), pubOf(ek)));
  eq(Buffer.concat(parts), Buffer.concat(bParts), t.name + " X3DH DH outputs both sides");
  const ikm = Buffer.concat([Buffer.alloc(32, 0xff), ...parts]);
  const sk = lhkdf(32, ikm, enc("ProjectM_X3DH_v1"), Buffer.alloc(32));
  eq(sk, b(t.x3dh_sk), t.name + " X3DH SK");
  ne(lhkdf(32, ikm, enc("WhisperText"), Buffer.alloc(32)), sk, "info label ProjectM_X3DH_v1 vs Signal WhisperText");
  return sk;
}
for (const t of T.transcripts) {
  const sk = x3dh(t);
  // 4. First root-key step: KDF_RK = HKDF(salt = rk, ikm = DH(ratchet, SPK)), 64 bytes -> rk || ck (Signal layout).
  const first = t.events[0].state.A;
  const o = lhkdf(64, agree(b(t.keys.alice.first_ratchet_priv), pubOf(b(t.keys.bob.spk_priv))), enc("ProjectM_Ratchet_v1"), sk);
  eq(o.subarray(0, 32), b(first.rk), t.name + " root key after init");
  // first send already advanced CKs once: CK1 = HMAC(CK0, 0x02) (Signal CHAIN_KEY_SEED = 0x02)
  eq(hmac(o.subarray(32), Buffer.from([2])), b(first.cks), t.name + " sending chain key");
}
// 5. Every later DH ratchet step in the transcripts: rk' || ck = HKDF(salt = rk, ikm = DH(our ratchet priv, their pub))
//    The root keys are public in the transcript (test keys); private ratchet keys come from the keysource.
for (const t of T.transcripts) {
  const privByPub = new Map();
  for (const k of [t.keys.alice.first_ratchet_priv, t.keys.bob.spk_priv, ...t.keysource]) privByPub.set(pubOf(b(k)).toString("base64"), b(k));
  let prev = { A: null, B: null };
  for (const ev of t.events) {
    for (const who of ["A", "B"]) {
      const p = prev[who], s = ev.state[who];
      if (p && s && p.dhr !== s.dhr && s.dhr) {
        const step1 = lhkdf(64, agree(privByPub.get(p.dhs_pub), b(s.dhr)), enc("ProjectM_Ratchet_v1"), b(p.rk));
        const step2 = lhkdf(64, agree(privByPub.get(s.dhs_pub), b(s.dhr)), enc("ProjectM_Ratchet_v1"), step1.subarray(0, 32));
        eq(step2.subarray(0, 32), b(s.rk), `${t.name} ${who} root key after DH ratchet`);
        let ck = step1.subarray(32);
        for (let i = 0; i < s.nr; i++) ck = hmac(ck, Buffer.from([2]));
        eq(ck, b(s.ckr), `${t.name} ${who} receiving chain after DH ratchet`);
        let cks = step2.subarray(32);
        for (let i = 0; i < s.ns; i++) cks = hmac(cks, Buffer.from([2]));
        eq(cks, b(s.cks), `${t.name} ${who} sending chain after DH ratchet`);
      }
    }
    prev = ev.state;
  }
}
const vecSk = b(V.x3dh_sk);
eq(x3dh({ name: "pm1_vectors", keys: { alice: V.alice, bob: V.bob }, x3dh_sk: V.x3dh_sk }), vecSk, "pm1_vectors X3DH SK");

// 6. Message keys: Signal derives 80 bytes (AES-256-CBC key, HMAC key, IV); PM1 derives 44 bytes for AES-256-GCM.
const mk = hmac(b(T.transcripts[0].events[0].state.A.cks), Buffer.from([1]));
ne(lhkdf(32, mk, enc("WhisperMessageKeys"), Buffer.alloc(32)), lhkdf(32, mk, enc("ProjectM_MsgKeys_v1"), Buffer.alloc(32)),
   "message key derivation (PM1 AES-GCM vs Signal AES-CBC+HMAC)");

// 7. Signatures: Signal uses XEdDSA on the X25519 identity; PM1 uses a separate Ed25519 key (CryptoKit has no XEdDSA).
const bobId = b(V.bob.identity);
const spkMsg = Buffer.concat([enc("ProjectM_SPK_v1"), b(V.bob.spk_pub)]);
const xedVerify = pub(bobId.subarray(0, 32)).verify(spkMsg, b(V.bob.spk_sig));
if (xedVerify) throw new Error("PM1 Ed25519 signature unexpectedly verifies as XEdDSA");
checks++;
const xsig = priv(b(V.bob.ik_dh_priv)).sign(spkMsg);
if (!pub(bobId.subarray(0, 32)).verify(spkMsg, xsig)) throw new Error("libsignal XEdDSA self-check failed");
checks++;

// 8. Safety number: Signal's NumericFingerprint uses the same iterated SHA-512 (5200 rounds, 5-byte chunks mod 1e5)
//    over version(2) || key || stableId; PM1 keeps that algorithm but hashes the 64-byte two-key identity.
function half(blob, user) {
  let d = createHash("sha512").update(Buffer.concat([Buffer.from([0, 0]), blob, enc(user)])).digest();
  for (let i = 0; i < 5200; i++) d = createHash("sha512").update(Buffer.concat([d, blob])).digest();
  let s = "";
  for (let i = 0; i < 30; i += 5) s += String(d.readUIntBE(i, 5) % 100000).padStart(5, "0");
  return s;
}
const sa = half(b(V.alice.identity), "alice"), sb = half(b(V.bob.identity), "bob");
if ((sa < sb ? sa + sb : sb + sa) !== V.safety_number) throw new Error("safety number");
checks++;

console.log(`libsignal comparison: ${checks} checks passed`);
