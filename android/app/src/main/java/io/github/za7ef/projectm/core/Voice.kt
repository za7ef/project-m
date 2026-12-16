// Copyright © 2026 za7ef
// Voice notes like iOS VoiceRecorder: AAC in an MPEG-4 (m4a) file, 24 kHz mono, 32 kbps, max 15 minutes,
// with level metering every 50 ms for the live waveform and a 64-point waveform sent with the note.
// Platform MediaRecorder / MediaPlayer only.
package io.github.za7ef.projectm.core

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import io.github.za7ef.projectm.data.Attachment
import io.github.za7ef.projectm.data.AttachmentKind
import java.io.File
import java.util.UUID
import kotlin.math.log10

class VoiceRecorder(private val ctx: Context) {
    val recording = mutableStateOf(false)
    val levels = mutableStateListOf<Float>()
    val elapsed = mutableStateOf(0.0)
    // 1.9.5: MediaRecorder.prepare/start/stop and the file read run on one background thread (they used to run on
    // the main thread at touch-down and release, a visible pause on many phones). The UI state flips at once on main;
    // the single thread keeps start → stop in order even for a very quick press.
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var recorder: MediaRecorder? = null      // written on io, read by the main-thread meter
    private var file: File? = null                              // io only
    @Volatile private var started = 0L
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (!recording.value) return
            val r = recorder
            if (r != null) {
                val amp = runCatching { r.maxAmplitude }.getOrDefault(0)           // 0…32767 since the last call
                val db = if (amp > 0) 20 * log10(amp / 32767.0) else -160.0          // dBFS, like averagePower
                levels.add(((db + 50) / 50).toFloat().coerceIn(0f, 1f))
                if (levels.size > 20_000) repeat(levels.size - 20_000) { levels.removeAt(0) }
                elapsed.value = (System.currentTimeMillis() - started) / 1000.0
                if (elapsed.value >= MAX_SECONDS) return
            }
            main.postDelayed(this, 50)
        }
    }

    companion object { const val MAX_SECONDS = 15 * 60.0 }

    private var warm: MediaRecorder? = null      // io only
    private var warmFile: File? = null           // io only

    private fun build(f: File): MediaRecorder {
        @Suppress("DEPRECATION")
        val r = if (android.os.Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
        r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        r.setAudioSamplingRate(24_000)
        r.setAudioChannels(1)
        r.setAudioEncodingBitRate(32_000)
        r.setMaxDuration((MAX_SECONDS * 1000).toInt())
        r.setOutputFile(f.absolutePath)
        r.prepare()
        return r
    }

    /** Prepares a recorder ahead (chat opened / after each note), off the main thread. */
    fun prewarm() {
        io.execute {
            if (warm != null || recorder != null) return@execute
            val f = File(ctx.cacheDir, UUID.randomUUID().toString() + ".m4a")
            runCatching { warm = build(f); warmFile = f }.onFailure { f.delete() }
        }
    }

    fun release() {
        io.execute {
            runCatching { warm?.release() }; warm = null
            warmFile?.delete(); warmFile = null
        }
    }

    /** Must be called with RECORD_AUDIO granted. The recording UI shows at once; capture starts on the io thread. */
    fun start(): Boolean {
        if (recording.value) return true
        levels.clear(); elapsed.value = 0.0; started = System.currentTimeMillis()
        recording.value = true
        main.post(tick)
        io.execute {
            val w = warm; val wf = warmFile
            warm = null; warmFile = null
            val f: File = if (w != null && wf != null) wf else File(ctx.cacheDir, UUID.randomUUID().toString() + ".m4a")
            var r: MediaRecorder? = null
            try {
                var rec = if (w != null && wf != null) w else build(f)
                r = rec
                try { rec.start() } catch (e: Exception) {
                    // 1.9.30: a recorder prepared earlier (app just opened, or the mic was held by a call) can fail to
                    // start on the first press; retry once with a fresh one instead of dropping the press
                    runCatching { rec.release() }
                    rec = build(f); r = rec
                    rec.start()
                }
                started = System.currentTimeMillis()
                file = f; recorder = rec
            } catch (e: Exception) {
                runCatching { r?.release() }; f.delete()
                main.post { recording.value = false; main.removeCallbacks(tick) }
            }
        }
        return true
    }

    /** Stops at once in the UI; finalizing and reading the file happen on the io thread, then [onResult] runs on
     *  main with the bytes and metadata (not called when cancelled, failed or shorter than 0.7 s). */
    fun stop(cancel: Boolean, onResult: ((Pair<ByteArray, Attachment>) -> Unit)? = null) {
        main.removeCallbacks(tick)
        recording.value = false
        val lv = levels.toList()
        io.execute {
            val r = recorder ?: return@execute
            val dur = (System.currentTimeMillis() - started) / 1000.0
            val ok = runCatching { r.stop() }.isSuccess
            runCatching { r.release() }
            recorder = null
            val f = file; file = null
            if (cancel || !ok || dur < 0.7 || f == null) { f?.delete(); return@execute }
            val data = runCatching { f.readBytes() }.getOrNull()
            f.delete()
            if (data == null || data.isEmpty()) return@execute
            val a = Attachment(AttachmentKind.voice, mime = "audio/mp4", duration = minOf(dur, MAX_SECONDS), size = data.size,
                waveform = downsample(lv, 64))
            if (onResult != null) main.post { onResult(data to a) }
        }
    }

    fun downsample(l: List<Float>, n: Int): List<Int> {
        if (l.isEmpty()) return emptyList()
        return (0 until n).map { i ->
            val a = i * l.size / n
            val b = maxOf(a + 1, (i + 1) * l.size / n)
            val peak = l.subList(a, minOf(b, l.size)).maxOrNull() ?: 0f
            (peak * 255).toInt().coerceIn(0, 255)
        }
    }
}

/** Plays one voice note at a time (iOS VoicePlayer.shared). */
object VoicePlayer {
    val playingId = mutableStateOf<String?>(null)
    val progress = mutableStateOf(0f)
    private var player: MediaPlayer? = null
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            runCatching { if (p.duration > 0) progress.value = (p.currentPosition.toFloat() / p.duration).coerceIn(0f, 1f) }
            main.postDelayed(this, 50)
        }
    }

    fun toggle(id: String, file: File) {
        if (playingId.value == id) { stop(); return }
        stop()
        try {
            val p = MediaPlayer()
            p.setDataSource(file.absolutePath)
            p.setOnCompletionListener { stop() }
            p.setOnErrorListener { _, _, _ -> stop(); true }
            p.prepare()
            p.start()
            player = p; playingId.value = id
            main.post(tick)
        } catch (_: Exception) { stop() }
    }

    fun stop() {
        main.removeCallbacks(tick)
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null; playingId.value = null; progress.value = 0f
    }
}
