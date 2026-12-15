// Copyright © 2026 za7ef
// 1.9.5: tilt parallax on chat photos and Live Photo playback (iOS 2.10.6).
// The sensor values are snapshot state read only inside graphicsLayer, so tilting never recomposes;
// the sensor runs (~30 Hz, game rotation vector, no magnetometer) only while a photo is on screen,
// and not with Battery Saver or reduced animations. Live Photos: at most two play at once, each once, muted.
package io.github.za7ef.projectm.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

object TiltState : SensorEventListener {
    val x = mutableFloatStateOf(0f)
    val y = mutableFloatStateOf(0f)
    /** 1.9.6 setting «حركة الصور مع الميلان» (default on), kept in pm_ui like the other UI toggles */
    val enabled = mutableStateOf(true)
    private var users = 0
    private var resumed = true
    private var running = false
    private var sm: SensorManager? = null
    private var app: Context? = null
    private var base: FloatArray? = null
    private val rot = FloatArray(9); private val ori = FloatArray(3)

    fun load(ctx: Context) { enabled.value = ctx.getSharedPreferences("pm_ui", Context.MODE_PRIVATE).getBoolean("tiltPhotos", true) }
    fun setEnabled(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences("pm_ui", Context.MODE_PRIVATE).edit().putBoolean("tiltPhotos", v).apply()
        enabled.value = v; refresh()
    }

    fun retain(ctx: Context) { app = ctx.applicationContext; users++; refresh() }
    fun release() { users = maxOf(0, users - 1); refresh() }
    /** called from the screen's lifecycle: the sensor is unregistered on pause and comes back on resume */
    fun setResumed(v: Boolean) { if (resumed != v) { resumed = v; refresh() } }

    /** One place decides whether the listener is registered; idempotent. Main thread only (Compose effects). */
    private fun refresh() {
        val ctx = app
        val pm = ctx?.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val scale = ctx?.let { android.provider.Settings.Global.getFloat(it.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) } ?: 1f
        val want = ctx != null && users > 0 && resumed && enabled.value && pm?.isPowerSaveMode != true && scale != 0f
        if (want == running) return
        if (want) {
            val m = ctx!!.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
            val s = m.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: return   // no sensor: photos simply stay still
            base = null
            if (!m.registerListener(this, s, 33_000)) return
            sm = m; running = true
        } else {
            sm?.unregisterListener(this); sm = null; running = false
            x.floatValue = 0f; y.floatValue = 0f
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (!running) return
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        SensorManager.getOrientation(rot, ori)          // [azimuth, pitch, roll]
        val b = base ?: floatArrayOf(ori[1], ori[2]).also { base = it }
        val nx = ((ori[2] - b[1]) / 0.35f).coerceIn(-1f, 1f)
        val ny = ((ori[1] - b[0]) / 0.35f).coerceIn(-1f, 1f)
        if (kotlin.math.abs(nx - x.floatValue) > 0.02f || kotlin.math.abs(ny - y.floatValue) > 0.02f) { x.floatValue = nx; y.floatValue = ny }
        b[0] += (ori[1] - b[0]) * 0.01f; b[1] += (ori[2] - b[1]) * 0.01f   // the resting point slowly follows the hand
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}

/** The picture moves ~5 dp with the tilt, scaled up 6 % so edges never show. The tilt is read only in the
 *  graphics layer (draw phase), so the sensor never recomposes the chat. */
fun Modifier.tiltParallax(): Modifier = composed {
    if (!TiltState.enabled.value) return@composed Modifier
    val ctx = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(Unit) { TiltState.retain(ctx); onDispose { TiltState.release() } }
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, ev ->
            if (ev == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) TiltState.setResumed(false)
            if (ev == androidx.lifecycle.Lifecycle.Event.ON_RESUME) TiltState.setResumed(true)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    clipToBounds().graphicsLayer {
        // 1.9.12: overscan from the real size, 1 + 2·(shift + 1 dp)/shorter side, with the tilt clamped, so no edge shows
        val k = 1f + 2f * 6.dp.toPx() / kotlin.math.max(1f, kotlin.math.min(size.width, size.height))
        scaleX = k; scaleY = k
        translationX = TiltState.x.floatValue.coerceIn(-1f, 1f) * 5.dp.toPx()
        translationY = TiltState.y.floatValue.coerceIn(-1f, 1f) * 5.dp.toPx()
    }
}

private object LivePlayback { var playing = 0; val played = HashSet<String>() }

/** Live Photo motion over the still: plays once (muted) when it first appears; «LIVE» replays. Offscreen = released. */
@Composable
fun LiveOverlay(id: String, file: File, modifier: Modifier = Modifier) {
    var play by remember { mutableIntStateOf(0) }
    var showing by remember { mutableStateOf(false) }
    val alpha by animateFloatAsState(if (showing) 1f else 0f, tween(250), label = "live")
    LaunchedEffect(id) { if (LivePlayback.played.add(id)) { kotlinx.coroutines.delay(250); play++ } }
    Box(modifier.fillMaxSize()) {
        if (play > 0 && (showing || LivePlayback.playing < 2)) key(play) {
            DisposableEffect(Unit) { LivePlayback.playing++; onDispose { LivePlayback.playing = maxOf(0, LivePlayback.playing - 1) } }
            AndroidView({ c ->
                TextureView(c).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        var mp: MediaPlayer? = null
                        override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                            mp = runCatching {
                                MediaPlayer().apply {
                                    setDataSource(file.path); setSurface(Surface(st)); setVolume(0f, 0f)
                                    setOnPreparedListener { it.start(); showing = true }
                                    setOnCompletionListener { showing = false }
                                    prepareAsync()
                                }
                            }.getOrNull()
                        }
                        override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {}
                        override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean { mp?.release(); mp = null; showing = false; return true }
                        override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
                    }
                }
            }, Modifier.fillMaxSize().alpha(alpha))
        }
        Text("LIVE", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Color.Black.copy(alpha = 0.35f), RoundedCornerShape(50))
                .clickable { if (!showing) play++ }.padding(horizontal = 7.dp, vertical = 3.dp))
    }
}
