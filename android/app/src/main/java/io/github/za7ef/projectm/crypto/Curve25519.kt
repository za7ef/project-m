// Copyright © 2026 za7ef
// X25519 (RFC 7748) and Ed25519 (RFC 8032), written from the RFCs in plain Kotlin on java.math.BigInteger.
// Own code, no third-party library. Same results on every Android version (minSdk 29), and the same code runs in
// the JVM unit tests against spec/pm1_vectors.json. Not constant-time; acceptable for this app's threat model
// (keys never leave the phone and no remote timing oracle exists), documented in spec/PROTOCOL.md (Android).
package io.github.za7ef.projectm.crypto

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

internal object Field {
    val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    val TWO: BigInteger = BigInteger.valueOf(2)

    fun inv(x: BigInteger): BigInteger = x.modPow(P.subtract(TWO), P)

    /** little-endian 32 bytes -> integer */
    fun le(b: ByteArray): BigInteger {
        val r = ByteArray(b.size + 1)
        for (i in b.indices) r[b.size - i] = b[i]
        return BigInteger(r)
    }

    /** integer -> little-endian 32 bytes */
    fun toLe(x: BigInteger, n: Int = 32): ByteArray {
        val be = x.toByteArray()
        val out = ByteArray(n)
        for (i in 0 until minOf(n, be.size)) out[i] = be[be.size - 1 - i]
        return out
    }
}

object X25519 {
    private val A24 = BigInteger.valueOf(121665)
    private val BASE = ByteArray(32).also { it[0] = 9 }

    private fun clamp(k: ByteArray): BigInteger {
        val c = k.copyOf()
        c[0] = (c[0].toInt() and 248).toByte()
        c[31] = ((c[31].toInt() and 127) or 64).toByte()
        return Field.le(c)
    }

    fun scalarMult(k: ByteArray, u: ByteArray): ByteArray {
        require(k.size == 32 && u.size == 32) { "bad key" }
        val p = Field.P
        val uu = u.copyOf().also { it[31] = (it[31].toInt() and 127).toByte() }
        val x1 = Field.le(uu).mod(p)
        val kk = clamp(k)
        var x2 = BigInteger.ONE; var z2 = BigInteger.ZERO
        var x3 = x1; var z3 = BigInteger.ONE
        var swap = 0
        for (t in 254 downTo 0) {
            val kt = if (kk.testBit(t)) 1 else 0
            swap = swap xor kt
            if (swap == 1) { val a = x2; x2 = x3; x3 = a; val b = z2; z2 = z3; z3 = b }
            swap = kt
            val a = x2.add(z2).mod(p); val aa = a.multiply(a).mod(p)
            val b = x2.subtract(z2).mod(p); val bb = b.multiply(b).mod(p)
            val e = aa.subtract(bb).mod(p)
            val c = x3.add(z3).mod(p); val d = x3.subtract(z3).mod(p)
            val da = d.multiply(a).mod(p); val cb = c.multiply(b).mod(p)
            x3 = da.add(cb).mod(p).let { it.multiply(it).mod(p) }
            z3 = x1.multiply(da.subtract(cb).mod(p).let { it.multiply(it).mod(p) }).mod(p)
            x2 = aa.multiply(bb).mod(p)
            z2 = e.multiply(aa.add(A24.multiply(e)).mod(p)).mod(p)
        }
        if (swap == 1) { val a = x2; x2 = x3; x3 = a; val b = z2; z2 = z3; z3 = b }
        return Field.toLe(x2.multiply(Field.inv(z2)).mod(p))
    }

    fun publicKey(priv: ByteArray): ByteArray = scalarMult(priv, BASE)

    /** Shared secret; an all-zero result (low-order peer key) is rejected like CryptoKit does. */
    fun dh(priv: ByteArray, pub: ByteArray): ByteArray {
        val s = scalarMult(priv, pub)
        if (s.all { it == 0.toByte() }) throw PM1Exception("bad key")
        return s
    }

    fun newPrivateKey(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
}

object Ed25519 {
    private val P = Field.P
    private val Q: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665).multiply(Field.inv(BigInteger.valueOf(121666))).mod(P)
    private val SQRT_M1: BigInteger = Field.TWO.modPow(P.subtract(BigInteger.ONE).divide(BigInteger.valueOf(4)), P)

    /** extended coordinates (X, Y, Z, T) */
    private class Pt(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val G: Pt = run {
        val gy = BigInteger.valueOf(4).multiply(Field.inv(BigInteger.valueOf(5))).mod(P)
        val gx = recoverX(gy, 0)!!
        Pt(gx, gy, BigInteger.ONE, gx.multiply(gy).mod(P))
    }
    private val ZERO_PT = Pt(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    private fun add(a: Pt, b: Pt): Pt {
        val aa = a.y.subtract(a.x).multiply(b.y.subtract(b.x)).mod(P)
        val bb = a.y.add(a.x).multiply(b.y.add(b.x)).mod(P)
        val c = Field.TWO.multiply(a.t).multiply(b.t).multiply(D).mod(P)
        val dd = Field.TWO.multiply(a.z).multiply(b.z).mod(P)
        val e = bb.subtract(aa); val f = dd.subtract(c); val g = dd.add(c); val h = bb.add(aa)
        return Pt(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
    }

    private fun mul(s: BigInteger, pt: Pt): Pt {
        var q = ZERO_PT; var p = pt; var k = s
        while (k.signum() > 0) {
            if (k.testBit(0)) q = add(q, p)
            p = add(p, p)
            k = k.shiftRight(1)
        }
        return q
    }

    private fun equal(a: Pt, b: Pt): Boolean =
        a.x.multiply(b.z).subtract(b.x.multiply(a.z)).mod(P).signum() == 0 &&
            a.y.multiply(b.z).subtract(b.y.multiply(a.z)).mod(P).signum() == 0

    private fun recoverX(y: BigInteger, sign: Int): BigInteger? {
        if (y >= P) return null
        val y2 = y.multiply(y).mod(P)
        val x2 = y2.subtract(BigInteger.ONE).multiply(Field.inv(D.multiply(y2).add(BigInteger.ONE))).mod(P)
        if (x2.signum() == 0) return if (sign == 1) null else BigInteger.ZERO
        var x = x2.modPow(P.add(BigInteger.valueOf(3)).divide(BigInteger.valueOf(8)), P)
        if (x.multiply(x).subtract(x2).mod(P).signum() != 0) x = x.multiply(SQRT_M1).mod(P)
        if (x.multiply(x).subtract(x2).mod(P).signum() != 0) return null
        if ((if (x.testBit(0)) 1 else 0) != sign) x = P.subtract(x)
        return x
    }

    private fun encode(p: Pt): ByteArray {
        val zi = Field.inv(p.z)
        val x = p.x.multiply(zi).mod(P); val y = p.y.multiply(zi).mod(P)
        val out = Field.toLe(y)
        if (x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    private fun decode(b: ByteArray): Pt? {
        if (b.size != 32) return null
        val c = b.copyOf()
        val sign = (c[31].toInt() shr 7) and 1
        c[31] = (c[31].toInt() and 0x7F).toByte()
        val y = Field.le(c)
        val x = recoverX(y, sign) ?: return null
        return Pt(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun sha512(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        for (p in parts) md.update(p)
        return md.digest()
    }

    private fun expand(seed: ByteArray): Pair<BigInteger, ByteArray> {
        require(seed.size == 32) { "bad key" }
        val h = sha512(seed)
        val a = h.copyOfRange(0, 32)
        a[0] = (a[0].toInt() and 248).toByte()
        a[31] = ((a[31].toInt() and 127) or 64).toByte()
        return Field.le(a) to h.copyOfRange(32, 64)
    }

    fun publicKey(seed: ByteArray): ByteArray = encode(mul(expand(seed).first, G))

    fun sign(seed: ByteArray, msg: ByteArray): ByteArray {
        val (a, prefix) = expand(seed)
        val pub = encode(mul(a, G))
        val r = Field.le(sha512(prefix, msg)).mod(Q)
        val rEnc = encode(mul(r, G))
        val h = Field.le(sha512(rEnc, pub, msg)).mod(Q)
        val s = r.add(h.multiply(a)).mod(Q)
        return rEnc + Field.toLe(s)
    }

    fun verify(pub: ByteArray, msg: ByteArray, sig: ByteArray): Boolean {
        if (pub.size != 32 || sig.size != 64) return false
        val a = decode(pub) ?: return false
        val rEnc = sig.copyOfRange(0, 32)
        val r = decode(rEnc) ?: return false
        val s = Field.le(sig.copyOfRange(32, 64))
        if (s >= Q) return false
        val h = Field.le(sha512(rEnc, pub, msg)).mod(Q)
        return equal(mul(s, G), add(r, mul(h, a)))
    }

    fun newPrivateKey(): ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }
}
