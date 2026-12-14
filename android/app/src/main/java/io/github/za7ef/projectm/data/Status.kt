// Copyright © 2026 za7ef
// 2.5 «التحديثات»: 24-hour statuses (iOS StatusModels.swift). Each status is sealed with its own random key (same
// AES-GCM format as attachments); the key goes to each viewer inside PM1. The server keeps ciphertext and audience only.
// Stored on this phone only (statuses.json), like iOS: never in the backup.
package io.github.za7ef.projectm.data

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import io.github.za7ef.projectm.data.SwiftJson.bool
import io.github.za7ef.projectm.data.SwiftJson.str
import kotlinx.serialization.json.*

enum class StatusKind { text, image, video }

data class StatusItem(
    val id: String,                  // server id (32 hex)
    val owner: String,
    val created: Long,               // epoch ms
    val expires: Long,
    val key: ByteArray,
    val sha256: String,
    // filled after download (or at once for our own)
    val kind: StatusKind? = null,
    val text: String? = null,
    val bg: Int? = null,             // index into BACKGROUNDS
    val mediaFile: String? = null,   // MediaFiles name
    val duration: Double? = null,
    val failed: Boolean? = null,
    val seen: Boolean? = null,       // viewer side
    val audience: List<String>? = null,          // owner side
    val viewers: Map<String, Long>? = null,      // who opened it (only if their read receipts are on)
) {
    val ready get() = kind != null
    val expired get() = expires <= System.currentTimeMillis()

    override fun equals(other: Any?) = other is StatusItem && id == other.id && kind == other.kind && mediaFile == other.mediaFile &&
        failed == other.failed && seen == other.seen && viewers == other.viewers && audience == other.audience
    override fun hashCode() = id.hashCode()

    fun toJson() = buildJsonObject {
        put("id", id); put("owner", owner); put("created", created); put("expires", expires)
        put("key", SwiftJson.data(key)); put("sha256", sha256)
        kind?.let { put("kind", it.name) }; text?.let { put("text", it) }; bg?.let { put("bg", it) }
        mediaFile?.let { put("mediaFile", it) }; duration?.let { put("duration", it) }; failed?.let { put("failed", it) }
        seen?.let { put("seen", it) }
        audience?.let { a -> put("audience", JsonArray(a.map { JsonPrimitive(it) })) }
        viewers?.let { v -> put("viewers", JsonObject(v.mapValues { JsonPrimitive(it.value) })) }
    }

    companion object {
        const val MAX_TEXT = 700
        const val MAX_VIDEO_SECONDS = 30.0
        const val MAX_BYTES = 16 * 1024 * 1024 - 64
        /** iOS StatusItem.backgrounds (r, g, b in 0…1) */
        val BACKGROUNDS = listOf(
            Triple(0.36, 0.25, 0.85), Triple(0.05, 0.45, 0.85), Triple(0.95, 0.40, 0.35),
            Triple(0.15, 0.60, 0.45), Triple(0.12, 0.13, 0.16), Triple(0.95, 0.62, 0.20))

        fun from(o: JsonObject): StatusItem? = runCatching {
            StatusItem(o.str("id")!!, o.str("owner")!!, o["created"]!!.jsonPrimitive.long, o["expires"]!!.jsonPrimitive.long,
                SwiftJson.data(o["key"])!!, o.str("sha256")!!,
                o.str("kind")?.let { k -> StatusKind.entries.firstOrNull { it.name == k } }, o.str("text"),
                (o["bg"] as? JsonPrimitive)?.intOrNull, o.str("mediaFile"), (o["duration"] as? JsonPrimitive)?.doubleOrNull,
                o.bool("failed"), o.bool("seen"),
                (o["audience"] as? JsonArray)?.map { it.jsonPrimitive.content },
                (o["viewers"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.long })
        }.getOrNull()

        fun listFrom(e: JsonElement?) = (e as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::from) } ?: emptyList()
        fun listTo(l: List<StatusItem>) = JsonArray(l.map { it.toJson() })

        /** Nearest preset for a received [r, g, b] (we only draw the six iOS backgrounds). */
        fun nearestBg(c: List<Double>): Int = BACKGROUNDS.indices.minBy { i ->
            val (r, g, b) = BACKGROUNDS[i]; (r - c[0]) * (r - c[0]) + (g - c[1]) * (g - c[1]) + (b - c[2]) * (b - c[2])
        }

        fun label(s: StatusItem): String = when (s.kind) {
            StatusKind.image -> "📷 " + (s.text?.take(60) ?: L.s(R.string.s0742))
            StatusKind.video -> "🎥 " + (s.text?.take(60) ?: L.s(R.string.s0786))
            else -> (s.text ?: "").take(80)
        }
    }
}

/** Plaintext before sealing: "S1" | u32 BE json length | JSON {kind, text?, bg?, dur?, v} | media bytes. */
object StatusCodec {
    class Unpacked(val kind: StatusKind, val text: String?, val bg: Int?, val duration: Double?, val media: ByteArray?)

    fun pack(kind: StatusKind, text: String?, bg: Int?, duration: Double?, media: ByteArray?): ByteArray {
        val j = buildJsonObject {
            put("kind", kind.name)
            if (!text.isNullOrEmpty()) put("text", text.take(StatusItem.MAX_TEXT))
            bg?.let { i -> val (r, g, b) = StatusItem.BACKGROUNDS[i]; put("bg", buildJsonArray { add(r); add(g); add(b) }) }
            duration?.let { put("dur", it) }
            put("v", 1)
        }.toString().toByteArray()
        val n = j.size
        return "S1".toByteArray() + byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + j + (media ?: ByteArray(0))
    }

    fun unpack(b: ByteArray): Unpacked? {
        if (b.size < 6 || b[0] != 'S'.code.toByte() || b[1] != '1'.code.toByte()) return null
        val n = ((b[2].toInt() and 0xFF) shl 24) or ((b[3].toInt() and 0xFF) shl 16) or ((b[4].toInt() and 0xFF) shl 8) or (b[5].toInt() and 0xFF)
        if (n <= 0 || n > 16_384 || b.size < 6 + n) return null
        val j = runCatching { Json.parseToJsonElement(String(b, 6, n)).jsonObject }.getOrNull() ?: return null
        val kind = j.str("kind")?.let { k -> StatusKind.entries.firstOrNull { it.name == k } } ?: return null
        val media = if (b.size > 6 + n) b.copyOfRange(6 + n, b.size) else null
        if (kind != StatusKind.text && media == null) return null
        val c = (j["bg"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }
        val bg = if (c != null && c.size == 3 && c.all { it in 0.0..1.0 }) StatusItem.nearestBg(c) else null
        val text = j.str("text")?.take(StatusItem.MAX_TEXT)
        if (kind == StatusKind.text && text.isNullOrEmpty()) return null
        return Unpacked(kind, text, bg, (j["dur"] as? JsonPrimitive)?.doubleOrNull?.coerceAtMost(StatusItem.MAX_VIDEO_SECONDS + 1), media)
    }
}
