// Copyright © 2026 za7ef
// 1.9.14 (iOS 2.10.17): «رد» quote, «تمت إعادة التوجيه», and the on-device translation / transcript fields.
// Stored with the iOS Codable keys so backups move both ways; sent on the wire with short keys.
package io.github.za7ef.projectm.data

import io.github.za7ef.projectm.data.SwiftJson.str
import kotlinx.serialization.json.*

data class ReplyRef(val id: String, val text: String, val sender: String?, val kind: String?) {
    fun toWire(): JsonObject = buildJsonObject {
        put("id", id); put("t", text.take(200)); sender?.let { put("s", it) }; kind?.let { put("k", it) }
    }
    fun toStore(): JsonObject = buildJsonObject {
        put("id", id); put("text", text); sender?.let { put("sender", it) }; kind?.let { put("kind", it) }
    }
    companion object {
        fun fromWire(e: JsonElement?): ReplyRef? {
            val o = e as? JsonObject ?: return null
            val id = o.str("id") ?: return null
            return ReplyRef(id.take(64), (o.str("t") ?: "").take(200), o.str("s")?.take(64), o.str("k")?.take(16))
        }
        fun fromStore(e: JsonElement?): ReplyRef? {
            val o = e as? JsonObject ?: return null
            val id = o.str("id") ?: return null
            return ReplyRef(id, o.str("text") ?: "", o.str("sender"), o.str("kind"))
        }
    }
}

val ChatMessage.replyRef: ReplyRef? get() = ReplyRef.fromStore(extra["reply"])
val ChatMessage.isForwarded: Boolean get() = (extra["forwarded"] as? JsonPrimitive)?.booleanOrNull == true
val ChatMessage.translation: String? get() = (extra["translation"] as? JsonPrimitive)?.contentOrNull
val ChatMessage.showOriginal: Boolean get() = (extra["showOriginal"] as? JsonPrimitive)?.booleanOrNull == true
val ChatMessage.transcript: String? get() = (extra["transcript"] as? JsonPrimitive)?.contentOrNull
/** The text shown in the bubble: the translation unless «الأصل» was chosen. */
val ChatMessage.shownText: String get() = translation?.takeIf { !showOriginal } ?: text
