// Copyright © 2026 za7ef
// 1:1 voice calls + 2.6 screen share (iOS AppModel+Calls.swift). Signaling ("call" payloads) travels inside the PM1
// session, so the server only sees encrypted messages. Media goes through the UDP relay, sealed with a per-call key.
package io.github.za7ef.projectm.core

import io.github.za7ef.projectm.R

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.projection.MediaProjection
import android.os.VibrationEffect
import android.os.Vibrator
import io.github.za7ef.projectm.crypto.Prim
import io.github.za7ef.projectm.crypto.toHex
import io.github.za7ef.projectm.data.SwiftJson
import io.github.za7ef.projectm.data.SwiftJson.bool
import io.github.za7ef.projectm.data.SwiftJson.str
import io.github.za7ef.projectm.net.ApiException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*

enum class CallOutcome(val label: String) {
    completed(L.s(R.string.s0972)), missed(L.s(R.string.s0775)), declined(L.s(R.string.s0929)), busy(L.s(R.string.s0947)), noAnswer(L.s(R.string.s0879)), cancelled(L.s(R.string.s0993)), failed(L.s(R.string.s0516))
}

/** iOS CallRecord (Swift Codable: every non-optional key is written). */
data class CallRecord(val id: String, val peer: String, val outgoing: Boolean, val video: Boolean = false, val date: Long,
                      val duration: Double = 0.0, val outcome: CallOutcome, val seen: Boolean? = null) {
    fun toJson() = buildJsonObject {
        put("id", id); put("peer", peer); put("outgoing", outgoing); put("video", video); put("date", SwiftJson.date(date))
        put("duration", duration); put("outcome", outcome.name); seen?.let { put("seen", it) }
    }
    companion object {
        fun from(o: JsonObject): CallRecord? = runCatching {
            CallRecord(o.str("id")!!, o.str("peer")!!, o.bool("outgoing") ?: false, o.bool("video") ?: false, SwiftJson.date(o["date"]),
                (o["duration"] as? JsonPrimitive)?.doubleOrNull ?: 0.0, CallOutcome.valueOf(o.str("outcome")!!), o.bool("seen"))
        }.getOrNull()
        fun listFrom(e: JsonElement?) = (e as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::from) } ?: emptyList()
        fun listTo(l: List<CallRecord>) = JsonArray(l.map { it.toJson() })
    }
}

enum class CallPhase { calling, incoming, connecting, active, ended }

/** What the call screen shows. */
data class CallState(val peer: String, val outgoing: Boolean, val phase: CallPhase, val connectedAt: Long? = null,
                     val muted: Boolean = false, val speaker: Boolean = false, val peerRinging: Boolean = false,
                     val endedReason: String? = null, val sharing: Boolean = false, val remoteSharing: Boolean = false,
                     val remoteRotation: Int = 1, val remoteSize: Pair<Int, Int>? = null,
                     // 2.8 video calls
                     val video: Boolean = false, val cameraOn: Boolean = false, val frontCamera: Boolean = true,
                     val remoteCamera: Boolean = false, val error: String? = null)

class Calls(private val ctx: Context, private val scope: CoroutineScope,
            private val signalOut: suspend (String, JsonObject) -> Unit,
            private val ticket: suspend (peer: String, callId: String, side: Int) -> JsonObject,
            private val isContact: (String) -> Boolean,
            private val logChanged: () -> Unit) {
    companion object {
        const val RING_TIMEOUT_MS = 45_000L
        const val CONNECT_TIMEOUT_MS = 20_000L
    }

    private class Active(val callId: ByteArray, val peer: String, val outgoing: Boolean, val secret: ByteArray) {
        val idHex: String = callId.toHex()
    }

    val state = MutableStateFlow<CallState?>(null)
    val log = MutableStateFlow<List<CallRecord>>(emptyList())
    /** speaking level 0…1 (own mic) */
    val level = MutableStateFlow(0f)
    /** set by the UI: shows an incoming-call notification when the app is in the background */
    var ringNotifier: ((peer: String?) -> Unit)? = null
    /** set by the UI: starts/stops the foreground call service (microphone); called again when the camera changes */
    var serviceControl: ((Boolean) -> Unit)? = null

    private var cur: Active? = null
    private var timer: Job? = null
    private var relay: MediaRelay? = null
    private var audio: CallAudio? = null
    private var rx: ScreenReceiver? = null
    private var tx: ScreenSender? = null
    @Volatile private var mediaConnected = false
    /** last authentic relay packet (both apps send HELLO every second, so silence = the link is gone) */
    @Volatile private var lastPacketAt = 0L
    private var watchdog: Job? = null
    private var ringtone: Ringtone? = null
    /** 1.9.1: audio outputs (earpiece, loudspeaker, headsets) for the call screen's audio button. */
    val routes = CallRoutes(ctx)

    private fun watchRoutes() {
        routes.start()
        routes.onChange = { spk -> update { it.copy(speaker = spk) } }
    }

    /** Earpiece/loudspeaker per the call, unless a headset or car audio is in use (it keeps the call). */
    private fun applyRoute(speaker: Boolean) {
        if (routes.externalInUse) { update { it.copy(speaker = false) }; return }
        CallAudio.setSpeaker(ctx, speaker); routes.refresh()
    }

    fun selectRoute(r: AudioRoute) { routes.select(r); update { it.copy(speaker = r.kind == RouteKind.speaker) } }

    private fun update(f: (CallState) -> CallState) { state.value?.let { state.value = f(it) } }

    private suspend fun signal(c: Active, op: String, extra: JsonObject? = null) = withContext(NonCancellable) {
        val p = buildJsonObject {
            put("kind", "call"); put("op", op); put("id", c.idHex); put("ts", System.currentTimeMillis()); put("v", 1)
            extra?.forEach { (k, v) -> put(k, v) }
        }
        runCatching { signalOut(c.peer, p) }
        Unit
    }

    private fun arm(ms: Long, fire: suspend () -> Unit) {
        timer?.cancel()
        timer = scope.launch { delay(ms); fire() }
    }

    // MARK: outgoing

    fun start(peer: String, video: Boolean = false): String? {
        if (cur != null) return L.s(R.string.s1029)
        if (!isContact(peer)) return L.s(R.string.s0405)
        val c = Active(Prim.random(16), peer, true, Prim.random(32))
        cur = c
        // video calls start on the loudspeaker, like FaceTime
        state.value = CallState(peer, true, CallPhase.calling, video = video, speaker = video)
        serviceControl?.invoke(true)
        watchRoutes()
        scope.launch {
            try {
                openRelay(c, 0)
                signal(c, "invite", buildJsonObject { put("secret", Prim.b64(c.secret)); put("media", if (video) "video" else "audio") })
                if (video) startCamera()      // our preview shows while it rings; frames flow once media connects
                // 1.9.1: ringback «tuut… tuut» until answered, declined or timed out
                if (cur === c && state.value?.phase == CallPhase.calling) CallTones.startRingback(ctx, (state.value?.speaker ?: video) && !routes.externalInUse)
            } catch (e: Exception) {
                finish(CallOutcome.failed, (e as? ApiException)?.arabic ?: L.s(R.string.s0531)); return@launch
            }
            arm(RING_TIMEOUT_MS) {
                if (cur === c && state.value?.phase == CallPhase.calling) { signal(c, "cancel"); finish(CallOutcome.noAnswer, L.s(R.string.s0879)) }
            }
        }
        return null
    }

    private suspend fun openRelay(c: Active, side: Int) {
        val j = ticket(c.peer, c.idHex, side)
        val host = j["host"]?.jsonPrimitive?.contentOrNull ?: throw ApiException("bad_response", 200)
        val port = j["port"]?.jsonPrimitive?.intOrNull ?: throw ApiException("bad_response", 200)
        val expiry = j["expiry"]?.jsonPrimitive?.longOrNull ?: throw ApiException("bad_response", 200)
        val tk = j["ticket"]?.jsonPrimitive?.contentOrNull?.let { Prim.unb64(it) } ?: throw ApiException("bad_response", 200)
        val r = MediaRelay(host, port, c.callId, side, expiry, tk, c.secret)
        val receiver = ScreenReceiver().apply {
            sendCtl = { d -> r.send(MediaRelay.VIDEO_CTL, d) }
            onActive = { on -> if (cur === c) update { it.copy(remoteSharing = on) } }
            onRotation = { rot -> if (cur === c) update { it.copy(remoteRotation = rot) } }
            onSize = { w, h -> if (cur === c) update { it.copy(remoteSize = w to h) } }
        }
        receiver.onCamera = { cam -> if (cur === c) update { it.copy(remoteCamera = cam) } }
        val sender = ScreenSender(ctx, r).apply {
            onState = { on -> scope.launch(Dispatchers.Main) { if (cur === c) update { it.copy(sharing = on) } } }
            onCamera = { on -> scope.launch(Dispatchers.Main) { if (cur === c) { update { it.copy(cameraOn = on) }; serviceControl?.invoke(true) } } }
            // 1.8: show the real reason instead of a silent stop
            onCameraFailed = { why -> scope.launch(Dispatchers.Main) { if (cur === c) update { it.copy(error = L.s(R.string.s0543, why)) } } }
        }
        rx = receiver; tx = sender
        r.onPacket = onPacket@{ kind, _, data ->
            when (kind) {
                MediaRelay.OPUS -> audio?.play(data)
                MediaRelay.VIDEO -> receiver.fragment(data)
                MediaRelay.VIDEO_CTL -> {
                    // PLI and reports are for our sender; start/stop are about the other side's stream
                    val op = data.firstOrNull()?.toInt()
                    if (op == ScreenWire.BYE && data.size == 1) {
                        scope.launch(Dispatchers.Main) { if (cur === c) remoteEnded(c) }
                        return@onPacket
                    }
                    if (op == ScreenWire.PLI || op == ScreenWire.REPORT) sender.control(data) else receiver.control(data)
                }
                MediaRelay.HELLO -> receiver.tick()
            }
            lastPacketAt = System.currentTimeMillis()
            if (!mediaConnected) { mediaConnected = true; scope.launch(Dispatchers.Main) { mediaArrived(c) } }
        }
        mediaConnected = false
        r.start()
        relay = r
    }

    // MARK: incoming signaling (from Core.apply, main-safe)

    fun handleSignal(p: JsonObject, peer: String) {
        val op = when (val o = p.str("op")?.lowercase() ?: return) { "hangup", "bye", "ended" -> "end"; else -> o }
        val idHex = p.str("id")?.lowercase()?.replace("-", "") ?: return
        if (idHex.length != 32) return
        val ts = (p["ts"] as? JsonPrimitive)?.longOrNull ?: 0L
        val exact = cur?.takeIf { it.peer == peer && it.idHex == idHex }
        // 2.8.2: an ending op with another id still ends the call with this peer
        val c = exact ?: cur?.takeIf { it.peer == peer && op in setOf("end", "cancel", "decline", "busy") }
        val answered = state.value?.phase == CallPhase.connecting || state.value?.phase == CallPhase.active
        if (c != null && answered && op in setOf("cancel", "decline", "busy")) { remoteEnded(c); return }
        when (op) {
            "invite" -> {
                val secret = p.str("secret")?.let { runCatching { Prim.unb64(it) }.getOrNull() } ?: return
                val cid = runCatching { ByteArray(16) { i -> idHex.substring(2 * i, 2 * i + 2).toInt(16).toByte() } }.getOrNull() ?: return
                if (secret.size != 32) return
                // signaling is stored while offline: an old invite is only a missed call
                val video = p.str("media") == "video"
                if (System.currentTimeMillis() - ts > RING_TIMEOUT_MS || !isContact(peer)) {
                    logCall(CallRecord(idHex, peer, false, video = video, date = ts, outcome = CallOutcome.missed)); return
                }
                if (cur != null) {
                    val busy = Active(cid, peer, false, secret)
                    scope.launch { signal(busy, "busy") }
                    logCall(CallRecord(idHex, peer, false, video = video, date = ts, outcome = CallOutcome.missed)); return
                }
                val a = Active(cid, peer, false, secret)
                cur = a
                state.value = CallState(peer, false, CallPhase.incoming, video = video, speaker = video)
                ring(true)
                ringNotifier?.invoke(peer)
                watchRoutes()
                scope.launch { signal(a, "ringing") }
                arm(RING_TIMEOUT_MS) { if (cur === a && state.value?.phase == CallPhase.incoming) finish(CallOutcome.missed, L.s(R.string.s0978)) }
            }
            "ringing" -> if (c != null) update { it.copy(peerRinging = true) }
            "accept" -> {
                if (c == null || !c.outgoing || state.value?.phase != CallPhase.calling) return
                update { it.copy(phase = CallPhase.connecting) }
                CallTones.stop(ctx, restoreMode = false)   // call media takes over the audio mode
                startMedia()
                if (mediaConnected) { mediaArrived(c); return }   // packets raced ahead of the accept message
                arm(CONNECT_TIMEOUT_MS) { if (cur === c && state.value?.phase == CallPhase.connecting) { signal(c, "end"); finish(CallOutcome.failed, L.s(R.string.s0516)) } }
            }
            "decline", "busy" -> if (c != null && c.outgoing)
                finish(if (op == "busy") CallOutcome.busy else CallOutcome.declined, if (op == "busy") L.s(R.string.s0348) else L.s(R.string.s0726))
            "cancel" -> {
                if (c != null && !c.outgoing && state.value?.phase == CallPhase.incoming) finish(CallOutcome.missed, L.s(R.string.s0978))
                else if (c == null && log.value.none { it.id == idHex }) logCall(CallRecord(idHex, peer, false, date = ts, outcome = CallOutcome.missed))
            }
            "end" -> if (c != null) remoteEnded(c)
        }
    }

    // MARK: answering, hanging up

    fun answer() {
        val c = cur ?: return
        if (c.outgoing || state.value?.phase != CallPhase.incoming) return
        ring(false); ringNotifier?.invoke(null)
        update { it.copy(phase = CallPhase.connecting) }
        timer?.cancel()
        serviceControl?.invoke(true)
        scope.launch {
            try {
                openRelay(c, 1)
                // 1.7.4: answered a video call: the camera and encoder warm up while the media connects, so the first
                // keyframe goes out as soon as it does (it used to start cold only after media arrived: 1–2 s of black)
                if (state.value?.video == true && cur === c) startCamera()
                signal(c, "accept")
                startMedia()
            } catch (e: Exception) {
                signal(c, "end"); finish(CallOutcome.failed, L.s(R.string.s0516)); return@launch
            }
            arm(CONNECT_TIMEOUT_MS) { if (cur === c && state.value?.phase == CallPhase.connecting) { signal(c, "end"); finish(CallOutcome.failed, L.s(R.string.s0516)) } }
        }
    }

    fun hangUp() {
        val c = cur ?: run { state.value = null; return }
        val st = state.value
        val (op, outcome, reason) = when (st?.phase) {
            CallPhase.ended -> { state.value = null; return }
            CallPhase.calling -> Triple("cancel", CallOutcome.cancelled, L.s(R.string.s0109))
            CallPhase.incoming -> Triple("decline", CallOutcome.declined, L.s(R.string.s0726))
            else -> Triple("end", if (st?.connectedAt == null) CallOutcome.cancelled else CallOutcome.completed, L.s(R.string.s0446))
        }
        sendBye(c, op) { finish(outcome, reason) }
    }

    /**
     * The end/cancel/decline signal goes out over the encrypted signaling path FIRST (same payload as iOS:
     * kind "call", op, id = 32 hex, ts ms, v 1), then once more after 2 s in case the first was lost while the
     * connection was busy. The other side ignores a repeat (no current call with that id).
     */
    private fun sendBye(c: Active, op: String, reason: String? = null, then: () -> Unit) {
        audio?.muted = true
        val extra = reason?.let { buildJsonObject { put("reason", it) } }
        // relay bye at once (the peer ends within a packet), socket closes ~150 ms later
        val r = relay; relay = null
        r?.sendByeAndStop()
        // the E2E signal on the app-lifetime scope, awaited (max 3 s) BEFORE media teardown
        // 1.6.2: the screen ends at once (it used to wait up to 3 s for the signal, so the call looked frozen)
        then()
        scope.launch(NonCancellable) {
            withTimeoutOrNull(3_000) { signal(c, op, extra) }
            delay(2_000)
            withTimeoutOrNull(5_000) { signal(c, op, extra) }
        }
    }

    /** The other side hung up (E2E signal or relay bye). Ringing → missed. */
    private fun remoteEnded(c: Active) {
        when (state.value?.phase) {
            null, CallPhase.ended -> {}
            CallPhase.incoming -> finish(CallOutcome.missed, L.s(R.string.s0978))
            else -> finish(if (state.value?.connectedAt == null) CallOutcome.failed else CallOutcome.completed, L.s(R.string.s0446))
        }
    }

    /** While connected: no relay packet for 10 s → «انقطع الاتصال» (catches an end signal that never arrived). */
    private fun startWatchdog(c: Active) {
        watchdog?.cancel()
        lastPacketAt = System.currentTimeMillis()
        watchdog = scope.launch {
            while (true) {
                delay(2_000)
                if (cur !== c || state.value?.phase != CallPhase.active) return@launch
                if (System.currentTimeMillis() - lastPacketAt > 10_000) {
                    withContext(Dispatchers.Main) {
                        if (cur === c && state.value?.phase == CallPhase.active) sendBye(c, "end", "timeout") { finish(CallOutcome.completed, L.s(R.string.s0451)) }
                    }
                    return@launch
                }
            }
        }
    }

    fun setMuted(on: Boolean) { audio?.muted = on; update { it.copy(muted = on) } }
    fun toggleSpeaker() { val on = !(state.value?.speaker ?: false); CallAudio.setSpeaker(ctx, on); update { it.copy(speaker = on) }; routes.refresh() }

    // MARK: media

    private fun startMedia() {
        val st = state.value ?: return
        if ((st.phase != CallPhase.connecting && st.phase != CallPhase.active) || relay == null || audio != null) return
        val r = relay ?: return
        val a = CallAudio(ctx)
        a.onEncoded = { pkt -> r.send(MediaRelay.OPUS, pkt) }
        a.onLevel = { l -> level.value = l }
        a.muted = st.muted
        try {
            a.start()
            audio = a
            applyRoute(st.speaker)
        } catch (e: Exception) {
            runCatching { a.stop() }
            cur?.let { c -> scope.launch { signal(c, "end") } }
            finish(CallOutcome.failed, e.message ?: L.s(R.string.s0541))
        }
    }

    private fun mediaArrived(c: Active) {
        if (cur !== c || state.value?.phase != CallPhase.connecting) return
        update { it.copy(phase = CallPhase.active, connectedAt = System.currentTimeMillis()) }
        timer?.cancel()
        startWatchdog(c)
        vibrate(40)
        val st = state.value ?: return
        if (st.cameraOn) tx?.goLive()
        else if (st.video && !c.outgoing) startCamera()   // answered a video call: our camera joins
    }

    /** Stops media, logs the call, shows the reason briefly, then closes the call screen. */
    fun finish(outcome: CallOutcome, reason: String) {
        val c = cur ?: return
        val st = state.value ?: return
        if (st.phase == CallPhase.ended) return
        timer?.cancel(); timer = null
        watchdog?.cancel(); watchdog = null
        ring(false); ringNotifier?.invoke(null)
        routes.stop()
        // 1.9.1: end the ringback; a short busy tone when the other side declined or is busy
        if (c.outgoing && st.phase == CallPhase.calling && (outcome == CallOutcome.busy || outcome == CallOutcome.declined)) CallTones.playBusy(ctx, st.speaker)
        else CallTones.stop(ctx, restoreMode = audio == null)
        // 1.6.2: mic thread join + codec release can block; not on the main thread
        audio?.let { a -> Thread({ runCatching { a.stop() } }, "pm.call.stop").start() }; audio = null
        tx?.close(); tx = null
        rx?.close(); rx = null
        relay?.stop(); relay = null
        mediaConnected = false
        level.value = 0f
        serviceControl?.invoke(false)
        val dur = st.connectedAt?.let { (System.currentTimeMillis() - it) / 1000.0 } ?: 0.0
        logCall(CallRecord(c.idHex, c.peer, c.outgoing, video = st.video || st.cameraOn,
            date = System.currentTimeMillis() - (dur * 1000).toLong(), duration = dur, outcome = outcome))
        state.value = st.copy(phase = CallPhase.ended, endedReason = reason, sharing = false, remoteSharing = false, cameraOn = false, remoteCamera = false)
        scope.launch {
            delay(1500)
            if (cur === c) { cur = null; state.value = null }
        }
    }

    // MARK: screen share

    private var remoteSurf: android.view.Surface? = null
    private var previewSurf: android.view.Surface? = null
    fun setRemoteSurface(s: android.view.Surface?) { remoteSurf = s; rx?.setSurface(s) }
    /** a view going away only clears the surface if a newer view has not replaced it (swap big ↔ small) */
    fun dropRemoteSurface(s: android.view.Surface?) { if (remoteSurf === s) setRemoteSurface(null) }
    val canShare get() = state.value?.phase == CallPhase.active && tx != null
    fun startShare(p: MediaProjection): Boolean = tx?.start(p) ?: run { p.stop(); false }
    fun stopShare() { tx?.stopSharing() }

    // MARK: 2.8 video

    private fun hasCamera() = ctx.checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Camera on (also how a voice call becomes video). The UI asks for the camera permission first. */
    fun startCamera() {
        val st = state.value ?: return
        val t = tx ?: return
        if (st.phase == CallPhase.ended) return
        if (!hasCamera()) { update { it.copy(error = L.s(R.string.s0215)) }; return }
        if (!st.speaker && !routes.externalInUse) { CallAudio.setSpeaker(ctx, true); update { it.copy(speaker = true) }; routes.refresh() }
        serviceControl?.invoke(true)      // camera foreground-service type before opening the camera
        if (!t.startCamera(st.frontCamera, st.phase == CallPhase.active)) update { it.copy(error = L.s(R.string.s0542) + (t.lastError?.let { e -> " ($e)." } ?: ".")) }
    }
    fun stopCamera() { tx?.stopCamera() }
    fun toggleCamera() { if (state.value?.cameraOn == true) stopCamera() else startCamera() }
    fun flipCamera() {
        val f = !(state.value?.frontCamera ?: true)
        update { it.copy(frontCamera = f) }
        tx?.switchCamera(f)
    }
    fun setPreviewSurface(s: android.view.Surface?, w: Int, h: Int) { previewSurf = s; tx?.setPreview(s, w, h) }
    fun dropPreviewSurface(s: android.view.Surface?) { if (previewSurf === s) setPreviewSurface(null, 0, 0) }
    fun clearError() = update { it.copy(error = null) }

    // MARK: ringing

    private fun ring(on: Boolean) {
        if (on) {
            runCatching {
                ringtone = RingtoneManager.getRingtone(ctx, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))?.apply {
                    audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
                    if (android.os.Build.VERSION.SDK_INT >= 28) isLooping = true
                    play()
                }
            }
            runCatching {
                ctx.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1200), 0))
            }
        } else {
            runCatching { ringtone?.stop() }; ringtone = null
            runCatching { ctx.getSystemService(Vibrator::class.java)?.cancel() }
        }
    }

    private fun vibrate(ms: Long) { runCatching { ctx.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(ms, 80)) } }

    // MARK: log

    fun logCall(r: CallRecord) {
        if (log.value.any { it.id == r.id && it.outgoing == r.outgoing }) return
        log.value = listOf(if (r.outgoing) r.copy(seen = true) else r) + log.value
        logChanged()
    }
    val unseenMissed get() = log.value.takeWhile { it.seen != true }.count { it.outcome == CallOutcome.missed }
    fun markSeen() { if (log.value.any { it.seen != true }) { log.value = log.value.map { it.copy(seen = true) }; logChanged() } }
    fun clearLog() { log.value = emptyList(); logChanged() }
    fun deleteCall(id: String) { log.value = log.value.filter { it.id != id }; logChanged() }
    fun reset() { if (cur != null) hangUp(); log.value = emptyList() }
}
