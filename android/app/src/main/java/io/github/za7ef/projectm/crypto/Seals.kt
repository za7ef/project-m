// Copyright © 2026 za7ef
// Small sealed formats shared with iOS: attachments/statuses (2.1/2.5), profile (2.2), group state and Sender Keys (2.4),
// call relay packets (2.0). Byte-for-byte as spec/PROTOCOL.md; checked against pm1_vectors.json in the unit tests.
package io.github.za7ef.projectm.crypto

object AttachmentSeal {
    private val AAD = "ProjectM_Attachment_v1".toByteArray()
    private val AAD2 = "ProjectM_Attachment_v2".toByteArray()
    private val MAGIC = "PMA2".toByteArray()
    const val CHUNK = 65536
    private const val HEAD = 16

    /** Upper bound of the sealed size for a file of [plainSize] bytes (download size checks). */
    fun sealedSize(plainSize: Long): Long = HEAD + plainSize + 16L * (plainSize / CHUNK + 1)

    private fun chunkNonce(base: ByteArray, i: Long) = base + Prim.be32(i)
    private fun chunkAad(head: ByteArray, i: Long, last: Boolean) = AAD2 + head + Prim.be32(i) + byteArrayOf(if (last) 1 else 0)

    /**
     * 1.9.22 chunked format: "PMA2" | chunk u32 | base nonce(8) | chunks, each AES-256-GCM(ct|tag) with
     * nonce = base|u32 index and aad = label|header|u32 index|last flag. Opened piece by piece, so big files never sit in memory.
     */
    fun seal(key: ByteArray, plain: ByteArray, base: ByteArray = Prim.random(8), chunk: Int = CHUNK): ByteArray {
        val head = MAGIC + Prim.be32(chunk.toLong()) + base
        val n = if (plain.isEmpty()) 1 else (plain.size + chunk - 1) / chunk
        val out = java.io.ByteArrayOutputStream(HEAD + plain.size + 16 * n)
        out.write(head)
        for (i in 0 until n) {
            val from = i * chunk; val to = minOf(plain.size, from + chunk)
            out.write(Prim.gcmSeal(key, chunkNonce(base, i.toLong()), plain.copyOfRange(from, to), chunkAad(head, i.toLong(), i == n - 1)))
        }
        return out.toByteArray()
    }

    /** In-memory open (small items: statuses). Old single-piece blobs still open. */
    fun open(key: ByteArray, blob: ByteArray, sha256Hex: String): ByteArray {
        if (Prim.sha256(blob).toHex() != sha256Hex.lowercase()) throw PM1Exception("digest")
        if (blob.size >= HEAD && blob.copyOfRange(0, 4).contentEquals(MAGIC)) {
            val out = java.io.ByteArrayOutputStream(blob.size)
            decode(key, java.io.ByteArrayInputStream(blob), out)
            return out.toByteArray()
        }
        if (blob.size < 28) throw PM1Exception("bad message")
        return Prim.gcmOpen(key, blob.copyOfRange(0, 12), blob.copyOfRange(12, blob.size), AAD)
    }

    /** Streaming open: checks the digest of [src], then writes the plaintext to [dst] one piece at a time. */
    fun openFile(key: ByteArray, src: java.io.File, sha256Hex: String, dst: java.io.File) {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        src.inputStream().buffered(CHUNK).use { i -> val b = ByteArray(CHUNK); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        if (md.digest().toHex() != sha256Hex.lowercase()) throw PM1Exception("digest")
        val magic = ByteArray(4).also { m -> src.inputStream().use { if (it.read(m) != 4) throw PM1Exception("bad message") } }
        if (!magic.contentEquals(MAGIC)) {
            // a single-piece blob from an older version: small enough to open in memory
            if (src.length() > 16L * 1024 * 1024) throw PM1Exception("bad message")
            val b = src.readBytes()
            if (b.size < 28) throw PM1Exception("bad message")
            dst.writeBytes(Prim.gcmOpen(key, b.copyOfRange(0, 12), b.copyOfRange(12, b.size), AAD)); return
        }
        try { src.inputStream().buffered(CHUNK + 16).use { i -> dst.outputStream().buffered(CHUNK).use { o -> decode(key, i, o) } } }
        catch (e: Exception) { dst.delete(); throw e }
    }

    private fun readFully(i: java.io.InputStream, b: ByteArray): Int {
        var got = 0
        while (got < b.size) { val n = i.read(b, got, b.size - got); if (n < 0) break; got += n }
        return got
    }

    private fun decode(key: ByteArray, i: java.io.InputStream, o: java.io.OutputStream) {
        val head = ByteArray(HEAD)
        if (readFully(i, head) != HEAD || !head.copyOfRange(0, 4).contentEquals(MAGIC)) throw PM1Exception("bad message")
        val cs = Prim.readBe32(head, 4)
        if (cs < 1024 || cs > 1024 * 1024) throw PM1Exception("bad message")
        val base = head.copyOfRange(8, 16)
        val buf = ByteArray(cs.toInt() + 16)
        var n = readFully(i, buf)
        var idx = 0L
        while (true) {
            if (n < 16) throw PM1Exception("bad message")
            // the last piece is the one followed by end of data
            val next = ByteArray(buf.size)
            val m = if (n == buf.size) readFully(i, next) else 0
            val last = m == 0
            o.write(Prim.gcmOpen(key, chunkNonce(base, idx), if (n == buf.size) buf else buf.copyOf(n), chunkAad(head, idx, last)))
            if (last) return
            if (n != buf.size) throw PM1Exception("bad message")
            System.arraycopy(next, 0, buf, 0, m); n = m; idx++
        }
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
