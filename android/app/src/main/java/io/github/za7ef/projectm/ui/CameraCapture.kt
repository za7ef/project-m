// Copyright © 2026 za7ef
// 1.7.7: in-app camera like iOS CameraCaptureView (Jetpack CameraX only): tap = photo, hold = video up to 30 s with a
// progress ring, flip, flash, the photo library button, then the media editor with a caption and send.
// Used by the statuses tab and by the chat «+» → «الكاميرا».
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed class CapturedMedia {
    class Photo(val data: ByteArray) : CapturedMedia()
    class Video(val file: File) : CapturedMedia()
}

private const val MAX_VIDEO_MS = 30_000L

private fun camDir(ctx: Context) = File(ctx.cacheDir, "camera").apply { mkdirs() }

/** «إرسال كتحديث» for statuses, «إرسال» in a chat. */
@SuppressLint("MissingPermission")
@Composable
fun CameraCapture(sendTitle: String, onDismiss: () -> Unit, onSend: (CapturedMedia, String) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var captured by remember { mutableStateOf<CapturedMedia?>(null) }
    var front by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf(false) }
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var recordStart by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var loading by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    val imageCapture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() }
    val videoCapture = remember {
        VideoCapture.withOutput(Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.HD)).build())
    }
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        granted = r[Manifest.permission.CAMERA] == true
        denied = !granted
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) {
            loading = true
            scope.launch {
                captured = withContext(Dispatchers.IO) { loadPicked(ctx, u) }
                loading = false
            }
        }
    }
    LaunchedEffect(Unit) {
        if (!granted) perm.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }
    // (re)bind when the lens changes or the editor closes
    DisposableEffect(granted, front, captured == null) {
        var provider: ProcessCameraProvider? = null
        if (granted && captured == null) {
            val f = ProcessCameraProvider.getInstance(ctx)
            f.addListener({
                runCatching {
                    val p = f.get(); provider = p
                    p.unbindAll()
                    val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
                    val sel = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                    camera = p.bindToLifecycle(owner, sel, preview, imageCapture, videoCapture)
                }.onFailure { denied = true }
            }, ContextCompat.getMainExecutor(ctx))
        }
        onDispose { recording?.stop(); provider?.unbindAll() }
    }
    LaunchedEffect(recording) {
        while (recording != null) {
            elapsed = System.currentTimeMillis() - recordStart
            if (elapsed >= MAX_VIDEO_MS) { recording?.stop(); break }
            delay(100)
        }
    }

    fun photo() {
        if (recording != null) return
        imageCapture.flashMode = if (flash) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        val out = File(camDir(ctx), UUID.randomUUID().toString() + ".jpg")
        loading = true
        imageCapture.takePicture(ImageCapture.OutputFileOptions.Builder(out).build(), ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(r: ImageCapture.OutputFileResults) {
                    scope.launch {
                        val bytes = withContext(Dispatchers.IO) { runCatching { out.readBytes() }.getOrNull().also { out.delete() } }
                        loading = false
                        if (bytes != null) captured = CapturedMedia.Photo(EditorImage.normalize(bytes, mirror = front))
                    }
                }
                override fun onError(e: ImageCaptureException) { loading = false; android.widget.Toast.makeText(ctx, L.s(R.string.s0522), android.widget.Toast.LENGTH_SHORT).show() }
            })
    }
    fun startVideo() {
        if (recording != null) return
        val out = File(camDir(ctx), UUID.randomUUID().toString() + ".mp4")
        if (flash && !front) camera?.cameraControl?.enableTorch(true)
        var pending = videoCapture.output.prepareRecording(ctx, FileOutputOptions.Builder(out).build())
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) pending = pending.withAudioEnabled()
        recordStart = System.currentTimeMillis(); elapsed = 0
        recording = pending.start(ContextCompat.getMainExecutor(ctx)) { ev ->
            if (ev is VideoRecordEvent.Finalize) {
                camera?.cameraControl?.enableTorch(false)
                recording = null
                // a too-short hold (no data) is reported as an error; anything playable goes to the editor
                if ((!ev.hasError() || ev.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED) && out.length() > 0) captured = CapturedMedia.Video(out)
                else out.delete()
            }
        }
    }
    fun stopVideo() { recording?.stop() }

    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PMTheme {
            BackHandler { if (captured != null) captured = null else onDismiss() }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                val c = captured
                if (c != null) {
                    MediaEditor(c, sendTitle, onRetake = { (c as? CapturedMedia.Video)?.file?.delete(); captured = null },
                        onSend = { m, caption -> onSend(m, caption); onDismiss() })
                } else CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    if (denied || !granted) Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Glyph(PMIcon.cameraFill, Color.White.copy(alpha = 0.6f), Modifier.size(44.dp))
                        Text(L.s(R.string.s0856), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                        Text(L.s(R.string.s0212), color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp,
                            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                    } else AndroidView({ previewView }, Modifier.fillMaxSize())
                    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        GlassCircleButton(if (flash) PMIcon.flashOn else PMIcon.flashOff, L.s(R.string.s0352), tint = Color.White, size = 48.dp) { flash = !flash }
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            if (recording != null) Text(durationText(elapsed / 1000.0), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.Red).padding(horizontal = 12.dp, vertical = 6.dp))
                        }
                        GlassCircleButton(PMIcon.close, L.s(R.string.s0150), tint = Color.White, size = 48.dp) { onDismiss() }
                    }
                    Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (recording == null) Text(L.s(R.string.s0227), color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp,
                            modifier = Modifier.padding(bottom = 12.dp))
                        Row(Modifier.fillMaxWidth().padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).border(1.5.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                                .pointerInput(Unit) { detectTapGestures { if (recording == null) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) } },
                                contentAlignment = Alignment.Center) { Glyph(PMIcon.photo, Color.White, Modifier.size(24.dp)) }
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                Shutter(recording != null, (elapsed.toFloat() / MAX_VIDEO_MS).coerceIn(0f, 1f), onTap = { photo() }, onHoldStart = { startVideo() }, onHoldEnd = { stopVideo() })
                            }
                            Box(Modifier.size(48.dp)) {
                                if (recording == null) GlassCircleButton(PMIcon.flipCamera, L.s(R.string.s0477), tint = Color.White, size = 48.dp) { front = !front }
                            }
                        }
                    }
                }
                if (loading) CircularProgressIndicator(Modifier.align(Alignment.Center).size(44.dp), color = Color.White)
            }
        }
    }
}

@Composable
private fun Shutter(recording: Boolean, progress: Float, onTap: () -> Unit, onHoldStart: () -> Unit, onHoldEnd: () -> Unit) {
    Box(Modifier.size(84.dp).pointerInput(Unit) {
        detectTapGestures(
            onTap = { onTap() },
            onLongPress = { onHoldStart() },
            onPress = { tryAwaitRelease(); onHoldEnd() })
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Color.White, size.minDimension / 2 - 3.dp.toPx(), style = Stroke(5.dp.toPx()))
            if (recording) drawArc(Color.Red, -90f, 360f * progress, false, style = Stroke(5.dp.toPx()),
                topLeft = androidx.compose.ui.geometry.Offset(3.dp.toPx(), 3.dp.toPx()),
                size = androidx.compose.ui.geometry.Size(size.width - 6.dp.toPx(), size.height - 6.dp.toPx()))
        }
        Box(Modifier.scale(if (recording) 0.55f else 1f).size(64.dp).clip(if (recording) RoundedCornerShape(10.dp) else CircleShape)
            .background(if (recording) Color.Red else Color.White))
    }
}

/** A picked photo (re-encoded, orientation applied) or a copied video, for the editor. */
private fun loadPicked(ctx: Context, u: Uri): CapturedMedia? = runCatching {
    val video = ctx.contentResolver.getType(u)?.startsWith("video") == true
    if (video) {
        val f = File(camDir(ctx), UUID.randomUUID().toString() + ".mp4")
        ctx.contentResolver.openInputStream(u)?.use { i -> f.outputStream().use { i.copyTo(it) } }
        CapturedMedia.Video(f)
    } else {
        val bytes = ctx.contentResolver.openInputStream(u)?.use { it.readBytes() } ?: return null
        CapturedMedia.Photo(EditorImage.normalize(bytes, mirror = false))
    }
}.getOrNull()
