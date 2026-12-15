// Copyright © 2026 za7ef
// PM1 must match spec/pm1_vectors.json byte for byte (same file the iOS tests use).
package io.github.za7ef.projectm

import io.github.za7ef.projectm.crypto.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class VectorsTest {
    private val v: JsonObject = Json.parseToJsonElement(
        javaClass.classLoader!!.getResource("pm1_vectors.json")!!.readText()
    ).jsonObject

    private fun JsonObject.b(k: String) = Prim.unb64(this[k]!!.jsonPrimitive.content)
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.o(k: String) = this[k]!!.jsonObject
    private fun JsonObject.l(k: String) = this[k]!!.jsonPrimitive.long

    @Test fun hkdfRfc5869() {
        val out = Prim.hkdf(ByteArray(22) { 0x0b }, ByteArray(13) { it.toByte() }, ByteArray(10) { (0xf0 + it).toByte() }, 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", out.toHex())
        assertArrayEquals(v.b("hkdf_check"), out)
    }

    @Test fun x25519Rfc7748() {
        val k = "a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4".hex()
        val u = "e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c".hex()
        assertEquals("c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552", X25519.scalarMult(k, u).toHex())
    }

    @Test fun ed25519Rfc8032Test1() {
        val sk = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60".hex()
        assertEquals("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", Ed25519.publicKey(sk).toHex())
        val sig = Ed25519.sign(sk, ByteArray(0))
        assertEquals("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b", sig.toHex())
        assertTrue(Ed25519.verify(Ed25519.publicKey(sk), ByteArray(0), sig))
        assertFalse(Ed25519.verify(Ed25519.publicKey(sk), byteArrayOf(1), sig))
    }

    @Test fun identitiesAndX3dhAndRatchet() {
        val a = v.o("alice"); val b = v.o("bob")
        val alice = PM1Identity(a.b("ik_dh_priv"), a.b("ik_sig_priv"))
        val bob = PM1Identity(b.b("ik_dh_priv"), b.b("ik_sig_priv"))
        assertArrayEquals(a.b("identity"), alice.blob())
        assertArrayEquals(b.b("identity"), bob.blob())
        assertArrayEquals(b.b("spk_sig"), bob.signPreKey(b.b("spk_pub")))   // Ed25519 is deterministic
        PM1Identity.verifyPreKey(bob.blob(), b.b("spk_pub"), b.b("spk_sig"))

        val ratchetKeys = ArrayDeque(v["ratchet_privs_in_order"]!!.jsonArray.map { Prim.unb64(it.jsonPrimitive.content) })
        PM1Session.keySource = { ratchetKeys.removeFirst() }
        val sA = PM1Session.initiate(alice, a.b("ek_priv"), a.b("first_ratchet_priv"), bob.blob(), b.l("spk_id"), b.b("spk_pub"),
            b.b("spk_sig"), b.l("opk_id"), b.b("opk_pub"))
        assertArrayEquals(v.b("ad"), sA.ad)
        var sB: PM1Session? = null
        for (m in v["messages"]!!.jsonArray.map { it.jsonObject }) {
            val pt = m.s("plaintext").toByteArray()
            val wire = m.b("wire")
            if (m.s("from") == "A") {
                val e = sA.encrypt(pt)
                assertEquals(m["type"]!!.jsonPrimitive.int, e.type)
                assertArrayEquals(wire, e.wire)
                val body = if (e.type == 3) {
                    val (info, rest) = PM1Session.parsePreKey(e.wire)
                    if (sB == null) sB = PM1Session.respond(bob, b.b("spk_priv"), b.b("opk_priv"), info)
                    rest
                } else e.wire
                assertArrayEquals(pt, sB!!.decrypt(body))
            } else {
                val e = sB!!.encrypt(pt)
                assertArrayEquals(wire, e.wire)
                assertArrayEquals(pt, sA.decrypt(e.wire))
            }
        }
        PM1Session.keySource = { X25519.newPrivateKey() }
    }

    @Test fun safetyNumber() {
        val a = v.o("alice"); val b = v.o("bob")
        assertEquals(v.s("safety_number"), PM1Safety.number(a.b("identity"), "alice", b.b("identity"), "bob"))
    }

    @Test fun vault() {
        val x = v.o("vault")
        val k = PM1Vault.derive(x.s("password"), x.b("salt"), x["iterations"]!!.jsonPrimitive.int)
        assertArrayEquals(x.b("master"), k.master)
        assertArrayEquals(x.b("auth_key"), k.auth)
        assertArrayEquals(x.b("vault_key"), k.vault)
        val blob = PM1Vault.seal(x.b("id_plain"), k.vault, "IdBlob", x.s("username"), x.b("id_nonce"))
        assertArrayEquals(x.b("id_blob"), blob)
        val id = PM1Vault.openIdentity(blob, k.vault, x.s("username"))
        assertArrayEquals(x.b("id_plain"), id.dhPriv + id.sigPriv)
        assertThrows(PM1Exception::class.java) { PM1Vault.openIdentity(blob, k.vault, "mallory") }
    }

    @Test fun call() {
        val c = v.o("call")
        val secret = c.b("secret"); val cid = c.b("call_id")
        assertArrayEquals(c.b("key0"), CallSeal.key(secret, cid, 0))
        assertArrayEquals(c.b("key1"), CallSeal.key(secret, cid, 1))
        val pkt = CallSeal.seal(CallSeal.key(secret, cid, 0), 0, c.l("seq"), c.b("header"), c["kind"]!!.jsonPrimitive.int, c.b("data"))
        assertArrayEquals(c.b("packet"), pkt)
        val o = CallSeal.open({ CallSeal.key(secret, cid, it) }, pkt)
        assertArrayEquals(c.b("data"), o.data)
    }

    @Test fun attachmentProfileGroup() {
        val at = v.o("attachment")
        // older single-piece blobs still open
        assertArrayEquals(at.b("plain"), AttachmentSeal.open(at.b("key"), at.b("blob"), at.s("sha256")))
        // chunked format: byte-exact with the reference, opens in memory and streamed, and rejects a cut-off blob
        val a2 = v.o("attachment2")
        for (c in a2["cases"]!!.jsonArray) {
            val co = c.jsonObject
            val plain = java.util.Base64.getDecoder().decode(co["plain"]!!.jsonPrimitive.content)
            val want = java.util.Base64.getDecoder().decode(co["blob"]!!.jsonPrimitive.content)
            val sha = co["sha256"]!!.jsonPrimitive.content
            val blob2 = AttachmentSeal.seal(a2.b("key"), plain, a2.b("base"), a2["chunk"]!!.jsonPrimitive.int)
            assertArrayEquals(want, blob2)
            assertArrayEquals(plain, AttachmentSeal.open(a2.b("key"), blob2, sha))
            val src = java.io.File.createTempFile("pma2", ".bin").apply { writeBytes(blob2) }
            val dst = java.io.File.createTempFile("pma2", ".out")
            AttachmentSeal.openFile(a2.b("key"), src, sha, dst)
            assertArrayEquals(plain, dst.readBytes())
            if (blob2.size > 16 + 1040) {
                val cut = blob2.copyOf(16 + 1040)
                assertThrows(Exception::class.java) { AttachmentSeal.open(a2.b("key"), cut, Prim.sha256(cut).toHex()) }
            }
            src.delete(); dst.delete()
        }
        val big = Prim.random(200_000); val k = Prim.random(32)
        val sb = AttachmentSeal.seal(k, big)
        assertArrayEquals(big, AttachmentSeal.open(k, sb, Prim.sha256(sb).toHex()))

        val p = v.o("profile")
        assertArrayEquals(p.b("blob"), ProfileSeal.seal(p.b("key"), p.s("username"), p.b("plain"), p.b("nonce")))

        val g = v.o("group")
        assertArrayEquals(g.b("sig_pub"), Ed25519.publicKey(g.b("sig_priv")))
        var ck = g.b("chain0")
        repeat(g["iteration"]!!.jsonPrimitive.int) { ck = GroupSeal.step(ck).second }
        val wire = GroupSeal.seal(g.b("gid"), g.l("key_id"), ck, g.l("iteration"), g.b("plain"), g.b("sig_priv"))
        assertArrayEquals(g.b("wire"), wire)
        assertArrayEquals(g.b("plain"), GroupSeal.open(wire, ck, g.b("sig_pub")))
        val gidHex = g.b("gid").toHex()
        assertArrayEquals(g.b("state_blob"), GroupSeal.stateSeal(g.b("state_key"), gidHex, g.b("state_plain"), g.b("state_nonce")))
    }

    @Test fun randomConversationOutOfOrder() {
        val alice = PM1Identity.generate(); val bob = PM1Identity.generate()
        val spk = X25519.newPrivateKey(); val spkPub = X25519.publicKey(spk)
        val a = PM1Session.initiate(alice, bundleIdentity = bob.blob(), spkId = 1, spkPub = spkPub,
            spkSig = bob.signPreKey(spkPub), opkId = null, opkPub = null)
        val m = (0 until 5).map { a.encrypt("m$it".toByteArray()) }
        val (info, _) = PM1Session.parsePreKey(m[0].wire)
        val b = PM1Session.respond(bob, spk, null, info)
        for (i in listOf(0, 3, 1, 4, 2)) {
            val body = PM1Session.parsePreKey(m[i].wire).second
            assertEquals("m$i", String(b.decrypt(body)))
        }
        val r = b.encrypt("reply".toByteArray())
        assertEquals(2, r.type)
        assertEquals("reply", String(a.decrypt(r.wire)))
        val x = a.encrypt("x".toByteArray()).wire
        x[x.size - 1] = (x[x.size - 1].toInt() xor 1).toByte()
        assertThrows(PM1Exception::class.java) { b.decrypt(x) }
    }

    /** 2.4 Sender Keys: same wire and sealed group state as the iPhone (spec/pm1_vectors.json "group"). */
    @Test fun groupSenderKeyAndState() {
        val g = v.o("group")
        val gid = g.b("gid"); val sigPriv = g.b("sig_priv")
        assertArrayEquals(g.b("sig_pub"), Ed25519.publicKey(sigPriv))
        var ck = g.b("chain0")
        repeat(3) { ck = GroupCrypto.step(ck).second }
        val mine = SenderKey(g.l("key_id"), ck, g.l("iteration"), g.b("sig_pub"), sigPriv)
        assertArrayEquals(g.b("wire"), GroupCrypto.seal(g.b("plain"), gid, mine))
        assertEquals(4L, mine.iteration)
        // the receiver holds the key from iteration 0 and skips forward to message #3
        val theirs = SenderKey(g.l("key_id"), g.b("chain0"), 0, g.b("sig_pub"))
        assertArrayEquals(g.b("plain"), GroupCrypto.open(g.b("wire"), theirs))
        assertEquals(4L, theirs.iteration)
        assertEquals(3, theirs.skipped?.size)
        // replay is refused
        assertThrows(PM1Exception::class.java) { GroupCrypto.open(g.b("wire"), theirs) }
        // a flipped byte fails the signature
        val bad = g.b("wire").also { it[30] = (it[30].toInt() xor 1).toByte() }
        assertThrows(PM1Exception::class.java) { GroupCrypto.open(bad, SenderKey(g.l("key_id"), g.b("chain0"), 0, g.b("sig_pub"))) }
        val blob = GroupCrypto.sealState(g.b("state_plain"), g.b("state_key"), gid.toHex(), g.b("state_nonce"))
        assertArrayEquals(g.b("state_blob"), blob)
        assertArrayEquals(g.b("state_plain"), GroupCrypto.openState(blob, g.b("state_key"), gid.toHex()))
    }

    /** Phase 2 call media packet: same keys and sealed relay packet as the iPhone ("call" vectors). */
    @Test fun callPacket() {
        val c = v.o("call")
        val secret = c.b("secret"); val id = c.b("call_id"); val header = c.b("header")
        assertArrayEquals(c.b("key0"), CallCrypto.key(secret, id, 0))
        assertArrayEquals(c.b("key1"), CallCrypto.key(secret, id, 1))
        val side = header[17].toInt()
        val pkt = CallCrypto.seal(CallCrypto.key(secret, id, side), side, c.l("seq"), header, c.l("kind").toInt(), c.b("data"))
        assertArrayEquals(c.b("packet"), pkt)
        val o = CallCrypto.open(CallCrypto.key(secret, id, side), pkt)
        assertEquals(c.l("seq"), o.seq); assertArrayEquals(c.b("data"), o.data)
    }

    private fun String.hex() = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
