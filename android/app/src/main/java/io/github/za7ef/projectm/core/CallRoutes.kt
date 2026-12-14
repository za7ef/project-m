// Copyright © 2026 za7ef
// 1.9.1: audio output picker for calls (iOS CallRoutes.swift). With a Bluetooth / wired headset or car audio
// connected, the speaker button opens a menu (the phone's earpiece, the loudspeaker, and each device by its name,
// with a check on the current route); with nothing connected it stays a loudspeaker toggle. Route changes are
// followed live: a headset that connects mid-call takes over, unplugging it falls back to the earpiece/speaker.
// API 31+: communication devices; API 29–30: speakerphone + Bluetooth SCO.
package io.github.za7ef.projectm.core

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.github.za7ef.projectm.R
import kotlinx.coroutines.flow.MutableStateFlow

enum class RouteKind { receiver, speaker, headphones, earbuds, bluetooth, car }

data class AudioRoute(val id: String, val name: String, val kind: RouteKind) {
    val external get() = kind != RouteKind.receiver && kind != RouteKind.speaker
}

class CallRoutes(private val ctx: Context) {
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    val routes = MutableStateFlow<List<AudioRoute>>(emptyList())
    val currentId = MutableStateFlow("receiver")
    /** Called on the main thread after any change, with «the loudspeaker is in use». */
    var onChange: ((speaker: Boolean) -> Unit)? = null
    private var active = false
    private var scoWanted = false   // API < 31: the user picked the Bluetooth headset
    private var since = 0L

    val hasExternal get() = routes.value.any { it.external }
    val externalInUse get() = routes.value.firstOrNull { it.id == currentId.value }?.external == true

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            // a headset connecting mid-call takes the call, like on iOS
            val ext = added.firstOrNull { it.isSink && kindOf(it)?.let { k -> k != RouteKind.receiver && k != RouteKind.speaker } == true }
            refresh()
            // the callback first reports the devices already present when registered: not a «new» headset
            if (android.os.SystemClock.uptimeMillis() - since < 800) { notifyChange(); return }
            if (active && ext != null) routes.value.firstOrNull { it.id == idOf(ext) }?.let { select(it) } ?: notifyChange()
        }
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            if (Build.VERSION.SDK_INT < 31 && removed.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }) scoOff()
            refresh(); notifyChange()
        }
    }
    private val commListener = if (Build.VERSION.SDK_INT >= 31) AudioManager.OnCommunicationDeviceChangedListener { refresh(); notifyChange() } else null

    fun start() {
        if (active) return
        active = true
        since = android.os.SystemClock.uptimeMillis()
        am.registerAudioDeviceCallback(deviceCallback, main)
        if (Build.VERSION.SDK_INT >= 31) commListener?.let { am.addOnCommunicationDeviceChangedListener(ctx.mainExecutor, it) }
        refresh()
    }

    fun stop() {
        if (!active) return
        active = false
        runCatching { am.unregisterAudioDeviceCallback(deviceCallback) }
        if (Build.VERSION.SDK_INT >= 31) commListener?.let { runCatching { am.removeOnCommunicationDeviceChangedListener(it) } }
        if (scoWanted) scoOff()
        onChange = null
    }

    private fun idOf(d: AudioDeviceInfo) = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "receiver"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        else -> "dev:${d.type}:${d.productName}"
    }

    private fun kindOf(d: AudioDeviceInfo): RouteKind? {
        val n = d.productName?.toString()?.lowercase() ?: ""
        return when (d.type) {
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> RouteKind.receiver
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> RouteKind.speaker
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID ->
                if ("car" in n || "auto" in n) RouteKind.car
                else if ("bud" in n || "airpods" in n || "pods" in n || "earbud" in n) RouteKind.earbuds
                else RouteKind.bluetooth
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET -> RouteKind.headphones
            else -> null
        }
    }

    private fun nameOf(d: AudioDeviceInfo, k: RouteKind): String = when (k) {
        RouteKind.receiver -> L.s(R.string.a0100)
        RouteKind.speaker -> L.s(R.string.s0984)
        else -> d.productName?.toString()?.takeIf { it.isNotBlank() && it != Build.MODEL }
            ?: if (k == RouteKind.headphones) L.s(R.string.a0102) else "Bluetooth"
    }

    private fun devices(): List<AudioDeviceInfo> =
        if (Build.VERSION.SDK_INT >= 31) am.availableCommunicationDevices
        else am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()

    fun refresh() {
        val list = mutableListOf(AudioRoute("receiver", L.s(R.string.a0100), RouteKind.receiver), AudioRoute("speaker", L.s(R.string.s0984), RouteKind.speaker))
        for (d in devices()) {
            val k = kindOf(d) ?: continue
            if (k == RouteKind.receiver || k == RouteKind.speaker) continue
            val r = AudioRoute(idOf(d), nameOf(d, k), k)
            if (list.none { it.id == r.id }) list.add(r)
        }
        routes.value = list
        currentId.value = if (Build.VERSION.SDK_INT >= 31) {
            am.communicationDevice?.let { idOf(it) }?.takeIf { id -> list.any { it.id == id } } ?: "receiver"
        } else {
            @Suppress("DEPRECATION")
            when {
                am.isSpeakerphoneOn -> "speaker"
                scoWanted -> list.firstOrNull { it.kind != RouteKind.headphones && it.external }?.id ?: "receiver"
                else -> list.firstOrNull { it.kind == RouteKind.headphones }?.id ?: "receiver"
            }
        }
    }

    private fun notifyChange() { onChange?.invoke(currentId.value == "speaker") }

    fun select(r: AudioRoute) {
        if (Build.VERSION.SDK_INT >= 31) {
            val d = am.availableCommunicationDevices.firstOrNull { idOf(it) == r.id }
            if (d != null) am.setCommunicationDevice(d) else am.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION")
            when (r.kind) {
                RouteKind.speaker -> { scoOff(); am.isSpeakerphoneOn = true }
                RouteKind.receiver, RouteKind.headphones -> { scoOff(); am.isSpeakerphoneOn = false }
                else -> { am.isSpeakerphoneOn = false; scoWanted = true; runCatching { am.startBluetoothSco(); am.isBluetoothScoOn = true } }
            }
        }
        refresh(); notifyChange()
    }

    @Suppress("DEPRECATION")
    private fun scoOff() { scoWanted = false; runCatching { am.isBluetoothScoOn = false; am.stopBluetoothSco() } }
}
