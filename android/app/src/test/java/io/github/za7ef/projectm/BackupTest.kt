// Copyright © 2026 za7ef
package io.github.za7ef.projectm

import io.github.za7ef.projectm.crypto.*
import io.github.za7ef.projectm.data.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BackupTest {
    @Test fun swiftShapes() {
        // Swift JSONEncoder: [UInt32: Data] -> alternating array, Date -> seconds since 2001
        val m = SwiftJson.u32DataMap(Json.parseToJsonElement("[7,\"AQI=\",9,\"Aw==\"]"))
        assertArrayEquals(byteArrayOf(1, 2), m[7L]); assertArrayEquals(byteArrayOf(3), m[9L])
        assertEquals(m.keys, SwiftJson.u32DataMap(SwiftJson.u32DataMap(m)).keys)
        assertEquals(978_307_200_000L, SwiftJson.date(JsonPrimitive(0.0)))
        assertEquals(0.0, SwiftJson.date(978_307_200_000L).double, 0.0)
    }

    @Test fun roundTripKeepsUnknownFields() {
        val key = Prim.random(32)
        val msg = ChatMessage.from(Json.parseToJsonElement(
            "{\"id\":\"A\",\"text\":\"هلا\",\"outgoing\":true,\"date\":700000000.5,\"status\":\"read\",\"attachment\":{\"kind\":\"image\"},\"readBy\":[\"x\"]}").jsonObject)!!
        val id = PM1Identity.generate()
        val p = BackupPayload(mapOf("bob" to Conversation("bob", listOf(msg), 2)), emptyMap(), mapOf("bob" to id.blob()),
            mapOf(5L to Prim.random(32)), emptyMap(), Prim.random(32), emptyMap(), Profile("سارة", "متاح"),
            buildJsonObject { put("groups", buildJsonObject { put("g1", 1) }); put("settings", buildJsonObject { put("x", true) }) })
        val sealed = BackupCodec.seal(p, key, "me")
        val back = BackupCodec.open(sealed, key, "me")
        val m2 = back.chats["bob"]!!.messages[0]
        assertEquals("هلا", m2.text); assertEquals(ChatStatus.read, m2.status); assertTrue(m2.hasAttachment)
        assertEquals(msg.date, m2.date)
        assertNotNull(m2.extra["readBy"])
        assertNotNull(back.extra["groups"]); assertNotNull(back.extra["settings"])
        assertEquals("سارة", back.myProfile!!.name)
        val (u, s2) = BackupCodec.unwrapFile(BackupCodec.wrapFile(sealed, "me"))!!
        assertEquals("me", u); assertArrayEquals(sealed, s2)
        try { BackupCodec.open(sealed, key, "other"); fail() } catch (e: Exception) {}
    }

    @Test fun sessionJson() {
        val s = PM1Session(Prim.random(32), null, Prim.random(32), Prim.random(32), null, 3, 4, 5,
            mutableMapOf("k|1" to Prim.random(32)), Prim.random(64), null, Prim.random(64), Prim.random(32))
        val b = SwiftJson.session(SwiftJson.session(s))!!
        assertArrayEquals(s.rk, b.rk); assertNull(b.dhr); assertEquals(4L, b.nr); assertArrayEquals(s.initEK, b.initEK)
        assertEquals(1, b.skipped.size)
    }
}
