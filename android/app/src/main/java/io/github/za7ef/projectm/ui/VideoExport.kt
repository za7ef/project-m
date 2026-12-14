// Copyright © 2026 za7ef
// 1.9: burns the editor's filter, text, emoji stickers and drawing into a video, like iOS MediaEditor.
// Jetpack Media3 Transformer (AndroidX): the filter becomes a 33³ colour LUT computed from the same colour matrix
// the photo path uses, and vignette + ink + overlays are drawn once into a transparent bitmap laid over every frame.
// Output: H.264 video in MP4, audio kept as is. Long sides above 1920 px are scaled down to keep weak phones working.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.annotation.OptIn
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SingleColorLut
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt
import android.graphics.Canvas as ACanvas
import android.graphics.Color as AColor
import android.graphics.Path as APath

object VideoExport {
    private const val MAX_SIDE = 1920
    private const val LUT = 33

    class Failed(msg: String, cause: Throwable? = null) : Exception(msg, cause)

    /** True when anything has to be burned in (otherwise the original file is sent untouched). */
    fun hasEdits(f: EditFilter, overlays: List<EditOverlay>, ink: List<InkStroke>, turns: Int = 0, aspect: Float? = null) =
        f != EditFilter.none || overlays.isNotEmpty() || ink.isNotEmpty() || turns % 4 != 0 || aspect != null

    /** 1.9.2: size after [turns] clockwise quarter turns and a centre crop to [aspect] (w/h), like the photo path. */
    internal fun editedSize(dw: Int, dh: Int, turns: Int, aspect: Float?): Pair<Int, Int> {
        val (rw, rh) = if (turns % 2 == 1) dh to dw else dw to dh
        val r = aspect ?: return rw to rh
        val w = minOf(rw.toFloat(), rh * r)
        return w.roundToInt() to (w / r).roundToInt()
    }

    /** Displayed size (rotation applied). */
    fun displaySize(file: File): Pair<Int, Int>? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot % 180 != 0) h to w else w to h
        } catch (_: Throwable) { null } finally { runCatching { r.release() } }
    }

    /** Output size: even numbers, long side at most [MAX_SIDE]. */
    internal fun outputSize(w: Int, h: Int): Pair<Int, Int> {
        val k = minOf(1f, MAX_SIDE.toFloat() / max(w, h))
        fun even(v: Float) = (v.roundToInt() / 2 * 2).coerceAtLeast(2)
        return even(w * k) to even(h * k)
    }

    /** The colour matrix as an N³ LUT (cube[r][g][b] = ARGB), identical maths to the photo path. */
    internal fun lutCube(m: FloatArray): Array<Array<IntArray>> = Array(LUT) { ri ->
        Array(LUT) { gi ->
            IntArray(LUT) { bi ->
                val r = ri * 255f / (LUT - 1); val g = gi * 255f / (LUT - 1); val b = bi * 255f / (LUT - 1)
                fun ch(o: Int) = (m[o] * r + m[o + 1] * g + m[o + 2] * b + m[o + 3] * 255f + m[o + 4]).roundToInt().coerceIn(0, 255)
                (0xFF shl 24) or (ch(0) shl 16) or (ch(5) shl 8) or ch(10)   // ARGB_8888, opaque
            }
        }
    }

    /** Vignette, ink and text/emoji overlays on a transparent bitmap of the output size. */
    internal fun overlayBitmap(w: Int, h: Int, f: EditFilter, overlays: List<EditOverlay>, ink: List<InkStroke>, canvasW: Float): Bitmap? {
        if (f.vig <= 0f && overlays.isEmpty() && ink.isEmpty()) return null
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = ACanvas(out)
        if (f.vig > 0) c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
            shader = RadialGradient(w / 2f, h / 2f, kotlin.math.hypot(w.toFloat(), h.toFloat()) / 2f,
                intArrayOf(AColor.TRANSPARENT, AColor.TRANSPARENT, AColor.argb((f.vig * 255).roundToInt(), 0, 0, 0)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        })
        for (s in ink) {
            val p = APath(); s.points.forEachIndexed { i, pt -> if (i == 0) p.moveTo(pt.x * w, pt.y * h) else p.lineTo(pt.x * w, pt.y * h) }
            c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = w * 0.02f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
                color = EditOverlay.colors[s.color].toArgb()
            })
        }
        val k = if (canvasW > 0) w / canvasW else 1f
        for (o in overlays) {
            val base = o.basePx(w.toFloat())
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = base; color = o.fg().toArgb(); typeface = EditOverlay.typeface(o.style)
                if (!o.highlight && !o.emoji) setShadowLayer(2f * k, 0f, 0f, AColor.argb(115, 0, 0, 0))
            }
            val lw = o.text.split('\n').maxOf { tp.measureText(it) }.let { kotlin.math.ceil(it).toInt() + 2 }
            val layout = StaticLayout.Builder.obtain(o.text, 0, o.text.length, tp, max(1, lw)).setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.0f).setIncludePad(false).build()
            val hl = o.highlight && !o.emoji
            val padX = if (hl) base * 0.35f else 0f; val padY = if (hl) base * 0.12f else 0f
            val bw = layout.width + padX * 2; val bh = layout.height + padY * 2
            c.save()
            c.translate(o.cx * w, o.cy * h); c.rotate(o.angle); c.scale(o.scale, o.scale)
            c.translate(-bw / 2f, -bh / 2f)
            if (hl) c.drawRoundRect(0f, 0f, bw, bh, base * 0.3f, base * 0.3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = EditOverlay.colors[o.color].toArgb() })
            c.translate(padX, padY)
            layout.draw(c)
            c.restore()
        }
        return out
    }

    /**
     * Exports [input] with the edits into a new MP4 in the cache. [progress] gets 0…1 on the main thread.
     * Throws [Failed] when the phone can't decode/encode it (the caller offers to send the original).
     */
    @OptIn(UnstableApi::class)
    suspend fun export(ctx: Context, input: File, f: EditFilter, overlays: List<EditOverlay>, ink: List<InkStroke>, canvasW: Float,
                       turns: Int = 0, aspect: Float? = null, progress: (Float) -> Unit): File {
        val (dw, dh) = withContext(Dispatchers.IO) { displaySize(input) } ?: throw Failed(L.s(R.string.s0564))
        val (ew, eh) = editedSize(dw, dh, turns % 4, aspect)
        val (ow, oh) = outputSize(ew, eh)
        val effects = withContext(Dispatchers.Default) {
            val list = mutableListOf<Effect>()
            // 1.9.2: Media3 rotates counter-clockwise; the editor turns clockwise like the photo path
            if (turns % 4 != 0) list += ScaleAndRotateTransformation.Builder().setRotationDegrees(360f - 90f * (turns % 4)).build()
            // the crop: scale to cover the output box and cut the overflow (centre crop), which also caps the size
            if (aspect != null) list += Presentation.createForWidthAndHeight(ow, oh, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
            else if (ow != ew || oh != eh) list += Presentation.createForWidthAndHeight(ow, oh, Presentation.LAYOUT_SCALE_TO_FIT)
            if (f != EditFilter.none && f != EditFilter.vignette) list += SingleColorLut.createFromCube(lutCube(f.matrix()))
            overlayBitmap(ow, oh, f, overlays, ink, canvasW)?.let { bmp ->
                list += OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(bmp, OverlaySettings.Builder().build())))
            }
            list
        }
        val out = File(File(ctx.cacheDir, "camera").apply { mkdirs() }, "edit-${System.currentTimeMillis()}.mp4")
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val main = Handler(Looper.getMainLooper())
                lateinit var poll: Runnable
                val transformer = Transformer.Builder(ctx)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            main.removeCallbacks(poll)
                            if (cont.isActive) { progress(1f); cont.resume(out) }
                        }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            main.removeCallbacks(poll); out.delete()
                            if (cont.isActive) cont.resumeWithException(Failed(exportException.errorCodeName, exportException))
                        }
                    }).build()
                val item = EditedMediaItem.Builder(MediaItem.fromUri(android.net.Uri.fromFile(input)))
                    .setEffects(Effects(emptyList(), effects)).build()
                val holder = ProgressHolder()
                poll = Runnable {
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress(holder.progress / 100f)
                    main.postDelayed(poll, 200)
                }
                try {
                    transformer.start(item, out.absolutePath)
                    main.post(poll)
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWithException(Failed(t.message ?: "", t))
                }
                cont.invokeOnCancellation { main.post { main.removeCallbacks(poll); runCatching { transformer.cancel() }; out.delete() } }
            }
        }
    }
}
