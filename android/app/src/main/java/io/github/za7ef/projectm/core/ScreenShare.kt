// Copyright © 2026 za7ef
// 2.6 screen share over the call relay (iOS ScreenShare.swift, PROTOCOL.md §Screen share).
// Wire: kind 2 video fragment `unitId u32 | index u16 | count u16 | unitType u8 | ≤1200 bytes`; kind 3 control.
// Unit types: 1 config `w u16 | h u16 | spsLen u16 | SPS | ppsLen u16 | PPS`, 2 frame `flags u8 | rotation u8 | ptsMs u32 | AVCC`.
// Android sends with MediaProjection + the system H.264 encoder and shows the other side with the system decoder.
package io.github.za7ef.projectm.core

import io.github.za7ef.projectm.R

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors

object ScreenWire {
    const val FRAG_HEADER = 9
    const val CHUNK = 1200
    const val MAX_UNIT = 1_500_000
    const val PLI = 1; const val STARTED = 2; const val STOPPED = 3; const val REPORT = 4
    /** 2.8.2: relay bye (1 byte), the call is over */
    const val BYE = 5
    /** 2.8: optional second byte of `started` (absent = screen, as sent by 2.6/2.7) */
    const val SRC_SCREEN = 1; const val SRC_CAMERA = 2
    const val CONFIG = 1; const val FRAME = 2

    fun u16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())
    fun u32(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    fun r16(b: ByteArray, at: Int): Int? = if (at + 2 <= b.size) ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF) else null
    fun r32(b: ByteArray, at: Int): Long? = if (at + 4 <= b.size) ((r16(b, at)!!.toLong() shl 16) or r16(b, at + 2)!!.toLong()) else null

    fun fragments(unitId: Long, type: Int, body: ByteArray): List<ByteArray> {
        val n = maxOf(1, (body.size + CHUNK - 1) / CHUNK)
        if (n > 0xFFFF) return emptyList()
        return (0 until n).map { i ->
            val a = i * CHUNK; val b = minOf(a + CHUNK, body.size)
            u32(unitId) + u16(i) + u16(n) + byteArrayOf(type.toByte()) + body.copyOfRange(a, b)
        }
    }

    /** Annex-B (00 00 01 / 00 00 00 01 start codes) -> list of NAL units. */
    fun splitAnnexB(b: ByteArray): List<ByteArray> {
        val starts = mutableListOf<Pair<Int, Int>>()   // (start code index, nal start)
        var i = 0
        while (i + 3 <= b.size) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1) { starts.add(i to i + 3); i += 3 }
            else if (i + 4 <= b.size && b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 0 && b[i + 3].toInt() == 1) { starts.add(i to i + 4); i += 4 }
            else i++
        }
        return starts.mapIndexed { k, (_, s) -> b.copyOfRange(s, if (k + 1 < starts.size) starts[k + 1].first else b.size) }.filter { it.isNotEmpty() }
    }

    fun avccToAnnexB(avcc: ByteArray, from: Int): ByteArray {
        val out = ByteArrayOutputStream(avcc.size + 16)
        var i = from
        while (i + 4 <= avcc.size) {
            val len = r32(avcc, i)!!.toInt(); i += 4
            if (len <= 0 || i + len > avcc.size) break
            out.write(byteArrayOf(0, 0, 0, 1)); out.write(avcc, i, len); i += len
        }
        return out.toByteArray()
    }
}

/** Receives the other side's screen and draws it into a Surface from the call screen. */
class ScreenReceiver {
    var onActive: ((Boolean) -> Unit)? = null
    var onRotation: ((Int) -> Unit)? = null
    var onSize: ((Int, Int) -> Unit)? = null
    /** 2.8: the stream is the other side's camera (fill) rather than its screen (fit) */
    var onCamera: ((Boolean) -> Unit)? = null
    var sendCtl: ((ByteArray) -> Unit)? = null

    private class Partial(val type: Int, val count: Int, val parts: HashMap<Int, ByteArray>, val born: Long)
    private val q = Executors.newSingleThreadExecutor { r -> Thread(r, "pm.screen.rx") }
    private val partial = HashMap<Long, Partial>()
    private var lastUnit = 0L
    private var needKey = true
    private var lastPLI = 0L
    private var firstShown = false   // 1.9.10: until then, ask for a keyframe every 300 ms
    private var received = 0; private var lost = 0; private var frames = 0
    private var lastReport = System.currentTimeMillis()
    private var rotation = 1
    @Volatile private var active = false
    private var lastFrameAt = System.currentTimeMillis()
    private var config: ByteArray? = null
    private var configured: ByteArray? = null
    private var surface: Surface? = null
    private var codec: MediaCodec? = null
    private var pts = 0L

    fun setSurface(s: Surface?) = q.execute {
        if (s === surface) return@execute
        release(); surface = s; needKey = true
        if (s != null) { pli(true) }
    }

    fun control(d: ByteArray) = q.execute {
        when (d.firstOrNull()?.toInt()) {
            ScreenWire.STARTED -> {
                val cam = d.size > 1 && d[1].toInt() == ScreenWire.SRC_CAMERA
                val cb = onCamera; Handler(Looper.getMainLooper()).post { cb?.invoke(cam) }
                // 1.9.10: a repeated «started» after the picture shows changes nothing
                if (!(active && firstShown)) { setActive(true); needKey = true; pli(true) }
            }
            ScreenWire.STOPPED -> { setActive(false); reset() }
        }
    }

    fun fragment(d: ByteArray) = q.execute {
        if (d.size <= ScreenWire.FRAG_HEADER) return@execute
        val id = ScreenWire.r32(d, 0)!!; val idx = ScreenWire.r16(d, 4)!!; val n = ScreenWire.r16(d, 6)!!
        if (n <= 0 || idx >= n || n > ScreenWire.MAX_UNIT / ScreenWire.CHUNK + 1) return@execute
        val type = d[8].toInt() and 0xFF
        if (!active) setActive(true)
        lastFrameAt = System.currentTimeMillis()
        // older than (or the same as) the last completed unit, with u32 wrap-around
        if (lastUnit != 0L) { val diff = (id - lastUnit) and 0xFFFFFFFFL; if (diff == 0L || diff > 0x80000000L) return@execute }
        val p = partial[id] ?: Partial(type, n, HashMap(), System.currentTimeMillis())
        if (p.count != n) return@execute
        p.parts[idx] = d.copyOfRange(ScreenWire.FRAG_HEADER, d.size)
        received++
        if (p.parts.size == n) {
            partial.remove(id)
            val out = ByteArrayOutputStream(n * ScreenWire.CHUNK)
            for (i in 0 until n) p.parts[i]?.let { out.write(it) }
            complete(id, type, out.toByteArray())
        } else partial[id] = p
        expire(); maybeReport()
    }

    private fun isKey(body: ByteArray) = body.firstOrNull()?.toInt() == 1

    private fun complete(id: Long, type: Int, body: ByteArray) {
        val gap = if (lastUnit != 0L) (id - lastUnit) and 0xFFFFFFFFL else 1L
        if (gap > 1 && type == ScreenWire.FRAME && !isKey(body)) { lost += (gap - 1).toInt(); needKey = true; pli() }
        lastUnit = id
        if (type == ScreenWire.CONFIG) { config = body; return }
        if (type != ScreenWire.FRAME || body.size <= 6) return
        val key = isKey(body)
        if (needKey && !key) { pli(); return }
        // 1.7.4: a keyframe with no usable config (the config unit was lost) asks for a new keyframe right away,
        // instead of waiting silently for the periodic one 4 s later
        if (!ensureCodec()) { needKey = true; pli(); return }
        if (key) needKey = false
        val rot = body[1].toInt() and 0xFF
        if (rot != rotation) { rotation = rot; val cb = onRotation; Handler(Looper.getMainLooper()).post { cb?.invoke(rot) } }
        decode(ScreenWire.avccToAnnexB(body, 6))
        frames++
    }

    private fun ensureCodec(): Boolean {
        val c = config ?: return false
        val s = surface ?: return false
        if (codec != null && configured.contentEqualsOrNull(c)) return true
        release()
        val w = ScreenWire.r16(c, 0) ?: return false; val h = ScreenWire.r16(c, 2) ?: return false
        val spsLen = ScreenWire.r16(c, 4) ?: return false
        val ppsLen = ScreenWire.r16(c, 6 + spsLen) ?: return false
        if (c.size < 8 + spsLen + ppsLen) return false
        val sc = byteArrayOf(0, 0, 0, 1)
        return runCatching {
            val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(sc + c.copyOfRange(6, 6 + spsLen)))
                setByteBuffer("csd-1", ByteBuffer.wrap(sc + c.copyOfRange(8 + spsLen, 8 + spsLen + ppsLen)))
                setInteger("low-latency", 1)
            }
            val m = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            m.configure(f, s, null, 0); m.start()
            codec = m; configured = c
            val cb = onSize; Handler(Looper.getMainLooper()).post { cb?.invoke(w, h) }
            true
        }.getOrElse { release(); false }
    }

    private fun ByteArray?.contentEqualsOrNull(o: ByteArray) = this != null && contentEquals(o)

    private fun decode(annexB: ByteArray) {
        val m = codec ?: return
        try {
            val ii = m.dequeueInputBuffer(10_000)
            if (ii >= 0) {
                m.getInputBuffer(ii)!!.apply { clear(); put(annexB) }
                m.queueInputBuffer(ii, 0, annexB.size, pts, 0); pts += 50_000
            } else { needKey = true; pli() }
            val info = MediaCodec.BufferInfo()
            while (true) {
                val oi = m.dequeueOutputBuffer(info, 0)
                if (oi < 0) break
                m.releaseOutputBuffer(oi, true)   // show at once
                firstShown = true
            }
        } catch (e: Exception) { release(); needKey = true; pli() }
    }

    private fun expire() {
        val now = System.currentTimeMillis()
        val it = partial.entries.iterator()
        while (it.hasNext()) {
            val (_, p) = it.next()
            if (now - p.born > 800) { it.remove(); lost++; if (p.type == ScreenWire.FRAME) { needKey = true; pli() } }
        }
        if (partial.size > 64) { partial.clear(); needKey = true; pli() }
    }

    /** 1.9.30: a video call's media path just opened: ask for a keyframe every 300 ms until the first picture shows. */
    fun expectVideo() {
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        for (i in 1..16) h.postDelayed({ q.execute { if (!firstShown) pli(true) } }, 300L * i)
    }

    private fun pli(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPLI < (if (firstShown) 500 else 300)) return
        lastPLI = now
        sendCtl?.invoke(byteArrayOf(ScreenWire.PLI.toByte()))
    }

    private fun maybeReport() {
        val now = System.currentTimeMillis()
        if (now - lastReport < 1000) return
        val total = received + lost
        val permille = if (total > 0) minOf(1000, lost * 1000 / total) else 0
        sendCtl?.invoke(byteArrayOf(ScreenWire.REPORT.toByte()) + ScreenWire.u16(permille) + ScreenWire.u16(frames))
        received = 0; lost = 0; frames = 0; lastReport = now
    }

    /** relay keepalive (1/s): the stream ended without a "stopped" */
    fun tick() = q.execute { if (active && System.currentTimeMillis() - lastFrameAt > 5000) { setActive(false); reset() } }

    private fun setActive(on: Boolean) {
        if (active == on) return
        active = on
        val cb = onActive; Handler(Looper.getMainLooper()).post { cb?.invoke(on) }
    }

    private fun reset() { partial.clear(); lastUnit = 0; needKey = true; config = null; firstShown = false; release() }

    private fun release() {
        runCatching { codec?.stop() }; runCatching { codec?.release() }; codec = null; configured = null
    }

    fun close() = q.execute { reset(); surface = null; q.shutdown() }
}

/**
 * Sends one video stream to the other side: this phone's screen (MediaProjection) or, in 2.8, its camera.
 * The two are exclusive; `started` carries the source byte (1 screen, 2 camera) so the viewer can fit or fill.
 */
class ScreenSender(private val ctx: Context, private val relay: MediaRelay) {
    var onState: ((Boolean) -> Unit)? = null
    /** 2.8: camera on/off (main thread) */
    var onCamera: ((Boolean) -> Unit)? = null
    private val q = Executors.newSingleThreadExecutor { r -> Thread(r, "pm.screen.tx") }
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var camera: CameraSource? = null
    /** 1.8: the camera failed after opening started (open/session) — the real reason */
    var onCameraFailed: ((String) -> Unit)? = null
    private var unitId = 0L
    @Volatile private var bitrate = 1_200_000
    private var lastPLI = 0L
    private var sps: ByteArray? = null; private var pps: ByteArray? = null
    private var w = 0; private var h = 0
    @Volatile var sharing = false; private set
    @Volatile var cameraOn = false; private set
    private var cameraLive = false
    private var preview: Triple<Surface, Int, Int>? = null
    private val main = Handler(Looper.getMainLooper())

    /** Last failure, for the user-facing error («المرمّز» = encoder, «الكاميرا» = camera). */
    @Volatile var lastError: String? = null

    /**
     * 1.8: tries the configuration step by step instead of failing on the first refusal (budget Qualcomm/MediaTek
     * encoders reject CBR, a fixed profile, or portrait sizes): full → no CBR → no profile → landscape-sized.
     */
    private fun openEncoder(fps: Int, repeatUs: Long?): Pair<MediaCodec, Surface> {
        var last: Exception? = null
        for (attempt in 0..2) {
            try { return openEncoderOnce(fps, repeatUs, cbr = attempt == 0, profile = attempt <= 1) }
            catch (e: Exception) { last = e }
        }
        throw last ?: IllegalStateException("encoder")
    }

    private fun openEncoderOnce(fps: Int, repeatUs: Long?, cbr: Boolean, profile: Boolean): Pair<MediaCodec, Surface> {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)   // 1.9.10: was 4 (a missed first keyframe cost up to 4 s)
            repeatUs?.let { setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, it) }   // static screens still send frames
            if (profile) setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            if (cbr) setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try { configureEncoder(c, f) } catch (e: Exception) { runCatching { c.release() }; throw e }
        val s = c.createInputSurface()
        c.start()
        return c to s
    }

    private fun configureEncoder(c: MediaCodec, f: MediaFormat) {
        c.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {}
            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                val data = runCatching {
                    val b = codec.getOutputBuffer(index)!!; b.position(info.offset); b.limit(info.offset + info.size)
                    ByteArray(info.size).also { b.get(it) }
                }.getOrNull()
                runCatching { codec.releaseOutputBuffer(index, false) }
                if (data != null) q.execute { output(data, info.flags, info.presentationTimeUs) }
            }
            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) { main.post { stopSharing(); stopCamera() } }
            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {}
        })
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }

    /** Starts after the user allowed screen capture (the call service must already run as a mediaProjection service). */
    fun start(p: MediaProjection): Boolean {
        if (sharing) return true
        if (cameraOn) stopCamera()
        val m = ctx.resources.displayMetrics
        val long = maxOf(m.widthPixels, m.heightPixels).toFloat()
        val k = minOf(1f, 1280f / long)
        w = ((m.widthPixels * k).toInt() / 16) * 16; h = ((m.heightPixels * k).toInt() / 16) * 16
        return try {
            val (c, s) = openEncoder(20, 250_000L)
            codec = c; inputSurface = s
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { main.post { stopSharing() } } }, main)
            display = p.createVirtualDisplay("ProjectM-share", w, h, m.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, s, null, null)
            projection = p
            sharing = true
            relay.send(MediaRelay.VIDEO_CTL, byteArrayOf(ScreenWire.STARTED.toByte(), ScreenWire.SRC_SCREEN.toByte()))
            onState?.invoke(true)
            true
        } catch (e: Exception) { stopSharing(); runCatching { p.stop() }; false }
    }

    // MARK: 2.8 camera

    /** Camera on: preview right away; frames go out only when [live] (the call is connected). Main thread. */
    fun startCamera(front: Boolean, live: Boolean): Boolean {
        if (cameraOn) { if (live) goLive(); return true }
        if (sharing) stopSharing()
        lastError = null
        // 1.8: size / fps / bitrate from what this phone's encoder and camera report, best first, falling back
        val prof = DeviceProfile.get(ctx)
        var opened: Pair<MediaCodec, Surface>? = null
        var mode: DeviceProfile.VideoMode? = null
        for (m in prof.callModes()) {
            w = m.w; h = m.h; bitrate = m.bitrate
            opened = runCatching { openEncoder(m.fps, null) }.onFailure { lastError = L.s(R.string.s0378, it.javaClass.simpleName, it.message ?: "").trim() }.getOrNull()
            if (opened != null) { mode = m; break }
        }
        if (opened == null || mode == null) { android.util.Log.w("PM.video", "encoder failed: $lastError · ${prof.summary()}"); return false }
        return try {
            val (c, s) = opened
            codec = c; inputSurface = s
            val cam = CameraSource(ctx, s, w, h, mode.fps) { why -> main.post { lastError = L.s(R.string.s0359, why); android.util.Log.w("PM.video", "camera failed: $why · ${prof.summary()}"); stopCamera(); onCameraFailed?.invoke(why) } }
            camera = cam
            preview?.let { (ps, pw, ph) -> cam.setPreview(ps, pw, ph) }
            cam.start(front)
            cameraOn = true
            cameraLive = false
            onCamera?.invoke(true)
            if (live) goLive()
            true
        } catch (e: Exception) { lastError = L.s(R.string.s0360, e.javaClass.simpleName, e.message ?: "").trim(); stopCamera(); false }
    }

    /** The call connected: start sending the camera (or it was turned on mid-call). */
    fun goLive() {
        val cam = camera ?: return
        if (cameraLive) return
        cameraLive = true
        cam.live = true
        relay.send(MediaRelay.VIDEO_CTL, byteArrayOf(ScreenWire.STARTED.toByte(), ScreenWire.SRC_CAMERA.toByte()))
        codec?.let { c -> runCatching { c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } }
        // 1.7.4: a second keyframe shortly after, in case the first one is lost while the path settles
        // 1.9.10: repeat «started» (one unreliable packet) and a keyframe over the first 2 s
        for (ms in longArrayOf(300, 700, 1200, 2000)) main.postDelayed({
            if (cameraLive) {
                relay.send(MediaRelay.VIDEO_CTL, byteArrayOf(ScreenWire.STARTED.toByte(), ScreenWire.SRC_CAMERA.toByte()))
                codec?.let { c -> runCatching { c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } }
            }
        }, ms)
    }

    fun switchCamera(front: Boolean) { camera?.switch(front) }

    /** The local preview view (null when it goes away). */
    fun setPreview(s: Surface?, pw: Int, ph: Int) {
        preview = s?.let { Triple(it, pw, ph) }
        camera?.setPreview(s, pw, ph)
    }

    fun stopCamera() {
        val was = cameraOn
        val live = cameraLive
        cameraOn = false; cameraLive = false
        camera?.stop(); camera = null
        releaseEncoder()
        if (was) { if (live) relay.send(MediaRelay.VIDEO_CTL, byteArrayOf(ScreenWire.STOPPED.toByte())); onCamera?.invoke(false) }
    }

    private fun releaseEncoder() {
        runCatching { codec?.stop() }; runCatching { codec?.release() }; codec = null
        runCatching { inputSurface?.release() }; inputSurface = null
        sps = null; pps = null
    }

    private fun output(data: ByteArray, flags: Int, ptsUs: Long) {
        if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
            for (nal in ScreenWire.splitAnnexB(data)) when (nal[0].toInt() and 0x1F) { 7 -> sps = nal; 8 -> pps = nal }
            return
        }
        val nals = ScreenWire.splitAnnexB(data)
        // some encoders put SPS/PPS in front of each keyframe instead of a config buffer
        for (nal in nals) when (nal[0].toInt() and 0x1F) { 7 -> sps = nal; 8 -> pps = nal }
        val key = flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        if (key) {
            val s = sps ?: return; val p = pps ?: return
            forward(ScreenWire.CONFIG, ScreenWire.u16(w) + ScreenWire.u16(h) + ScreenWire.u16(s.size) + s + ScreenWire.u16(p.size) + p)
        }
        val avcc = ByteArrayOutputStream(data.size + 16)
        for (nal in nals) { val t = nal[0].toInt() and 0x1F; if (t == 7 || t == 8 || t == 9) continue; avcc.write(ScreenWire.u32(nal.size.toLong())); avcc.write(nal) }
        val body = avcc.toByteArray()
        if (body.isEmpty()) return
        forward(ScreenWire.FRAME, byteArrayOf(if (key) 1 else 0, 1) + ScreenWire.u32((ptsUs / 1000) and 0xFFFFFFFFL) + body)
    }

    private fun forward(type: Int, body: ByteArray) {
        if (body.size > ScreenWire.MAX_UNIT) return
        unitId = (unitId + 1) and 0xFFFFFFFFL
        relay.sendBatch(MediaRelay.VIDEO, ScreenWire.fragments(unitId, type, body))
    }

    /** PLI / loss report from the viewer. */
    fun control(d: ByteArray) = q.execute {
        val c = codec ?: return@execute
        when (d.firstOrNull()?.toInt()) {
            ScreenWire.PLI -> {
                val now = System.currentTimeMillis()
                if (now - lastPLI < 250) return@execute   // 1.9.10: was 500
                lastPLI = now
                runCatching { c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
            }
            ScreenWire.REPORT -> {
                val loss = ScreenWire.r16(d, 1) ?: return@execute
                var b = when { loss > 50 -> bitrate * 0.7; loss > 10 -> bitrate * 0.9; else -> bitrate * 1.08 }.toInt()
                b = b.coerceIn(250_000, 2_500_000)
                if (b != bitrate) { bitrate = b; runCatching { c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, b) }) } }
            }
        }
    }

    fun stopSharing() {
        val was = sharing
        sharing = false
        runCatching { display?.release() }; display = null
        if (!cameraOn) releaseEncoder()
        runCatching { projection?.stop() }; projection = null
        if (was) { relay.send(MediaRelay.VIDEO_CTL, byteArrayOf(ScreenWire.STOPPED.toByte())); onState?.invoke(false) }
    }

    fun stop() { stopSharing(); stopCamera() }

    fun close() { stop(); q.shutdown() }
}
