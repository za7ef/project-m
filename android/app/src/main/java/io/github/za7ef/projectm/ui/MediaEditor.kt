// Copyright © 2026 za7ef
// 1.7.7: media editor like iOS MediaEditor (after the in-app camera or a pick). Android framework + Compose only:
// colour-matrix filters (swipe across the picture to change), text and emoji overlays (drag / pinch / rotate, drag to
// the bin to delete), drawing with undo, crop presets and 90° rotation, caption.
// Photos are flattened on the phone into a brand-new JPEG (no EXIF / location) before anything is encrypted.
// 1.9: videos get the same filters, text, stickers and drawing, burned in with Media3 Transformer (VideoExport.kt);
// 1.9.2: crop presets and 90° rotation for videos too (Presentation + ScaleAndRotateTransformation).
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import android.graphics.Canvas as ACanvas
import android.graphics.Color as AColor
import android.graphics.ColorMatrix as AColorMatrix
import android.graphics.ColorMatrixColorFilter as AColorFilter
import android.graphics.Path as APath

object EditorImage {
    const val MAX_SIDE = 2560
    /** Decodes with the EXIF orientation applied, downsizes, optionally mirrors (front camera), re-encodes. */
    fun normalize(bytes: ByteArray, mirror: Boolean): ByteArray = runCatching {
        var b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val s = info.size; val m = max(s.width, s.height)
            if (m > MAX_SIDE) { val k = MAX_SIDE.toFloat() / m; d.setTargetSize((s.width * k).roundToInt(), (s.height * k).roundToInt()) }
        }
        if (mirror) b = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { preScale(-1f, 1f) }, true)
        ByteArrayOutputStream().use { o -> b.compress(Bitmap.CompressFormat.JPEG, 95, o); o.toByteArray() }
    }.getOrDefault(bytes)

    fun decode(bytes: ByteArray): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE; d.isMutableRequired = false }
    }.getOrNull()
}

// MARK: filters (iOS EditFilter, as colour matrices)

enum class EditFilter(val title: String, val vig: Float = 0f) {
    none(L.s(R.string.s0462)), vivid(L.s(R.string.s0686)), warm(L.s(R.string.s0694)), cool(L.s(R.string.s0453)), mono(L.s(R.string.s0080)), fade(L.s(R.string.s0458)),
    chrome(L.s(R.string.s0815)), dramatic(L.s(R.string.s0696), 0.55f), sepia(L.s(R.string.s0473)), vignette(L.s(R.string.s0141), 0.8f);

    fun matrix(): FloatArray {
        val m = AColorMatrix()
        fun contrast(c: Float, bright: Float = 0f) = AColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, 128f * (1 - c) + bright * 255f, 0f, c, 0f, 0f, 128f * (1 - c) + bright * 255f,
            0f, 0f, c, 0f, 128f * (1 - c) + bright * 255f, 0f, 0f, 0f, 1f, 0f))
        fun sat(s: Float) = AColorMatrix().apply { setSaturation(s) }
        when (this) {
            none, vignette -> {}
            vivid -> { m.postConcat(sat(1.45f)); m.postConcat(contrast(1.08f)) }
            warm -> m.setScale(1.10f, 1.02f, 0.86f, 1f)
            cool -> m.setScale(0.88f, 1f, 1.12f, 1f)
            mono -> { m.postConcat(sat(0f)); m.postConcat(contrast(1.15f)) }
            fade -> { m.postConcat(sat(0.75f)); m.postConcat(AColorMatrix(floatArrayOf(0.82f, 0f, 0f, 0f, 30f, 0f, 0.82f, 0f, 0f, 30f, 0f, 0f, 0.82f, 0f, 34f, 0f, 0f, 0f, 1f, 0f))) }
            chrome -> { m.postConcat(sat(1.25f)); m.postConcat(contrast(1.18f)) }
            dramatic -> { m.postConcat(sat(0.85f)); m.postConcat(contrast(1.35f, -0.03f)) }
            sepia -> m.set(floatArrayOf(
                0.393f * 0.85f + 0.15f, 0.769f * 0.85f, 0.189f * 0.85f, 0f, 0f,
                0.349f * 0.85f, 0.686f * 0.85f + 0.15f, 0.168f * 0.85f, 0f, 0f,
                0.272f * 0.85f, 0.534f * 0.85f, 0.131f * 0.85f + 0.15f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
        }
        return m.array
    }
}

// MARK: overlays (iOS EditOverlay)

data class EditOverlay(val id: String = UUID.randomUUID().toString(), val emoji: Boolean, val text: String, val style: Int = 0, val color: Int = 0,
                       val highlight: Boolean = false, val cx: Float = 0.5f, val cy: Float = 0.45f, val scale: Float = 1f, val angle: Float = 0f) {
    companion object {
        val styles = listOf(L.s(R.string.s0755), L.s(R.string.s0759), L.s(R.string.s0692), L.s(R.string.s0819))
        val colors = listOf(Color.White, Color.Black, Color(0xFFFF3B30), Color(0xFFFF9500), Color(0xFFFFCC00), Color(0xFF34C759),
            Color(0xFF32ADE6), Color(0xFF007AFF), Color(0xFFAF52DE), Color(0xFFFF2D55))
        fun weight(style: Int) = when (style) { 1 -> 900; 2 -> 700; else -> if (style == 3) 400 else 500 }
        fun family(style: Int) = if (style == 3) FontFamily.Serif else FontFamily.SansSerif
        fun typeface(style: Int): Typeface = Typeface.create(if (style == 3) Typeface.SERIF else Typeface.SANS_SERIF, weight(style), false)
    }
    fun basePx(canvasW: Float) = canvasW * (if (emoji) 0.2f else 0.075f)
    fun fg() = if (highlight && !emoji) (if (color == 0) Color.Black else Color.White) else colors[color]
}

class InkStroke(val color: Int, val points: List<Offset>)   // normalized 0…1

enum class CropAspect(private val titleId: Int, private val fixed: String?, val ratio: Float?) { original(R.string.s0239, null, null), square(R.string.s0926, null, 1f), p45(0, "4:5", 0.8f), story(0, "9:16", 9f / 16f), wide(0, "16:9", 16f / 9f);
    val title: String get() = fixed ?: L.s(titleId) }

private val EMOJIS = listOf("😀","😂","🥹","😍","🥰","😎","🤩","🥳","😜","🤔","😴","😭","😡","🤯","🥶","😱","🤝","👍","👎","👏","🙌","🙏","💪","👀","🫶",
    "❤️","🧡","💛","💚","💙","💜","🖤","🤍","💔","🔥","✨","⭐️","🌙","☀️","🌈","⚡️","❄️","🎉","🎂","🎁","🎈","🏆","⚽️","🎮","🎧","📸","🚗","✈️","🏠",
    "🌴","🌹","🌸","🍕","🍔","☕️","🍰","🍉","🐱","🐶","🦁","🐼","🦋","👑","💎","💯","✅","❌","❓","❗️","😇","🤲","🕋")

private fun buildSource(orig: Bitmap, turns: Int, aspect: CropAspect): Bitmap {
    var b = if (turns == 0) orig else Bitmap.createBitmap(orig, 0, 0, orig.width, orig.height, Matrix().apply { postRotate(90f * turns) }, true)
    aspect.ratio?.let { r ->
        val w = min(b.width.toFloat(), b.height * r); val h = w / r
        b = Bitmap.createBitmap(b, ((b.width - w) / 2).roundToInt().coerceAtLeast(0), ((b.height - h) / 2).roundToInt().coerceAtLeast(0),
            w.roundToInt().coerceAtMost(b.width), h.roundToInt().coerceAtMost(b.height))
    }
    return b
}

@Composable
fun MediaEditor(media: CapturedMedia, sendTitle: String, onRetake: () -> Unit, onSend: (CapturedMedia, String) -> Unit) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val isVideo = media is CapturedMedia.Video
    var original by remember { mutableStateOf<Bitmap?>(null) }
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var videoAspect by remember { mutableFloatStateOf(9f / 16f) }
    var filter by remember { mutableStateOf(EditFilter.none) }
    var filterName by remember { mutableStateOf<String?>(null) }
    val overlays = remember { mutableStateListOf<EditOverlay>() }
    val strokes = remember { mutableStateListOf<InkStroke>() }
    var live by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var brush by remember { mutableIntStateOf(2) }
    var tool by remember { mutableStateOf("none") }        // none · draw · crop
    var turns by remember { mutableIntStateOf(0) }
    var aspect by remember { mutableStateOf(CropAspect.original) }
    var caption by remember { mutableStateOf("") }
    var editingText by remember { mutableStateOf<EditOverlay?>(null) }
    var showEmoji by remember { mutableStateOf(false) }
    var canvasPx by remember { mutableStateOf(IntSize.Zero) }
    var dragging by remember { mutableStateOf<String?>(null) }
    var overTrash by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableStateOf<Float?>(null) }   // 1.9: video export 0…1
    var videoFailed by remember { mutableStateOf(false) }
    var exportJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(media) {
        when (media) {
            is CapturedMedia.Photo -> original = withContext(Dispatchers.Default) { EditorImage.decode(media.data) }
            is CapturedMedia.Video -> withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                runCatching {
                    r.setDataSource(media.file.absolutePath)
                    val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toFloatOrNull() ?: 0f
                    val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toFloatOrNull() ?: 0f
                    val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    if (w > 0 && h > 0) videoAspect = if (rot % 180 != 0) h / w else w / h
                }
                runCatching { r.release() }
            }
        }
    }
    LaunchedEffect(original, turns, aspect) {
        val o = original ?: return@LaunchedEffect
        source = withContext(Dispatchers.Default) { buildSource(o, turns, aspect) }
    }
    fun setFilter(f: EditFilter) {
        filter = f; filterName = f.title
        scope.launch { delay(900); if (filter == f) filterName = null }
    }
    fun commitText(o: EditOverlay?) {
        editingText = null
        o ?: return
        val t = o.text.trim()
        val i = overlays.indexOfFirst { it.id == o.id }
        if (i >= 0) { if (t.isEmpty()) overlays.removeAt(i) else overlays[i] = o } else if (t.isNotEmpty()) overlays.add(o)
    }
    fun finish() {
        if (exporting) return
        when (media) {
            is CapturedMedia.Video -> {
                val ov = overlays.toList(); val ink = strokes.toList(); val f = filter; val cw = canvasPx.width.toFloat()
                val tr = turns; val asp = aspect.ratio
                if (!VideoExport.hasEdits(f, ov, ink, tr, asp)) { onSend(media, caption.trim()); return }
                exporting = true; exportProgress = 0f
                exportJob = scope.launch {
                    val out = runCatching { VideoExport.export(ctx, media.file, f, ov, ink, cw, tr, asp) { exportProgress = it } }
                    exporting = false; exportProgress = null; exportJob = null
                    out.onSuccess { onSend(CapturedMedia.Video(it), caption.trim()) }
                        .onFailure { if (it !is kotlinx.coroutines.CancellationException) videoFailed = true }
                }
            }
            is CapturedMedia.Photo -> {
                val s = source ?: return
                exporting = true
                val ov = overlays.toList(); val ink = strokes.toList(); val f = filter; val cw = canvasPx.width.toFloat()
                scope.launch {
                    val jpeg = withContext(Dispatchers.Default) { runCatching { flatten(s, f, ov, ink, cw) }.getOrNull() }
                    exporting = false
                    if (jpeg != null) onSend(CapturedMedia.Photo(jpeg), caption.trim())
                }
            }
        }
    }
    BackHandler { when { editingText != null -> commitText(editingText); tool != "none" -> tool = "none"; else -> onRetake() } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // canvas, fitted between the chrome bars
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(top = 60.dp, bottom = 70.dp), contentAlignment = Alignment.Center) {
            // 1.9.2: a video's frame is rotated (quarter turns) and centre-cropped to the preset, like the photo
            val videoRotAr = if (turns % 2 == 1) 1f / videoAspect else videoAspect
            val ar = if (isVideo) (aspect.ratio ?: videoRotAr) else source?.let { it.width.toFloat() / max(1, it.height) } ?: 0.75f
            val boxAr = maxWidth / maxHeight
            val w = if (boxAr > ar) maxHeight * ar else maxWidth
            val h = if (boxAr > ar) maxHeight else maxWidth / ar
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(Modifier.size(w, h).clipToBounds().onSizeChanged { canvasPx = it }
                    .pointerInput(tool) {
                        if (tool != "none") return@pointerInput
                        var dx = 0f
                        detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
                            if (kotlin.math.abs(dx) > 50.dp.toPx()) {
                                val n = EditFilter.entries.size
                                setFilter(EditFilter.entries[(filter.ordinal + (if (dx < 0) 1 else n - 1)) % n])
                            }
                        }) { _, d -> dx += d }
                    }) {
                    when (media) {
                        is CapturedMedia.Video -> {
                            // 1.9: TextureView, so the filter preview can be drawn on it (RenderEffect, Android 12+)
                            val player = remember { android.media.MediaPlayer() }
                            DisposableEffect(Unit) { onDispose { runCatching { player.release() } } }
                            val fx = if (android.os.Build.VERSION.SDK_INT >= 31 && filter != EditFilter.none && filter != EditFilter.vignette)
                                android.graphics.RenderEffect.createColorFilterEffect(AColorFilter(filter.matrix())).asComposeRenderEffect() else null
                            AndroidView({ c ->
                                android.view.TextureView(c).apply {
                                    surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                                        override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                                            runCatching {
                                                player.reset(); player.setDataSource(media.file.absolutePath); player.setSurface(android.view.Surface(st))
                                                player.isLooping = true; player.setOnPreparedListener { it.start() }; player.prepareAsync()
                                            }
                                        }
                                        override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {}
                                        override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean { runCatching { player.stop() }; return true }
                                        override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
                                    }
                                }
                            }, run {
                                // the rotated frame covers the cropped box; the view is laid out unrotated, then turned
                                val coverW = if (videoRotAr > ar) h * videoRotAr else w
                                val coverH = if (videoRotAr > ar) h else w / videoRotAr
                                val odd = turns % 2 == 1
                                Modifier.wrapContentSize(unbounded = true).requiredSize(if (odd) coverH else coverW, if (odd) coverW else coverH)
                                    .graphicsLayer { renderEffect = fx; rotationZ = 90f * turns }
                            })
                            if (filter.vig > 0) Canvas(Modifier.fillMaxSize()) {
                                drawRect(Brush.radialGradient(0f to Color.Transparent, 0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = filter.vig),
                                    center = center, radius = kotlin.math.hypot(size.width, size.height) / 2))
                            }
                        }
                        is CapturedMedia.Photo -> source?.let { s ->
                            val img = remember(s) { s.asImageBitmap() }
                            Image(img, null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize(),
                                colorFilter = if (filter == EditFilter.none || filter == EditFilter.vignette) null else ColorFilter.colorMatrix(ColorMatrix(filter.matrix())))
                            if (filter.vig > 0) Canvas(Modifier.fillMaxSize()) {
                                drawRect(Brush.radialGradient(0f to Color.Transparent, 0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = filter.vig),
                                    center = center, radius = kotlin.math.hypot(size.width, size.height) / 2))
                            }
                        }
                    }
                    // ink
                    Canvas(Modifier.fillMaxSize().pointerInput(tool) {
                        if (tool != "draw") return@pointerInput
                        detectDragGestures(onDragStart = { p -> live = listOf(Offset(p.x / size.width, p.y / size.height)) },
                            onDragEnd = { if (live.size > 1) strokes.add(InkStroke(brush, live)); live = emptyList() },
                            onDragCancel = { live = emptyList() }) { ch, _ ->
                            live = live + Offset(ch.position.x / size.width, ch.position.y / size.height)
                        }
                    }) {
                        fun draw(c: Int, pts: List<Offset>) {
                            if (pts.size < 2) return
                            val p = Path().apply { moveTo(pts[0].x * size.width, pts[0].y * size.height); pts.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) } }
                            drawPath(p, EditOverlay.colors[c], style = Stroke(size.width * 0.02f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                        strokes.forEach { draw(it.color, it.points) }
                        draw(brush, live)
                    }
                    // overlays
                    val cw = canvasPx.width.toFloat(); val chh = canvasPx.height.toFloat()
                    overlays.forEach { o ->
                        key(o.id) {
                            var lay by remember { mutableStateOf(IntSize.Zero) }
                            Box(Modifier
                                .offset { IntOffset((o.cx * cw - lay.width / 2f).roundToInt(), (o.cy * chh - lay.height / 2f).roundToInt()) }
                                .onSizeChanged { lay = it }
                                .pointerInput(o.id, tool) {
                                    if (tool != "none") return@pointerInput
                                    awaitEachGesture {
                                        val down = awaitFirstDown()
                                        var moved = false
                                        val t0 = System.currentTimeMillis()
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            if (ev.changes.none { it.pressed }) break
                                            val pan = ev.calculatePan(); val zoom = ev.calculateZoom(); val rot = ev.calculateRotation()
                                            if (pan != Offset.Zero || zoom != 1f || rot != 0f) {
                                                moved = true; dragging = o.id
                                                val i = overlays.indexOfFirst { it.id == o.id }
                                                if (i >= 0) {
                                                    val cur = overlays[i]
                                                    val ny = (cur.cy + pan.y / chh).coerceIn(0f, 1f)
                                                    overlays[i] = cur.copy(cx = (cur.cx + pan.x / cw).coerceIn(0f, 1f), cy = ny,
                                                        scale = (cur.scale * zoom).coerceIn(0.3f, 6f), angle = cur.angle + rot)
                                                    overTrash = ny > 0.9f
                                                }
                                            }
                                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                                        }
                                        if (!moved && System.currentTimeMillis() - t0 < 400 && !o.emoji) editingText = overlays.firstOrNull { it.id == o.id }
                                        if (overTrash) overlays.removeAll { it.id == o.id }
                                        dragging = null; overTrash = false
                                        down.consume()
                                    }
                                }
                                .graphicsLayer(scaleX = o.scale, scaleY = o.scale, rotationZ = o.angle)) {
                                OverlayLabel(o, cw)
                            }
                        }
                    }
                    filterName?.let { Text(it, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.Center),
                        style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.6f), blurRadius = 8f))) }
                }
            }
        }

        // chrome: tools on the left, ✕ on the top right (WhatsApp in Arabic)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    when (tool) {
                        "draw" -> { GlassCircleButton(PMIcon.undo, L.s(R.string.s0488), tint = Color.White) { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) }
                            GlassCircleButton(PMIcon.check, L.s(R.string.s0584), tint = Color.White) { tool = "none" } }
                        "crop" -> GlassCircleButton(PMIcon.check, L.s(R.string.s0584), tint = Color.White) { tool = "none" }
                        else -> {
                            GlassCircleButton(PMIcon.textFormat, L.s(R.string.s1015), tint = Color.White) { editingText = EditOverlay(emoji = false, text = "") }
                            GlassCircleButton(PMIcon.smile, L.s(R.string.s0989), tint = Color.White) { showEmoji = true }
                            GlassCircleButton(PMIcon.scribble, L.s(R.string.s0713), tint = Color.White) { tool = "draw" }
                            GlassCircleButton(PMIcon.cropRotate, L.s(R.string.s0800), tint = Color.White) { tool = "crop" }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    GlassCircleButton(PMIcon.close, L.s(R.string.s0702), tint = Color.White) { onRetake() }
                }
                if (tool == "draw") ColorRow(brush) { brush = it }
                Spacer(Modifier.weight(1f))
                when {
                    dragging != null -> Box(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp).size(if (overTrash) 70.dp else 56.dp)
                        .glass(CircleShape), contentAlignment = Alignment.Center) { Glyph(PMIcon.trash, if (overTrash) PM.danger else Color.White, Modifier.size(26.dp)) }
                    tool == "crop" -> Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CropAspect.entries.forEach { a ->
                                Text(a.title, color = if (aspect == a) PM.accent else Color.White, fontSize = 13.sp,
                                    fontWeight = if (aspect == a) FontWeight.SemiBold else FontWeight.Normal,
                                    modifier = Modifier.glass(RoundedCornerShape(50)).clickable { aspect = a }.padding(horizontal = 12.dp, vertical = 8.dp))
                            }
                        }
                        Row(Modifier.glass(RoundedCornerShape(50)).clickable { turns = (turns + 1) % 4 }.padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Glyph(PMIcon.refresh, Color.White, Modifier.size(16.dp)); Text(L.s(R.string.s0487), color = Color.White, fontSize = 14.sp, modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                    else -> CompositionLocalProvider(LocalLayoutDirection provides io.github.za7ef.projectm.core.L.dir) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(Modifier.weight(1f).glass(RoundedCornerShape(22.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
                                if (caption.isEmpty()) Text(L.s(R.string.s0090), color = Color.White.copy(alpha = 0.5f), fontSize = 16.sp)
                                BasicTextField(caption, { caption = it }, maxLines = 4, cursorBrush = SolidColor(PM.accent),
                                    textStyle = TextStyle(color = Color.White, fontSize = 16.sp, textDirection = androidx.compose.ui.text.style.TextDirection.Content),
                                    modifier = Modifier.fillMaxWidth())
                            }
                            Row(Modifier.clip(RoundedCornerShape(50)).background(PM.accent).clickable(enabled = !exporting) { finish() }
                                .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Glyph(PMIcon.send, Color.White, Modifier.size(16.dp))
                                Text(sendTitle, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                }
            }
        }
        editingText?.let { e -> TextEditLayer(e) { commitText(it) } }
        if (exporting) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
            val p = exportProgress
            if (p == null) CircularProgressIndicator(color = Color.White)
            else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // 1.9: video export progress
                CircularProgressIndicator(progress = { p.coerceIn(0f, 1f) }, color = Color.White, trackColor = Color.White.copy(alpha = 0.2f), modifier = Modifier.size(56.dp))
                Text(L.s(R.string.s0641, (p * 100).roundToInt()), color = Color.White, fontSize = 15.sp)
                Text(L.s(R.string.s0152), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.glass(RoundedCornerShape(50)).clickable { exportJob?.cancel(); exportJob = null; exporting = false; exportProgress = null }
                        .padding(horizontal = 18.dp, vertical = 9.dp))
            }
        }
        if (videoFailed) GlassAlertDialog(onDismissRequest = { videoFailed = false },
            title = { Text(L.s(R.string.s0546)) },
            text = { Text(L.s(R.string.s0851)) },
            confirmButton = { androidx.compose.material3.TextButton({ videoFailed = false; onSend(media, caption.trim()) }) { Text(L.s(R.string.s0117)) } },
            dismissButton = { androidx.compose.material3.TextButton({ videoFailed = false }) { Text(L.s(R.string.s0152)) } })
    }
    if (showEmoji) Dialog({ showEmoji = false }) {
        Box(Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(RoundedCornerShape(24.dp)).background(GlassSheet.color)) {
            LazyVerticalGrid(GridCells.Fixed(7), contentPadding = PaddingValues(12.dp)) {
                items(EMOJIS) { e -> Text(e, fontSize = 32.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(4.dp).clickable { overlays.add(EditOverlay(emoji = true, text = e, cy = 0.5f)); showEmoji = false }) }
            }
        }
    }
}

@Composable
private fun ColorRow(selected: Int, pick: (Int) -> Unit) {
    Row(Modifier.padding(top = 6.dp).fillMaxWidth().wrapContentWidth().glass(RoundedCornerShape(50)).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EditOverlay.colors.forEachIndexed { i, c ->
            Box(Modifier.size(26.dp).clip(CircleShape).background(c).border(if (selected == i) 3.dp else 1.dp, Color.White, CircleShape).clickable { pick(i) })
        }
    }
}

/** One overlay on the canvas (sizes follow the canvas width, like iOS OverlayLabel). */
@Composable
private fun OverlayLabel(o: EditOverlay, canvasW: Float) {
    val d = LocalDensity.current
    val base = o.basePx(max(canvasW, 1f))
    val fs = with(d) { base.toSp() }
    val bg = EditOverlay.colors[o.color]
    Text(o.text, color = o.fg(), fontSize = fs, lineHeight = fs * 1.15f, textAlign = TextAlign.Center,
        fontWeight = FontWeight(EditOverlay.weight(o.style)), fontFamily = EditOverlay.family(o.style),
        style = TextStyle(shadow = if (o.highlight || o.emoji) null else Shadow(Color.Black.copy(alpha = 0.45f), blurRadius = 4f),
            textDirection = androidx.compose.ui.text.style.TextDirection.Content),
        modifier = Modifier.then(if (o.highlight && !o.emoji) Modifier.clip(RoundedCornerShape(with(d) { (base * 0.3f).toDp() })).background(bg)
            .padding(horizontal = with(d) { (base * 0.35f).toDp() }, vertical = with(d) { (base * 0.12f).toDp() }) else Modifier))
}

/** iOS TextEditLayer. */
@Composable
private fun TextEditLayer(start: EditOverlay, done: (EditOverlay?) -> Unit) {
    var o by remember { mutableStateOf(start) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).pointerInput(Unit) { detectTapGestures { done(o) } }.statusBarsPadding().imePadding()) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.s(R.string.s0584), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(PM.accent).clickable { done(o) }.padding(horizontal = 18.dp, vertical = 9.dp))
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(44.dp).clip(CircleShape).background(if (o.highlight) Color.White else Color.White.copy(alpha = 0.15f)).clickable { o = o.copy(highlight = !o.highlight) },
                        contentAlignment = Alignment.Center) { Text("A", color = if (o.highlight) Color.Black else Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                }
            }
            Spacer(Modifier.weight(1f))
            val bg = EditOverlay.colors[o.color]
            BasicTextField(o.text, { o = o.copy(text = it) }, cursorBrush = SolidColor(if (o.highlight) o.fg() else Color.White),
                textStyle = TextStyle(color = o.fg(), fontSize = 30.sp, textAlign = TextAlign.Center, fontWeight = FontWeight(EditOverlay.weight(o.style)),
                    fontFamily = EditOverlay.family(o.style), textDirection = androidx.compose.ui.text.style.TextDirection.Content),
                modifier = Modifier.padding(horizontal = 24.dp).focusRequester(focus).widthIn(min = 40.dp)
                    .then(if (o.highlight) Modifier.clip(RoundedCornerShape(10.dp)).background(bg) else Modifier).padding(horizontal = 12.dp, vertical = 6.dp))
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EditOverlay.styles.forEachIndexed { i, t ->
                    Text(t, color = if (o.style == i) PM.accent else Color.White, fontSize = 15.sp, fontWeight = FontWeight(EditOverlay.weight(i)), fontFamily = EditOverlay.family(i),
                        modifier = Modifier.glass(RoundedCornerShape(50)).clickable { o = o.copy(style = i) }.padding(horizontal = 12.dp, vertical = 8.dp))
                }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditOverlay.colors.forEachIndexed { i, c ->
                        Box(Modifier.size(26.dp).clip(CircleShape).background(c).border(if (o.color == i) 3.dp else 1.dp, Color.White, CircleShape).clickable { o = o.copy(color = i) })
                    }
                }
            }
        }
    }
}

// MARK: flatten

/** Filter + ink + overlays drawn into a new bitmap at full size, then a fresh JPEG (no metadata). */
private fun flatten(src: Bitmap, f: EditFilter, overlays: List<EditOverlay>, ink: List<InkStroke>, canvasW: Float): ByteArray {
    val w = src.width; val h = src.height
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = ACanvas(out)
    c.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { if (f != EditFilter.none && f != EditFilter.vignette) colorFilter = AColorFilter(f.matrix()) })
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
        val padX = if (o.highlight && !o.emoji) base * 0.35f else 0f; val padY = if (o.highlight && !o.emoji) base * 0.12f else 0f
        val bw = layout.width + padX * 2; val bh = layout.height + padY * 2
        c.save()
        c.translate(o.cx * w, o.cy * h); c.rotate(o.angle); c.scale(o.scale, o.scale)
        c.translate(-bw / 2f, -bh / 2f)
        if (o.highlight && !o.emoji) c.drawRoundRect(0f, 0f, bw, bh, base * 0.3f, base * 0.3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = EditOverlay.colors[o.color].toArgb() })
        c.translate(padX, padY)
        layout.draw(c)
        c.restore()
    }
    return ByteArrayOutputStream().use { o -> out.compress(Bitmap.CompressFormat.JPEG, 92, o); o.toByteArray() }
}
