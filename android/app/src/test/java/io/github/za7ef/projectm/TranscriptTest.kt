// Copyright © 2026 za7ef
// Cross-implementation PM1 transcripts (spec/pm1_transcripts.py, same file as the iOS tests):
// identical X3DH secret, identical ratchet state after every event (root/chain keys, DH keys, counters, skipped keys),
// byte-identical wires, out-of-order delivery, skipped keys across DH ratchet steps, tamper/replay/skip-limit rejection.
//
// Interop with iOS in CI:
//  - always writes build/interop/android_transcripts.json: the same scripts with fresh random keys,
//    replayed by spec/pm1_transcripts.py --verify and by the iOS tests (PM_INTEROP bundle).
//  - if PM_INTEROP_IN points to transcripts exported by iOS, replays them here.
package io.github.za7ef.projectm

import io.github.za7ef.projectm.crypto.*
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import java.io.File

class TranscriptTest {
    private val fixed: List<JsonObject> = Json.parseToJsonElement(
        javaClass.classLoader!!.getResource("pm1_transcripts.json")!!.readText()
    ).jsonObject["transcripts"]!!.jsonArray.map { it.jsonObject }

    @After fun resetKeySource() { PM1Session.keySource = { X25519.newPrivateKey() } }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.b(k: String) = Prim.unb64(s(k))
    private fun JsonObject.o(k: String) = this[k]!!.jsonObject
    private fun JsonObject.i(k: String) = this[k]!!.jsonPrimitive.int

    /** Both parties of one PM1 conversation, keys from `keys`, ratchet keys from `keysource` (in order). */
    class Runner(val keys: JsonObject, keysource: List<ByteArray>) {
        private val ks = keysource.toMutableList()
        var used = 0
        val alice: PM1Identity
        val bob: PM1Identity
        private val spkPriv: ByteArray
        private val opkPriv: ByteArray?
        val a: PM1Session
        var b: PM1Session? = null
        val wires = mutableMapOf<String, Triple<ByteArray, String, Int>>()
        val generated = mutableListOf<ByteArray>()   // keys handed out (for export)
        var randomKeys = false

        init {
            PM1Session.keySource = {
                if (randomKeys && used >= ks.size) ks += X25519.newPrivateKey()
                if (used >= ks.size) throw AssertionError("keysource exhausted")
                ks[used++].also { if (used > generated.size) generated += it }
            }
            val ak = keys["alice"]!!.jsonObject; val bk = keys["bob"]!!.jsonObject
            fun JsonObject.b(k: String) = Prim.unb64(this[k]!!.jsonPrimitive.content)
            alice = PM1Identity(ak.b("ik_dh_priv"), ak.b("ik_sig_priv"))
            bob = PM1Identity(bk.b("ik_dh_priv"), bk.b("ik_sig_priv"))
            spkPriv = bk.b("spk_priv")
            opkPriv = if (bk["opk_priv"] != null) bk.b("opk_priv") else null
            val spkPub = X25519.publicKey(spkPriv)
            a = PM1Session.initiate(
                alice, ak.b("ek_priv"), ak.b("first_ratchet_priv"), bob.blob(), bk["spk_id"]!!.jsonPrimitive.long, spkPub,
                bob.signPreKey(spkPub), bk["opk_id"]?.jsonPrimitive?.long, opkPriv?.let { X25519.publicKey(it) })
        }

        fun encrypt(who: String, text: String): PM1Session.Encrypted =
            (if (who == "A") a else b ?: throw AssertionError("B has no session yet")).encrypt(text.toByteArray())

        /** Transactional like the app: on failure the session and the key source are unchanged. */
        fun decrypt(to: String, wire: ByteArray, type: Int): ByteArray {
            var body = wire
            if (type == 3) {
                assertEquals("PreKey messages go to the responder", "B", to)
                val (info, rest) = PM1Session.parsePreKey(wire)
                if (b == null) b = PM1Session.respond(bob, spkPriv, if (info.opkId != null) opkPriv else null, info)
                body = rest
            }
            val s = if (to == "A") a else b!!
            val mark = used
            try { return s.decrypt(body) } catch (e: Exception) { used = mark; throw e }
        }

        fun state(): JsonObject = buildJsonObject { put("A", snap(a)); put("B", b?.let { snap(it) } ?: JsonNull) }

        companion object {
            fun snap(s: PM1Session): JsonObject = buildJsonObject {
                fun opt(x: ByteArray?) = x?.let { JsonPrimitive(Prim.b64(it)) } ?: JsonNull
                put("rk", Prim.b64(s.rk)); put("cks", opt(s.cks)); put("ckr", opt(s.ckr))
                put("dhs_pub", Prim.b64(X25519.publicKey(s.dhsPriv))); put("dhr", opt(s.dhr))
                put("ns", s.ns); put("nr", s.nr); put("pn", s.pn)
                put("skipped", JsonArray(s.skipped.keys.sorted().map { JsonPrimitive(it) }))
            }
        }
    }

    /** Replays a transcript; every wire and every state snapshot must match. Returns the number of events. */
    private fun replay(t: JsonObject): Int {
        val name = t.s("name")
        val r = Runner(t.o("keys"), t["keysource"]!!.jsonArray.map { Prim.unb64(it.jsonPrimitive.content) })
        for ((n, e) in t["events"]!!.jsonArray.map { it.jsonObject }.withIndex()) {
            val where = "$name event $n (${e.s("op")})"
            when (e.s("op")) {
                "send" -> {
                    val out = r.encrypt(e.s("from"), e.s("plaintext"))
                    assertEquals(where, e.i("type"), out.type)
                    assertEquals(where, e.s("wire"), Prim.b64(out.wire))
                    r.wires[e.s("id")] = Triple(out.wire, e.s("plaintext"), out.type)
                }
                "send_bulk" -> {
                    val outs = (0 until e.i("count")).map { r.encrypt(e.s("from"), "bulk $it") }
                    assertEquals(where, e.s("first_wire"), Prim.b64(outs.first().wire))
                    assertEquals(where, e.s("last_wire"), Prim.b64(outs.last().wire))
                    r.wires[e.s("first_id")] = Triple(outs.first().wire, "bulk 0", outs.first().type)
                    r.wires[e.s("last_id")] = Triple(outs.last().wire, "bulk ${outs.size - 1}", outs.last().type)
                }
                "recv" -> {
                    val (w, text, type) = r.wires[e.s("id")]!!
                    assertEquals(where, e.i("type"), type)
                    assertEquals(where, e.s("plaintext"), String(r.decrypt(e.s("to"), w, type)))
                    assertEquals(where, text, e.s("plaintext"))
                }
                "recv_fail" -> {
                    val w = if (e["wire"] != null) e.b("wire") else r.wires[e.s("id")]!!.first
                    val before = r.state()
                    assertThrows(where, PM1Exception::class.java) { r.decrypt(e.s("to"), w, e.i("type")) }
                    assertEquals("$where: failed decrypt changed the session", before, r.state())
                }
                else -> fail("unknown op in $where")
            }
            e["state"]?.let { assertEquals("$where: ratchet state", it, r.state()) }
        }
        return t["events"]!!.jsonArray.size
    }

    @Test fun fixedTranscriptsMatchReference() {
        for (t in fixed) {
            val r = Runner(t.o("keys"), emptyList())
            assertEquals(t.s("name") + " identities", t.o("keys").o("bob").s("identity"), Prim.b64(r.bob.blob()))
            assertEquals(t.s("name") + " AD", t.s("ad"), Prim.b64(r.a.ad))
            assertTrue(replay(t) > 0)
        }
    }

    @Test fun x3dhSharedSecretMatchesReference() {
        for (t in fixed) {
            val bk = t.o("keys").o("bob"); val ak = t.o("keys").o("alice")
            val bob = PM1Identity(bk.b("ik_dh_priv"), bk.b("ik_sig_priv"))
            val alice = PM1Identity(ak.b("ik_dh_priv"), ak.b("ik_sig_priv"))
            val ek = ak.b("ek_priv"); val spk = bk.b("spk_priv")
            val opk = if (bk["opk_priv"] != null) bk.b("opk_priv") else null
            var dh = X25519.dh(alice.dhPriv, X25519.publicKey(spk)) + X25519.dh(ek, X25519.publicKey(bob.dhPriv)) +
                X25519.dh(ek, X25519.publicKey(spk))
            if (opk != null) dh += X25519.dh(ek, X25519.publicKey(opk))
            val sk = Prim.hkdf(ByteArray(32) { 0xFF.toByte() } + dh, PM1.ZEROS32, PM1.INFO_X3DH, 32)
            assertEquals(t.s("name"), t.s("x3dh_sk"), Prim.b64(sk))
        }
    }

    /** Runs the same scripts with fresh random keys and writes them for the reference and iOS to replay. */
    @Test fun exportRandomTranscriptsForInterop() {
        val out = JsonArray(fixed.map { t -> record(t, randomKeys(t.o("keys").o("bob")["opk_priv"] != null)) })
        for (t in out) assertTrue(replay(t.jsonObject) > 0)   // self-consistency before export
        val f = File(System.getenv("PM_INTEROP_OUT") ?: "build/interop/android_transcripts.json")
        f.parentFile?.mkdirs()
        f.writeText(buildJsonObject { put("protocol", "PM1"); put("producer", "android"); put("transcripts", out) }.toString())
        println("PM1 interop transcripts written: ${f.absolutePath}")
    }

    @Test fun replayTranscriptsFromIos() {
        val path = System.getenv("PM_INTEROP_IN")
        Assume.assumeTrue("PM_INTEROP_IN not set (only in the CI interop job)", path != null && File(path).exists())
        val ts = Json.parseToJsonElement(File(path!!).readText()).jsonObject["transcripts"]!!.jsonArray
        assertEquals(fixed.size, ts.size)
        for (t in ts) println("iOS transcript ${t.jsonObject.s("name")}: ${replay(t.jsonObject)} events OK")
    }

    private fun randomKeys(withOpk: Boolean): JsonObject {
        val alice = PM1Identity.generate(); val bob = PM1Identity.generate()
        val spk = X25519.newPrivateKey(); val opk = X25519.newPrivateKey()
        return buildJsonObject {
            put("alice", buildJsonObject {
                put("ik_dh_priv", Prim.b64(alice.dhPriv)); put("ik_sig_priv", Prim.b64(alice.sigPriv)); put("identity", Prim.b64(alice.blob()))
                put("ek_priv", Prim.b64(X25519.newPrivateKey())); put("first_ratchet_priv", Prim.b64(X25519.newPrivateKey()))
            })
            put("bob", buildJsonObject {
                put("ik_dh_priv", Prim.b64(bob.dhPriv)); put("ik_sig_priv", Prim.b64(bob.sigPriv)); put("identity", Prim.b64(bob.blob()))
                put("spk_id", 5); put("spk_priv", Prim.b64(spk)); put("spk_pub", Prim.b64(X25519.publicKey(spk)))
                put("spk_sig", Prim.b64(bob.signPreKey(X25519.publicKey(spk))))
                if (withOpk) { put("opk_id", 9); put("opk_priv", Prim.b64(opk)); put("opk_pub", Prim.b64(X25519.publicKey(opk))) }
            })
        }
    }

    /** Re-runs the op sequence of a fixed transcript with other keys and records what this implementation produces. */
    private fun record(template: JsonObject, keys: JsonObject): JsonObject {
        val r = Runner(keys, emptyList()).also { it.randomKeys = true }
        val events = mutableListOf<JsonObject>()
        for (e in template["events"]!!.jsonArray.map { it.jsonObject }) {
            val ev = buildJsonObject {
                put("op", e.s("op"))
                when (e.s("op")) {
                    "send" -> {
                        val o = r.encrypt(e.s("from"), e.s("plaintext"))
                        r.wires[e.s("id")] = Triple(o.wire, e.s("plaintext"), o.type)
                        put("from", e.s("from")); put("id", e.s("id")); put("plaintext", e.s("plaintext")); put("type", o.type); put("wire", Prim.b64(o.wire))
                    }
                    "send_bulk" -> {
                        val outs = (0 until e.i("count")).map { r.encrypt(e.s("from"), "bulk $it") }
                        r.wires[e.s("first_id")] = Triple(outs.first().wire, "bulk 0", outs.first().type)
                        r.wires[e.s("last_id")] = Triple(outs.last().wire, "bulk ${outs.size - 1}", outs.last().type)
                        put("from", e.s("from")); put("count", outs.size); put("plaintext_format", "bulk {i}")
                        put("first_id", e.s("first_id")); put("first_wire", Prim.b64(outs.first().wire))
                        put("last_id", e.s("last_id")); put("last_wire", Prim.b64(outs.last().wire))
                    }
                    "recv" -> {
                        val (w, text, type) = r.wires[e.s("id")]!!
                        assertEquals(text, String(r.decrypt(e.s("to"), w, type)))
                        put("to", e.s("to")); put("id", e.s("id")); put("type", type); put("plaintext", text)
                    }
                    "recv_fail" -> {
                        var (w, _, type) = r.wires[e.s("id")]!!
                        if (e.s("reason") == "tamper_tag") w = w.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
                        assertThrows(PM1Exception::class.java) { r.decrypt(e.s("to"), w, type) }
                        put("to", e.s("to")); put("id", e.s("id")); put("type", type); put("reason", e.s("reason"))
                        if (e.s("reason") == "tamper_tag") put("wire", Prim.b64(w))
                    }
                }
                put("state", r.state())
            }
            events += ev
        }
        val sk = run {
            val ak = keys.o("alice"); val bk = keys.o("bob")
            val spk = bk.b("spk_priv"); val ek = ak.b("ek_priv")
            var dh = X25519.dh(ak.b("ik_dh_priv"), X25519.publicKey(spk)) + X25519.dh(ek, X25519.publicKey(bk.b("ik_dh_priv"))) +
                X25519.dh(ek, X25519.publicKey(spk))
            if (bk["opk_priv"] != null) dh += X25519.dh(ek, X25519.publicKey(bk.b("opk_priv")))
            Prim.hkdf(ByteArray(32) { 0xFF.toByte() } + dh, PM1.ZEROS32, PM1.INFO_X3DH, 32)
        }
        return buildJsonObject {
            put("name", template.s("name")); put("keys", keys)
            put("keysource", JsonArray(r.generated.map { JsonPrimitive(Prim.b64(it)) }))
            put("x3dh_sk", Prim.b64(sk)); put("ad", Prim.b64(r.a.ad)); put("events", JsonArray(events))
        }
    }
}
