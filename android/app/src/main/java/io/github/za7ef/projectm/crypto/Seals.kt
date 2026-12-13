// Copyright © 2026 za7ef
// Small sealed formats shared with iOS: attachments/statuses (2.1/2.5), profile (2.2), group state and Sender Keys (2.4),
// call relay packets (2.0). Byte-for-byte as spec/PROTOCOL.md; checked against pm1_vectors.json in the unit tests.
package io.github.za7ef.projectm.crypto

object AttachmentSeal {
    private val AAD = "ProjectM_Attachment_v1".toByteArray()

    /** blob = nonce(12) | ct | tag(16) */
    fun seal(key: ByteArray, plain: ByteArray, nonce: ByteArray = Prim.random(12)) = nonce + Prim.gcmSeal(key, nonce, plain, AAD)

    fun open(key: ByteArray, blob: ByteArray, sha256Hex: String): ByteArray {
        if (Prim.sha256(blob).toHex() != sha256Hex.lowercase()) throw PM1Exception("digest")
        if (blob.size < 28) throw PM1Exception("bad message")
        return Prim.gcmOpen(key, blob.copyOfRange(0, 12), blob.copyOfRange(12, blob.size), AAD)
    }
}

object ProfileSeal {
    private fun aad(username: String) = "ProjectM_Profile_v1|$username".toByteArray()
    fun seal(key: ByteArray, username: String, plain: ByteArray, nonce: ByteArray = Prim.random(12)) =
        nonce + Prim.gcmSeal(key, nonce, plain, aad(username))
    fun open(key: ByteArray, username: String, blob: ByteArray): ByteArray {
        if (blob.size < 28) throw PM1Exception("bad message")
        return Prim.gcmOpen(key, blob.copyOfRange(0, 12), blob.copyOfRange(12, blob.size), aad(username))
    }
}

object GroupSeal {
    private val INFO_SK = "ProjectM_SenderKey_v1".toByteArray()

    fun stateSeal(key: ByteArray, gidHex: String, plain: ByteArray, nonce: ByteArray = Prim.random(12)) =
        nonce + Prim.gcmSeal(key, nonce, plain, "ProjectM_Group_v1|$gidHex".toByteArray())

    fun stateOpen(key: ByteArray, gidHex: String, blob: ByteArray): ByteArray =
        Prim.gcmOpen(key, blob.copyOfRange(0, 12), blob.copyOfRange(12, blob.size), "ProjectM_Group_v1|$gidHex".toByteArray())

    /** (message key, next chain key) */
    fun step(ck: ByteArray): Pair<ByteArray, ByteArray> = Prim.hmac(ck, byteArrayOf(1)) to Prim.hmac(ck, byteArrayOf(2))

    /** "G1" | gid(16) | keyId u32 | iter u32 | AES-GCM(ct|tag, aad=header) | Ed25519 sig over everything before */
    fun seal(gid: ByteArray, keyId: Long, ck: ByteArray, iteration: Long, plain: ByteArray, sigPriv: ByteArray): ByteArray {
        val (mk, _) = step(ck)
        val o = Prim.hkdf(mk, PM1.ZEROS32, INFO_SK, 44)
        val head = "G1".toByteArray() + gid + Prim.be32(keyId) + Prim.be32(iteration)
        val body = head + Prim.gcmSeal(o.copyOfRange(0, 32), o.copyOfRange(32, 44), plain, head)
        return body + Ed25519.sign(sigPriv, body)
    }

    /** Opens with the chain key already advanced to `iteration`. */
    fun open(wire: ByteArray, ck: ByteArray, sigPub: ByteArray): ByteArray {
        if (wire.size < 26 + 16 + 64) throw PM1Exception("bad message")
        val body = wire.copyOfRange(0, wire.size - 64)
        if (!Ed25519.verify(sigPub, body, wire.copyOfRange(wire.size - 64, wire.size))) throw PM1Exception("bad signature")
        val head = body.copyOfRange(0, 26)
        val (mk, _) = step(ck)
        val o = Prim.hkdf(mk, PM1.ZEROS32, INFO_SK, 44)
        return Prim.gcmOpen(o.copyOfRange(0, 32), o.copyOfRange(32, 44), body.copyOfRange(26, body.size), head)
    }
}

object CallSeal {
    private val INFO = "ProjectM_CallKey_v1".toByteArray()

    fun key(secret: ByteArray, callId: ByteArray, side: Int): ByteArray = Prim.hkdf(secret, callId, INFO + byteArrayOf(side.toByte()), 32)

    private fun nonce(side: Int, seq: Long): ByteArray =
        byteArrayOf(side.toByte(), 0, 0, 0) + java.nio.ByteBuffer.allocate(8).putLong(seq).array()

    /** header(38) | seq u64 | AES-GCM(kind | data) | tag */
    fun seal(key: ByteArray, side: Int, seq: Long, header: ByteArray, kind: Int, data: ByteArray): ByteArray =
        header + java.nio.ByteBuffer.allocate(8).putLong(seq).array() + Prim.gcmSeal(key, nonce(side, seq), byteArrayOf(kind.toByte()) + data, header)

    class Opened(val side: Int, val seq: Long, val kind: Int, val data: ByteArray)

    fun open(keyFor: (Int) -> ByteArray, packet: ByteArray): Opened {
        if (packet.size < 46 + 17) throw PM1Exception("bad message")
        val header = packet.copyOfRange(0, 38)
        val seq = java.nio.ByteBuffer.wrap(packet, 38, 8).long
        val side = header[17].toInt() and 0xFF
        val pt = Prim.gcmOpen(keyFor(side), nonce(side, seq), packet.copyOfRange(46, packet.size), header)
        return Opened(side, seq, pt[0].toInt() and 0xFF, pt.copyOfRange(1, pt.size))
    }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
