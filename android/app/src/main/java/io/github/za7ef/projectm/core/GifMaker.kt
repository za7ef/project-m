// Copyright © 2026 za7ef
// 1.7.6: «إنشاء GIF من فيديو», a port of iOS GifTools.fromVideo: up to 6 s, 10 fps, ≤ 360 px, looping.
// Frames from MediaMetadataRetriever; the GIF89a/LZW encoder is our own (no libraries).
package io.github.za7ef.projectm.core

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

object GifMaker {
    /** Video length in seconds (0 when unknown). */
    fun duration(ctx: Context, uri: Uri): Double = runCatching {
        MediaMetadataRetriever().run { try { setDataSource(ctx, uri); (extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0 } finally { release() } }
    }.getOrDefault(0.0)

    fun frame(ctx: Context, uri: Uri, t: Double): Bitmap? = runCatching {
        MediaMetadataRetriever().run { try { setDataSource(ctx, uri); getScaledFrameAtTime((t * 1_000_000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST, 360, 360) } finally { release() } }
    }.getOrNull()

    fun fromVideo(ctx: Context, uri: Uri, start: Double, length: Double): ByteArray? {
        val fps = 10.0
        val len = min(max(length, 0.5), 6.0)
        val count = (len * fps).toInt()
        val r = MediaMetadataRetriever()
        val frames = ArrayList<Bitmap>()
        try {
            r.setDataSource(ctx, uri)
            for (i in 0 until count) {
                val us = ((start + i / fps) * 1_000_000).toLong()
                r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, 360, 360)?.let { frames += it }
            }
        } catch (_: Exception) { } finally { runCatching { r.release() } }
        if (frames.isEmpty()) return null
        return encode(frames, 10)
    }

    /** GIF89a, global 6×7×6 palette (252 colours) with 4×4 ordered dithering, infinite loop. */
    fun encode(frames: List<Bitmap>, delayCs: Int): ByteArray {
        val w = frames[0].width; val h = frames[0].height
        val o = ByteArrayOutputStream()
        fun u16(v: Int) { o.write(v and 255); o.write((v shr 8) and 255) }
        o.write("GIF89a".toByteArray()); u16(w); u16(h)
        o.write(0xF7); o.write(0); o.write(0)          // global table, 256 entries
        for (i in 0 until 256) {
            if (i < 252) { val rr = i / 42; val gg = (i / 6) % 7; val bb = i % 6
                o.write(rr * 255 / 5); o.write(gg * 255 / 6); o.write(bb * 255 / 5) } else { o.write(0); o.write(0); o.write(0) }
        }
        o.write(byteArrayOf(0x21, 0xFF.toByte(), 11)); o.write("NETSCAPE2.0".toByteArray()); o.write(byteArrayOf(3, 1, 0, 0, 0))
        val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
        val px = IntArray(w * h); val idx = ByteArray(w * h)
        for (f in frames) {
            val bm = if (f.width == w && f.height == h) f else Bitmap.createScaledBitmap(f, w, h, true)
            bm.getPixels(px, 0, w, 0, 0, w, h)
            for (y in 0 until h) for (x in 0 until w) {
                val c = px[y * w + x]; val d = bayer[(y and 3) * 4 + (x and 3)] / 16f - 0.47f
                fun q(v: Int, levels: Int) = min(levels - 1, max(0, (v / 255f * (levels - 1) + d + 0.5f).toInt()))
                val rr = q((c shr 16) and 255, 6); val gg = q((c shr 8) and 255, 7); val bb = q(c and 255, 6)
                idx[y * w + x] = (rr * 42 + gg * 6 + bb).toByte()
            }
            o.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0)); u16(delayCs); o.write(0); o.write(0)
            o.write(0x2C); u16(0); u16(0); u16(w); u16(h); o.write(0)
            o.write(8); lzw(idx, o); o.write(0)
        }
        o.write(0x3B)
        return o.toByteArray()
    }

    /** Variable-width LZW (min code size 8) packed into ≤255-byte sub-blocks. */
    private fun lzw(data: ByteArray, out: ByteArrayOutputStream) {
        val clear = 256; val eoi = 257
        val dict = HashMap<Int, Int>(8192)
        var size = 9; var next = 258
        val block = ByteArrayOutputStream(); var acc = 0; var bits = 0
        val sub = ByteArray(255); var subN = 0
        fun flushSub() { if (subN > 0) { out.write(subN); out.write(sub, 0, subN); subN = 0 } }
        fun emit(code: Int) {
            acc = acc or (code shl bits); bits += size
            while (bits >= 8) { sub[subN++] = (acc and 255).toByte(); acc = acc ushr 8; bits -= 8; if (subN == 255) flushSub() }
        }
        emit(clear)
        var prefix = data[0].toInt() and 255
        for (i in 1 until data.size) {
            val c = data[i].toInt() and 255
            val key = (prefix shl 8) or c
            val hit = dict[key]
            if (hit != null) { prefix = hit; continue }
            emit(prefix)
            if (next < 4096) {
                dict[key] = next++
                if (next > (1 shl size) && size < 12) size++
            } else { emit(clear); dict.clear(); size = 9; next = 258 }
            prefix = c
        }
        emit(prefix); emit(eoi)
        if (bits > 0) { sub[subN++] = (acc and 255).toByte(); if (subN == 255) flushSub() }
        flushSub()
        block.close()
    }
}
