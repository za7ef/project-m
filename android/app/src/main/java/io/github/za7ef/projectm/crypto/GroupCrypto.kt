// Copyright © 2026 za7ef
// Group encryption, Signal-style Sender Keys (iOS GroupCrypto.swift, spec PROTOCOL.md §Groups). Each member has a
// chain key and an Ed25519 signing key, shared with the other members one by one inside PM1. A message is encrypted
// once and the server fans it out. Name and photo are sealed with a separate group key.
package io.github.za7ef.projectm.crypto

/** One member's sender key for one group. `skipped`: iteration -> message key for out-of-order messages. */
class SenderKey(
    var keyId: Long,
    var chainKey: ByteArray,
    var iteration: Long,
    var sigPub: ByteArray,
    var sigPriv: ByteArray? = null,
    var skipped: MutableMap<Long, ByteArray>? = null,
) {
    fun copy() = SenderKey(keyId, chainKey, iteration, sigPub, sigPriv, skipped?.toMutableMap())

    companion object {
        const val MAX_SKIP = 2000L

        fun generate(): SenderKey {
            val seed = Ed25519.newPrivateKey()
            val id = Prim.readBe32(Prim.random(4), 0) and 0x7FFF_FFFFL
            return SenderKey(id, Prim.random(32), 0, Ed25519.publicKey(seed), seed)
        }
    }
}

object GroupCrypto {
    private val MAGIC = "G1".toByteArray()
    const val HEADER_SIZE = 2 + 16 + 4 + 4

    fun step(ck: ByteArray): Pair<ByteArray, ByteArray> = Prim.hmac(ck, byteArrayOf(1)) to Prim.hmac(ck, byteArrayOf(2))

    private fun keys(mk: ByteArray): Pair<ByteArray, ByteArray> {
        val okm = Prim.hkdf(mk, ByteArray(32), "ProjectM_SenderKey_v1".toByteArray(), 44)
        return okm.copyOfRange(0, 32) to okm.copyOfRange(32, 44)
    }

    fun header(gid: ByteArray, keyId: Long, iteration: Long): ByteArray = MAGIC + gid + Prim.be32(keyId) + Prim.be32(iteration)

    /** Header + ciphertext + tag (everything the signature covers). Deterministic; used by the test vectors. */
    fun sealBody(plain: ByteArray, gid: ByteArray, keyId: Long, iteration: Long, messageKey: ByteArray): ByteArray {
        val h = header(gid, keyId, iteration)
        val (k, n) = keys(messageKey)
        return h + Prim.gcmSeal(k, n, plain, h)
    }

    /** Encrypts with our own sender key and advances it. */
    fun seal(plain: ByteArray, gid: ByteArray, key: SenderKey): ByteArray {
        val sp = key.sigPriv ?: throw PM1Exception("bad key")
        val (mk, next) = step(key.chainKey)
        val body = sealBody(plain, gid, key.keyId, key.iteration, mk)
        val sig = Ed25519.sign(sp, body)
        key.chainKey = next
        key.iteration = (key.iteration + 1) and 0xFFFFFFFFL
        return body + sig
    }

    class Header(val gid: ByteArray, val keyId: Long, val iteration: Long)

    fun parse(w: ByteArray): Header? {
        if (w.size < HEADER_SIZE + 16 + 64) return null
        if (w[0] != MAGIC[0] || w[1] != MAGIC[1]) return null
        return Header(w.copyOfRange(2, 18), Prim.readBe32(w, 18), Prim.readBe32(w, 22))
    }

    /** Verifies the signature, then decrypts with the sender's key (skipping forward if needed). Updates `key` only on success. */
    fun open(w: ByteArray, key: SenderKey): ByteArray {
        val p = parse(w) ?: throw PM1Exception("bad message")
        if (p.keyId != key.keyId) throw PM1Exception("bad key")
        val it = p.iteration
        val body = w.copyOfRange(0, w.size - 64)
        val sig = w.copyOfRange(w.size - 64, w.size)
        if (!Ed25519.verify(key.sigPub, body, sig)) throw PM1Exception("bad signature")
        val k = key.copy()
        val mk: ByteArray
        if (it < k.iteration) {
            mk = k.skipped?.remove(it) ?: throw PM1Exception("bad message")   // replay or too old
        } else {
            if (it - k.iteration > SenderKey.MAX_SKIP) throw PM1Exception("too many skipped")
            var ck = k.chainKey
            while (k.iteration < it) {
                val (m, n) = step(ck)
                if (k.skipped == null) k.skipped = mutableMapOf()
                k.skipped!![k.iteration] = m
                ck = n; k.iteration += 1
            }
            val (m, n) = step(ck)
            mk = m; k.chainKey = n; k.iteration = it + 1
            k.skipped?.let { s -> if (s.size > SenderKey.MAX_SKIP) s.keys.retainAll { x -> x + SenderKey.MAX_SKIP >= k.iteration } }
        }
        val h = body.copyOfRange(0, HEADER_SIZE)
        val (aes, nonce) = keys(mk)
        val plain = Prim.gcmOpen(aes, nonce, body.copyOfRange(HEADER_SIZE, body.size), h)
        key.chainKey = k.chainKey; key.iteration = k.iteration; key.skipped = k.skipped
        return plain
    }

    // MARK: group state (name, photo, description)

    private fun stateAAD(gidHex: String) = "ProjectM_Group_v1|$gidHex".toByteArray()

    fun sealState(plain: ByteArray, key: ByteArray, gidHex: String, nonce: ByteArray = Prim.random(12)): ByteArray =
        nonce + Prim.gcmSeal(key, nonce, plain, stateAAD(gidHex))

    fun openState(blob: ByteArray, key: ByteArray, gidHex: String): ByteArray {
        if (blob.size < 28) throw PM1Exception("bad message")
        return Prim.gcmOpen(key, blob.copyOfRange(0, 12), blob.copyOfRange(12, blob.size), stateAAD(gidHex))
    }

    fun hexBytes(h: String): ByteArray? {
        if (h.length % 2 != 0) return null
        return runCatching { ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
    }
}
