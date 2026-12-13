// Copyright © 2026 za7ef
package io.github.za7ef.projectm

import io.github.za7ef.projectm.data.StatusCodec
import io.github.za7ef.projectm.data.StatusItem
import io.github.za7ef.projectm.data.StatusKind
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** "S1" | u32 BE json length | JSON | media, same layout as iOS StatusCodec. */
class StatusCodecTest {
    @Test fun textRoundTrip() {
        val b = StatusCodec.pack(StatusKind.text, "هلا", 2, null, null)
        assertEquals('S'.code.toByte(), b[0]); assertEquals('1'.code.toByte(), b[1])
        val n = ((b[2].toInt() and 0xFF) shl 24) or ((b[3].toInt() and 0xFF) shl 16) or ((b[4].toInt() and 0xFF) shl 8) or (b[5].toInt() and 0xFF)
        assertEquals(b.size - 6, n)
        val j = Json.parseToJsonElement(String(b, 6, n)).jsonObject
        assertEquals("text", j["kind"]!!.jsonPrimitive.content); assertEquals(1, j["v"]!!.jsonPrimitive.int)
        assertEquals(3, j["bg"]!!.jsonArray.size)
        val u = StatusCodec.unpack(b)!!
        assertEquals(StatusKind.text, u.kind); assertEquals("هلا", u.text); assertEquals(2, u.bg); assertNull(u.media)
    }

    @Test fun mediaAndRejects() {
        val media = ByteArray(1000) { it.toByte() }
        val u = StatusCodec.unpack(StatusCodec.pack(StatusKind.video, "x", null, 12.5, media))!!
        assertArrayEquals(media, u.media); assertEquals(12.5, u.duration!!, 0.0)
        assertNull(StatusCodec.unpack(StatusCodec.pack(StatusKind.image, null, null, null, null)))   // media missing
        assertNull(StatusCodec.unpack(StatusCodec.pack(StatusKind.text, "", null, null, null)))      // empty text
        assertNull(StatusCodec.unpack("XX".toByteArray()))
    }

    @Test fun iosColourMapsToNearestPreset() {
        assertEquals(4, StatusItem.nearestBg(listOf(0.12, 0.13, 0.16)))
        assertEquals(StatusItem.BACKGROUNDS.size, 6)
    }
}
