// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
// Call screen (iOS CallViews) with screen share, and the Calls tab (history).
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.CallOutcome
import io.github.za7ef.projectm.core.CallPhase
import io.github.za7ef.projectm.core.CallService
import io.github.za7ef.projectm.core.Core
import kotlinx.coroutines.delay

private fun Context.activity(): Activity? {
    var c = this
    while (c is android.content.ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

/** 2.8: Android Picture in Picture state of the activity (the video call shows only the big video in it). */
object CallPip { val active = mutableStateOf(false) }

/** Starts a voice or video call after the microphone (and, for video, camera) permission. */
@Composable
fun rememberCallStarter(core: Core): (String, Boolean) -> Unit {
    val ctx = LocalContext.current
    var target by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val t = target
        val mic = res[android.Manifest.permission.RECORD_AUDIO] ?: granted(ctx, android.Manifest.permission.RECORD_AUDIO)
        if (mic && t != null) core.calls.start(t.first, t.second)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
        else if (!mic) Toast.makeText(ctx, L.s(R.string.s0218), Toast.LENGTH_LONG).show()
    }
    return { peer, video ->
        target = peer to video
        // 1.9.2: Bluetooth (Android 12+) so headsets show by their real names in the audio menu; optional
        val need = listOfNotNull(android.Manifest.permission.RECORD_AUDIO, if (video) android.Manifest.permission.CAMERA else null, if (android.os.Build.VERSION.SDK_INT >= 31) android.Manifest.permission.BLUETOOTH_CONNECT else null)
            .filter { !granted(ctx, it) }
        if (need.isEmpty()) core.calls.start(peer, video)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
        else perm.launch(need.toTypedArray())
    }
}

private fun granted(ctx: Context, p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

private fun dur(s: Long) = "%d:%02d".format(s / 60, s % 60)

@Composable
fun CallOverlay(core: Core) {
    val st by core.calls.state.collectAsStateWithLifecycle()
    val s = st ?: return
    // 1.9.24: a space has its own screen, and shrinks to a bar while browsing the app
    if (s.group != null) { SpaceOverlay(core, s); return }
    // 1.9.30: a minimized call floats while the app stays usable (docked inside the caller's chat instead)
    if (s.minimized && s.phase != CallPhase.incoming) { MinimizedCall(core, s); return }
    val ctx = LocalContext.current
    val act = ctx.activity()
    val level by core.calls.level.collectAsStateWithLifecycle()
    // ring over the lock screen only while a call is on screen
    DisposableEffect(Unit) {
        act?.setShowWhenLocked(true); act?.setTurnScreenOn(true)
        onDispose { act?.setShowWhenLocked(false); act?.setTurnScreenOn(false) }
    }
    BackHandler {}
    // answering: microphone, plus the camera for a video call (the camera joins once media connects)
    val answerPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        core.calls.routes.refresh()
        if (res[android.Manifest.permission.RECORD_AUDIO] ?: granted(ctx, android.Manifest.permission.RECORD_AUDIO)) core.calls.answer() else core.calls.hangUp()
    }
    val answer = {
        val need = listOfNotNull(android.Manifest.permission.RECORD_AUDIO, if (s.video) android.Manifest.permission.CAMERA else null, if (android.os.Build.VERSION.SDK_INT >= 31) android.Manifest.permission.BLUETOOTH_CONNECT else null).filter { !granted(ctx, it) }
        if (need.isEmpty()) core.calls.answer() else answerPerm.launch(need.toTypedArray())
    }
    val camPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) core.calls.startCamera() else Toast.makeText(ctx, L.s(R.string.s0215), Toast.LENGTH_LONG).show()
    }
    val toggleCamera = {
        if (s.cameraOn) core.calls.stopCamera()
        else if (granted(ctx, android.Manifest.permission.CAMERA)) core.calls.startCamera()
        else camPerm.launch(android.Manifest.permission.CAMERA)
    }
    LaunchedEffect(s.error) { s.error?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); core.calls.clearError() } }
    val shareLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == Activity.RESULT_OK && d != null) CallService.share(ctx, r.resultCode, d)
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.phase) { while (s.phase == CallPhase.active) { now = System.currentTimeMillis(); delay(500) } }
    val status = when (s.phase) {
        CallPhase.calling -> if (s.peerRinging) L.s(R.string.s1057) else L.s(R.string.s0634)
        CallPhase.incoming -> if (s.video) L.s(R.string.s0981) else L.s(R.string.s0977)
        CallPhase.connecting -> L.s(R.string.s0638)
        CallPhase.active -> s.connectedAt?.let { dur((now - it) / 1000) } ?: ""
        CallPhase.ended -> s.endedReason ?: L.s(R.string.s0446)
    }
    // 1.9.23: more people, or a group voice chat → the grid (an invite still rings like a normal call)
    if (s.multi && s.phase != CallPhase.incoming) {
        GroupCallStage(core, s, status, toggleCamera)
        return
    }
    var addOpen by remember { mutableStateOf(false) }
    if (addOpen) AddPeopleSheet(core, s) { addOpen = false }
    // 2.8: either side's camera → the full-screen video layout (iOS VideoCallStage)
    if (s.video || s.cameraOn || (s.remoteCamera && s.remoteSharing)) {
        VideoCallStage(core, s, status, answer, toggleCamera) { addOpen = true }
        return
    }

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2A1F4A), Color(0xFF0E0E12)))).clickable(enabled = false) {}) {
        if (s.remoteSharing) {
            // the other side's screen, kept upright using the rotation they send (CGImagePropertyOrientation)
            val rot = when (s.remoteRotation) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
            AndroidView({ c -> SurfaceView(c).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) { core.calls.setRemoteSurface(h.surface) }
                    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
                    override fun surfaceDestroyed(h: SurfaceHolder) { core.calls.setRemoteSurface(null) }
                })
            } }, Modifier.align(Alignment.Center).fillMaxWidth()
                .aspectRatio(s.remoteSize?.let { (w, h) -> if (h > 0) w.toFloat() / h else 0.56f } ?: 0.56f)
                .graphicsLayer { rotationZ = rot })
        }
        // 1.9.23: add a person, top leading corner (once the call is going)
        if (s.phase == CallPhase.active || s.phase == CallPhase.calling)
            Box(Modifier.systemBarsPadding().padding(16.dp).align(Alignment.TopStart)) {
                GlassCircleButton(PMIcon.personPlus, L.s(R.string.ac_add), tint = Color.White, size = 42.dp) { addOpen = true }
            }
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(if (s.remoteSharing) 8.dp else 40.dp))
            if (!s.remoteSharing) {
                val pulse by animateFloatAsState(1f + level * 0.15f, label = "lvl")
                Box(Modifier.scale(pulse)) { Avatar(core, s.peer, 120.dp) }
                Spacer(Modifier.height(20.dp))
            }
            Text(core.displayName(s.peer), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            Text("@" + s.peer, color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
            Text(when (s.phase) {
                CallPhase.calling -> if (s.peerRinging) L.s(R.string.s1057) else L.s(R.string.s0634)
                CallPhase.incoming -> status
                CallPhase.connecting -> status
                CallPhase.active -> status + if (s.sharing) L.s(R.string.s0005) else ""
                CallPhase.ended -> status
            }, color = Color.White.copy(alpha = 0.85f), fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 10.dp))
            // iOS: lock label in a glass capsule
            Row(Modifier.padding(top = 14.dp).glass(RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.lock, Color.White.copy(alpha = 0.85f), Modifier.size(11.dp))
                Text(L.s(R.string.s0013), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
            }
            Spacer(Modifier.weight(1f))
            if (s.phase == CallPhase.incoming) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    RoundAction(PMIcon.phone, L.s(R.string.s0714), PM.danger, rotate = 135f) { core.calls.hangUp() }
                    RoundAction(PMIcon.phone, L.s(R.string.s0703), Color(0xFF30D158)) { answer() }
                }
            } else if (s.phase != CallPhase.ended) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    ToggleAction(PMIcon.mic, L.s(R.string.s0809), s.muted) { core.calls.setMuted(!s.muted) }
                    AudioButton(core, s, large = true)
                    // 2.8: voice → video mid-call
                    ToggleAction(PMIcon.video, L.s(R.string.s0786), false, enabled = s.phase == CallPhase.active) { toggleCamera() }
                    ToggleAction(PMIcon.share, if (s.sharing) L.s(R.string.s0170) else L.s(R.string.s0943), s.sharing, enabled = s.phase == CallPhase.active) {
                        if (s.sharing) core.calls.stopShare()
                        else shareLauncher.launch(ctx.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
                    }
                }
                Spacer(Modifier.height(28.dp))
                RoundAction(PMIcon.phone, L.s(R.string.s0169), PM.danger, rotate = 135f) { core.calls.hangUp() }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

// MARK: 2.8 video calls (iOS VideoCallViews.swift)

/** Full-screen video: the other side big, our camera in a draggable corner preview (tap to swap), tap to hide controls. */
@Composable
private fun VideoCallStage(core: Core, s: io.github.za7ef.projectm.core.CallState, status: String, answer: () -> Unit, toggleCamera: () -> Unit, onAdd: () -> Unit) {
    val inPip by CallPip.active
    var chrome by remember { mutableStateOf(true) }
    var swapped by remember { mutableStateOf(false) }
    val remoteVisible = s.remoteCamera && s.remoteSharing
    val smallVisible = remoteVisible && s.cameraOn && !inPip
    LaunchedEffect(smallVisible) { if (!smallVisible) swapped = false }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)
        .clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { chrome = !chrome }) {
        // big
        when {
            remoteVisible && !(swapped && s.cameraOn) -> RemoteVideo(core, s, Modifier.fillMaxSize())
            s.cameraOn -> LocalPreview(core, Modifier.fillMaxSize())
            else -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                // camera off on both sides: the avatar, as in a voice call
                Avatar(core, s.peer, if (inPip) 64.dp else 120.dp)
                if (!inPip) Text(L.s(R.string.s0358), color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 14.dp))
            }
        }
        if (inPip) return@BoxWithConstraints
        // small, snapping to the nearest corner like FaceTime
        if (smallVisible) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val insets = WindowInsets.systemBars
            val topPx = insets.getTop(density) + with(density) { (if (chrome) 64.dp else 12.dp).toPx() }
            val bottomPx = insets.getBottom(density) + with(density) { (if (chrome) 210.dp else 16.dp).toPx() }
            val side = with(density) { 14.dp.toPx() }
            val pw = with(density) { 110.dp.toPx() }; val ph = with(density) { 165.dp.toPx() }
            val W = constraints.maxWidth.toFloat(); val H = constraints.maxHeight.toFloat()
            var corner by remember { mutableIntStateOf(0) }       // 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right
            fun target(c: Int) = androidx.compose.ui.geometry.Offset(if (c % 2 == 0) side else W - side - pw, if (c < 2) topPx else H - bottomPx - ph)
            val pos = remember { androidx.compose.animation.core.Animatable(target(0), androidx.compose.ui.geometry.Offset.VectorConverter) }
            val scope = rememberCoroutineScope()
            var dragging by remember { mutableStateOf(false) }
            LaunchedEffect(corner, chrome, W, H) { if (!dragging) pos.animateTo(target(corner), androidx.compose.animation.core.spring(0.75f, 400f)) }
            Box(Modifier.absoluteOffset { androidx.compose.ui.unit.IntOffset(pos.value.x.toInt(), pos.value.y.toInt()) }
                .size(110.dp, 165.dp).shadow(10.dp, RoundedCornerShape(18.dp)).clip(RoundedCornerShape(18.dp))
                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
                .pointerInput(W, H, chrome) {
                    detectDragGestures(onDragStart = { dragging = true }, onDragEnd = {
                        dragging = false
                        val cx = pos.value.x + pw / 2; val cy = pos.value.y + ph / 2
                        val c = (if (cy < H / 2) 0 else 2) + (if (cx < W / 2) 0 else 1)
                        corner = c
                        scope.launch { pos.animateTo(target(c), androidx.compose.animation.core.spring(0.75f, 400f)) }
                    }, onDragCancel = { dragging = false; scope.launch { pos.animateTo(target(corner)) } }) { ch, d ->
                        ch.consume(); scope.launch { pos.snapTo(pos.value + d) }
                    }
                }
                .clickable { swapped = !swapped }) {
                if (swapped) RemoteVideo(core, s, Modifier.fillMaxSize()) else LocalPreview(core, Modifier.fillMaxSize())
            }
        }
        androidx.compose.animation.AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter),
            enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
            Box(Modifier.fillMaxWidth()) {
            if (s.phase == CallPhase.active || s.phase == CallPhase.calling)
                Box(Modifier.statusBarsPadding().padding(start = 16.dp, top = 8.dp).align(Alignment.TopStart)) {
                    GlassCircleButton(PMIcon.personPlus, L.s(R.string.ac_add), tint = Color.White, size = 42.dp) { onAdd() }
                }
            Column(Modifier.statusBarsPadding().padding(top = 8.dp).align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(core.displayName(s.peer), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                    style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 12f)))
                Text(status, color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp),
                    style = androidx.compose.ui.text.TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 12f)))
            }
            }
        }
        androidx.compose.animation.AnimatedVisibility(chrome, Modifier.align(Alignment.BottomCenter),
            enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInVertically { it },
            exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.slideOutVertically { it }) {
            Box(Modifier.navigationBarsPadding().padding(bottom = 24.dp)) { VideoControls(core, s, answer, toggleCamera) }
        }
    }
}

/** Glass controls: camera · flip · mute · speaker · end (left to right, as on iOS). */
@Composable
private fun VideoControls(core: Core, s: io.github.za7ef.projectm.core.CallState, answer: () -> Unit, toggleCamera: () -> Unit) {
    if (s.phase == CallPhase.incoming) {
        Row(horizontalArrangement = Arrangement.spacedBy(60.dp)) {
            RoundAction(PMIcon.phone, L.s(R.string.s0714), PM.danger, rotate = 135f) { core.calls.hangUp() }
            RoundAction(PMIcon.video, L.s(R.string.s0703), Color(0xFF30D158)) { answer() }
        }
        return
    }
    val ended = s.phase == CallPhase.ended
    CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            SmallGlass(if (s.cameraOn) PMIcon.video else PMIcon.videoSlash, L.s(R.string.s0357), on = s.cameraOn, enabled = !ended) { toggleCamera() }
            SmallGlass(PMIcon.flipCamera, L.s(R.string.s0477), enabled = s.cameraOn && !ended) { core.calls.flipCamera() }
            SmallGlass(PMIcon.mic, L.s(R.string.s0809), on = s.muted, enabled = !ended) { core.calls.setMuted(!s.muted) }
            AudioButton(core, s, large = false, enabled = !ended)
            Box(Modifier.size(58.dp).clip(CircleShape).background(PM.danger).clickable(enabled = !ended) { core.calls.hangUp() },
                contentAlignment = Alignment.Center) {
                Glyph(PMIcon.phone, Color.White, Modifier.size(24.dp).graphicsLayer { rotationZ = 135f })
            }
        }
    }
}

@Composable
private fun SmallGlass(icon: PMIcon, desc: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(52.dp).alpha(if (enabled) 1f else 0.4f).clip(CircleShape)
        .then(if (on) Modifier.background(Color.White) else Modifier.glass(CircleShape))
        .clickable(enabled = enabled, onClick = onClick)
        .semantics { contentDescription = desc }, contentAlignment = Alignment.Center) {
        Glyph(icon, if (on) Color.Black else Color.White, Modifier.size(22.dp))
    }
}

/** The other side's camera: fills the area (iOS resizeAspectFill); a screen stream fits instead. */
@Composable
private fun RemoteVideo(core: Core, s: io.github.za7ef.projectm.core.CallState, modifier: Modifier) {
    BoxWithConstraints(modifier.clipToBounds().background(Color.Black), contentAlignment = Alignment.Center) {
        val ar = s.remoteSize?.let { (w, h) -> if (w > 0 && h > 0) w.toFloat() / h else null } ?: (9f / 16f)
        val bw = maxWidth; val bh = maxHeight
        val cover = s.remoteCamera
        val wider = bw / bh > ar
        val (w, h) = if (wider == cover) bw to bw / ar else bh * ar to bh
        AndroidView({ c -> TextureView(c).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                var surf: android.view.Surface? = null
                override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                    surf = android.view.Surface(st); core.calls.setRemoteSurface(surf)
                }
                override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                    core.calls.dropRemoteSurface(surf); surf?.release(); surf = null; return true
                }
                override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
            }
        } }, Modifier.requiredSize(w, h))
    }
}

/** Our camera, mirrored for the front camera (drawn by the camera pipeline, center-cropped to this view). */
@Composable
internal fun LocalPreview(core: Core, modifier: Modifier) {
    AndroidView({ c -> TextureView(c).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            var surf: android.view.Surface? = null
            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                surf = android.view.Surface(st); core.calls.setPreviewSurface(surf, w, h)
            }
            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) { core.calls.setPreviewSurface(surf, w, h) }
            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                core.calls.dropPreviewSurface(surf); surf?.release(); surf = null; return true
            }
            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
        }
    } }, modifier.background(Color.Black))
}

@Composable
private fun RoundAction(icon: PMIcon, label: String, color: Color, rotate: Float = 0f, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(color).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Glyph(icon, Color.White, Modifier.size(30.dp).graphicsLayer { rotationZ = rotate })
        }
        Text(label, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun ToggleAction(icon: PMIcon, label: String, on: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(84.dp)) {
        Box(Modifier.size(62.dp).clip(CircleShape).background(if (on) Color.White else Color.White.copy(alpha = if (enabled) 0.18f else 0.08f))
            .clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
            Glyph(icon, if (on) Color.Black else Color.White.copy(alpha = if (enabled) 1f else 0.4f), Modifier.size(26.dp))
        }
        Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Calls tab (iOS CallsView): «الكل / الفائتة» segmented control, new-call menu, «مسح», rows with a glass call button. */
@Composable
fun CallsScreen(core: Core) {
    val log by core.calls.log.collectAsStateWithLifecycle()
    val call by core.calls.state.collectAsStateWithLifecycle()
    val contacts by core.contacts.collectAsStateWithLifecycle()
    val startCall = rememberCallStarter(core)
    var missedOnly by remember { mutableStateOf(false) }
    var newCall by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    val records = if (missedOnly) log.filter { it.outcome == CallOutcome.missed } else log
    LaunchedEffect(Unit) { core.calls.markSeen() }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = tabListPadding()) {
            item { LargeTitle(L.s(R.string.s0402)) }
            if (records.isNotEmpty()) {
                item {
                    ListCard {
                        records.forEachIndexed { i, r ->
                            if (i > 0) RowHairline(72.dp)
                            val missed = r.outcome == CallOutcome.missed
                            Box {
                                Row(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { menuFor = r.id + r.outgoing })
                                    .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Avatar(core, r.peer, 44.dp)
                                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                        Text(core.displayName(r.peer), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                            color = if (missed) PM.danger else PM.text, maxLines = 1)
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                                            Glyph(if (r.outgoing) PMIcon.arrowOut else PMIcon.arrowIn, PM.secondary, Modifier.size(14.dp))
                                            if (r.video) Glyph(PMIcon.video, PM.secondary, Modifier.padding(start = 3.dp).size(14.dp))
                                            Text(if (r.outcome == CallOutcome.completed) dur(r.duration.toLong()) else r.outcome.label,
                                                color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp))
                                        }
                                    }
                                    Text(shortTime(r.date), color = PM.secondary, fontSize = 12.sp)
                                    Spacer(Modifier.width(10.dp))
                                    val can = call == null && r.peer in contacts.contacts
                                    Box(Modifier.alpha(if (can) 1f else 0.4f)) {
                                        GlassCircleButton(if (r.video) PMIcon.video else PMIcon.phone, L.s(R.string.s0177, r.peer), tint = PM.accent, size = 40.dp) { if (can) startCall(r.peer, r.video) }
                                    }
                                }
                                // iOS swipe «حذف»
                                GlassMenu(menuFor == r.id + r.outgoing, { menuFor = null }, alignLeft = false, preferAbove = false, items = listOf(
                                    GlassMenuItem(L.s(R.string.s0653), PMIcon.trash, danger = true) { core.calls.deleteCall(r.id) }))
                            }
                        }
                    }
                }
                item {
                    Text(L.s(R.string.s0407),
                        color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 36.dp, vertical = 8.dp))
                }
            } else item {
                // iOS ContentUnavailableView
                Column(Modifier.fillMaxWidth().padding(top = 140.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Glyph(PMIcon.phone, PM.secondary, Modifier.size(44.dp))
                    Text(L.s(R.string.s0841), fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                    Text(L.s(R.string.s0179), color = PM.secondary, fontSize = 15.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        // toolbar: «مسح» on the leading (right) side, segmented control in the middle, new call on the trailing (left) side
        SoftTopBar("", leading = {
            if (log.isNotEmpty()) Box(Modifier.height(44.dp).glass(RoundedCornerShape(50)).clickable { core.calls.clearLog() }.padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center) { Text(L.s(R.string.s0936), color = PM.danger, fontSize = 16.sp) }
        }) {
            Box {
                Box(Modifier.alpha(if (call == null && contacts.contacts.isNotEmpty()) 1f else 0.4f)) {
                    GlassCircleButton(PMIcon.phonePlus, L.s(R.string.s0974), tint = PM.accent, size = 48.dp) { if (call == null && contacts.contacts.isNotEmpty()) newCall = true }
                }
            }
        }
        if (newCall) NewCallSheet(core, contacts.contacts, { newCall = false }) { c, v -> startCall(c, v) }
        Segmented(listOf(L.s(R.string.s0363), L.s(R.string.s0351)), if (missedOnly) 1 else 0, { missedOnly = it == 1 },
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 8.dp).width(180.dp))
    }
}

/** «+» in Calls: a sliding sheet with a searchable contact list; each row has voice and video buttons. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun NewCallSheet(core: Core, contacts: List<String>, onDismiss: () -> Unit, onCall: (String, Boolean) -> Unit) {
    var q by remember { mutableStateOf("") }
    val list = contacts.filter { q.isBlank() || it.contains(q.trim(), true) || core.displayName(it).contains(q.trim(), true) }
        .sortedBy { core.displayName(it).lowercase() }
    androidx.compose.material3.ModalBottomSheet(onDismiss, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = GlassSheet.color, shape = GlassSheet.shape) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f)) {
            Text(L.s(R.string.s0974), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 10.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp)).background(PM.surface2).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.search, PM.secondary, Modifier.size(16.dp))
                Box(Modifier.weight(1f).padding(start = 8.dp)) {
                    if (q.isEmpty()) Text(L.s(R.string.s0459), color = PM.tertiary, fontSize = 17.sp)
                    androidx.compose.foundation.text.BasicTextField(q, { q = it }, singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = PM.text, fontSize = 17.sp),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(PM.accent), modifier = Modifier.fillMaxWidth())
                }
            }
            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                if (list.isEmpty()) item { Text(L.s(R.string.s0848), color = PM.secondary, modifier = Modifier.fillMaxWidth().padding(24.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                items(list.size) { i -> val c = list[i]
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(core, c, 40.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(core.displayName(c), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text("@$c", fontSize = 12.sp, color = PM.secondary, maxLines = 1)
                        }
                        Box(Modifier.size(40.dp).clip(CircleShape).clickable { onDismiss(); onCall(c, false) }, contentAlignment = Alignment.Center) { Glyph(PMIcon.phone, PM.accent, Modifier.size(22.dp)) }
                        Box(Modifier.size(40.dp).clip(CircleShape).clickable { onDismiss(); onCall(c, true) }, contentAlignment = Alignment.Center) { Glyph(PMIcon.video, PM.accent, Modifier.size(22.dp)) }
                    }
                }
            }
        }
    }
}

/** iOS segmented Picker in a glass capsule. */
@Composable
fun Segmented(labels: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.height(36.dp).glass(RoundedCornerShape(50)).padding(3.dp)) {
        labels.forEachIndexed { i, l ->
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50))
                .background(if (i == selected) (if (Appearance.dark) Color.White.copy(alpha = 0.22f) else Color.White) else Color.Transparent).clickable { onSelect(i) },
                contentAlignment = Alignment.Center) {
                Text(l, color = PM.text, fontSize = 14.sp, fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

/** 1.9.1 (iOS AudioRouteButton): nothing connected → loudspeaker toggle; a headset or car audio connected → a menu of
 *  outputs with icons and a check on the current one. The button shows the device in use. */
private fun routeIcon(k: io.github.za7ef.projectm.core.RouteKind) = when (k) {
    io.github.za7ef.projectm.core.RouteKind.receiver -> PMIcon.iphone
    io.github.za7ef.projectm.core.RouteKind.speaker -> PMIcon.speaker
    io.github.za7ef.projectm.core.RouteKind.headphones -> PMIcon.headphones
    io.github.za7ef.projectm.core.RouteKind.earbuds -> PMIcon.earbuds
    io.github.za7ef.projectm.core.RouteKind.bluetooth -> PMIcon.bluetooth
    io.github.za7ef.projectm.core.RouteKind.car -> PMIcon.car
}

@Composable
internal fun AudioButton(core: Core, s: io.github.za7ef.projectm.core.CallState, large: Boolean, enabled: Boolean = true) {
    val list by core.calls.routes.routes.collectAsStateWithLifecycle()
    val curId by core.calls.routes.currentId.collectAsStateWithLifecycle()
    val ext = list.any { it.external }
    val current = list.firstOrNull { it.id == curId }
    val icon = if (ext && current?.external == true) routeIcon(current.kind) else PMIcon.speaker
    val title = if (ext) L.s(R.string.a0101) else L.s(R.string.s0984)
    var menu by remember { mutableStateOf(false) }
    val click: () -> Unit = { if (ext) { menu = true } else { core.calls.toggleSpeaker() } }
    Box {
        if (large) ToggleAction(icon, title, on = !ext && s.speaker, enabled = enabled) { click() }
        else SmallGlass(icon, title, on = !ext && s.speaker, enabled = enabled) { click() }
        GlassMenu(menu && ext, { menu = false }, alignLeft = true, preferAbove = true, items = list.map { r ->
            GlassMenuItem(r.name, routeIcon(r.kind), checked = r.id == curId) { core.calls.selectRoute(r) }
        })
    }
}


/** 1.9.30: the call timer / status as one short line (bubble, PiP window, docked bar). */
@Composable
fun callStatusLine(s: io.github.za7ef.projectm.core.CallState): String {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.phase) { while (s.phase == CallPhase.active) { now = System.currentTimeMillis(); delay(500) } }
    return when (s.phase) {
        CallPhase.calling -> if (s.peerRinging) L.s(R.string.s1057) else L.s(R.string.s0634)
        CallPhase.incoming -> L.s(R.string.s0977)
        CallPhase.connecting -> L.s(R.string.s0638)
        CallPhase.active -> s.connectedAt?.let { dur((now - it) / 1000) } ?: ""
        CallPhase.ended -> s.endedReason ?: L.s(R.string.s0446)
    }
}

/** How a minimized voice call is reached outside its chat (pending Mohammed's choice); the bubble stays ready here. */
const val VOICE_BUBBLE = true

fun callShowsVideo(s: io.github.za7ef.projectm.core.CallState) = showsVideo(s)

private fun showsVideo(s: io.github.za7ef.projectm.core.CallState) = !s.multi && (s.video || s.cameraOn || (s.remoteCamera && s.remoteSharing))

/** 1.9.30: outside the caller's chat, a voice call is a draggable bubble (snaps to a side edge) and a video
 *  call a draggable window with their video (snaps to a corner). Both keep their spot; tap returns. */
@Composable
private fun MinimizedCall(core: Core, s: io.github.za7ef.projectm.core.CallState) {
    val open by core.visibleChat.collectAsStateWithLifecycle()
    val video0 = showsVideo(s)
    if (!video0 && (!VOICE_BUBBLE || (!s.multi && open == s.peer))) return   // voice: reached from the chat header pill
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("call_float", Context.MODE_PRIVATE) }
    val video = showsVideo(s)
    val status = callStatusLine(s)
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp), contentAlignment = androidx.compose.ui.AbsoluteAlignment.TopLeft) {
        val dens = androidx.compose.ui.platform.LocalDensity.current
        val wDp = if (video) 112.dp else 76.dp
        val hDp = if (video) 168.dp else 92.dp
        val wPx = with(dens) { wDp.toPx() }; val hPx = with(dens) { hDp.toPx() }
        val maxX = (constraints.maxWidth - wPx).coerceAtLeast(0f)
        val maxY = (constraints.maxHeight - hPx).coerceAtLeast(0f)
        val k = if (video) "v" else "a"
        val x = remember(video) { androidx.compose.animation.core.Animatable(if (prefs.getBoolean(k + "left", false)) 0f else maxX) }
        val y = remember(video) { androidx.compose.animation.core.Animatable(prefs.getFloat(k + "y", if (video) 0f else 0.3f) * maxY) }
        Box(Modifier.absoluteOffset { androidx.compose.ui.unit.IntOffset(x.value.toInt(), y.value.toInt()) }.size(wDp, hDp)
            .pointerInput(maxX, maxY, video) {
                detectDragGestures(onDragEnd = {
                    val left = x.value < maxX / 2
                    val ty = if (video) (if (y.value < maxY / 2) 0f else maxY) else y.value
                    prefs.edit().putBoolean(k + "left", left).putFloat(k + "y", if (maxY > 0) ty / maxY else 0f).apply()
                    scope.launch { x.animateTo(if (left) 0f else maxX, androidx.compose.animation.core.spring(dampingRatio = 0.7f)) }
                    scope.launch { y.animateTo(ty, androidx.compose.animation.core.spring(dampingRatio = 0.7f)) }
                }) { ch, d -> ch.consume()
                    scope.launch { x.snapTo((x.value + d.x).coerceIn(0f, maxX)); y.snapTo((y.value + d.y).coerceIn(0f, maxY)) } }
            }
            .clickable { core.calls.setMinimized(false) }
            .semantics { contentDescription = L.s(R.string.call_back) }, contentAlignment = Alignment.Center) {
            if (video) {
                Box(Modifier.fillMaxSize().shadow(10.dp, RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).background(Color.Black)
                    .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                    if (s.remoteCamera && s.remoteSharing) RemoteVideo(core, s, Modifier.fillMaxSize()) else Avatar(core, s.peer, 56.dp)
                    Text(status, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 2.dp))
                }
            } else {
                val active = s.phase == CallPhase.active
                val pulse by androidx.compose.animation.core.rememberInfiniteTransition(label = "c").animateFloat(1f, 1.12f,
                    androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(800), androidx.compose.animation.core.RepeatMode.Reverse), label = "p")
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(64.dp).scale(if (active) pulse else 1f).border(3.dp, if (active) Color(0xFF30D158) else Color.White.copy(alpha = 0.5f), CircleShape))
                        Avatar(core, s.peer, 54.dp)
                    }
                    Text(status, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(50))
                            .background(if (active) Color(0xE630D158) else Color.Black.copy(alpha = 0.6f)).padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
        }
    }
}

/** 1.9.30: inside the caller's chat, the minimized call docks above the composer («في مكالمة · 03:12»). */
@Composable
fun CallDockBar(core: Core, s: io.github.za7ef.projectm.core.CallState) {
    val status = callStatusLine(s)
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 6.dp).height(52.dp)
        .clip(RoundedCornerShape(26.dp)).background(Color(0xD930D158)).clickable { core.calls.setMinimized(false) }
        .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(core, s.peer, 34.dp)
        Text(L.s(R.string.call_in) + " · " + status, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
        Box(Modifier.size(36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.18f)).clickable { core.calls.setMinimized(false) }
            .semantics { contentDescription = L.s(R.string.call_back) }, contentAlignment = Alignment.Center) {
            Glyph(PMIcon.chevronDown, Color.White, Modifier.size(16.dp).graphicsLayer { rotationZ = 180f })
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(36.dp).clip(CircleShape).background(PM.danger).clickable { core.calls.hangUp() }
            .semantics { contentDescription = L.s(R.string.call_end) }, contentAlignment = Alignment.Center) {
            Glyph(PMIcon.phone, Color.White, Modifier.size(16.dp).graphicsLayer { rotationZ = 135f })
        }
    }
}

/** 1.9.30: the collapse button over a 1:1 / group call screen (a live voice group has its own). */
@Composable
fun CallMinimizeButton(core: Core) {
    val st by core.calls.state.collectAsStateWithLifecycle()
    val s = st ?: return
    if (s.group != null || s.minimized || s.phase == CallPhase.incoming || s.phase == CallPhase.ended) return
    Box(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), contentAlignment = Alignment.TopEnd) {
        GlassCircleButton(PMIcon.chevronDown, L.s(R.string.call_min), tint = Color.White, size = 42.dp) { core.calls.setMinimized(true) }
    }
}


/** 1.9.30: chat header pill during a call with this person: yellow + phone (voice), green + video, blinking gently. */
@Composable
fun InCallPill(video: Boolean, onClick: () -> Unit) {
    val a by androidx.compose.animation.core.rememberInfiniteTransition(label = "ic").animateFloat(0.55f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(800), androidx.compose.animation.core.RepeatMode.Reverse), label = "a")
    val bg = if (video) Color(0xFF30D158) else Color(0xFFFFD60A)
    Box(Modifier.height(36.dp).clip(RoundedCornerShape(50)).background(bg.copy(alpha = a)).clickable(onClick = onClick)
        .semantics { contentDescription = L.s(R.string.call_back) }.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        Glyph(if (video) PMIcon.video else PMIcon.phone, if (video) Color.White else Color.Black, Modifier.size(18.dp))
    }
}
