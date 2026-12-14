// Copyright © 2026 za7ef
// Known-answer tests for every primitive the app uses, from the official documents (spec/crypto_kat.json,
// generated and cross-checked against the RFC texts by spec/crypto_kat.py):
// X25519 RFC 7748, Ed25519 RFC 8032, HKDF RFC 5869, HMAC-SHA256 RFC 4231, PBKDF2-SHA256 RFC 7914,
// AES-256-GCM (NIST GCM test cases 13–16), SHA-256/512 FIPS 180-4.
package io.github.za7ef.projectm

import io.github.za7ef.projectm.crypto.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CryptoKatTest {
    private val k: JsonObject = Json.parseToJsonElement(
        javaClass.classLoader!!.getResource("crypto_kat.json")!!.readText()
    ).jsonObject

    private fun JsonElement.s(key: String) = jsonObject[key]!!.jsonPrimitive.content
    private fun JsonElement.h(key: String) = s(key).hex()
    private fun String.hex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun arr(vararg path: String): JsonArray {
        var e: JsonElement = k
        for (p in path) e = e.jsonObject[p]!!
        return e.jsonArray
    }

    @Test fun x25519Rfc7748ScalarMult() {
        for (c in arr("x25519", "scalarmult")) assertEquals(c.s("out"), X25519.scalarMult(c.h("k"), c.h("u")).toHex())
    }

    @Test fun x25519Rfc7748Iterated() {
        var kk = ByteArray(32).also { it[0] = 9 }
        var u = kk.copyOf()
        val want = arr("x25519", "iterated").associate { it.jsonObject["iterations"]!!.jsonPrimitive.int to it.s("k") }
        for (i in 1..want.keys.max()) {
            val r = X25519.scalarMult(kk, u); u = kk; kk = r
            want[i]?.let { assertEquals("after $i iterations", it, kk.toHex()) }
        }
    }

    @Test fun x25519Rfc7748DiffieHellman() {
        val d = k["x25519"]!!.jsonObject["dh"]!!
        assertEquals(d.s("alice_pub"), X25519.publicKey(d.h("alice_priv")).toHex())
        assertEquals(d.s("bob_pub"), X25519.publicKey(d.h("bob_priv")).toHex())
        assertEquals(d.s("shared"), X25519.dh(d.h("alice_priv"), d.h("bob_pub")).toHex())
        assertEquals(d.s("shared"), X25519.dh(d.h("bob_priv"), d.h("alice_pub")).toHex())
    }

    @Test fun x25519RejectsLowOrderPoints() {
        val priv = k["x25519"]!!.jsonObject["dh"]!!.h("alice_priv")
        for (u in arr("x25519", "low_order_u")) {
            assertThrows(PM1Exception::class.java) { X25519.dh(priv, u.jsonPrimitive.content.hex()) }
        }
    }

    @Test fun ed25519Rfc8032() {
        for (c in arr("ed25519", "sign")) {
            val name = c.s("name")
            assertEquals(name, c.s("pk"), Ed25519.publicKey(c.h("sk")).toHex())
            assertEquals(name, c.s("sig"), Ed25519.sign(c.h("sk"), c.h("msg")).toHex())
            assertTrue(name, Ed25519.verify(c.h("pk"), c.h("msg"), c.h("sig")))
        }
    }

    @Test fun ed25519RejectsForgeriesAndMalleability() {
        for (c in arr("ed25519", "must_reject")) assertFalse(c.s("name"), Ed25519.verify(c.h("pk"), c.h("msg"), c.h("sig")))
    }

    @Test fun hkdfRfc5869() {
        for (c in arr("hkdf_sha256")) {
            assertEquals(c.s("name"), c.s("okm"), Prim.hkdf(c.h("ikm"), c.h("salt"), c.h("info"), c.jsonObject["length"]!!.jsonPrimitive.int).toHex())
            // the extract step on its own (PRK = HMAC(salt or 0^32, IKM))
            assertEquals(c.s("name"), c.s("prk"), Prim.hmac(c.h("salt"), c.h("ikm")).toHex())
        }
    }

    @Test fun hmacSha256Rfc4231() {
        for (c in arr("hmac_sha256")) assertEquals(c.s("name"), c.s("mac"), Prim.hmac(c.h("key"), c.h("data")).toHex())
    }

    @Test fun pbkdf2Sha256Rfc7914() {
        for (c in arr("pbkdf2_sha256")) {
            val o = c.jsonObject
            val dk = Prim.pbkdf2(c.s("password").toByteArray(), c.h("salt"), o["iterations"]!!.jsonPrimitive.int, o["length"]!!.jsonPrimitive.int)
            assertEquals(c.s("dk"), dk.toHex())
            // the vault path (NFC + UTF-8) gives the same bytes for ASCII passwords; 32-byte prefix of the same PRF output
            assertEquals(c.s("dk").substring(0, 64), PM1Vault.derive(c.s("password"), c.h("salt"), o["iterations"]!!.jsonPrimitive.int).master.toHex())
        }
    }

    @Test fun aes256GcmNist() {
        for (c in arr("aes256gcm")) {
            val name = c.s("name")
            val out = Prim.gcmSeal(c.h("key"), c.h("iv"), c.h("pt"), c.h("aad"))
            assertEquals(name, c.s("ct") + c.s("tag"), out.toHex())
            assertEquals(name, c.s("pt"), Prim.gcmOpen(c.h("key"), c.h("iv"), out, c.h("aad")).toHex())
            val bad = out.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
            assertThrows(name, PM1Exception::class.java) { Prim.gcmOpen(c.h("key"), c.h("iv"), bad, c.h("aad")) }
            val badAad = c.h("aad") + byteArrayOf(0)
            assertThrows(name, PM1Exception::class.java) { Prim.gcmOpen(c.h("key"), c.h("iv"), out, badAad) }
        }
    }

    @Test fun shaFips180() {
        val s = k["sha"]!!
        assertEquals(s.s("sha256"), Prim.sha256(s.h("msg")).toHex())
        assertEquals(s.s("sha512"), Prim.sha512(s.h("msg")).toHex())
    }
}
