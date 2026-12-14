// Copyright © 2026 za7ef
// Preparing media before encryption, platform APIs only (like iOS MediaPrep with ImageIO/AVFoundation):
//  • photos: ≤2048 px JPEG (quality 78) with the EXIF rotation applied; re-encoding drops all metadata (GPS, EXIF)
//  • videos: sent as recorded (Android has no system 720p exporter without third-party code), with a thumbnail
//  • files: as they are, with the name and type
// Every attachment gets a tiny JPEG preview that travels inside the encrypted message.
package io.github.za7ef.projectm.core

import io.github.za7ef.projectm.R

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import io.github.za7ef.projectm.data.Attachment
import io.github.za7ef.projectm.data.AttachmentKind
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object MediaPrep {
    const val MAX_IMAGE_SIDE = 2048
    const val JPEG_QUALITY = 78

    /** Small JPEG (≤ ~6 KB) sent inside the E2E message. */
    fun thumbnail(b: Bitmap, maxSide: Int = 64): ByteArray? = runCatching {
        val s = minOf(1f, maxSide.toFloat() / max(b.width, b.height))
        val t = Bitmap.createScaledBitmap(b, max(1, (b.width * s).roundToInt()), max(1, (b.height * s).roundToInt()), true)
        ByteArrayOutputStream().also { t.compress(Bitmap.CompressFormat.JPEG, 50, it) }.toByteArray()
    }.getOrNull()

    private fun orientation(data: ByteArray): Int = runCatching {
        ExifInterface(data.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun rotate(b: Bitmap, o: Int): Bitmap {
        val m = Matrix()
        when (o) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return b
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    /** Decodes at most [maxSide] px on the long side, upright. */
    fun decode(data: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val raw = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val s = minOf(1f, maxSide.toFloat() / max(raw.width, raw.height))
        val scaled = if (s < 1f) Bitmap.createScaledBitmap(raw, (raw.width * s).roundToInt(), (raw.height * s).roundToInt(), true) else raw
        return rotate(scaled, orientation(data))
    }

    /** Photo: original bytes when [original], else ≤2048 px JPEG without metadata. */
    fun image(data: ByteArray, original: Boolean): Pair<ByteArray, Attachment>? {
        val bmp = decode(data, if (original) 8192 else MAX_IMAGE_SIDE) ?: return null
        var a = Attachment(AttachmentKind.image, width = bmp.width, height = bmp.height, thumb = thumbnail(bmp))
        if (original) {
            val mime = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                .also { BitmapFactory.decodeByteArray(data, 0, data.size, it) }.outMimeType ?: "image/jpeg"
            return data to a.copy(mime = mime, size = data.size)
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        val jpeg = out.toByteArray()
        a = a.copy(mime = "image/jpeg", size = jpeg.size)
        return jpeg to a
    }

    fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    fun readAll(ctx: Context, uri: Uri, limit: Long = 100L * 1024 * 1024): ByteArray? = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf); if (n < 0) break
                total += n
                if (total > limit) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    /** Video: as recorded; duration, size and a 96 px thumbnail from the first frame. */
    fun video(ctx: Context, uri: Uri): Pair<ByteArray, Attachment>? {
        val data = readAll(ctx, uri) ?: return null
        var a = Attachment(AttachmentKind.video, mime = ctx.contentResolver.getType(uri) ?: "video/mp4", size = data.size,
            name = displayName(ctx, uri))
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            val frame = r.getFrameAtTime(0)
            a = a.copy(duration = dur?.let { it / 1000.0 }, width = frame?.width, height = frame?.height, thumb = frame?.let { thumbnail(it, 96) })
        } catch (_: Exception) {
        } finally { runCatching { r.release() } }
        return data to a
    }

    fun file(ctx: Context, uri: Uri): Pair<ByteArray, Attachment>? {
        val data = readAll(ctx, uri) ?: return null
        val mime = ctx.contentResolver.getType(uri) ?: "application/octet-stream"
        var a = Attachment(AttachmentKind.file, mime = mime, size = data.size, name = displayName(ctx, uri) ?: L.s(R.string.s0994))
        if (mime.startsWith("image/")) decode(data, 128)?.let { a = a.copy(thumb = thumbnail(it)) }
        return data to a
    }
}
