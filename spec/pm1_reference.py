"""
PM1 — مرجع بايثون لبروتوكول Project M (X3DH + Double Ratchet حسب مواصفات Signal المنشورة).
الغرض: توليد متجهات اختبار ثابتة (test vectors) ومقارنة تنفيذ Swift (CryptoKit) ولاحقاً Kotlin بها.
البدائيات: X25519، Ed25519، HKDF-SHA256، HMAC-SHA256، AES-256-GCM، SHA-512 — كلها متوفرة مدمجة في CryptoKit وفي Android.

انحراف واحد موثّق عن مواصفات Signal: بدلاً من XEdDSA (غير متوفر في CryptoKit) تتكون الهوية من مفتاحين:
X25519 للتبادل و Ed25519 للتوقيع، والكتلة العامة للهوية = IKdh_pub(32) || IKsig_pub(32).
"""
import hashlib, hmac, json, os, struct, sys, base64
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey, Ed25519PublicKey
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

VERSION = 1
INFO_X3DH = b"ProjectM_X3DH_v1"
INFO_RK = b"ProjectM_Ratchet_v1"
INFO_MSG = b"ProjectM_MsgKeys_v1"
SPK_SIG_PREFIX = b"ProjectM_SPK_v1"
MAX_SKIP = 1000
NO_OPK = 0xFFFFFFFF
RAW = dict(encoding=serialization.Encoding.Raw, format=serialization.PublicFormat.Raw)
RAWP = dict(encoding=serialization.Encoding.Raw, format=serialization.PrivateFormat.Raw,
            encryption_algorithm=serialization.NoEncryption())


def hkdf(ikm, salt, info, n):
    return HKDF(algorithm=hashes.SHA256(), length=n, salt=salt, info=info).derive(ikm)


class DH:
    def __init__(self, priv: bytes | None = None):
        self.k = X25519PrivateKey.from_private_bytes(priv) if priv else X25519PrivateKey.generate()
        self.priv = self.k.private_bytes(**RAWP)
        self.pub = self.k.public_key().public_bytes(**RAW)

    def __reduce__(self):  # يسمح بحفظ الحالة في اختبار النسخ الاحتياطي
        return (DH, (self.priv,))

    def dh(self, pub: bytes) -> bytes:
        return self.k.exchange(X25519PublicKey.from_public_bytes(pub))


class Identity:
    def __init__(self, dh_priv=None, sig_priv=None):
        self.dh = DH(dh_priv)
        self.sk = Ed25519PrivateKey.from_private_bytes(sig_priv) if sig_priv else Ed25519PrivateKey.generate()
        self.sig_pub = self.sk.public_key().public_bytes(**RAW)

    @property
    def blob(self):
        return self.dh.pub + self.sig_pub


def sign_spk(ident: Identity, spk_pub: bytes) -> bytes:
    return ident.sk.sign(SPK_SIG_PREFIX + spk_pub)


def verify_spk(identity_blob: bytes, spk_pub: bytes, sig: bytes):
    Ed25519PublicKey.from_public_bytes(identity_blob[32:64]).verify(sig, SPK_SIG_PREFIX + spk_pub)


def kdf_rk(rk, dh_out):
    o = hkdf(dh_out, rk, INFO_RK, 64)
    return o[:32], o[32:]


def kdf_ck(ck):
    return hmac.new(ck, b"\x02", hashlib.sha256).digest(), hmac.new(ck, b"\x01", hashlib.sha256).digest()  # (ck', mk)


def msg_keys(mk):
    o = hkdf(mk, b"\x00" * 32, INFO_MSG, 44)
    return o[:32], o[32:]  # aes key, nonce


def header(dh_pub, pn, n):
    return dh_pub + struct.pack(">II", pn, n)


class Ratchet:
    def __init__(self):
        self.DHs = None; self.DHr = None; self.RK = None; self.CKs = None; self.CKr = None
        self.Ns = 0; self.Nr = 0; self.PN = 0; self.skipped = {}; self.AD = b""

    @staticmethod
    def init_alice(sk, bob_spk_pub, ad, dhs: DH):
        r = Ratchet(); r.AD = ad; r.DHs = dhs; r.DHr = bob_spk_pub
        r.RK, r.CKs = kdf_rk(sk, dhs.dh(bob_spk_pub))
        return r

    @staticmethod
    def init_bob(sk, spk: DH, ad):
        r = Ratchet(); r.AD = ad; r.DHs = spk; r.RK = sk
        return r

    def encrypt(self, pt):
        self.CKs, mk = kdf_ck(self.CKs)
        h = header(self.DHs.pub, self.PN, self.Ns); self.Ns += 1
        key, nonce = msg_keys(mk)
        return h, AESGCM(key).encrypt(nonce, pt, self.AD + h)

    def _skip(self, until):
        if self.Nr + MAX_SKIP < until: raise ValueError("too many skipped")
        if self.CKr is not None:
            if len(self.skipped) + max(0, until - self.Nr) > 2 * MAX_SKIP: raise ValueError("too many stored skipped keys")
            while self.Nr < until:
                self.CKr, mk = kdf_ck(self.CKr)
                self.skipped[(self.DHr, self.Nr)] = mk; self.Nr += 1

    def decrypt(self, h, ct):
        dh_pub, (pn, n) = h[:32], struct.unpack(">II", h[32:40])
        if (dh_pub, n) in self.skipped:
            mk = self.skipped.pop((dh_pub, n))
            k, nonce = msg_keys(mk); return AESGCM(k).decrypt(nonce, ct, self.AD + h)
        if dh_pub != self.DHr:
            self._skip(pn)
            self.PN = self.Ns; self.Ns = 0; self.Nr = 0; self.DHr = dh_pub
            self.RK, self.CKr = kdf_rk(self.RK, self.DHs.dh(self.DHr))
            self.DHs = DH(self._next_dh_priv())
            self.RK, self.CKs = kdf_rk(self.RK, self.DHs.dh(self.DHr))
        self._skip(n)
        self.CKr, mk = kdf_ck(self.CKr); self.Nr += 1
        k, nonce = msg_keys(mk)
        return AESGCM(k).decrypt(nonce, ct, self.AD + h)

    # للمتجهات الثابتة فقط: مصدر عشوائي قابل للحقن
    _det = None
    def _next_dh_priv(self):
        return Ratchet._det.pop(0) if Ratchet._det else None


def x3dh_alice(ident: Identity, ek: DH, bundle):
    ib, spk, opk = bundle["identity"], bundle["spk_pub"], bundle.get("opk_pub")
    verify_spk(ib, spk, bundle["spk_sig"])
    dh = ident.dh.dh(spk) + ek.dh(ib[:32]) + ek.dh(spk) + (ek.dh(opk) if opk else b"")
    sk = hkdf(b"\xff" * 32 + dh, b"\x00" * 32, INFO_X3DH, 32)
    return sk, ident.blob + ib


def x3dh_bob(ident: Identity, spk: DH, opk: DH | None, alice_blob, ek_pub):
    dh = spk.dh(alice_blob[:32]) + ident.dh.dh(ek_pub) + spk.dh(ek_pub) + (opk.dh(ek_pub) if opk else b"")
    sk = hkdf(b"\xff" * 32 + dh, b"\x00" * 32, INFO_X3DH, 32)
    return sk, alice_blob + ident.blob


# صيغة السلك (wire):
# type 3 (أول رسالة): ver(1) | IKa_blob(64) | EK(32) | spk_id(u32) | opk_id(u32, 0xFFFFFFFF = لا يوجد) | header(40) | ct
# type 2 (عادية):    ver(1) | header(40) | ct
def wire_prekey(alice_blob, ek_pub, spk_id, opk_id, h, ct):
    return bytes([VERSION]) + alice_blob + ek_pub + struct.pack(">II", spk_id, NO_OPK if opk_id is None else opk_id) + h + ct


def wire_normal(h, ct):
    return bytes([VERSION]) + h + ct


def safety_half(blob, user: bytes):
    d = hashlib.sha512(b"\x00\x00" + blob + user).digest()
    for _ in range(5200):
        d = hashlib.sha512(d + blob).digest()
    return "".join("%05d" % (int.from_bytes(d[i:i + 5], "big") % 100000) for i in range(0, 30, 5))


def safety_number(blob_a, user_a, blob_b, user_b):
    a, b = safety_half(blob_a, user_a), safety_half(blob_b, user_b)
    return a + b if a < b else b + a


def b64(x): return base64.b64encode(x).decode()


# ---- خزنة الحساب (1.2): كلمة المرور -> مفتاح مصادقة + مفتاح تشفير ----
VAULT_ITER = 600_000
INFO_AUTH = b"ProjectM_Auth_v1"
INFO_VAULT = b"ProjectM_Vault_v1"


def vault_keys(password: str, salt: bytes, iterations: int = VAULT_ITER):
    """PBKDF2-HMAC-SHA256 (NFC UTF-8) ثم HKDF لمفتاحين مستقلين. الخادم يرى auth_key فقط."""
    import unicodedata
    master = hashlib.pbkdf2_hmac("sha256", unicodedata.normalize("NFC", password).encode(), salt, iterations, 32)
    return master, hkdf(master, b"\0" * 32, INFO_AUTH, 32), hkdf(master, b"\0" * 32, INFO_VAULT, 32)


def vault_aad(kind: str, username: str) -> bytes:
    return b"ProjectM_" + kind.encode() + b"_v1|" + username.encode()


def vault_seal(key: bytes, kind: str, username: str, pt: bytes, nonce: bytes) -> bytes:
    return nonce + AESGCM(key).encrypt(nonce, pt, vault_aad(kind, username))


def vault_open(key: bytes, kind: str, username: str, blob: bytes) -> bytes:
    return AESGCM(key).decrypt(blob[:12], blob[12:], vault_aad(kind, username))


# ---- المكالمات (المرحلة 2): حزم وسائط مشفّرة عبر المرحّل ----
INFO_CALL = b"ProjectM_CallKey_v1"


def relay_header(call_id: bytes, side: int, expiry: int, ticket: bytes) -> bytes:
    return b"P" + call_id + bytes([side]) + struct.pack(">I", expiry) + ticket


def call_key(secret: bytes, call_id: bytes, side: int) -> bytes:
    """مفتاح مستقل لكل اتجاه، فلا يتكرر nonce بين الطرفين."""
    return hkdf(secret, call_id, INFO_CALL + bytes([side]), 32)


def call_seal(secret, call_id, side, seq, header, kind, data):
    nonce = bytes([side, 0, 0, 0]) + struct.pack(">Q", seq)
    return header + struct.pack(">Q", seq) + AESGCM(call_key(secret, call_id, side)).encrypt(nonce, bytes([kind]) + data, header)


def call_open(secret, call_id, packet):
    header, seq = packet[:38], struct.unpack(">Q", packet[38:46])[0]
    side = header[17]
    nonce = bytes([side, 0, 0, 0]) + struct.pack(">Q", seq)
    pt = AESGCM(call_key(secret, call_id, side)).decrypt(nonce, packet[46:], header)
    return side, seq, pt[0], pt[1:]


def call_vectors():
    secret, cid = bytes([0x33]) * 32, bytes(range(16))
    hdr = relay_header(cid, 0, 1_900_000_000, bytes([0x44]) * 16)
    pkt = call_seal(secret, cid, 0, 7, hdr, 1, b"opus-frame")
    assert call_open(secret, cid, pkt) == (0, 7, 1, b"opus-frame")
    return {"secret": b64(secret), "call_id": b64(cid), "header": b64(hdr), "seq": 7, "kind": 1,
            "data": b64(b"opus-frame"), "key0": b64(call_key(secret, cid, 0)), "key1": b64(call_key(secret, cid, 1)),
            "packet": b64(pkt)}


# ---- المرفقات: مفتاح عشوائي لكل ملف، والخادم يخزّن النص المشفّر فقط ----
ATT_AAD = b"ProjectM_Attachment_v1"


def att_seal(key: bytes, nonce: bytes, plain: bytes) -> bytes:
    return nonce + AESGCM(key).encrypt(nonce, plain, ATT_AAD)


def att_open(key: bytes, blob: bytes, sha256_hex: str) -> bytes:
    if hashlib.sha256(blob).hexdigest() != sha256_hex:
        raise ValueError("digest")
    return AESGCM(key).decrypt(blob[:12], blob[12:], ATT_AAD)


ATT2_AAD = b"ProjectM_Attachment_v2"


def att2_seal(key: bytes, base: bytes, plain: bytes, chunk: int = 65536) -> bytes:
    """الصيغة المقطّعة: PMA2 | حجم المقطع u32 | nonce أساسي 8 | مقاطع AES-GCM، aad = label|header|index|last"""
    head = b"PMA2" + struct.pack(">I", chunk) + base
    n = 1 if not plain else (len(plain) + chunk - 1) // chunk
    out = head
    for i in range(n):
        last = b"\x01" if i == n - 1 else b"\x00"
        out += AESGCM(key).encrypt(base + struct.pack(">I", i), plain[i * chunk:(i + 1) * chunk], ATT2_AAD + head + struct.pack(">I", i) + last)
    return out


def att2_open(key: bytes, blob: bytes, sha256_hex: str) -> bytes:
    if hashlib.sha256(blob).hexdigest() != sha256_hex or blob[:4] != b"PMA2":
        raise ValueError("digest")
    head, chunk = blob[:16], struct.unpack(">I", blob[4:8])[0]
    body, out, i, pos = blob[16:], b"", 0, 0
    while True:
        piece = body[pos:pos + chunk + 16]
        pos += len(piece)
        last = pos >= len(body)
        out += AESGCM(key).decrypt(head[8:16] + struct.pack(">I", i), piece, ATT2_AAD + head + struct.pack(">I", i) + (b"\x01" if last else b"\x00"))
        if last:
            return out
        i += 1


def att2_vectors():
    key, base = bytes([0x57]) * 32, bytes([0x68]) * 8
    out = []
    for plain in (bytes(range(256)) * 9 + b"tail", bytes(range(256)) * 8, b""):   # 3 pieces, exact 2 pieces, empty
        blob = att2_seal(key, base, plain, 1024)
        sha = hashlib.sha256(blob).hexdigest()
        assert att2_open(key, blob, sha) == plain
        out.append({"plain": b64(plain), "blob": b64(blob), "sha256": sha})
    return {"key": b64(key), "base": b64(base), "chunk": 1024, "cases": out}


def att_vectors():
    key, nonce, plain = bytes([0x55]) * 32, bytes([0x66]) * 12, b"\xff\xd8 tiny jpeg"
    blob = att_seal(key, nonce, plain)
    digest = hashlib.sha256(blob).hexdigest()
    assert att_open(key, blob, digest) == plain
    return {"key": b64(key), "nonce": b64(nonce), "plain": b64(plain), "blob": b64(blob), "sha256": digest}


# ---- الملف الشخصي (2.2): مفتاح ملف شخصي لكل مستخدم يُشارك مع جهات الاتصال داخل PM1 ----
def profile_seal(key: bytes, nonce: bytes, username: str, plain: bytes) -> bytes:
    return nonce + AESGCM(key).encrypt(nonce, plain, b"ProjectM_Profile_v1|" + username.encode())


def profile_vectors():
    key, nonce = bytes([0x77]) * 32, bytes([0x88]) * 12
    plain = '{"name":"قمر 🌙","status":"متاح","v":1}'.encode()
    blob = profile_seal(key, nonce, "deathgun", plain)
    assert AESGCM(key).decrypt(blob[:12], blob[12:], b"ProjectM_Profile_v1|deathgun") == plain
    return {"key": b64(key), "nonce": b64(nonce), "username": "deathgun", "plain": b64(plain), "blob": b64(blob)}


def vault_vectors():
    pw, salt, user = "كلمة سر Project M 2026", bytes(range(1, 17)), "alice"
    master, auth, vk = vault_keys(pw, salt)
    ident = bytes([1]) * 32 + bytes([2]) * 32  # ik_dh_priv || ik_sig_priv لأليس
    blob = vault_seal(vk, "IdBlob", user, ident, bytes([0x2A]) * 12)
    assert vault_open(vk, "IdBlob", user, blob) == ident
    return {"password": pw, "salt": b64(salt), "iterations": VAULT_ITER, "username": user,
            "master": b64(master), "auth_key": b64(auth), "vault_key": b64(vk),
            "id_plain": b64(ident), "id_nonce": b64(bytes([0x2A]) * 12), "id_blob": b64(blob)}


# ---- 2.4 Sender Keys (groups) ----
import hmac as _hmac, hashlib as _hashlib, struct as _struct
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey as _EdPriv
from cryptography.hazmat.primitives.kdf.hkdf import HKDF as _HKDF
from cryptography.hazmat.primitives import hashes as _hashes, serialization as _ser

def sk_step(ck):
    """Signal chain step: message key = HMAC(ck, 0x01), next chain key = HMAC(ck, 0x02)."""
    return _hmac.new(ck, b"\x01", _hashlib.sha256).digest(), _hmac.new(ck, b"\x02", _hashlib.sha256).digest()

def sk_keys(mk):
    okm = _HKDF(algorithm=_hashes.SHA256(), length=44, salt=bytes(32), info=b"ProjectM_SenderKey_v1").derive(mk)
    return okm[:32], okm[32:]

def sk_seal(gid, key_id, ck, iteration, plain, sig_priv):
    """'G1' | gid(16) | keyId u32 | iteration u32 | AES-GCM(ct|tag, aad = header) | Ed25519 sig over everything before."""
    mk, _ = sk_step(ck)
    k, n = sk_keys(mk)
    head = b"G1" + gid + _struct.pack(">II", key_id, iteration)
    body = head + AESGCM(k).encrypt(n, plain, head)
    return body + _EdPriv.from_private_bytes(sig_priv).sign(body)

def group_state_seal(key, nonce, gid_hex, plain):
    return nonce + AESGCM(key).encrypt(nonce, plain, ("ProjectM_Group_v1|" + gid_hex).encode())

def group_vectors():
    gid = bytes(range(16)); ck0 = bytes([0x31]) * 32; sig_priv = bytes([0x41]) * 32
    sig_pub = _EdPriv.from_private_bytes(sig_priv).public_key().public_bytes(_ser.Encoding.Raw, _ser.PublicFormat.Raw)
    plain = '{"kind":"text","text":"مرحبا يا شباب","cid":"c1","v":1}'.encode()
    ck = ck0
    for _ in range(3): ck = sk_step(ck)[1]          # message #3: tests skipping forward
    wire = sk_seal(gid, 7, ck, 3, plain, sig_priv)
    gk, gn = bytes([0x55]) * 32, bytes([0x66]) * 12
    st = '{"name":"العيلة","v":1}'.encode()
    return {"gid": b64(gid), "chain0": b64(ck0), "key_id": 7, "iteration": 3, "sig_priv": b64(sig_priv), "sig_pub": b64(sig_pub),
            "plain": b64(plain), "wire": b64(wire),
            "state_key": b64(gk), "state_nonce": b64(gn), "state_plain": b64(st), "state_blob": b64(group_state_seal(gk, gn, gid.hex(), st))}


def make_vectors():
    S = lambda i: bytes([i]) * 32  # مفاتيح خاصة ثابتة للمتجهات
    alice = Identity(S(1), S(2)); bob = Identity(S(3), S(4))
    spk = DH(S(5)); opk = DH(S(6)); ek = DH(S(7)); a_ratchet = DH(S(8))
    Ratchet._det = [S(9), S(10), S(11), S(12)]
    sig = sign_spk(bob, spk.pub)
    bundle = {"identity": bob.blob, "spk_pub": spk.pub, "spk_sig": sig, "opk_pub": opk.pub}
    skA, adA = x3dh_alice(alice, ek, bundle)
    skB, adB = x3dh_bob(bob, spk, opk, alice.blob, ek.pub)
    assert skA == skB and adA == adB
    A = Ratchet.init_alice(skA, spk.pub, adA, a_ratchet)
    B = Ratchet.init_bob(skB, spk, adB)
    script = [("A", "مرحبا يا بوب 👋"), ("A", "رسالة ثانية"), ("B", "هلا أليس"), ("A", "ثالثة"), ("B", "تمام")]
    msgs = []
    a_got_reply = False  # يرسل A رسائل PreKey (type 3) حتى يصله أول رد
    for i, (who, text) in enumerate(script):
        s, r = (A, B) if who == "A" else (B, A)
        h, ct = s.encrypt(text.encode())
        pre = who == "A" and not a_got_reply
        wire = wire_prekey(alice.blob, ek.pub, 1, 1, h, ct) if pre else wire_normal(h, ct)
        assert r.decrypt(h, ct).decode() == text
        if who == "B": a_got_reply = True
        msgs.append({"from": who, "type": 3 if pre else 2, "plaintext": text, "wire": b64(wire)})
    return {
        "protocol": "PM1",
        "note": "All private keys are fixed test values. Ratchet DH keys generated during the run, in order: 0x09.., 0x0a.., 0x0b.., 0x0c..",
        "alice": {"ik_dh_priv": b64(S(1)), "ik_sig_priv": b64(S(2)), "identity": b64(alice.blob), "username": "alice",
                  "first_ratchet_priv": b64(S(8)), "ek_priv": b64(S(7))},
        "bob": {"ik_dh_priv": b64(S(3)), "ik_sig_priv": b64(S(4)), "identity": b64(bob.blob), "username": "bob",
                "spk_id": 1, "spk_priv": b64(S(5)), "spk_pub": b64(spk.pub), "spk_sig": b64(sig),
                "opk_id": 1, "opk_priv": b64(S(6)), "opk_pub": b64(opk.pub)},
        "ratchet_privs_in_order": [b64(S(i)) for i in (9, 10, 11, 12)],
        "x3dh_sk": b64(skA), "ad": b64(adA),
        "messages": msgs,
        "safety_number": safety_number(alice.blob, b"alice", bob.blob, b"bob"),
        "vault": vault_vectors(),
        "call": call_vectors(),
        "attachment": att_vectors(),
        "attachment2": att2_vectors(),
        "profile": profile_vectors(),
        "group": group_vectors(),
        "hkdf_check": b64(hkdf(b"\x0b" * 22, bytes(range(13)), bytes(range(0xf0, 0xfa)), 42)),
    }


def self_test():
    # RFC 5869 الحالة 1 للتأكد من HKDF
    assert hkdf(b"\x0b" * 22, bytes(range(13)), bytes(range(0xf0, 0xfa)), 42).hex() == \
        "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"
    # مراسلة عشوائية + رسائل خارج الترتيب
    alice, bob = Identity(), Identity(); spk, opk, ek = DH(), DH(), DH()
    Ratchet._det = None
    b = {"identity": bob.blob, "spk_pub": spk.pub, "spk_sig": sign_spk(bob, spk.pub), "opk_pub": opk.pub}
    skA, adA = x3dh_alice(alice, ek, b); skB, adB = x3dh_bob(bob, spk, opk, alice.blob, ek.pub)
    A = Ratchet.init_alice(skA, spk.pub, adA, DH()); B = Ratchet.init_bob(skB, spk, adB)
    m = [A.encrypt(f"m{i}".encode()) for i in range(5)]
    for i in (0, 3, 1, 4, 2):
        assert B.decrypt(*m[i]) == f"m{i}".encode()
    r = B.encrypt(b"reply"); assert A.decrypt(*r) == b"reply"
    # تلاعب بالنص المشفّر يجب أن يفشل
    h, ct = A.encrypt(b"x"); bad = ct[:-1] + bytes([ct[-1] ^ 1])
    try: B.decrypt(h, bad); raise SystemExit("tamper not detected")
    except SystemExit: raise
    except Exception: pass
    # توقيع SPK مزوّر يجب أن يُرفض
    try: verify_spk(bob.blob, DH().pub, b["spk_sig"]); raise SystemExit("bad spk accepted")
    except SystemExit: raise
    except Exception: pass
    # الخزنة: اسم مستخدم مختلف أو مفتاح خاطئ يجب أن يفشل
    _, _, vk = vault_keys("pw-test-1", b"s" * 16, 1000)
    blob = vault_seal(vk, "IdBlob", "u1", b"secret", os.urandom(12))
    for k, u in ((vk, "u2"), (vault_keys("pw-test-2", b"s" * 16, 1000)[2], "u1")):
        try: vault_open(k, "IdBlob", u, blob); raise SystemExit("vault accepted wrong key/user")
        except SystemExit: raise
        except Exception: pass
    print("reference self-test: OK")


if __name__ == "__main__":
    self_test()
    v = make_vectors(); v2 = make_vectors()
    assert v == v2, "vectors must be deterministic"
    out = sys.argv[1] if len(sys.argv) > 1 else "pm1_vectors.json"
    json.dump(v, open(out, "w"), ensure_ascii=False, indent=1)
    print("vectors written:", out, "| safety:", v["safety_number"])
