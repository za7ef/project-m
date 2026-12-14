// Copyright © 2026 za7ef
// 1.8: the app adapts to the phone by what it can do (no model lists). Measured once per device + app build, cached.
//  • calls: video size / fps / bitrate from the H.264 encoder's real limits, the camera's hardware level and
//    fps ranges, RAM and CPU cores
//  • looks: the live glass blur (RenderEffect + lens shader) only on capable phones; a flat translucent fill otherwise
//  • app lock: shown only when the phone has a fingerprint/face sensor or a screen lock
package io.github.za7ef.projectm.core

import android.app.ActivityManager
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import org.json.JSONObject

data class DeviceProfile(
    val api: Int, val lowRam: Boolean, val ramMb: Int, val memClassMb: Int, val cores: Int,
    val avcMaxW: Int, val avcMaxH: Int, val avcPortraitOk: Boolean, val cbr: Boolean, val hevc: Boolean,
    val camLevel: Int, val camMaxFps: Int, val biometric: Boolean,
) {
    /** 0 low, 1 mid, 2 high */
    val tier: Int get() = when {
        lowRam || ramMb < 3500 || cores < 6 || camLevel == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> 0
        ramMb < 7000 || api < 31 -> 1
        else -> 2
    }
    /** live backdrop blur and the lens shader (RenderEffect needs API 31; cheap fill on low tier) */
    val richGlass: Boolean get() = api >= 31 && tier >= 1
    val camLevelName: String get() = when (camLevel) {
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
        -1 -> "none"
        else -> "?"
    }

    data class VideoMode(val w: Int, val h: Int, val fps: Int, val bitrate: Int)

    /** Call video modes, best first, all within what the encoder reports. The caller tries them in order. */
    fun callModes(): List<VideoMode> {
        val all = listOf(VideoMode(720, 1280, 24, 1_200_000), VideoMode(540, 960, 24, 850_000),
            VideoMode(480, 848, 20, 650_000), VideoMode(360, 640, 15, 420_000))
        val start = when (tier) { 2 -> 0; 1 -> 0; else -> 1 }
        val fpsCap = camMaxFps.coerceIn(15, 30)
        return all.drop(start).filter { minOf(it.w, it.h) <= minOf(avcMaxW, avcMaxH) && maxOf(it.w, it.h) <= maxOf(avcMaxW, avcMaxH) }
            .map { it.copy(fps = minOf(it.fps, fpsCap)) }
            .ifEmpty { listOf(VideoMode(360, 640, 15, 420_000)) }
    }

    fun summary() = "API $api · RAM ${ramMb}MB${if (lowRam) " (low)" else ""} · $cores cores · H.264 ≤${avcMaxW}×$avcMaxH" +
        "${if (cbr) " CBR" else ""}${if (hevc) " · HEVC" else ""} · camera $camLevelName ≤${camMaxFps}fps · tier $tier"

    private fun json() = JSONObject().apply {
        put("api", api); put("lowRam", lowRam); put("ramMb", ramMb); put("memClassMb", memClassMb); put("cores", cores)
        put("avcMaxW", avcMaxW); put("avcMaxH", avcMaxH); put("avcPortraitOk", avcPortraitOk); put("cbr", cbr); put("hevc", hevc)
        put("camLevel", camLevel); put("camMaxFps", camMaxFps); put("biometric", biometric)
    }

    companion object {
        @Volatile private var cached: DeviceProfile? = null
        private const val V = 1

        /** Safe middle-of-the-road values used until the background check finishes (never blocks the UI). */
        val DEFAULT = DeviceProfile(Build.VERSION.SDK_INT, false, 4000, 256, 8, 1920, 1088, true, false, false,
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED, 30, false)

        fun get(@Suppress("UNUSED_PARAMETER") ctx: Context): DeviceProfile = cached ?: DEFAULT

        /** Called once at app start: reads the cache (re-measures after an OS or app update) on a background thread. */
        fun warmUp(ctx: Context) {
            val app = ctx.applicationContext
            Thread({ runCatching { cached = load(app) } }, "pm.deviceprofile").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
        }

        private fun load(ctx: Context): DeviceProfile {
            val prefs = ctx.getSharedPreferences("device_profile", Context.MODE_PRIVATE)
            val key = "$V|${Build.FINGERPRINT}|${io.github.za7ef.projectm.BuildConfig.VERSION_CODE}"
            if (prefs.getString("key", null) == key) runCatching {
                val o = JSONObject(prefs.getString("json", "")!!)
                // biometric enrolment can change, so it is checked live
                return DeviceProfile(o.getInt("api"), o.getBoolean("lowRam"), o.getInt("ramMb"), o.getInt("memClassMb"), o.getInt("cores"),
                    o.getInt("avcMaxW"), o.getInt("avcMaxH"), o.getBoolean("avcPortraitOk"), o.getBoolean("cbr"), o.getBoolean("hevc"),
                    o.getInt("camLevel"), o.getInt("camMaxFps"), biometricNow(ctx))
            }
            val p = measure(ctx)
            prefs.edit().putString("key", key).putString("json", p.json().toString()).apply()
            return p
        }

        fun biometricNow(ctx: Context): Boolean = runCatching {
            val bm = ctx.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
            if (Build.VERSION.SDK_INT >= 30) bm.canAuthenticate(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL) == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
            else @Suppress("DEPRECATION") (bm.canAuthenticate() == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS ||
                ctx.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure)
        }.getOrDefault(false)

        private fun measure(ctx: Context): DeviceProfile {
            val am = ctx.getSystemService(ActivityManager::class.java)
            val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            var maxW = 1280; var maxH = 720; var portrait = true; var cbr = false; var hevc = false
            runCatching {
                val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }
                hevc = infos.any { i -> i.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) } }
                val avc = infos.filter { i -> i.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
                    .sortedBy { if (Build.VERSION.SDK_INT >= 29 && !it.isHardwareAccelerated) 1 else 0 }.firstOrNull()
                if (avc != null) {
                    val caps = avc.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    val v = caps.videoCapabilities
                    maxW = v.supportedWidths.upper; maxH = v.supportedHeights.upper
                    portrait = v.isSizeSupported(720, 1280)
                    cbr = caps.encoderCapabilities.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                }
            }
            var level = -1; var fps = 30
            runCatching {
                val cm = ctx.getSystemService(CameraManager::class.java)
                val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT }
                    ?: cm.cameraIdList.firstOrNull()
                if (id != null) {
                    val ch = cm.getCameraCharacteristics(id)
                    level = ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) ?: -1
                    fps = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty().maxOfOrNull { it.upper }?.coerceAtMost(30) ?: 30
                }
            }
            return DeviceProfile(Build.VERSION.SDK_INT, am.isLowRamDevice, (mi.totalMem / 1_048_576L).toInt(), am.memoryClass,
                Runtime.getRuntime().availableProcessors(), maxW, maxH, portrait, cbr, hevc, level, fps, biometricNow(ctx))
        }
    }
}
