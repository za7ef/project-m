"""
Known-answer tests (KAT) for every primitive Project M uses, from the official documents:
  X25519 ......... RFC 7748 §5.2 (incl. 1 and 1,000 iterations) and §6.1
  Ed25519 ........ RFC 8032 §7.1 tests 1, 2, 3 and SHA(abc), plus must-reject cases
  HKDF-SHA256 .... RFC 5869 A.1–A.3
  HMAC-SHA256 .... RFC 4231 cases 1–4, 6, 7
  PBKDF2-SHA256 .. RFC 7914 §11
  AES-256-GCM .... McGrew & Viega GCM spec test cases 13–16 (the NIST GCM vectors)
  SHA-256/512 .... FIPS 180-4 "abc" examples
ChaCha20-Poly1305 and XEdDSA are NOT used by the apps (audited 2026-12-14), so they are not listed.

Run:  python3 spec/crypto_kat.py [out.json]   (default spec/crypto_kat.json)
With --rfc-dir DIR (holding rfc7748.txt, rfc8032.txt, rfc5869.txt, rfc4231.txt, rfc7914.txt) every expected
value is also checked to appear verbatim in the RFC text, so a typo in this file cannot become a "vector".
Copyright © 2026 za7ef
"""
import hashlib, hmac, json, os, re, sys
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey, Ed25519PublicKey
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.exceptions import InvalidSignature

H = bytes.fromhex
RAW = dict(encoding=serialization.Encoding.Raw, format=serialization.PublicFormat.Raw)
L = 2**252 + 27742317777372353535851937790883648493
CHECK_IN_RFC = []  # (rfc number, hex) pairs verified against the RFC text


def rfc(n, hexstr):
    CHECK_IN_RFC.append((n, hexstr.lower()))
    return hexstr.lower()


def x25519(k, u):
    return X25519PrivateKey.from_private_bytes(k).exchange(X25519PublicKey.from_public_bytes(u))


def x25519_vectors():
    out = {"scalarmult": [], "iterated": [], "dh": None, "low_order_u": []}
    for k, u, r in [
        ("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4",
         "e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c",
         "c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552"),
        ("4b66e9d4d1b4673c5ad22691957d6af5c11b6421e0ea01d42ca4169e7918ba0d",
         "e5210f12786811d3f4b7959d0538ae2c31dbe7106fc03c3efc4cd549c715a493",
         "95cbde9476e8907d7aade45cb4b873f88b595a68799fa152e6f8f7647aac7957"),
    ]:
        assert x25519(H(k), H(u)).hex() == r
        out["scalarmult"].append({"k": rfc(7748, k), "u": rfc(7748, u), "out": rfc(7748, r)})
    k = u = bytes([9]) + bytes(31)
    for i in range(1, 1001):
        k, u = x25519(k, u), k
        if i in (1, 1000):
            out["iterated"].append({"iterations": i, "k": rfc(7748, k.hex())})
    a = H("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
    b = H("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
    apub = X25519PrivateKey.from_private_bytes(a).public_key().public_bytes(**RAW)
    bpub = X25519PrivateKey.from_private_bytes(b).public_key().public_bytes(**RAW)
    k = x25519(a, bpub)
    assert k == x25519(b, apub)
    out["dh"] = {"alice_priv": rfc(7748, a.hex()), "alice_pub": rfc(7748, apub.hex()), "bob_priv": rfc(7748, b.hex()),
                 "bob_pub": rfc(7748, bpub.hex()), "shared": rfc(7748, k.hex())}
    # Low-order points: the shared secret is all zero; PM1 must reject it (CryptoKit-compatible behaviour).
    for u in ("0000000000000000000000000000000000000000000000000000000000000000",
              "0100000000000000000000000000000000000000000000000000000000000000",
              "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800"):
        try:
            z = x25519(a, H(u))
        except ValueError:
            z = bytes(32)  # pyca refuses low-order points outright
        assert z == bytes(32)
        out["low_order_u"].append(u)
    return out


def ed25519_vectors():
    cases = [
        ("TEST 1", "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60", ""),
        ("TEST 2", "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb", "72"),
        ("TEST 3", "c5aa8df43f9f837bedb7442f31dcb7b166d38535076f094b85ce3a2e0b4458f7", "af82"),
        ("TEST SHA(abc)", "833fe62409237b9d62ec77587520911e9a759cec1d19755b7da901b96dca3d42",
         hashlib.sha512(b"abc").hexdigest()),
    ]
    out = {"sign": [], "must_reject": []}
    for name, sk, msg in cases:
        k = Ed25519PrivateKey.from_private_bytes(H(sk))
        pk = k.public_key().public_bytes(**RAW)
        sig = k.sign(H(msg))
        out["sign"].append({"name": name, "sk": rfc(8032, sk), "pk": rfc(8032, pk.hex()),
                            "msg": rfc(8032, msg) if msg else "", "sig": rfc(8032, sig.hex())})
    t1 = out["sign"][0]
    pk, sig = H(t1["pk"]), H(t1["sig"])
    s = int.from_bytes(sig[32:], "little")
    bad = []
    bad.append(("flipped bit in R", pk.hex(), "", bytes([sig[0] ^ 1]) + sig[1:]))
    bad.append(("flipped bit in S", pk.hex(), "", sig[:32] + bytes([sig[32] ^ 1]) + sig[33:]))
    bad.append(("wrong message", pk.hex(), "00", sig))
    bad.append(("non-canonical S (S + L, malleability)", pk.hex(), "", sig[:32] + (s + L).to_bytes(32, "little")))
    for name, p, m, sg in bad:
        try:
            Ed25519PublicKey.from_public_bytes(H(p)).verify(sg, H(m)); raise SystemExit("accepted: " + name)
        except InvalidSignature:
            pass
        out["must_reject"].append({"name": name, "pk": p, "msg": m, "sig": sg.hex()})
    return out


def hkdf_vectors():
    out = []
    for name, ikm, salt, info, n in [
        ("A.1", b"\x0b" * 22, bytes(range(0x00, 0x0d)), bytes(range(0xf0, 0xfa)), 42),
        ("A.2", bytes(range(0x00, 0x50)), bytes(range(0x60, 0xb0)), bytes(range(0xb0, 0x100)), 82),
        ("A.3", b"\x0b" * 22, b"", b"", 42),
    ]:
        okm = HKDF(algorithm=hashes.SHA256(), length=n, salt=salt or None, info=info).derive(ikm)
        prk = hmac.new(salt or bytes(32), ikm, hashlib.sha256).digest()
        out.append({"name": name, "ikm": ikm.hex(), "salt": salt.hex(), "info": info.hex(), "length": n,
                    "prk": rfc(5869, prk.hex()), "okm": rfc(5869, okm.hex())})
    return out


def hmac_vectors():
    out = []
    for name, key, data in [
        ("1", b"\x0b" * 20, b"Hi There"),
        ("2", b"Jefe", b"what do ya want for nothing?"),
        ("3", b"\xaa" * 20, b"\xdd" * 50),
        ("4", bytes(range(1, 26)), b"\xcd" * 50),
        ("6", b"\xaa" * 131, b"Test Using Larger Than Block-Size Key - Hash Key First"),
        ("7", b"\xaa" * 131, b"This is a test using a larger than block-size key and a larger than block-size data. "
                              b"The key needs to be hashed before being used by the HMAC algorithm."),
    ]:
        out.append({"name": "RFC 4231 case " + name, "key": key.hex(), "data": data.hex(),
                    "mac": rfc(4231, hmac.new(key, data, hashlib.sha256).hexdigest())})
    return out


def pbkdf2_vectors():
    out = []
    for p, s, c, n in [(b"passwd", b"salt", 1, 64), (b"Password", b"NaCl", 80000, 64)]:
        out.append({"password": p.decode(), "salt": s.hex(), "iterations": c, "length": n,
                    "dk": rfc(7914, hashlib.pbkdf2_hmac("sha256", p, s, c, n).hex())})
    return out


def gcm_vectors():
    k15 = "feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308"
    iv15 = "cafebabefacedbaddecaf888"
    p15 = ("d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a72"
           "1c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b391aafd255")
    c15 = ("522dc1f099567d07f47f37a32a84427d643a8cdcbfe5c0c97598a2bd2555d1aa"
           "8cb08e48590dbb3da7b08b1056828838c5f61e6393ba7a0abcc9f662898015ad")
    cases = [
        ("Test Case 13", "00" * 32, "00" * 12, "", "", "", "530f8afbc74536b9a963b4f1c4cb738b"),
        ("Test Case 14", "00" * 32, "00" * 12, "00" * 16, "", "cea7403d4d606b6e074ec5d3baf39d18",
         "d0d1c8a799996bf0265b98b5d48ab919"),
        ("Test Case 15", k15, iv15, p15, "", c15, "b094dac5d93471bdec1a502270e3cc6c"),
        ("Test Case 16", k15, iv15, p15[:120], "feedfacedeadbeeffeedfacedeadbeefabaddad2", c15[:120],
         "76fc6ece0f4e1768cddf8853bb2d551b"),
    ]
    out = []
    for name, k, iv, p, a, c, t in cases:
        got = AESGCM(H(k)).encrypt(H(iv), H(p), H(a) if a else None).hex()
        assert got == c + t, name
        out.append({"name": name, "key": k, "iv": iv, "pt": p, "aad": a, "ct": c, "tag": t})
    return out


def sha_vectors():
    s256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    s512 = ("ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a"
            "2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f")
    assert hashlib.sha256(b"abc").hexdigest() == s256 and hashlib.sha512(b"abc").hexdigest() == s512
    return {"msg": b"abc".hex(), "sha256": s256, "sha512": s512}


def build():
    return {"note": "Official known-answer vectors; generated and cross-checked by spec/crypto_kat.py",
            "x25519": x25519_vectors(), "ed25519": ed25519_vectors(), "hkdf_sha256": hkdf_vectors(),
            "hmac_sha256": hmac_vectors(), "pbkdf2_sha256": pbkdf2_vectors(), "aes256gcm": gcm_vectors(),
            "sha": sha_vectors()}


def check_rfcs(d):
    texts = {}
    for n, hx in CHECK_IN_RFC:
        if n not in texts:
            texts[n] = re.sub(r"[^0-9a-f]", "", open(os.path.join(d, f"rfc{n}.txt")).read().lower().replace("0x", ""))
        if hx and hx not in texts[n]:
            raise SystemExit(f"value not found in RFC {n}: {hx}")
    print(f"RFC cross-check: {len(CHECK_IN_RFC)} values found verbatim")


if __name__ == "__main__":
    args = sys.argv[1:]
    rfc_dir = None
    if "--rfc-dir" in args:
        i = args.index("--rfc-dir"); rfc_dir = args[i + 1]; del args[i:i + 2]
    v = build()
    if rfc_dir:
        check_rfcs(rfc_dir)
    out = args[0] if args else os.path.join(os.path.dirname(__file__), "crypto_kat.json")
    json.dump(v, open(out, "w"), indent=1)
    print("KAT written:", out)
