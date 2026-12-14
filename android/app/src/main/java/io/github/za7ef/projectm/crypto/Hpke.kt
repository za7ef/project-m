// Copyright © 2026 za7ef
// 2.9 (Android 1.8): HPKE base mode, RFC 9180: DHKEM(X25519, HKDF-SHA256) + HKDF-SHA256 + ChaCha20-Poly1305.
// The same suite iOS uses through CryptoKit (Curve25519_SHA256_ChachaPoly). Wire format: enc (32 bytes) ‖ ciphertext.
// Platform crypto only: X25519 from Curve25519.kt, HMAC-SHA256 and ChaCha20-Poly1305 from javax.crypto.
package io.github.za7ef.projectm.crypto

import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class HpkeException(msg: String) : Exception(msg)

object Hpke {
    val REPORT_INFO = "ProjectM report v1".toByteArray()
    val REPLY_INFO = "ProjectM reply v1".toByteArray()

    private val V1 = "HPKE-v1".toByteArray()
    private val KEM_ID = byteArrayOf(0x00, 0x20)
    private val KEM_SUITE = "KEM".toByteArray() + KEM_ID
    private val SUITE = "HPKE".toByteArray() + KEM_ID + byteArrayOf(0x00, 0x01) + byteArrayOf(0x00, 0x03)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(if (key.isEmpty()) ByteArray(32) else key, "HmacSHA256")); doFinal(data) }
    private fun extract(salt: ByteArray, ikm: ByteArray) = hmac(salt, ikm)
    private fun expand(prk: ByteArray, info: ByteArray, n: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var t = ByteArray(0); var i = 1
        while (out.size() < n) { t = hmac(prk, t + info + byteArrayOf(i.toByte())); out.write(t); i++ }
        return out.toByteArray().copyOf(n)
    }
    private fun i2osp2(n: Int) = byteArrayOf((n shr 8).toByte(), n.toByte())
    private fun labeledExtract(suite: ByteArray, salt: ByteArray, label: String, ikm: ByteArray) =
        extract(salt, V1 + suite + label.toByteArray() + ikm)
    private fun labeledExpand(suite: ByteArray, prk: ByteArray, label: String, info: ByteArray, n: Int) =
        expand(prk, i2osp2(n) + V1 + suite + label.toByteArray() + info, n)

    private fun sharedSecret(dh: ByteArray, enc: ByteArray, pkR: ByteArray): ByteArray {
        val prk = labeledExtract(KEM_SUITE, ByteArray(0), "eae_prk", dh)
        return labeledExpand(KEM_SUITE, prk, "shared_secret", enc + pkR, 32)
    }

    /** key and base nonce for mode_base with an empty PSK. */
    private fun schedule(shared: ByteArray, info: ByteArray): Pair<ByteArray, ByteArray> {
        val pskIdHash = labeledExtract(SUITE, ByteArray(0), "psk_id_hash", ByteArray(0))
        val infoHash = labeledExtract(SUITE, ByteArray(0), "info_hash", info)
        val ctx = byteArrayOf(0x00) + pskIdHash + infoHash
        val secret = labeledExtract(SUITE, shared, "secret", ByteArray(0))
        return labeledExpand(SUITE, secret, "key", ctx, 32) to labeledExpand(SUITE, secret, "base_nonce", ctx, 12)
    }

    private fun aead(mode: Int, key: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("ChaCha20-Poly1305").run { init(mode, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce)); doFinal(data) }

    /** Seals one message to [pkR] (raw 32-byte X25519 public key). [ephemeral] is for tests only. */
    fun seal(plain: ByteArray, pkR: ByteArray, info: ByteArray, ephemeral: ByteArray = X25519.newPrivateKey()): ByteArray {
        if (pkR.size != 32) throw HpkeException("bad_key")
        val enc = X25519.publicKey(ephemeral)
        val (key, nonce) = schedule(sharedSecret(X25519.dh(ephemeral, pkR), enc, pkR), info)
        return enc + aead(Cipher.ENCRYPT_MODE, key, nonce, plain)
    }

    fun open(sealed: ByteArray, skR: ByteArray, info: ByteArray): ByteArray {
        if (sealed.size <= 32 + 16) throw HpkeException("too_short")
        val enc = sealed.copyOfRange(0, 32)
        val pkR = X25519.publicKey(skR)
        val (key, nonce) = schedule(sharedSecret(X25519.dh(skR, enc), enc, pkR), info)
        return try { aead(Cipher.DECRYPT_MODE, key, nonce, sealed.copyOfRange(32, sealed.size)) }
        catch (e: Exception) { throw HpkeException("open_failed") }
    }
}
