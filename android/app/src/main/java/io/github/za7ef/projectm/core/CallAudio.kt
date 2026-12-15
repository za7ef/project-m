// Copyright © 2026 za7ef
// Voice path with Android system parts only (iOS CallAudio.swift):
// microphone (VOICE_COMMUNICATION + echo cancel / noise suppression) -> 48 kHz mono -> Opus 20 ms frames (MediaCodec)
// -> MediaRelay; and the reverse (Opus -> MediaCodec -> AudioTrack). Opus encode needs Android 10, our minimum.
package io.github.za7ef.projectm.core

import io.github.za7ef.projectm.R

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class CallAudio(private val ctx: Context) {
    companion object {
        const val RATE = 48_000
        const val FRAME = 960                     // 20 ms
        private const val PRE_SKIP = 312

        fun setSpeaker(ctx: Context, on: Boolean) {
            val am = ctx.getSystemService(AudioManager::class.java)
            if (Build.VERSION.SDK_INT >= 31) {
                if (on) am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { am.setCommunicationDevice(it) }
                else am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = on
            }
        }
    }

    @Volatile var muted = false
    /** Opus packet ready to send (capture thread). */
    @Volatile var onEncoded: ((ByteArray) -> Unit)? = null
    /** input level 0…1 for the speaking indicator */
    @Volatile var onLevel: ((Float) -> Unit)? = null

    private var rec: AudioRecord? = null
    private var track: AudioTrack? = null
    private var enc: MediaCodec? = null
    private var dec: MediaCodec? = null
    private val decLock = Any()
    private var effects = mutableListOf<android.media.audiofx.AudioEffect>()
    @Volatile private var running = false
    private var thread: Thread? = null
    private var pts = 0L
    private var decPts = 0L
    private var sessionId = 0
    // 1.9.23 calls with more people: every other speaker has their own decoder and track (the system mixes the tracks)
    private class Voice(val dec: MediaCodec, val track: AudioTrack) { var pts = 0L }
    private val voices = HashMap<Int, Voice>()
    private var mainSide = -1
    /** 1.9.24 spaces: a listener only plays (no microphone at all) */
    @Volatile var listenOnly = false
    /** side → (peak 0…1, when) of what we last played, for the speaking rings */
    private val peaks = java.util.concurrent.ConcurrentHashMap<Int, Pair<Float, Long>>()
    fun speaking(now: Long = System.currentTimeMillis()): Set<Int> = peaks.filterValues { (p, t) -> p > 0.06f && now - t < 450 }.keys

    @SuppressLint("MissingPermission")
    fun start() {
        val am = ctx.getSystemService(AudioManager::class.java)
        am.mode = AudioManager.MODE_IN_COMMUNICATION

        val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        e.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
            setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        e.start(); enc = e
        if (listenOnly) { runCatching { e.stop() }; runCatching { e.release() }; enc = null }

        val d = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        configureDecoder(d)
        d.start(); dec = d

        if (listenOnly) {
            sessionId = am.generateAudioSessionId()
            val t = newTrack(sessionId); t.play(); track = t
            running = true
            return
        }
        val minRec = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minRec, FRAME * 2 * 4))
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); throw IllegalStateException(L.s(R.string.s0545)) }
        rec = r
        val sid = r.audioSessionId
        sessionId = sid
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sid)?.let { it.enabled = true; effects.add(it) }
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sid)?.let { it.enabled = true; effects.add(it) }
        if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(sid)?.let { it.enabled = true; effects.add(it) }

        val t = newTrack(sid)
        t.play(); track = t

        running = true
        r.startRecording()
        thread = Thread({ captureLoop() }, "pm.call.mic").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    private fun configureDecoder(d: MediaCodec) {
        d.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1).apply {
            setByteBuffer("csd-0", opusHead())
            setByteBuffer("csd-1", ns(PRE_SKIP * 1_000_000_000L / RATE))
            setByteBuffer("csd-2", ns(80_000_000L))
        }, null, null, 0)
    }

    private fun newTrack(sid: Int): AudioTrack {
        val minPlay = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minPlay, FRAME * 2 * 8))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setSessionId(sid)
            .build()
    }

    private fun opusHead(): ByteBuffer = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("OpusHead".toByteArray()); put(1); put(1); putShort(PRE_SKIP.toShort()); putInt(RATE); putShort(0); put(0); flip()
    }

    private fun ns(v: Long): ByteBuffer = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).apply { putLong(v); flip() }

    private fun captureLoop() {
        val pcm = ShortArray(FRAME)
        val bytes = ByteArray(FRAME * 2)
        val info = MediaCodec.BufferInfo()
        while (running) {
            val r = rec ?: break
            var got = 0
            while (got < FRAME && running) {
                val n = r.read(pcm, got, FRAME - got)
                if (n <= 0) break
                got += n
            }
            if (got < FRAME) continue
            var peak = 0
            for (s in pcm) peak = maxOf(peak, abs(s.toInt()))
            onLevel?.invoke(minOf(peak / 16384f, 1f))
            if (muted) continue
            for (i in 0 until FRAME) { bytes[2 * i] = pcm[i].toByte(); bytes[2 * i + 1] = (pcm[i].toInt() shr 8).toByte() }
            val e = enc ?: break
            try {
                val ii = e.dequeueInputBuffer(5_000)
                if (ii >= 0) {
                    e.getInputBuffer(ii)!!.apply { clear(); put(bytes) }
                    e.queueInputBuffer(ii, 0, bytes.size, pts, 0)
                    pts += 20_000
                }
                while (true) {
                    val oi = e.dequeueOutputBuffer(info, 0)
                    if (oi < 0) break
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val out = ByteArray(info.size)
                        e.getOutputBuffer(oi)!!.apply { position(info.offset); get(out) }
                        onEncoded?.invoke(out)
                    }
                    e.releaseOutputBuffer(oi, false)
                }
            } catch (_: Exception) { if (!running) break }
        }
    }

    /** Opus packet from the relay (receive thread). `side` = who sent it (1.9.23: one decoder per speaker). */
    fun play(packet: ByteArray, side: Int = -1) {
        if (!running || packet.isEmpty()) return
        synchronized(decLock) {
            if (mainSide == -1) mainSide = side
            if (side != mainSide) {
                val v = voices[side] ?: runCatching {
                    if (voices.size >= 7) return
                    val d = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
                    configureDecoder(d); d.start()
                    val t = newTrack(sessionId); t.play()
                    Voice(d, t).also { voices[side] = it }
                }.getOrNull() ?: return
                v.pts = decode(v.dec, v.track, packet, v.pts, side)
                return
            }
            val d = dec ?: return
            val t = track ?: return
            decPts = decode(d, t, packet, decPts, side)
        }
    }

    /** A speaker left the call: their decoder and track go. */
    fun dropSide(side: Int) = synchronized(decLock) {
        voices.remove(side)?.let { v -> runCatching { v.dec.stop() }; runCatching { v.dec.release() }; runCatching { v.track.stop() }; runCatching { v.track.release() } }
        Unit
    }

    private fun decode(d: MediaCodec, t: AudioTrack, packet: ByteArray, ptsIn: Long, side: Int = -1): Long {
        var decPts = ptsIn
        run {
            try {
                val ii = d.dequeueInputBuffer(2_000)
                if (ii >= 0) {
                    d.getInputBuffer(ii)!!.apply { clear(); put(packet) }
                    d.queueInputBuffer(ii, 0, packet.size, decPts, 0)
                    decPts += 20_000
                }
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val oi = d.dequeueOutputBuffer(info, 2_000)
                    if (oi < 0) break
                    if (info.size > 0) {
                        // the track holds ~160 ms; when it is full a non-blocking write drops the rest (latency over completeness)
                        val buf = d.getOutputBuffer(oi)!!
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        var peak = 0
                        val sb = buf.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
                        var k = 0
                        while (k < sb.remaining()) { val v = kotlin.math.abs(sb.get(k).toInt()); if (v > peak) peak = v; k += 4 }
                        peaks[side] = (peak / 16384f).coerceAtMost(1f) to System.currentTimeMillis()
                        t.write(buf, info.size, AudioTrack.WRITE_NON_BLOCKING)
                    }
                    d.releaseOutputBuffer(oi, false)
                }
            } catch (_: Exception) {}
        }
        return decPts
    }

    fun stop() {
        running = false
        runCatching { thread?.join(300) }
        runCatching { rec?.stop() }; runCatching { rec?.release() }; rec = null
        effects.forEach { runCatching { it.release() } }; effects.clear()
        runCatching { enc?.stop() }; runCatching { enc?.release() }; enc = null
        synchronized(decLock) {
            runCatching { dec?.stop() }; runCatching { dec?.release() }; dec = null
            runCatching { track?.stop() }; runCatching { track?.release() }; track = null
            for (v in voices.values) { runCatching { v.dec.stop() }; runCatching { v.dec.release() }; runCatching { v.track.stop() }; runCatching { v.track.release() } }
            voices.clear()
        }
        val am = ctx.getSystemService(AudioManager::class.java)
        runCatching { setSpeaker(ctx, false) }
        am.mode = AudioManager.MODE_NORMAL
    }
}
