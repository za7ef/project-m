// Copyright © 2026 za7ef
// Attachments, same model as the iOS client (Attachments/Attachment.swift):
//  • wire form: the "att" object inside the PM1 "attachment" message (keys id, key, sha256, w, h, dur, thumb, wave…)
//  • stored form: the Swift Codable form inside a message's "attachment" key (blobId, key, width, height, duration…),
//    so chats with media move between iPhone and Android through the encrypted backup.
// Each file is sealed on the phone with its own random AES-256-GCM key (crypto/Seals.kt AttachmentSeal);
// the server keeps only the ciphertext.
package io.github.za7ef.projectm.data

import android.content.Context
import io.github.za7ef.projectm.crypto.Prim
import kotlinx.serialization.json.*
import java.io.File

enum class AttachmentKind { image, video, file, voice, location, sticker, gif }

data class Attachment(
    val kind: AttachmentKind,
    val blobId: String? = null,
    val key: ByteArray? = null,
    val sha256: String? = null,
    val mime: String = "application/octet-stream",
    val size: Int = 0,
    val name: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val duration: Double? = null,
    val thumb: ByteArray? = null,
    val waveform: List<Int>? = null,     // 0…255
    val lat: Double? = null,
    val lon: Double? = null,
    val place: String? = null,
    val album: String? = null,           // 1.9.5: photos/videos sent together share it (shown as a stack); older apps ignore it
    // 1.9.5: Live Photo motion (iOS sends it as a second encrypted blob); older apps show only the still
    val liveId: String? = null,
    val liveKey: ByteArray? = null,
    val liveSha: String? = null,
    val liveSize: Int = 0,
    val liveLocal: String? = null,       // local only
    // local only
    val localFile: String? = null,
    val failed: Boolean? = null,
) {
    // ByteArray fields compare by content so unchanged messages don't redraw
    override fun equals(other: Any?): Boolean = other is Attachment && kind == other.kind && blobId == other.blobId &&
        sha256 == other.sha256 && size == other.size && localFile == other.localFile && failed == other.failed &&
        lat == other.lat && lon == other.lon && name == other.name && liveId == other.liveId && liveLocal == other.liveLocal && (key?.contentEquals(other.key) ?: (other.key == null))
    override fun hashCode(): Int = (blobId ?: "").hashCode() * 31 + kind.hashCode() + (localFile ?: "").hashCode()

    /** Fields sent inside the PM1 message (no local state). */
    fun wire(): JsonObject = buildJsonObject {
        put("kind", kind.name); put("mime", mime); put("size", size)
        blobId?.let { put("id", it) }
        key?.let { put("key", Prim.b64(it)) }
        sha256?.let { put("sha256", it) }
        name?.let { put("name", it.take(200)) }
        width?.let { put("w", it) }; height?.let { put("h", it) }
        duration?.let { put("dur", it) }
        thumb?.let { put("thumb", Prim.b64(it)) }
        waveform?.let { w -> put("wave", Prim.b64(ByteArray(w.size) { i -> w[i].coerceIn(0, 255).toByte() })) }
        if (lat != null && lon != null) { put("lat", lat); put("lon", lon) }
        place?.let { put("place", it.take(200)) }
        album?.let { put("album", it.take(64)) }
        if (liveId != null && liveKey != null && liveSha != null)
            put("live", buildJsonObject { put("id", liveId); put("key", Prim.b64(liveKey)); put("sha256", liveSha); put("size", liveSize) })
    }

    /** Swift Codable form (stored in chats.json and the backup). */
    fun stored(): JsonObject = buildJsonObject {
        put("kind", kind.name)
        blobId?.let { put("blobId", it) }
        key?.let { put("key", SwiftJson.data(it)) }
        sha256?.let { put("sha256", it) }
        put("mime", mime); put("size", size)
        name?.let { put("name", it) }
        width?.let { put("width", it) }; height?.let { put("height", it) }
        duration?.let { put("duration", it) }
        thumb?.let { put("thumb", SwiftJson.data(it)) }
        waveform?.let { put("waveform", JsonArray(it.map { v -> JsonPrimitive(v) })) }
        lat?.let { put("lat", it) }; lon?.let { put("lon", it) }
        place?.let { put("place", it) }
        album?.let { put("album", it) }
        if (liveId != null || liveLocal != null) put("live", buildJsonObject {   // same shape as iOS LivePart (Codable)
            liveId?.let { put("blobId", it) }; liveKey?.let { put("key", SwiftJson.data(it)) }; liveSha?.let { put("sha256", it) }
            put("size", liveSize); liveLocal?.let { put("localFile", it) }
        })
        localFile?.let { put("localFile", it) }
        failed?.let { put("failed", it) }
    }

    companion object {
        private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
        private fun JsonObject.d(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
        private fun kindOf(s: String?) = runCatching { AttachmentKind.valueOf(s ?: "") }.getOrNull()
        private val HEX = Regex("^[0-9a-fA-F]+$")

        /** Validates like iOS `init?(wire:)`: bad ids, keys or coordinates drop the attachment. */
        fun fromWire(d: JsonObject): Attachment? {
            val k = kindOf(d.s("kind")) ?: return null
            val thumb = d.s("thumb")?.let { runCatching { Prim.unb64(it) }.getOrNull() }?.takeIf { it.size <= 16_384 }
            val wave = d.s("wave")?.let { runCatching { Prim.unb64(it) }.getOrNull() }?.take(200)?.map { it.toInt() and 0xFF }
            val lat = d.d("lat"); val lon = d.d("lon")
            var a = Attachment(k, mime = (d.s("mime") ?: "application/octet-stream").take(100), size = d.i("size") ?: 0,
                name = d.s("name")?.take(200), width = d.i("w"), height = d.i("h"), duration = d.d("dur"), thumb = thumb,
                waveform = wave, lat = lat, lon = lon, place = d.s("place")?.take(200), album = d.s("album")?.take(64))
            if (k != AttachmentKind.location) {
                val id = d.s("id") ?: return null
                if (id.length != 32 || !HEX.matches(id)) return null
                val key = d.s("key")?.let { runCatching { Prim.unb64(it) }.getOrNull() } ?: return null
                if (key.size != 32) return null
                val sha = d.s("sha256") ?: return null
                if (sha.length != 64) return null
                a = a.copy(blobId = id, key = key, sha256 = sha)
                val l = d["live"] as? JsonObject
                if (k == AttachmentKind.image && l != null) {
                    val lid = l.s("id"); val lk = l.s("key")?.let { runCatching { Prim.unb64(it) }.getOrNull() }; val ls = l.s("sha256")
                    if (lid != null && lid.length == 32 && HEX.matches(lid) && lk != null && lk.size == 32 && ls != null && ls.length == 64)
                        a = a.copy(liveId = lid, liveKey = lk, liveSha = ls, liveSize = minOf(l.i("size") ?: 0, 30_000_000))
                }
            } else {
                if (lat == null || lon == null || kotlin.math.abs(lat) > 90 || kotlin.math.abs(lon) > 180) return null
            }
            return a
        }

        fun fromStored(e: JsonElement?): Attachment? {
            val o = e as? JsonObject ?: return null
            val k = kindOf(o.s("kind")) ?: return null
            val lv = o["live"] as? JsonObject
            return Attachment(liveId = lv?.s("blobId"), liveKey = lv?.let { SwiftJson.data(it["key"]) }, liveSha = lv?.s("sha256"),
                liveSize = lv?.i("size") ?: 0, liveLocal = lv?.s("localFile"), kind = k, blobId = o.s("blobId"), key = SwiftJson.data(o["key"]), sha256 = o.s("sha256"),
                mime = o.s("mime") ?: "application/octet-stream", size = o.i("size") ?: 0, name = o.s("name"),
                width = o.i("width"), height = o.i("height"), duration = o.d("duration"), thumb = SwiftJson.data(o["thumb"]),
                waveform = (o["waveform"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull },
                lat = o.d("lat"), lon = o.d("lon"), place = o.s("place"), album = o.s("album"), localFile = o.s("localFile"),
                failed = (o["failed"] as? JsonPrimitive)?.booleanOrNull)
        }

        /** iOS ext(for:name:): the file name's extension, else one from the MIME type. */
        fun ext(mime: String, name: String?): String {
            val n = name?.substringAfterLast('/', name)
            if (n != null && n.contains('.') && n.substringAfterLast('.').isNotEmpty()) return n.substringAfterLast('.').take(10)
            return android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: when (mime) {
                "audio/mp4" -> "m4a"; "image/jpeg" -> "jpg"; "video/mp4" -> "mp4"; else -> "bin"
            }
        }
    }
}

/** Decrypted media on this phone: app-private files/media (not in Android backups: allowBackup=false). */
object MediaFiles {
    fun dir(ctx: Context): File = File(ctx.filesDir, "media").also { if (!it.exists()) it.mkdirs() }
    private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,96}$")
    private val SAFE_EXT = Regex("^[A-Za-z0-9]{1,10}$")

    /** 1.9.19: plain file names inside media/ only. */
    fun file(ctx: Context, name: String): File {
        val d = dir(ctx)
        val f = File(d, name)
        require(!name.contains('/') && !name.contains('\\') && f.canonicalFile.parentFile == d.canonicalFile) { "bad media name" }
        return f
    }
    fun existing(ctx: Context, name: String?): File? = name?.let { runCatching { file(ctx, it) }.getOrNull() }?.takeIf { it.exists() && it.length() > 0 }

    /** 1.9.22: a temporary file in media/ for streamed downloads (same folder, so the final rename is cheap). */
    fun temp(ctx: Context): File = File(dir(ctx), ".dl-" + java.util.UUID.randomUUID().toString())

    /** Moves a finished temporary file into place under a safe name. */
    fun saveFile(ctx: Context, src: File, id: String, ext: String): String {
        val safeId = if (SAFE_ID.matches(id)) id else java.util.UUID.randomUUID().toString().uppercase()
        val safeExt = when { ext.isEmpty() -> ""; SAFE_EXT.matches(ext) -> ext.lowercase(); else -> "bin" }
        val name = safeId + if (safeExt.isEmpty()) "" else ".$safeExt"
        val f = file(ctx, name)
        if (!src.renameTo(f)) { src.copyTo(f, overwrite = true); src.delete() }
        return name
    }

    fun save(ctx: Context, data: ByteArray, id: String, ext: String): String {
        val safeId = if (SAFE_ID.matches(id)) id else java.util.UUID.randomUUID().toString().uppercase()
        val safeExt = when { ext.isEmpty() -> ""; SAFE_EXT.matches(ext) -> ext.lowercase(); else -> "bin" }
        val name = safeId + if (safeExt.isEmpty()) "" else ".$safeExt"
        val f = file(ctx, name)
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(f)) { f.writeBytes(data); tmp.delete() }
        return name
    }

    fun delete(ctx: Context, name: String?) { name?.let { runCatching { file(ctx, it).delete() } } }
    fun wipe(ctx: Context) { dir(ctx).deleteRecursively() }
    fun totalBytes(ctx: Context): Long = dir(ctx).listFiles()?.sumOf { it.length() } ?: 0L
}

/** The attachment stored in a message (iOS key "attachment"). */
val ChatMessage.attachment: Attachment? get() = Attachment.fromStored(extra["attachment"])

fun ChatMessage.withAttachment(a: Attachment?): ChatMessage =
    copy(extra = if (a == null) JsonObject(extra - "attachment") else JsonObject(extra + ("attachment" to a.stored())))
