// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.App
import io.github.za7ef.projectm.core.MessagingService

object AppLockState {
    val locked = mutableStateOf(true)
    var leftAt = 0L
}

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(io.github.za7ef.projectm.core.L.wrap(base))
    override fun onStop() { super.onStop(); AppLockState.leftAt = System.currentTimeMillis(); App.core.flush(); App.core.setVisible(false) }
    override fun onStart() {
        super.onStart()
        App.core.setVisible(true)
        if (AppLockState.leftAt != 0L && System.currentTimeMillis() - AppLockState.leftAt > 60_000) AppLockState.locked.value = true
    }

    /** chat to open, from a notification tap */
    private val pendingChat = mutableStateOf<String?>(null)

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        pendingChat.value = intent?.getStringExtra(MessagingService.EXTRA_CHAT)
        openLink(intent)   // 1.9.17
        TiltState.load(this)   // 1.9.6
        setContent {
            PMTheme {
                val core = App.core
                val signedIn by core.signedIn.collectAsStateWithLifecycle()
                LaunchedEffect(signedIn) {
                    if (signedIn) {
                        MessagingService.start(this@MainActivity)
                        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                // 1.7: «إخفاء المحتوى في مبدّل التطبيقات» (also blocks screenshots, like FLAG_SECURE does)
                LaunchedEffect(Unit) { core.hideContent.value = core.hideInSwitcher() }
                val hide by core.hideContent.collectAsStateWithLifecycle()
                LaunchedEffect(hide) {
                    if (hide) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                }
                val call by core.calls.state.collectAsStateWithLifecycle()
                // auto-enter PiP (API 31+) only while a video call is on screen
                LaunchedEffect(call?.video, call?.cameraOn, call?.remoteCamera, call?.remoteSharing, call?.phase) {
                    runCatching { setPictureInPictureParams(pipParams()) }
                }
                // call over while in Picture in Picture: leave PiP (the call window would stay frozen otherwise)
                LaunchedEffect(call == null || call?.phase == io.github.za7ef.projectm.core.CallPhase.ended) {
                    if ((call == null || call?.phase == io.github.za7ef.projectm.core.CallPhase.ended) && CallPip.active.value) {
                        kotlinx.coroutines.delay(1600); if (isInPictureInPictureMode) moveTaskToBack(false)
                    }
                }
                if (signedIn) androidx.compose.foundation.layout.Box {
                    MainScreen(core, pendingChat)
                    CallOverlay(core)
                    CallMinimizeButton(core)
                    // 1.9.17: «رمز QR الخاص بي» and the add preview (from a scan or a projectm:// link)
                    val myQR by core.showMyQR.collectAsStateWithLifecycle()
                    if (myQR) FullScreen({ core.showMyQR.value = false }) { MyQRScreen(core) { core.showMyQR.value = false } }
                    val add by core.qrAdd.collectAsStateWithLifecycle()
                    add?.let { (u, f) -> QRAddDialog(core, u, f) { core.qrAdd.value = null } }
                    // 1.8: app lock; locks again after 60 s in the background (iOS: on every return)
                    val locked by AppLockState.locked
                    if (locked && core.appLock() && core.calls.state.value == null) LockScreen { AppLockState.locked.value = false }
                } else AuthScreen(core)
            }
        }
    }

    /** 2.8: a video call keeps showing the other side in Android Picture in Picture when the app goes to the background. */
    private fun videoCall(): Boolean {
        val c = App.core.calls.state.value ?: return false
        return c.phase != io.github.za7ef.projectm.core.CallPhase.ended && (c.video || c.cameraOn || (c.remoteSharing && c.remoteCamera))
    }

    private fun pipParams(): android.app.PictureInPictureParams {
        val b = android.app.PictureInPictureParams.Builder().setAspectRatio(android.util.Rational(9, 16))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(videoCall()).setSeamlessResizeEnabled(false)
        return b.build()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && videoCall()) runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        CallPip.active.value = inPip
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(MessagingService.EXTRA_CHAT)?.let { pendingChat.value = it }
        openLink(intent)
    }

    /** 1.9.17: projectm://add?u=…&f=… (contact QR / shared link) opens the add preview. */
    private fun openLink(i: Intent?) {
        val d = i?.data?.toString() ?: return
        io.github.za7ef.projectm.core.ContactQRCodec.parse(d)?.let { App.core.qrAdd.value = it }
    }
}
