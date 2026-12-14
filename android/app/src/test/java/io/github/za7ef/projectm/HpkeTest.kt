// Copyright © 2026 za7ef
// 1.8: HPKE (RFC 9180, X25519 / HKDF-SHA256 / ChaCha20-Poly1305) against a vector sealed by an independent
// implementation (Python cryptography 50, OpenSSL HPKE), which is the same suite iOS CryptoKit uses.
package io.github.za7ef.projectm

import io.github.za7ef.projectm.crypto.Hpke
import io.github.za7ef.projectm.crypto.HpkeException
import io.github.za7ef.projectm.crypto.X25519
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

class HpkeTest {
    private val sk = ByteArray(32) { (it + 1).toByte() }
    private val vector = "qpqUe42gaCnmJZ10xIhStPJscS1YjY0Wi7nyUedmfWE9Ic2mmtxObbVCn7CN75G/hT+H+HEMoCmb2MiCExkROqfk2aKY2Q4="

    @Test fun opensExternalVector() {
        assertEquals("Project M report vector", String(Hpke.open(Base64.getDecoder().decode(vector), sk, Hpke.REPORT_INFO)))
    }

    @Test(expected = HpkeException::class) fun wrongInfoFails() {
        Hpke.open(Base64.getDecoder().decode(vector), sk, Hpke.REPLY_INFO)
    }

    @Test fun roundTrip() {
        val key = X25519.newPrivateKey()
        val msg = "رد المطوّر".toByteArray()
        assertArrayEquals(msg, Hpke.open(Hpke.seal(msg, X25519.publicKey(key), Hpke.REPLY_INFO), key, Hpke.REPLY_INFO))
    }

    @Test(expected = HpkeException::class) fun tamperFails() {
        val key = X25519.newPrivateKey()
        val c = Hpke.seal("x".toByteArray(), X25519.publicKey(key), Hpke.REPORT_INFO)
        c[c.size - 1] = (c[c.size - 1].toInt() xor 1).toByte()
        Hpke.open(c, key, Hpke.REPORT_INFO)
    }
}
