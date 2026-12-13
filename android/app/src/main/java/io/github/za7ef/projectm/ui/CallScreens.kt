// Copyright © 2026 za7ef
// Call screen (iOS CallViews) with screen share, and the Calls tab (history).
package io.github.za7ef.projectm.ui

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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

/** Starts a call after the microphone permission. */
@Composable
fun rememberCallStarter(core: Core): (String) -> Unit {
    val ctx = LocalContext.current
    var target by remember { mutableStateOf<String?>(null) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val p = target
        if (ok && p != null) core.calls.start(p)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
        else if (!ok) Toast.makeText(ctx, "اسمح للتطبيق باستخدام الميكروفون لإجراء المكالمات.", Toast.LENGTH_LONG).show()
    }
    return { peer ->
        target = peer
        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            core.calls.start(peer)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
        else perm.launch(android.Manifest.permission.RECORD_AUDIO)
    }
}

private fun dur(s: Long) = "%d:%02d".format(s / 60, s % 60)

@Composable
fun CallOverlay(core: Core) {
    val st by core.calls.state.collectAsStateWithLifecycle()
    val s = st ?: return
    val ctx = LocalContext.current
    val act = ctx.activity()
    val level by core.calls.level.collectAsStateWithLifecycle()
    // ring over the lock screen only while a call is on screen
    DisposableEffect(Unit) {
        act?.setShowWhenLocked(true); act?.setTurnScreenOn(true)
        onDispose { act?.setShowWhenLocked(false); act?.setTurnScreenOn(false) }
    }
    BackHandler {}
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) core.calls.answer() else core.calls.hangUp()
    }
    val shareLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == Activity.RESULT_OK && d != null) CallService.share(ctx, r.resultCode, d)
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.phase) { while (s.phase == CallPhase.active) { now = System.currentTimeMillis(); delay(500) } }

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
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(if (s.remoteSharing) 8.dp else 60.dp))
            if (!s.remoteSharing) {
                val pulse by animateFloatAsState(1f + level * 0.15f, label = "lvl")
                Box(Modifier.scale(pulse)) { Avatar(core, s.peer, 120.dp) }
                Spacer(Modifier.height(20.dp))
            }
            Text(core.displayName(s.peer), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
            Text(when (s.phase) {
                CallPhase.calling -> if (s.peerRinging) "يرن…" else "جارٍ الاتصال…"
                CallPhase.incoming -> "مكالمة صوتية مشفّرة"
                CallPhase.connecting -> "جارٍ التوصيل…"
                CallPhase.active -> (s.connectedAt?.let { dur((now - it) / 1000) } ?: "") + if (s.sharing) " · تشارك شاشتك" else ""
                CallPhase.ended -> s.endedReason ?: "انتهت المكالمة"
            }, color = Color.White.copy(alpha = 0.75f), fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.lock, Color.White.copy(alpha = 0.6f), Modifier.size(11.dp))
                Text(" مشفّرة من طرف لطرف", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
            }
            Spacer(Modifier.weight(1f))
            if (s.phase == CallPhase.incoming) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    RoundAction(PMIcon.phone, "رفض", PM.danger, rotate = 135f) { core.calls.hangUp() }
                    RoundAction(PMIcon.phone, "رد", Color(0xFF30D158)) {
                        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) core.calls.answer()
                        else micPerm.launch(android.Manifest.permission.RECORD_AUDIO)
                    }
                }
            } else if (s.phase != CallPhase.ended) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    ToggleAction(PMIcon.mic, if (s.muted) "إلغاء الكتم" else "كتم", s.muted) { core.calls.setMuted(!s.muted) }
                    ToggleAction(PMIcon.share, if (s.sharing) "إيقاف المشاركة" else "مشاركة الشاشة", s.sharing, enabled = s.phase == CallPhase.active) {
                        if (s.sharing) core.calls.stopShare()
                        else shareLauncher.launch(ctx.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
                    }
                    ToggleAction(PMIcon.calls, "مكبّر الصوت", s.speaker) { core.calls.toggleSpeaker() }
                }
                Spacer(Modifier.height(28.dp))
                RoundAction(PMIcon.phone, "إنهاء", PM.danger, rotate = 135f) { core.calls.hangUp() }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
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
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(96.dp)) {
        Box(Modifier.size(62.dp).clip(CircleShape).background(if (on) Color.White else Color.White.copy(alpha = if (enabled) 0.18f else 0.08f))
            .clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
            Glyph(icon, if (on) Color.Black else Color.White.copy(alpha = if (enabled) 1f else 0.4f), Modifier.size(26.dp))
        }
        Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
    }
}

/** Calls tab: history, newest first; tap to call back. */
@Composable
fun CallsScreen(core: Core) {
    val log by core.calls.log.collectAsStateWithLifecycle()
    val startCall = rememberCallStarter(core)
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { core.calls.markSeen() }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = tabListPadding()) {
            item { LargeTitle("المكالمات", "صوتية ومشفّرة من طرف لطرف") }
            if (log.isEmpty()) item {
                Text("لا توجد مكالمات بعد. ابدأ مكالمة من زر الهاتف في أي محادثة.", color = PM.secondary, fontSize = 15.sp,
                    modifier = Modifier.fillMaxWidth().padding(32.dp))
            }
            items(log, key = { it.id + it.outgoing }) { r ->
                val missed = r.outcome == CallOutcome.missed
                Row(Modifier.fillMaxWidth().clickable { startCall(r.peer) }.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Avatar(core, r.peer, 44.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(core.displayName(r.peer), fontSize = 16.sp, fontWeight = FontWeight.Medium, color = if (missed) PM.danger else PM.text, maxLines = 1)
                        Text((if (r.outgoing) "صادرة · " else "واردة · ") + r.outcome.label +
                            (if (r.duration >= 1) " · " + dur(r.duration.toLong()) else ""), color = PM.secondary, fontSize = 13.sp)
                    }
                    Text(shortTime(r.date), color = PM.secondary, fontSize = 13.sp)
                }
            }
            if (log.isNotEmpty()) item {
                TextButton({ confirmClear = true }, Modifier.fillMaxWidth().padding(16.dp)) { Text("مسح السجل", color = PM.danger) }
            }
        }
        SoftTopBar("")
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("مسح سجل المكالمات؟") },
        confirmButton = { TextButton({ core.calls.clearLog(); confirmClear = false }) { Text("مسح", color = PM.danger) } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("إلغاء") } })
}
