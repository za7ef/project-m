// Copyright © 2026 za7ef
// 1.9.1: caller-side tones, synthesized in code (no audio files): ringback 440+480 Hz, 1 s on / 3 s off, while the
// other side rings; and a short busy tone (480+620 Hz, 3 × 0.25 s) when the call is declined or the peer is busy.
// Played as in-call audio (USAGE_VOICE_COMMUNICATION in MODE_IN_COMMUNICATION), so it follows the call route
// (earpiece, or the loudspeaker for video) and is heard in silent/vibrate mode, like the ringback of a phone call.
package io.github.za7ef.projectm.core

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

object CallTones {
    private const val RATE = 16_000
    private var track: AudioTrack? = null

    /** [onSec] of the dual tone, then silence up to [periodSec], repeated [reps] times. 20 ms fades, no clicks. */
    private fun pcm(f1: Double, f2: Double, onSec: Double, periodSec: Double, reps: Int, amp: Double): ShortArray {
        val per = (RATE * periodSec).toInt(); val on = (RATE * onSec).toInt(); val fade = RATE * 0.02
        val out = ShortArray(per * reps)
        for (r in 0 until reps) for (i in 0 until on) {
            val t = i.toDouble() / RATE
            val env = min(1.0, min(i / fade, (on - i) / fade))
            val v = (sin(2 * PI * f1 * t) + sin(2 * PI * f2 * t)) * 0.5 * amp * env
            out[r * per + i] = (v * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private val ringback by lazy { pcm(440.0, 480.0, 1.0, 4.0, 1, 0.5) }   // 1.9.5: was 0.22 (≈ −13 dBFS), too quiet in the earpiece
    private val busy by lazy { pcm(480.0, 620.0, 0.25, 0.5, 3, 0.22) }

    private fun build(data: ShortArray): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(data.size * 2).build()
        .also { it.write(data, 0, data.size) }

    private fun route(ctx: Context, speaker: Boolean) {
        ctx.getSystemService(AudioManager::class.java)?.mode = AudioManager.MODE_IN_COMMUNICATION
        CallAudio.setSpeaker(ctx, speaker)
    }

    @Synchronized fun startRingback(ctx: Context, speaker: Boolean) {
        if (track != null) return
        runCatching {
            route(ctx, speaker)
            track = build(ringback).apply { setLoopPoints(0, ringback.size, -1); play() }
        }
    }

    /** [restoreMode] false when call media takes over the audio mode right after. */
    @Synchronized fun stop(ctx: Context, restoreMode: Boolean) {
        val t = track ?: return
        track = null
        runCatching { t.stop() }; runCatching { t.release() }
        if (restoreMode) runCatching {
            CallAudio.setSpeaker(ctx, false)
            ctx.getSystemService(AudioManager::class.java)?.mode = AudioManager.MODE_NORMAL
        }
    }

    /** Short busy/declined tone after the call ended; restores the normal audio mode afterwards. */
    @Synchronized fun playBusy(ctx: Context, speaker: Boolean) {
        stop(ctx, false)
        runCatching {
            route(ctx, speaker)
            val t = build(busy); track = t
            t.setNotificationMarkerPosition(busy.size - 1)
            t.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(a: AudioTrack?) { if (track === t) stop(ctx, true) }
                override fun onPeriodicNotification(a: AudioTrack?) {}
            })
            t.play()
        }
    }
}
