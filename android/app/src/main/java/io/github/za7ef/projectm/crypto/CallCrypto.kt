// Copyright © 2026 za7ef
// Call media packets (iOS CallCrypto.swift): relay header (38 bytes) | seq (u64 BE) | AES-256-GCM(kind(1) | data) | tag(16).
// The call secret (32 random bytes) is made by the caller and sent inside the PM1 session, so the relay never sees it.
// Each direction has its own key, so nonces never repeat across sides.
package io.github.za7ef.projectm.crypto

object CallCrypto {
    const val HEADER = 38
    private val INFO = "ProjectM_CallKey_v1".toByteArray()

    fun key(secret: ByteArray, callId: ByteArray, side: Int): ByteArray = Prim.hkdf(secret, callId, INFO + byteArrayOf(side.toByte()), 32)

    fun header(callId: ByteArray, side: Int, expiry: Long, ticket: ByteArray): ByteArray =
        byteArrayOf(0x50) + callId + byteArrayOf(side.toByte()) + Prim.be32(expiry) + ticket

    fun be64(v: Long) = ByteArray(8) { i -> (v ushr (56 - 8 * i)).toByte() }

    fun nonce(side: Int, seq: Long) = byteArrayOf(side.toByte(), 0, 0, 0) + be64(seq)

    fun seal(key: ByteArray, side: Int, seq: Long, header: ByteArray, kind: Int, data: ByteArray): ByteArray =
        header + be64(seq) + Prim.gcmSeal(key, nonce(side, seq), byteArrayOf(kind.toByte()) + data, header)

    class Opened(val side: Int, val seq: Long, val kind: Int, val data: ByteArray)

    /** The key must be the sending side's key. */
    fun open(key: ByteArray, p: ByteArray, len: Int = p.size): Opened {
        if (len < HEADER + 8 + 1 + 16) throw PM1Exception("short packet")
        val header = p.copyOfRange(0, HEADER)
        val side = p[17].toInt() and 0xFF
        var seq = 0L
        for (i in 0 until 8) seq = (seq shl 8) or (p[HEADER + i].toLong() and 0xFF)
        val pt = Prim.gcmOpen(key, nonce(side, seq), p.copyOfRange(HEADER + 8, len), header)
        if (pt.isEmpty()) throw PM1Exception("empty")
        return Opened(side, seq, pt[0].toInt() and 0xFF, pt.copyOfRange(1, pt.size))
    }
}
