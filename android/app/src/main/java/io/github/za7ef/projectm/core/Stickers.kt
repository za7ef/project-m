// Copyright © 2026 za7ef
// 1.8: stickers and saved GIFs, a port of iOS Stickers/StickerLibrary.swift. Sent as normal end-to-end encrypted
// attachments (kind "sticker" / "gif"), so iOS and Android show each other's stickers.
// «ملصقاتي», saved GIFs and recents live on this phone (stickers.json, same shape as iOS).
package io.github.za7ef.projectm.core

import io.github.za7ef.projectm.R

import android.content.Context
import android.graphics.*
import io.github.za7ef.projectm.data.Attachment
import io.github.za7ef.projectm.data.AttachmentKind
import io.github.za7ef.projectm.data.MediaFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

data class MySticker(val id: String, val file: String, val added: Double = swiftNow())
data class SavedGif(val id: String, val file: String, val tags: List<String> = emptyList(), val w: Int? = null, val h: Int? = null, val added: Double = swiftNow())

/** Seconds since 2001-01-01 (Swift Date's JSON form). */
fun swiftNow() = System.currentTimeMillis() / 1000.0 - 978307200.0
data class StickerLib(val mine: List<MySticker> = emptyList(), val gifs: List<SavedGif> = emptyList(), val recents: List<String> = emptyList())

class StickerStore(private val ctx: Context, private val send: (ByteArray, Attachment, String) -> Unit) {
    /** 1.7.6: schedules the encrypted backup (the library is in it, like iOS). */
    var onChange: (() -> Unit)? = null
    val lib = MutableStateFlow(load())
    private val path get() = File(ctx.filesDir, "stickers.json")

    private fun load(): StickerLib = runCatching { parse(Json.parseToJsonElement(path.readText()).jsonObject) }.getOrDefault(StickerLib())
        .let { l -> l.copy(mine = l.mine.filter { file(it.file) != null }, gifs = l.gifs.filter { file(it.file) != null }) }

    /** iOS StickerLibrary JSON (also the backup's «stickers»). */
    fun parse(o: JsonObject): StickerLib = run {
        fun d(e: JsonElement) = (e.jsonObject["added"] as? JsonPrimitive)?.doubleOrNull ?: swiftNow()
        fun s(e: JsonElement, k: String) = (e.jsonObject[k] as? JsonPrimitive)?.contentOrNull
        StickerLib(
            (o["mine"] as? JsonArray)?.mapNotNull { e -> MySticker(s(e, "id") ?: return@mapNotNull null, s(e, "file") ?: return@mapNotNull null, d(e)) } ?: emptyList(),
            (o["gifs"] as? JsonArray)?.mapNotNull { e ->
                SavedGif(s(e, "id") ?: return@mapNotNull null, s(e, "file") ?: return@mapNotNull null,
                    (e.jsonObject["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                    s(e, "w")?.toIntOrNull(), s(e, "h")?.toIntOrNull(), d(e))
            } ?: emptyList(),
            (o["recents"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
        )
    }

    fun toJson(l: StickerLib = lib.value): JsonObject = buildJsonObject {
        put("mine", JsonArray(l.mine.map { buildJsonObject { put("id", it.id); put("file", it.file); put("added", it.added) } }))
        put("gifs", JsonArray(l.gifs.map { g -> buildJsonObject { put("id", g.id); put("file", g.file); put("tags", JsonArray(g.tags.map(::JsonPrimitive)))
            g.w?.let { put("w", it) }; g.h?.let { put("h", it) }; put("added", g.added) } }))
        put("recents", JsonArray(l.recents.map(::JsonPrimitive)))
    }

    /** iOS StickerLibrary.backupFiles: every sticker, then GIFs newest first while they fit in 12 MB. Base64 like Swift Data. */
    fun backupFiles(maxBytes: Int = 12 * 1024 * 1024): JsonObject {
        val l = lib.value; var total = 0
        val out = LinkedHashMap<String, JsonElement>()
        for (name in l.mine.map { it.file } + l.gifs.sortedByDescending { it.added }.map { it.file }) {
            val d = file(name)?.readBytes() ?: continue
            if (total + d.size > maxBytes) continue
            out[name] = JsonPrimitive(android.util.Base64.encodeToString(d, android.util.Base64.NO_WRAP)); total += d.size
        }
        return JsonObject(out)
    }

    /** iOS restoreStickers: writes the files, keeps the entries whose file exists. */
    fun restore(libJson: JsonObject, files: JsonObject?) {
        files?.forEach { (name, v) ->
            if ('/' in name || name.contains("..")) return@forEach
            val d = runCatching { android.util.Base64.decode((v as JsonPrimitive).content, android.util.Base64.DEFAULT) }.getOrNull() ?: return@forEach
            runCatching { File(MediaFiles.dir(ctx), name).writeBytes(d) }
        }
        val l = parse(libJson)
        save(l.copy(mine = l.mine.filter { file(it.file) != null }, gifs = l.gifs.filter { file(it.file) != null }))
    }

    private fun save(l: StickerLib) {
        lib.value = l
        runCatching { path.writeText(toJson(l).toString()) }
        onChange?.invoke()
    }

    fun file(name: String): File? = MediaFiles.existing(ctx, name)

    private fun noteRecent(ref: String) {
        val l = lib.value
        save(l.copy(recents = (listOf(ref) + l.recents.filter { it != ref }).take(32)))
    }

    fun addMine(png: ByteArray): Boolean {
        val id = "stk-" + UUID.randomUUID().toString().uppercase()
        val name = runCatching { MediaFiles.save(ctx, png, id, "png") }.getOrNull() ?: return false
        save(lib.value.let { it.copy(mine = listOf(MySticker(id, name)) + it.mine) })
        return true
    }

    fun removeMine(id: String) {
        val l = lib.value
        l.mine.firstOrNull { it.id == id }?.let { MediaFiles.delete(ctx, it.file) }
        save(l.copy(mine = l.mine.filter { it.id != id }, recents = l.recents.filter { it != "m:$id" }))
    }

    fun setTags(id: String, tags: List<String>) {
        val l = lib.value
        save(l.copy(gifs = l.gifs.map { if (it.id == id) it.copy(tags = cleanTags(tags)) else it }))
    }

    fun saveGif(data: ByteArray, meta: Attachment? = null, tags: List<String> = emptyList()): Boolean {
        if (!isGif(data)) return false
        val id = "gif-" + UUID.randomUUID().toString().uppercase()
        val name = runCatching { MediaFiles.save(ctx, data, id, "gif") }.getOrNull() ?: return false
        val (w, h) = meta?.let { it.width to it.height } ?: gifSize(data)
        save(lib.value.let { it.copy(gifs = listOf(SavedGif(id, name, cleanTags(tags), w, h)) + it.gifs) })
        return true
    }

    fun removeGif(id: String) {
        val l = lib.value
        l.gifs.firstOrNull { it.id == id }?.let { MediaFiles.delete(ctx, it.file) }
        save(l.copy(gifs = l.gifs.filter { it.id != id }, recents = l.recents.filter { it != "g:$id" }))
    }

    // MARK: sending (the panel stays open)

    fun sendSticker(png: ByteArray, ref: String, chat: String) {
        noteRecent(ref)
        send(png, Attachment(AttachmentKind.sticker, mime = "image/png", width = 512, height = 512), chat)
    }

    fun sendMine(s: MySticker, chat: String) { file(s.file)?.readBytes()?.let { sendSticker(it, "m:" + s.id, chat) } }
    fun sendBuiltIn(i: Int, chat: String) { BuiltInStickers.png(i)?.let { sendSticker(it, BuiltInStickers.ref(i), chat) } }

    fun sendGif(g: SavedGif, chat: String) {
        val d = file(g.file)?.readBytes() ?: return
        noteRecent("g:" + g.id)
        send(d, gifAttachment(d, g.w, g.h), chat)
    }

    companion object {
        /** iOS GifTools.cleanTags / parseTags. */
        fun cleanTags(t: List<String>) = t.map { it.trim().lowercase().take(30) }.filter { it.isNotEmpty() }.toSortedSet().take(10)
        fun parseTags(s: String) = cleanTags(s.split(',', '،', ' '))

        fun isGif(d: ByteArray) = d.size > 6 && d[0] == 'G'.code.toByte() && d[1] == 'I'.code.toByte() && d[2] == 'F'.code.toByte() && d[3] == '8'.code.toByte()

        fun gifSize(d: ByteArray): Pair<Int?, Int?> =
            if (d.size >= 10) ((d[6].toInt() and 0xFF) or ((d[7].toInt() and 0xFF) shl 8)) to ((d[8].toInt() and 0xFF) or ((d[9].toInt() and 0xFF) shl 8)) else null to null

        /** Sent byte-for-byte (never re-encoded), with a small JPEG thumb of the first frame like iOS. */
        fun gifAttachment(d: ByteArray, w: Int?, h: Int?): Attachment {
            val (gw, gh) = if (w != null && h != null) w to h else gifSize(d)
            val thumb = runCatching {
                val b = BitmapFactory.decodeByteArray(d, 0, d.size) ?: return@runCatching null
                val k = 160f / maxOf(b.width, b.height)
                val t = Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
                ByteArrayOutputStream().also { t.compress(Bitmap.CompressFormat.JPEG, 60, it) }.toByteArray()
            }.getOrNull()
            return Attachment(AttachmentKind.gif, mime = "image/gif", size = d.size, width = gw, height = gh, thumb = thumb)
        }

        /** «ملصق من صورة»: Android has no on-device subject cut-out without Play services, so the photo is centre-cropped
         *  to a rounded square with an optional white outline, then centred in a 512×512 transparent PNG. */
        fun fromPhoto(src: Bitmap, outline: Boolean): ByteArray {
            val side = 512; val pad = 16f
            val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val m = minOf(src.width, src.height)
            val crop = Rect((src.width - m) / 2, (src.height - m) / 2, (src.width + m) / 2, (src.height + m) / 2)
            val border = if (outline) 14f else 0f
            val dst = RectF(pad + border, pad + border, side - pad - border, side - pad - border)
            val r = 64f
            if (outline) c.drawRoundRect(RectF(pad, pad, side - pad, side - pad), r + border, r + border, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
            val path = Path().apply { addRoundRect(dst, r, r, Path.Direction.CW) }
            c.save(); c.clipPath(path)
            c.drawBitmap(src, crop, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            c.restore()
            return ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
    }
}

/** «عبارات»: the same 12 words, colours and tilts as iOS BuiltInStickers (our own art, drawn in code). */
object BuiltInStickers {
    data class Word(val text: String, val c1: Int, val c2: Int, val tilt: Float)
    const val PACK = "words"
    private const val ORANGE = 0xFFFF9500.toInt(); private const val PINK = 0xFFFF2D55.toInt(); private const val GREEN = 0xFF34C759.toInt()
    private const val TEAL = 0xFF30B0C7.toInt(); private const val PURPLE = 0xFFAF52DE.toInt(); private const val BLUE = 0xFF007AFF.toInt()
    private const val INDIGO = 0xFF5856D6.toInt(); private const val YELLOW = 0xFFFFCC00.toInt(); private const val RED = 0xFFFF3B30.toInt()
    private const val GRAY = 0xFF8E8E93.toInt(); private const val BLACK = 0xFF000000.toInt()
    val words = listOf(
        Word(L.s(R.string.s1027), ORANGE, PINK, -6f), Word(L.s(R.string.s0607), GREEN, TEAL, 4f), Word(L.s(R.string.s0739), PURPLE, BLUE, -3f),
        Word(L.s(R.string.s1044), INDIGO, PURPLE, 5f), Word(L.s(R.string.s1045), YELLOW, ORANGE, -4f), Word(L.s(R.string.s0079), TEAL, BLUE, 3f),
        Word(L.s(R.string.s0740), YELLOW, PINK, -5f), Word(L.s(R.string.s0931), BLUE, INDIGO, 4f), Word(L.s(R.string.s1030), PINK, RED, -7f),
        Word(L.s(R.string.s0865), GRAY, BLUE, 2f), Word(L.s(R.string.s0496), INDIGO, BLACK, -3f), Word(L.s(R.string.s0902), RED, ORANGE, 6f),
    )

    fun ref(i: Int) = "b:$PACK:$i"
    fun index(ref: String): Int? {
        val p = ref.split(":")
        return if (p.size == 3 && p[1] == PACK) p[2].toIntOrNull()?.takeIf { it in words.indices } else null
    }

    private val cache = HashMap<Int, Bitmap>()

    /** 512×512 transparent bitmap: gradient rounded card, white 4-pt rim, soft shadow, tilted (iOS layout at 170 pt × 3.01). */
    @Synchronized fun bitmap(i: Int): Bitmap = cache.getOrPut(i) {
        val w = words[i]
        val side = 512; val k = 512f / 170f
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD).let { Typeface.create(it, 900, false) }
            textAlign = Paint.Align.CENTER; textSize = 30f * k
        }
        // fit: up to 2 lines inside 170 − 16 (outer) − 28 (h padding) pt, shrinking down to 40 %
        val maxW = (170f - 16f - 28f) * k
        var lines = listOf(w.text)
        if (tp.measureText(w.text) > maxW && w.text.contains(' ')) {
            val parts = w.text.split(' '); val mid = (parts.size + 1) / 2
            lines = listOf(parts.take(mid).joinToString(" "), parts.drop(mid).joinToString(" "))
        }
        while (lines.maxOf { tp.measureText(it) } > maxW && tp.textSize > 12f * k) tp.textSize *= 0.95f
        val fm = tp.fontMetrics; val lh = fm.descent - fm.ascent
        val textW = lines.maxOf { tp.measureText(it) }; val textH = lh * lines.size
        val cardW = textW + 28f * k; val cardH = textH + 20f * k
        val rect = RectF((side - cardW) / 2, (side - cardH) / 2, (side + cardW) / 2, (side + cardH) / 2)
        c.save(); c.rotate(w.tilt, side / 2f, side / 2f)
        val r = 22f * k
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, w.c1, w.c2, Shader.TileMode.CLAMP)
            setShadowLayer(3f * k, 0f, 2f * k, 0x40000000)
        }
        c.drawRoundRect(rect, r, r, fill)
        c.drawRoundRect(rect, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f * k; color = Color.WHITE })
        var y = rect.centerY() - textH / 2 - fm.ascent
        for (l in lines) { c.drawText(l, rect.centerX(), y, tp); y += lh }
        c.restore()
        out
    }

    fun png(i: Int): ByteArray? = runCatching { ByteArrayOutputStream().also { bitmap(i).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }.getOrNull()
}
