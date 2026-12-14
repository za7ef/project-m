// Copyright © 2026 za7ef
// PM1 — X3DH + Double Ratchet (published Signal specifications), same bytes as the iOS client and spec/pm1_reference.py.
// Primitives: javax.crypto (AES-256-GCM, HMAC-SHA256), java.security (SHA-256/512), own X25519/Ed25519 (Curve25519.kt).
package io.github.za7ef.projectm.crypto

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class PM1Exception(msg: String) : Exception(msg)

object Prim {
    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(if (key.isEmpty()) ByteArray(32) else key, "HmacSHA256"))
        return m.doFinal(data)
    }

    /** RFC 5869 */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, n: Int): ByteArray {
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        while (out.size() < n) {
            t = hmac(prk, t + info + byteArrayOf(i.toByte()))
            out.write(t); i++
        }
        return out.toByteArray().copyOf(n)
    }

    /** PBKDF2-HMAC-SHA256, own loop over javax Mac (avoids provider differences in password-to-bytes encoding). */
    fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Int, n: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // HMAC zero-pads the key, so an empty password equals a single zero byte (SecretKeySpec rejects empty keys)
        mac.init(SecretKeySpec(if (password.isEmpty()) byteArrayOf(0) else password, "HmacSHA256"))
        val out = java.io.ByteArrayOutputStream()
        var block = 1
        while (out.size() < n) {
            mac.update(salt); mac.update(ByteBuffer.allocate(4).putInt(block).array())
            var u = mac.doFinal()
            val t = u.copyOf()
            for (i in 1 until iterations) {
                u = mac.doFinal(u)
                for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
            out.write(t); block++
        }
        return out.toByteArray().copyOf(n)
    }

    fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }
    fun sha512(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").run { parts.forEach { update(it) }; digest() }

    /** ct || tag(16) */
    fun gcmSeal(key: ByteArray, nonce: ByteArray, pt: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad)
        return c.doFinal(pt)
    }

    fun gcmOpen(key: ByteArray, nonce: ByteArray, ctTag: ByteArray, aad: ByteArray): ByteArray {
        if (ctTag.size < 16) throw PM1Exception("bad message")
        try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            c.updateAAD(aad)
            return c.doFinal(ctTag)
        } catch (e: Exception) { throw PM1Exception("decrypt failed") }
    }

    fun random(n: Int): ByteArray = ByteArray(n).also { SecureRandom().nextBytes(it) }
    fun be32(v: Long): ByteArray = ByteBuffer.allocate(4).putInt(v.toInt()).array()
    fun readBe32(b: ByteArray, at: Int): Long = ByteBuffer.wrap(b, at, 4).int.toLong() and 0xFFFFFFFFL
    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)
}

object PM1 {
    const val VERSION: Byte = 1
    val INFO_X3DH = "ProjectM_X3DH_v1".toByteArray()
    val INFO_RK = "ProjectM_Ratchet_v1".toByteArray()
    val INFO_MSG = "ProjectM_MsgKeys_v1".toByteArray()
    val SPK_PREFIX = "ProjectM_SPK_v1".toByteArray()
    const val MAX_SKIP = 1000L
    const val NO_OPK = 0xFFFFFFFFL
    val ZEROS32 = ByteArray(32)

    fun kdfRK(rk: ByteArray, dh: ByteArray): Pair<ByteArray, ByteArray> {
        val o = Prim.hkdf(dh, rk, INFO_RK, 64)
        return o.copyOfRange(0, 32) to o.copyOfRange(32, 64)
    }

    /** (next chain key, message key) */
    fun kdfCK(ck: ByteArray): Pair<ByteArray, ByteArray> = Prim.hmac(ck, byteArrayOf(2)) to Prim.hmac(ck, byteArrayOf(1))

    fun seal(mk: ByteArray, pt: ByteArray, ad: ByteArray): ByteArray {
        val o = Prim.hkdf(mk, ZEROS32, INFO_MSG, 44)
        return Prim.gcmSeal(o.copyOfRange(0, 32), o.copyOfRange(32, 44), pt, ad)
    }

    fun open(mk: ByteArray, ct: ByteArray, ad: ByteArray): ByteArray {
        val o = Prim.hkdf(mk, ZEROS32, INFO_MSG, 44)
        return Prim.gcmOpen(o.copyOfRange(0, 32), o.copyOfRange(32, 44), ct, ad)
    }
}

class PM1Identity(val dhPriv: ByteArray, val sigPriv: ByteArray) {
    fun blob(): ByteArray = X25519.publicKey(dhPriv) + Ed25519.publicKey(sigPriv)
    fun signPreKey(spkPub: ByteArray): ByteArray = Ed25519.sign(sigPriv, PM1.SPK_PREFIX + spkPub)

    companion object {
        fun generate() = PM1Identity(X25519.newPrivateKey(), Ed25519.newPrivateKey())
        fun verifyPreKey(identityBlob: ByteArray, spkPub: ByteArray, sig: ByteArray) {
            if (identityBlob.size != 64) throw PM1Exception("bad key")
            if (!Ed25519.verify(identityBlob.copyOfRange(32, 64), PM1.SPK_PREFIX + spkPub, sig)) throw PM1Exception("bad signature")
        }
    }
}

/**
 * Double Ratchet state. Field names match the iOS `PM1Session` Codable keys, so sessions move between
 * iPhone and Android inside the encrypted backup (see data/SwiftJson.kt).
 */
class PM1Session(
    var dhsPriv: ByteArray,
    var dhr: ByteArray?,
    var rk: ByteArray,
    var cks: ByteArray?,
    var ckr: ByteArray?,
    var ns: Long = 0,
    var nr: Long = 0,
    var pn: Long = 0,
    var skipped: MutableMap<String, ByteArray> = mutableMapOf(),
    var ad: ByteArray,
    var pendingPreKey: ByteArray? = null,
    var remoteIdentity: ByteArray,
    var initEK: ByteArray? = null,
) {
    fun copy() = PM1Session(dhsPriv, dhr, rk, cks, ckr, ns, nr, pn, skipped.toMutableMap(), ad, pendingPreKey, remoteIdentity, initEK)

    class PreKeyInfo(val identity: ByteArray, val ek: ByteArray, val spkId: Long, val opkId: Long?)

    data class Encrypted(val type: Int, val wire: ByteArray)

    fun encrypt(plaintext: ByteArray): Encrypted {
        val ck = cks ?: throw PM1Exception("bad message")
        val (next, mk) = PM1.kdfCK(ck)
        cks = next
        val header = X25519.publicKey(dhsPriv) + Prim.be32(pn) + Prim.be32(ns)
        ns += 1
        val ct = PM1.seal(mk, plaintext, ad + header)
        val p = pendingPreKey
        return if (p != null) Encrypted(3, byteArrayOf(PM1.VERSION) + p + header + ct) else Encrypted(2, byteArrayOf(PM1.VERSION) + header + ct)
    }

    private fun skip(until: Long) {
        if (until > nr + PM1.MAX_SKIP) throw PM1Exception("too many skipped")
        var ck = ckr ?: return
        val r = dhr ?: return
        // Bounded store: refuse the gap instead of wiping keys of messages still in flight.
        if (skipped.size + maxOf(0L, until - nr) > PM1.MAX_SKIP * 2) throw PM1Exception("too many skipped")
        while (nr < until) {
            val (next, mk) = PM1.kdfCK(ck)
            ck = next
            skipped[skipKey(r, nr)] = mk
            nr += 1
        }
        ckr = ck
    }

    /** Decrypts a type-2 body (ver | header | ct). Transactional: state changes only on success. */
    fun decrypt(wire: ByteArray): ByteArray {
        if (wire.size < 1 + 40 + 16) throw PM1Exception("bad message")
        if (wire[0] != PM1.VERSION) throw PM1Exception("unsupported version")
        val header = wire.copyOfRange(1, 41)
        val ct = wire.copyOfRange(41, wire.size)
        val dhPub = header.copyOfRange(0, 32)
        val pnIn = Prim.readBe32(header, 32)
        val n = Prim.readBe32(header, 36)
        val s = copy()
        s.skipped.remove(skipKey(dhPub, n))?.let { mk ->
            val pt = PM1.open(mk, ct, s.ad + header)
            s.pendingPreKey = null
            assign(s); return pt
        }
        if (s.dhr == null || !s.dhr!!.contentEquals(dhPub)) {
            s.skip(pnIn)
            s.pn = s.ns; s.ns = 0; s.nr = 0; s.dhr = dhPub
            val (rk1, ckr1) = PM1.kdfRK(s.rk, X25519.dh(s.dhsPriv, dhPub))
            s.rk = rk1; s.ckr = ckr1
            s.dhsPriv = keySource()
            val (rk2, cks2) = PM1.kdfRK(s.rk, X25519.dh(s.dhsPriv, dhPub))
            s.rk = rk2; s.cks = cks2
        }
        s.skip(n)
        val ck = s.ckr ?: throw PM1Exception("bad message")
        val (next, mk) = PM1.kdfCK(ck)
        s.ckr = next; s.nr += 1
        val pt = PM1.open(mk, ct, s.ad + header)
        s.pendingPreKey = null
        assign(s)
        return pt
    }

    private fun assign(s: PM1Session) {
        dhsPriv = s.dhsPriv; dhr = s.dhr; rk = s.rk; cks = s.cks; ckr = s.ckr
        ns = s.ns; nr = s.nr; pn = s.pn; skipped = s.skipped; ad = s.ad; pendingPreKey = s.pendingPreKey
        remoteIdentity = s.remoteIdentity; initEK = s.initEK
    }

    companion object {
        /** Injectable key source (test vectors only). */
        var keySource: () -> ByteArray = { X25519.newPrivateKey() }

        /** Same text as iOS: base64(dh) + "|" + n */
        fun skipKey(dh: ByteArray, n: Long) = Prim.b64(dh) + "|" + n

        fun initiate(
            identity: PM1Identity, ekPriv: ByteArray = keySource(), ratchetPriv: ByteArray = keySource(),
            bundleIdentity: ByteArray, spkId: Long, spkPub: ByteArray, spkSig: ByteArray, opkId: Long?, opkPub: ByteArray?,
        ): PM1Session {
            PM1Identity.verifyPreKey(bundleIdentity, spkPub, spkSig)
            var dhs = X25519.dh(identity.dhPriv, spkPub) +
                X25519.dh(ekPriv, bundleIdentity.copyOfRange(0, 32)) +
                X25519.dh(ekPriv, spkPub)
            if (opkPub != null) dhs += X25519.dh(ekPriv, opkPub)
            val sk = Prim.hkdf(ByteArray(32) { 0xFF.toByte() } + dhs, PM1.ZEROS32, PM1.INFO_X3DH, 32)
            val myBlob = identity.blob()
            val (rk, cks) = PM1.kdfRK(sk, X25519.dh(ratchetPriv, spkPub))
            val s = PM1Session(dhsPriv = ratchetPriv, dhr = spkPub, rk = rk, cks = cks, ckr = null, ad = myBlob + bundleIdentity, remoteIdentity = bundleIdentity)
            s.pendingPreKey = myBlob + X25519.publicKey(ekPriv) + Prim.be32(spkId) + Prim.be32(opkId ?: PM1.NO_OPK)
            return s
        }

        /** Returns the PreKey prefix and the remaining type-2 body (ver | header | ct). */
        fun parsePreKey(wire: ByteArray): Pair<PreKeyInfo, ByteArray> {
            if (wire.size < 1 + 64 + 32 + 8 + 40 + 16) throw PM1Exception("bad message")
            if (wire[0] != PM1.VERSION) throw PM1Exception("unsupported version")
            val idb = wire.copyOfRange(1, 65)
            val ek = wire.copyOfRange(65, 97)
            val spkId = Prim.readBe32(wire, 97)
            val opk = Prim.readBe32(wire, 101)
            val rest = byteArrayOf(PM1.VERSION) + wire.copyOfRange(105, wire.size)
            return PreKeyInfo(idb, ek, spkId, if (opk == PM1.NO_OPK) null else opk) to rest
        }

        fun respond(identity: PM1Identity, spkPriv: ByteArray, opkPriv: ByteArray?, info: PreKeyInfo): PM1Session {
            var dhs = X25519.dh(spkPriv, info.identity.copyOfRange(0, 32)) +
                X25519.dh(identity.dhPriv, info.ek) +
                X25519.dh(spkPriv, info.ek)
            if (opkPriv != null) dhs += X25519.dh(opkPriv, info.ek)
            val sk = Prim.hkdf(ByteArray(32) { 0xFF.toByte() } + dhs, PM1.ZEROS32, PM1.INFO_X3DH, 32)
            val s = PM1Session(dhsPriv = spkPriv, dhr = null, rk = sk, cks = null, ckr = null, ad = info.identity + identity.blob(), remoteIdentity = info.identity)
            s.initEK = info.ek
            return s
        }
    }
}

object PM1Safety {
    private fun half(blob: ByteArray, user: String): String {
        var d = Prim.sha512(byteArrayOf(0, 0), blob, user.toByteArray())
        repeat(5200) { d = Prim.sha512(d, blob) }
        val sb = StringBuilder()
        for (i in 0 until 30 step 5) {
            var v = 0L
            for (j in 0 until 5) v = (v shl 8) or (d[i + j].toLong() and 0xFF)
            sb.append(String.format(java.util.Locale.ROOT, "%05d", v % 100000))
        }
        return sb.toString()
    }

    fun number(myBlob: ByteArray, myUser: String, theirBlob: ByteArray, theirUser: String): String {
        val a = half(myBlob, myUser); val b = half(theirBlob, theirUser)
        return if (a < b) a + b else b + a
    }
}

/** Account vault (1.2): the password never leaves the phone. */
object PM1Vault {
    const val ITERATIONS = 600_000
    private val INFO_AUTH = "ProjectM_Auth_v1".toByteArray()
    private val INFO_VAULT = "ProjectM_Vault_v1".toByteArray()

    class Keys(val master: ByteArray, val auth: ByteArray, val vault: ByteArray)

    fun derive(password: String, salt: ByteArray, iterations: Int = ITERATIONS): Keys {
        val pw = Normalizer.normalize(password, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8)
        val master = Prim.pbkdf2(pw, salt, iterations, 32)
        return Keys(master, Prim.hkdf(master, PM1.ZEROS32, INFO_AUTH, 32), Prim.hkdf(master, PM1.ZEROS32, INFO_VAULT, 32))
    }

    private fun aad(kind: String, username: String) = "ProjectM_${kind}_v1|$username".toByteArray()

    fun seal(plain: ByteArray, key: ByteArray, kind: String, username: String, nonce: ByteArray = Prim.random(12)): ByteArray =
        nonce + Prim.gcmSeal(key, nonce, plain, aad(kind, username))

    fun open(blob: ByteArray, key: ByteArray, kind: String, username: String): ByteArray {
        if (blob.size < 28) throw PM1Exception("bad message")
        return Prim.gcmOpen(key, blob.copyOfRange(0, 12), blob.copyOfRange(12, blob.size), aad(kind, username))
    }

    fun sealIdentity(id: PM1Identity, key: ByteArray, username: String) = seal(id.dhPriv + id.sigPriv, key, "IdBlob", username)

    fun openIdentity(blob: ByteArray, key: ByteArray, username: String): PM1Identity {
        val p = open(blob, key, "IdBlob", username)
        if (p.size != 64) throw PM1Exception("bad key")
        return PM1Identity(p.copyOfRange(0, 32), p.copyOfRange(32, 64))
    }
}
