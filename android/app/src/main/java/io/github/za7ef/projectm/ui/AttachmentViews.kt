@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
// Copyright © 2026 za7ef
// Attachment bubbles and viewers, like iOS AttachmentViews.swift / LocationViews.swift:
// photo/video tiles (240 wide, blurred thumbnail until downloaded), file rows, voice notes with a waveform,
// location cards, a full-screen viewer (pinch to zoom, save to the gallery, share), and the location sheet.
// Maps: Android has no map view without Google Play Services or third-party code, so the location card is
// drawn by the app and «فتح في الخرائط» hands the point to the map app on the phone.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.VoicePlayer
import io.github.za7ef.projectm.data.Attachment
import io.github.za7ef.projectm.data.AttachmentKind
import io.github.za7ef.projectm.data.ChatMessage
import io.github.za7ef.projectm.data.ChatStatus
import io.github.za7ef.projectm.data.attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

fun byteCount(n: Int): String = when {
    n >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", n / 1048576.0)
    n >= 1024 -> "${n / 1024} KB"
    else -> "$n B"
}

fun durationText(sec: Double): String { val s = sec.toInt(); return "%d:%02d".format(s / 60, s % 60) }

/** Content of a bubble that carries an attachment (the caption is drawn by the bubble below it). */
@Composable
fun AttachmentContent(core: Core, peer: String, m: ChatMessage, flush: Boolean = false, onOpen: (File, AttachmentKind) -> Unit) {   // onOpen last: trailing-lambda callers
    val a = m.attachment ?: return
    val ctx = LocalContext.current
    val downloading by core.downloading.collectAsStateWithLifecycle()
    val busy = m.id in downloading
    val transfers by core.transfer.collectAsStateWithLifecycle()
    val prog = transfers[m.id]   // 1.7.2: live upload/download progress
    val local = remember(a.localFile, busy) { core.localFile(m) }
    val fg = Color.White
    when (a.kind) {
        AttachmentKind.image, AttachmentKind.video -> MediaTile(a, local, busy, flush,
            time = if (flush && m.text.isEmpty()) java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(m.date)) else null,
            own = m.outgoing, upload = if (m.outgoing) prog else null, failedOut = m.outgoing && m.status == ChatStatus.failed,
            down = if (!m.outgoing) prog else null, onStopDown = { core.cancelTransfer(m.id) }) {
            when {
                m.outgoing && prog != null -> core.cancelTransfer(m.id)               // 1.9.13: ring tap = stop
                m.outgoing && m.status == ChatStatus.failed -> core.retry(m.id, peer)  // retry
                local != null -> onOpen(local, a.kind)
                !m.outgoing -> core.download(m.id, peer)
            }
        }
        AttachmentKind.file -> Row(Modifier.widthIn(max = 250.dp).clip(RoundedCornerShape(12.dp)).clickable {
            when {
                prog != null -> core.cancelTransfer(m.id)
                m.outgoing && m.status == ChatStatus.failed -> core.retry(m.id, peer)   // 1.9.13
                local != null -> openExternally(ctx, local, a.mime)
                else -> core.download(m.id, peer)
            }
        }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            // 1.7.2: WhatsApp-style. A real progress ring with a stop square while uploading/downloading
            Box(Modifier.size(44.dp).glass(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                if (prog != null) {
                    CircularProgressIndicator(progress = { prog.toFloat().coerceAtLeast(0.03f) }, modifier = Modifier.size(32.dp),
                        color = fg, strokeWidth = 3.dp, trackColor = fg.copy(alpha = 0.25f))
                    Box(Modifier.size(10.dp).background(fg, RoundedCornerShape(2.dp)))
                } else if (busy) CircularProgressIndicator(Modifier.size(22.dp), color = fg, strokeWidth = 2.dp)
                else if (local == null) Glyph(PMIcon.download, fg, Modifier.size(24.dp))
                else Text(fileEmoji(a.name, a.mime), fontSize = 22.sp)
            }
            Column(Modifier.padding(start = 10.dp)) {
                Text(a.name ?: L.s(R.string.s0994), color = fg, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val ext = (a.name ?: "").substringAfterLast('.', "").uppercase()
                val line = if (prog != null) byteCount((a.size * prog).toLong().toInt()) + L.s(R.string.s0014) + byteCount(a.size)
                    else byteCount(a.size) + (if (ext.isNotEmpty()) " · $ext" else "") + (if (a.failed == true) L.s(R.string.s0006) else "")
                Text(line, color = fg.copy(alpha = 0.75f), fontSize = 12.sp)
            }
        }
        AttachmentKind.voice -> VoiceNote(core, peer, m, a, local, busy)
        AttachmentKind.location -> LocationCard(a)
        AttachmentKind.sticker -> if (local == null && !busy && a.failed == true) {
            // 1.9.5: failed / gone from the server: a retry tile instead of an endless spinner
            Column(Modifier.size(width = 130.dp, height = 110.dp).glass(RoundedCornerShape(18.dp)).clickable { core.download(m.id, peer) },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Glyph(PMIcon.refresh, PM.secondary, Modifier.size(26.dp))
                Text(L.s(R.string.x015), color = PM.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
        } else StickerTile(local) { if (local == null && !busy && a.failed != true) core.download(m.id, peer) }
        AttachmentKind.gif -> GifTile(a, local, busy) { if (local == null) core.download(m.id, peer) }
    }
}

/** 1.8: a sticker has no bubble (iOS 2.8): 160 dp, transparent PNG/WebP. */
@Composable
fun StickerTile(local: File?, size: androidx.compose.ui.unit.Dp = 160.dp, fetch: () -> Unit) {
    val img: ImageBitmap? by produceState<ImageBitmap?>(null, local) {
        value = local?.let { f -> withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() } }
    }
    LaunchedEffect(local) { if (local == null) fetch() }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        val i = img
        if (i != null) Image(i, L.s(R.string.s0989), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else CircularProgressIndicator(Modifier.size(24.dp), color = PM.secondary, strokeWidth = 2.dp)
    }
}

/** 1.8: an animated GIF loops muted inside the bubble like a photo (AnimatedImageDrawable, API 28+). */
@Composable
fun GifTile(a: Attachment, local: File?, busy: Boolean, w: androidx.compose.ui.unit.Dp = 240.dp, onTap: () -> Unit = {}) {
    val aspect = if ((a.width ?: 0) > 0 && (a.height ?: 0) > 0) (a.width!!.toFloat() / a.height!!).coerceIn(0.5f, 2f) else 1f
    val thumb = remember(a.thumb) { a.thumb?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() } }
    Box(Modifier.width(w).height(w / aspect).clip(RoundedCornerShape(15.dp)).background(PM.surface2).clickable(onClick = onTap), contentAlignment = Alignment.Center) {
        if (local != null) AnimatedGif(local, Modifier.fillMaxSize())
        else {
            thumb?.let { Image(it, null, Modifier.fillMaxSize().blur(6.dp), contentScale = ContentScale.Crop) }
            if (busy) Box(Modifier.size(54.dp).glass(CircleShape), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(26.dp), color = Color.White, strokeWidth = 2.5.dp)
            } else Text("GIF", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.glass(RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 8.dp))
        }
    }
}

@Composable
fun AnimatedGif(file: File, modifier: Modifier = Modifier) {
    androidx.compose.ui.viewinterop.AndroidView({ c ->
        android.widget.ImageView(c).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
    }, modifier, update = { v ->
        if (v.tag != file.path) {
            v.tag = file.path
            runCatching {
                val d = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(file))
                v.setImageDrawable(d)
                (d as? android.graphics.drawable.AnimatedImageDrawable)?.apply { repeatCount = android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE; start() }
            }
        }
    })
}

@Composable
private fun MediaTile(a: Attachment, local: File?, busy: Boolean, flush: Boolean = false, time: String? = null,
                      own: Boolean = false, upload: Double? = null, failedOut: Boolean = false,
                      down: Double? = null, onStopDown: () -> Unit = {}, onTap: () -> Unit) {
    val aspect = if ((a.width ?: 0) > 0 && (a.height ?: 0) > 0) (a.width!!.toFloat() / a.height!!).coerceIn(0.5f, 2f) else 4f / 3f
    val full: ImageBitmap? by produceState<ImageBitmap?>(null, local, a.kind) {
        value = if (a.kind == AttachmentKind.image && local != null) withContext(Dispatchers.IO) {
            runCatching { io.github.za7ef.projectm.core.MediaPrep.decode(local.readBytes(), 720)?.asImageBitmap() }.getOrNull()
        } else null
    }
    val thumb = remember(a.thumb) { a.thumb?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() } }
    // 1.9.5: flush = the photo is the bubble (edge to edge, the bubble shape clips it), like WhatsApp
    val w = if (flush) 256.dp else 240.dp
    Box(Modifier.width(w).height(w / aspect).then(if (flush) Modifier else Modifier.clip(RoundedCornerShape(15.dp))).background(PM.surface2).clickable(onClick = onTap),
        contentAlignment = Alignment.Center) {
        // the time on the photo, over a soft shadow (physical right; a video's duration sits on the left)
        if (time != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(34.dp)
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.35f)))))
        if (time != null) Text(time, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium,
            style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.6f), blurRadius = 4f)),
            modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 6.dp))
        val img = full
        when {
            img != null -> {
                Image(img, null, Modifier.fillMaxSize().tiltParallax(), contentScale = ContentScale.Crop)
                val ctx = LocalContext.current
                val live = remember(a.liveLocal) { io.github.za7ef.projectm.data.MediaFiles.existing(ctx, a.liveLocal) }
                if (live != null) LiveOverlay(a.liveId ?: live.name, live)
            }
            thumb != null -> Image(thumb, null, Modifier.fillMaxSize().then(if (a.kind == AttachmentKind.image && !own) Modifier.blur(8.dp) else Modifier),
                contentScale = ContentScale.Crop)
        }
        when {
            upload != null -> GlassRing(upload, "✕", onClick = onTap)   // 1.9.13 upload ring (tap = stop)
            failedOut -> GlassRing(null, "↻", onClick = onTap)
            busy -> if (down != null) GlassRing(down, "■", onClick = onStopDown) else Box(Modifier.size(54.dp).glass(CircleShape, tint = Color.White.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(26.dp), color = Color.White, strokeWidth = 2.5.dp)
            }
            a.kind == AttachmentKind.video && local != null -> Box(Modifier.size(54.dp).glass(CircleShape), contentAlignment = Alignment.Center) {
                Glyph(PMIcon.play, Color.White, Modifier.size(22.dp))
            }
            local == null && !own -> Row(Modifier.glass(RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.download, Color.White, Modifier.size(14.dp))
                Text(" " + byteCount(a.size) + if (a.failed == true) L.s(R.string.s0004) else "", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (a.kind == AttachmentKind.video) a.duration?.let { d ->
            Text(durationText(d), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).glass(RoundedCornerShape(50)).padding(horizontal = 7.dp, vertical = 3.dp))
        }
    }
}

@Composable
private fun VoiceNote(core: Core, peer: String, m: ChatMessage, a: Attachment, local: File?, busy: Boolean) {
    val playingId by VoicePlayer.playingId
    val progress by VoicePlayer.progress
    val playing = playingId == m.id
    val up = core.transfer.collectAsStateWithLifecycle().value[m.id]   // 1.9.13: upload progress
    val bars = remember(a.waveform) { (a.waveform?.takeIf { it.isNotEmpty() } ?: List(40) { 60 }).map { it / 255f } }
    // waveform reads left to right like audio, whatever the layout direction
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.width(204.dp).padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(CircleShape).clickable {
                when {
                    m.outgoing && up != null -> core.cancelTransfer(m.id)                    // 1.9.13: stop the upload
                    m.outgoing && m.status == ChatStatus.failed -> core.retry(m.id, peer)
                    local != null -> VoicePlayer.toggle(m.id, local)
                    else -> core.download(m.id, peer)
                }
            }, contentAlignment = Alignment.Center) {
                if (m.outgoing && up != null) {
                    CircularProgressIndicator(progress = { up.toFloat().coerceAtLeast(0.03f) }, modifier = Modifier.size(26.dp),
                        color = Color.White, strokeWidth = 2.5.dp, trackColor = Color.White.copy(alpha = 0.3f))
                    Box(Modifier.size(8.dp).background(Color.White, RoundedCornerShape(2.dp)))
                } else if (m.outgoing && m.status == ChatStatus.failed) Text("↻", color = Color.White, fontSize = 18.sp)
                else if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                else Glyph(if (local == null) PMIcon.download else if (playing) PMIcon.pause else PMIcon.play, Color.White, Modifier.size(18.dp))
            }
            Waveform(bars, Color.White.copy(alpha = 0.45f), Modifier.width(130.dp).height(26.dp).padding(start = 4.dp),
                progress = if (playing) progress else -1f, playedColor = Color.White)
            Text(durationText(a.duration ?: 0.0), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                maxLines = 1, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

/** 1.7.7: real OpenStreetMap snapshot (own tile code), like the iOS map card. Tap opens the full-screen map. */
@Composable
private fun LocationCard(a: Attachment) {
    val lat = a.lat ?: return; val lon = a.lon ?: return
    var open by remember { mutableStateOf(false) }
    if (open) LocationViewer(lat, lon, a.place) { open = false }
    // 2.8: map exactly 240×150 like photos, clipped to 15 (bubble 18 − 3 dp border)
    Column(Modifier.width(240.dp).clip(RoundedCornerShape(15.dp)).clickable { open = true }) {
        val cam = remember(lat, lon) { MapCamera(lat, lon, 15.0) }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            OsmMap(cam, Modifier.size(240.dp, 150.dp).clip(RoundedCornerShape(15.dp)), interactive = false, pin = lat to lon)
        }
        Row(Modifier.padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(PMIcon.pin, Color.White, Modifier.size(14.dp))
            Text(a.place ?: L.s(R.string.s0423), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp))
        }
    }
}

// MARK: system hand-offs

private fun authority(ctx: Context) = ctx.packageName + ".files"

fun contentUri(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, authority(ctx), f)

fun openExternally(ctx: Context, f: File, mime: String) {
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(contentUri(ctx, f), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { ctx.startActivity(Intent.createChooser(i, L.s(R.string.s0780))) }
        .onFailure { Toast.makeText(ctx, L.s(R.string.s0859), Toast.LENGTH_SHORT).show() }
}

fun shareFile(ctx: Context, f: File, mime: String) {
    val i = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, contentUri(ctx, f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { ctx.startActivity(Intent.createChooser(i, L.s(R.string.s0942))) }
}

fun openMap(ctx: Context, lat: Double, lon: Double, place: String?) {
    val label = Uri.encode(place ?: L.s(R.string.s0423))
    val i = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon($label)"))
    runCatching { ctx.startActivity(i) }.onFailure {
        // no map app: the browser with OpenStreetMap
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=17/$lat/$lon"))) }
    }
}

/** Saves into Pictures/Movies «Project M» through MediaStore (no storage permission on Android 10+). */
fun saveToGallery(ctx: Context, f: File, mime: String, video: Boolean): Boolean = runCatching {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, (if (video) "Movies" else "Pictures") + "/Wasm Chat")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val coll = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val uri = ctx.contentResolver.insert(coll, values) ?: return false
    ctx.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
    values.clear(); values.put(MediaStore.MediaColumns.IS_PENDING, 0)
    ctx.contentResolver.update(uri, values, null, null)
    true
}.getOrDefault(false)

/** Full-screen viewer: pinch to zoom and double-tap for photos, the system video view for videos. */
@Composable
fun MediaViewer(file: File, video: Boolean, mime: String, allowExport: Boolean = true, onClose: () -> Unit) {
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        MediaPage(file, video, mime, allowExport, paged = false, onClose = onClose)
    }
}

/** 1.11: the viewer's content without its own window, so the album gallery shows it directly on each page (one layer, like iOS).
 *  paged = inside a pager: one-finger drags at normal zoom belong to the pages / swipe-down. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaPage(file: File, video: Boolean, mime: String, allowExport: Boolean = true, paged: Boolean = false, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val img: ImageBitmap? by produceState<ImageBitmap?>(null, file) {
        value = if (!video) withContext(Dispatchers.IO) { runCatching { io.github.za7ef.projectm.core.MediaPrep.decode(file.readBytes(), 4096)?.asImageBitmap() }.getOrNull() } else null
    }
    run {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (video) {
                AndroidView({ c -> VideoView(c).apply {
                    setVideoPath(file.absolutePath)
                    setMediaController(android.widget.MediaController(c).also { it.setAnchorView(this) })
                    setOnPreparedListener { start() }
                } }, Modifier.align(Alignment.Center).fillMaxWidth())
            } else img?.let { b ->
                val st = rememberTransformableState { z, pan, _ ->
                    scale = (scale * z).coerceIn(1f, 6f)
                    offset = if (scale > 1f) offset + pan else Offset.Zero
                }
                Image(b, null, Modifier.fillMaxSize()
                    .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }
                    .transformable(st, canPan = { !paged || scale > 1f })
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f }) },
                    contentScale = ContentScale.Fit)
            }
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                GlassCircleButton(PMIcon.close, L.s(R.string.s0150), onClick = onClose)
                if (allowExport) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {   // 1.8: hidden in a restricted chat
                    GlassCircleButton(PMIcon.save, L.s(R.string.s0684)) {
                        Toast.makeText(ctx, if (saveToGallery(ctx, file, mime, video)) L.s(R.string.s0592) else L.s(R.string.s0523), Toast.LENGTH_SHORT).show()
                    }
                    GlassCircleButton(PMIcon.share, L.s(R.string.s0942)) { shareFile(ctx, file, mime) }
                }
            }
        }
    }
}

// MARK: location

/** One current location from the platform (GPS or network), no Google Play Services. */
@SuppressLint("MissingPermission")
suspend fun currentLocation(ctx: Context): Location? {
    val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
    if (providers.isEmpty()) return null
    val fresh = withTimeoutOrNull(15_000) {
        suspendCancellableCoroutine<Location?> { cont ->
            val provider = if (LocationManager.GPS_PROVIDER in providers) LocationManager.GPS_PROVIDER else providers.first()
            if (Build.VERSION.SDK_INT >= 30) {
                val cancel = CancellationSignal()
                cont.invokeOnCancellation { cancel.cancel() }
                lm.getCurrentLocation(provider, cancel, ContextCompat.getMainExecutor(ctx)) { l -> if (cont.isActive) cont.resume(l) }
            } else {
                val listener = object : android.location.LocationListener {
                    override fun onLocationChanged(l: Location) { lm.removeUpdates(this); if (cont.isActive) cont.resume(l) }
                    @Deprecated("old API") override fun onStatusChanged(p: String?, s: Int, e: android.os.Bundle?) {}
                    override fun onProviderEnabled(p: String) {}
                    override fun onProviderDisabled(p: String) {}
                }
                cont.invokeOnCancellation { lm.removeUpdates(listener) }
                @Suppress("DEPRECATION") lm.requestSingleUpdate(provider, listener, android.os.Looper.getMainLooper())
            }
        }
    }
    return fresh ?: providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
}

/** Street and district for the card, from the platform geocoder when the phone has one. */
suspend fun placeName(ctx: Context, lat: Double, lon: Double): String? = withContext(Dispatchers.IO) {
    if (!Geocoder.isPresent()) return@withContext null
    runCatching {
        @Suppress("DEPRECATION")
        val a = Geocoder(ctx, io.github.za7ef.projectm.core.L.arLocale()).getFromLocation(lat, lon, 1)?.firstOrNull() ?: return@runCatching null
        listOfNotNull(a.thoroughfare ?: a.featureName, a.subLocality ?: a.locality).distinct().joinToString(L.s(R.string.s0064)).ifEmpty { null }
    }.getOrNull()
}

/** 1.7.2: file-type icon, like WhatsApp's document icons. */
fun fileEmoji(name: String?, mime: String?): String {
    val ext = (name ?: "").substringAfterLast('.', "").lowercase(); val m = (mime ?: "").lowercase()
    return when {
        ext == "pdf" || "pdf" in m -> "📕"
        ext in setOf("zip", "rar", "7z", "tar", "gz") -> "🗜️"
        ext in setOf("ipa", "apk") -> "📦"
        m.startsWith("audio") -> "🎵"
        m.startsWith("video") -> "🎬"
        m.startsWith("image") -> "🖼️"
        ext in setOf("xls", "xlsx", "csv") -> "📊"
        ext in setOf("ppt", "pptx") -> "📽️"
        ext in setOf("doc", "docx", "txt", "rtf") -> "📝"
        else -> "📄"
    }
}


/** 1.9.13: Liquid-Glass-style transfer button (iOS UploadRing): the app's glass circle (live blur where the device
 *  allows, translucent fill otherwise) with a light rim, and the progress arc drawn on its edge (white, round caps). */
@Composable
fun GlassRing(progress: Double?, symbol: String, size: androidx.compose.ui.unit.Dp = 54.dp, onClick: () -> Unit) {
    Box(Modifier.size(size).glass(CircleShape, tint = Color.White.copy(alpha = 0.2f))
        .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        if (progress != null) CircularProgressIndicator(progress = { progress.toFloat().coerceAtLeast(0.03f) },
            modifier = Modifier.fillMaxSize().padding(2.5.dp), color = Color.White, strokeWidth = 3.dp,
            trackColor = Color.White.copy(alpha = 0.25f), strokeCap = androidx.compose.ui.graphics.StrokeCap.Round)
        Text(symbol, color = Color.White, fontSize = (size.value * 0.3f).sp, fontWeight = FontWeight.Bold)
    }
}
