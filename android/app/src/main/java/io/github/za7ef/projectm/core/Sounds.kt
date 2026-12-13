// Copyright © 2026 za7ef
// iMessage-like send/receive feedback, like iOS 2.8: our own synthesized sounds (no audio files from anyone),
// a soft "swoosh" on send and a short "pop" on receive, with a light haptic.
// Silent when: the toggle is off, the ringer is on silent/vibrate, or Do Not Disturb is filtering.
package io.github.za7ef.projectm.core

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.VibrationEffect
import android.os.Vibrator
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

object Sounds {
    private const val RATE = 44_100
    private const val PREFS = "pm_ui"
    private const val KEY = "messageSounds"

    fun enabled(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)
    fun setEnabled(ctx: Context, on: Boolean) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

    /** Ringer normal and no Do Not Disturb filter. */
    private fun allowed(ctx: Context): Boolean {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return false
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        val nm = ctx.getSystemService(NotificationManager::class.java)
        return nm == null || nm.currentInterruptionFilter <= NotificationManager.INTERRUPTION_FILTER_ALL
    }

    // swoosh: a falling-pitch sine with filtered noise, 0.28 s
    private val swoosh: ShortArray by lazy {
        val n = (RATE * 0.28).toInt(); val rnd = java.util.Random(7); var lp = 0.0; var phase = 0.0
        ShortArray(n) { i ->
            val t = i.toDouble() / n
            val f = 1400.0 - 900.0 * t
            phase += 2 * PI * f / RATE
            lp += 0.08 * (rnd.nextGaussian() - lp)
            val env = sin(PI * t) * (1 - t * 0.4)
            ((0.35 * sin(phase) + 0.9 * lp) * env * 0.5 * Short.MAX_VALUE).toInt().coerceIn(-32767, 32767).toShort()
        }
    }

    // pop: two quick rising tones with a fast decay, 0.12 s
    private val pop: ShortArray by lazy {
        val n = (RATE * 0.12).toInt(); var phase = 0.0
        ShortArray(n) { i ->
            val t = i.toDouble() / RATE
            val f = if (t < 0.05) 880.0 else 1320.0
            phase += 2 * PI * f / RATE
            val env = exp(-((t % 0.05) * 60)) * (if (t < 0.003) t / 0.003 else 1.0)
            (sin(phase) * env * 0.45 * Short.MAX_VALUE).toInt().toShort()
        }
    }

    fun sent(ctx: Context) = play(ctx, swoosh, 12)
    fun received(ctx: Context) = play(ctx, pop, 20)

    private fun play(ctx: Context, pcm: ShortArray, hapticMs: Long) {
        if (!enabled(ctx)) return
        runCatching {
            ctx.getSystemService(Vibrator::class.java)?.takeIf { it.hasVibrator() }
                ?.vibrate(VibrationEffect.createOneShot(hapticMs, 60))
        }
        if (!allowed(ctx)) return
        Thread {
            runCatching {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(pcm.size * 1000L / RATE + 60)
                track.release()
            }
        }.start()
    }
}
