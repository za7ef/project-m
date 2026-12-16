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

/** 1.9.23 calls with more people: everyone else in the call, by relay side (0…7). */
enum class MemberStatus { calling, joined }
data class Participant(val user: String, val side: Int, val status: MemberStatus, val camera: Boolean = false)

/** 1.9.24 a group voice chat is a space: a host, speakers, listeners (the server decides who may speak). */
data class SpaceState(val host: String = "", val speakers: List<String> = emptyList(), val hands: List<String> = emptyList(),
                      val invited: List<String> = emptyList(), val muted: List<String> = emptyList(), val members: List<String> = emptyList(),
                      val speaking: Set<String> = emptySet(), val reactions: List<Reaction> = emptyList(), val iCoHost: Boolean = false) {
    data class Reaction(val user: String, val emoji: String, val at: Long)
    fun isSpeaker(u: String) = u in speakers
    val listeners get() = members.filter { it !in speakers }
}

/** What the call screen shows. */
data class CallState(val peer: String, val outgoing: Boolean, val phase: CallPhase, val connectedAt: Long? = null,
                     val muted: Boolean = false, val speaker: Boolean = false, val peerRinging: Boolean = false,
                     val endedReason: String? = null, val sharing: Boolean = false, val remoteSharing: Boolean = false,
                     val remoteRotation: Int = 1, val remoteSize: Pair<Int, Int>? = null,
                     // 2.8 video calls
                     val video: Boolean = false, val cameraOn: Boolean = false, val frontCamera: Boolean = true,
                     val remoteCamera: Boolean = false, val error: String? = null,
                     // 1.9.23: others in the call (the pair call has one), and the group of a group voice chat
                     val participants: List<Participant> = emptyList(), val group: String? = null, val grouped: Boolean = false,
                     // 1.9.24 spaces: roles, and the small bar while browsing the app
                     val space: SpaceState? = null, val minimized: Boolean = false) {
    /** more than two people (ever, in this call), or a group voice chat: the group layout */
    val multi get() = group != null || grouped || participants.size > 1
}

class Calls(private val ctx: Context, private val scope: CoroutineScope,
            private val signalOut: suspend (String, JsonObject) -> Unit,
            private val ticket: suspend (peer: String, callId: String, side: Int) -> JsonObject,
            private val isContact: (String) -> Boolean,
            private val logChanged: () -> Unit,
            // 1.9.23: server side of adding a person (returns their relay side) and of group voice chats
            private val addSide: suspend (callId: String, peer: String) -> Int = { _, _ -> throw ApiException("bad_call", 0) },
            private val voice: VoiceChatLink? = null) {
    companion object {
        const val RING_TIMEOUT_MS = 45_000L
        const val CONNECT_TIMEOUT_MS = 20_000L
        /** relay sides: everyone uploads once and the relay copies to the others, so each phone receives and decodes
         *  N−1 streams; 8 keeps video at a load mid-range phones and home connections handle */
        const val MAX_PEOPLE = MediaRelay.MAX_SIDES
    }

    /** What a group voice chat needs from Core (server calls and the end-to-end group messages). */
    interface VoiceChatLink {
        /** joins (or starts) the group's voice chat: callId, our side, user → side of who is in it, started by us */
        suspend fun join(gid: String, callId: String): JsonObject
        suspend fun leave(gid: String)
        /** the room secret: ours when we start it (sent to the group end-to-end), else asked from the group */
        suspend fun secret(gid: String, callId: String, started: Boolean, mine: ByteArray): ByteArray?
    }

    private class Active(val callId: ByteArray, val peer: String, val outgoing: Boolean, val secret: ByteArray,
                         var side: Int = if (outgoing) 0 else 1, val gid: String? = null) {
        val idHex: String = callId.toHex()
        /** side → user of everyone else (calling or in); the pair call starts with the other side */
        val members = java.util.concurrent.ConcurrentHashMap<Int, String>()
        val addedAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
        val lastSeen = java.util.concurrent.ConcurrentHashMap<Int, Long>()
        init { if (gid == null) members[1 - side.coerceAtMost(1)] = peer }
        fun sideOf(u: String) = members.entries.firstOrNull { it.value == u }?.key
        val primarySide get() = sideOf(peer) ?: -1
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
    /** 1.9.23: video from the other people in a bigger call, one receiver each */
    private val rxs = java.util.concurrent.ConcurrentHashMap<Int, ScreenReceiver>()
    private val tileSurfaces = java.util.concurrent.ConcurrentHashMap<Int, android.view.Surface>()
    @Volatile private var multiNow = false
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
        // 1.9.23: everyone in the call hears it (the pair call: just the other side)
        val to = (if (c.members.isEmpty()) listOf(c.peer) else c.members.values.toList()).distinct()
        for (u in to) runCatching { signalOut(u, p) }
        Unit
    }

    /** Only to the person who invited us (ringing, accept, busy) or one person (an invite). */
    private suspend fun signalTo(u: String, c: Active, op: String, extra: JsonObject? = null) = withContext(NonCancellable) {
        val p = buildJsonObject {
            put("kind", "call"); put("op", op); put("id", c.idHex); put("ts", System.currentTimeMillis()); put("v", 1)
            extra?.forEach { (k, v) -> put(k, v) }
        }
        runCatching { signalOut(u, p) }
        Unit
    }

    private fun roster(c: Active) = JsonArray(c.members.map { (s, u) -> buildJsonObject { put("u", u); put("s", s) } })

    /** Pushes the member list to the screen. */
    private fun publish(c: Active) {
        if (cur !== c) return
        multiNow = c.members.size > 1 || c.gid != null
        val old = state.value?.participants?.associateBy { it.side } ?: emptyMap()
        val list = c.members.entries.sortedBy { it.key }.map { (s, u) ->
            val joined = c.lastSeen.containsKey(s)
            Participant(u, s, if (joined) MemberStatus.joined else MemberStatus.calling, old[s]?.camera ?: false)
        }
        update { it.copy(participants = list, grouped = it.grouped || list.size > 1) }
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
        publish(c)
        serviceControl?.invoke(true)
        watchRoutes()
        scope.launch {
            try {
                openRelay(c, 0)
                signalTo(peer, c, "invite", buildJsonObject { put("secret", Prim.b64(c.secret)); put("media", if (video) "video" else "audio") })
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
        val j = ticket(if (c.gid != null) "" else c.peer, c.idHex, side)   // a group voice chat: the server knows the group
        val host = j["host"]?.jsonPrimitive?.contentOrNull ?: throw ApiException("bad_response", 200)
        val port = j["port"]?.jsonPrimitive?.intOrNull ?: throw ApiException("bad_response", 200)
        val expiry = j["expiry"]?.jsonPrimitive?.longOrNull ?: throw ApiException("bad_response", 200)
        val tk = j["ticket"]?.jsonPrimitive?.contentOrNull?.let { Prim.unb64(it) } ?: throw ApiException("bad_response", 200)
        val r = MediaRelay(host, port, c.callId, side, expiry, tk, c.secret)
        val receiver = ScreenReceiver().apply {
            // 1.9.23: with more people, our requests (keyframe, reports) are addressed to the side we watch
            sendCtl = { d -> val ps = c.primarySide; if (multiNow && ps >= 0) r.send(MediaRelay.VIDEO_CTL_TO, byteArrayOf(ps.toByte()) + d) else r.send(MediaRelay.VIDEO_CTL, d) }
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
        r.onPacket = onPacket@{ kind, from, _, data ->
            // 1.9.23: packets carry who sent them; the person we called keeps the main receiver
            val main = from == c.primarySide
            if (!c.members.containsKey(from)) return@onPacket          // not (yet) someone we know in this call
            val first = c.lastSeen.put(from, System.currentTimeMillis()) == null
            if (first) scope.launch(Dispatchers.Main) { publish(c) }
            when (kind) {
                MediaRelay.OPUS -> audio?.play(data, from)
                MediaRelay.VIDEO -> (if (main) receiver else receiverFor(c, r, from)).fragment(data)
                MediaRelay.VIDEO_CTL -> {
                    // PLI and reports are for our sender; start/stop are about the other side's stream
                    val op = data.firstOrNull()?.toInt()
                    if (op == ScreenWire.BYE && data.size == 1) {
                        scope.launch(Dispatchers.Main) { if (cur === c) memberGone(c, from) }
                        return@onPacket
                    }
                    if (op == ScreenWire.PLI || op == ScreenWire.REPORT) sender.control(data)
                    else (if (main) receiver else receiverFor(c, r, from)).control(data)
                }
                MediaRelay.HELLO -> if (main) receiver.tick() else rxs[from]?.tick()
            }
            lastPacketAt = System.currentTimeMillis()
            if (!mediaConnected) { mediaConnected = true; scope.launch(Dispatchers.Main) { mediaArrived(c) } }
        }
        mediaConnected = false
        r.start()
        relay = r
    }

    private fun receiverFor(c: Active, r: MediaRelay, from: Int): ScreenReceiver = rxs.getOrPut(from) {
        ScreenReceiver().apply {
            sendCtl = { d -> r.send(MediaRelay.VIDEO_CTL_TO, byteArrayOf(from.toByte()) + d) }
            onCamera = { cam -> scope.launch(Dispatchers.Main) { if (cur === c) update { st -> st.copy(participants = st.participants.map { if (it.side == from) it.copy(camera = cam) else it }) } } }
            tileSurfaces[from]?.let { setSurface(it) }
        }
    }

    /** 1.9.23: one person left (their end signal, relay bye, decline or silence). The pair call ends as before. */
    private fun memberGone(c: Active, side: Int) {
        if (cur !== c) return
        if (c.gid == null && c.members.size <= 1) { remoteEnded(c); return }
        c.members.remove(side) ?: return
        c.lastSeen.remove(side); c.addedAt.remove(side)
        rxs.remove(side)?.close()
        audio?.dropSide(side)
        // the person we called left a bigger call: someone still in it becomes the main one on screen
        publish(c)
        if (c.gid == null && c.members.isEmpty()) finish(CallOutcome.completed, L.s(R.string.s0446))
    }

    // MARK: 1.9.23 add a person

    /** Adds a contact to the call (rings them). Returns an error to show, or null. */
    fun addPerson(user: String): String? {
        val c = cur ?: return null
        val st = state.value ?: return null
        if (c.gid != null || st.phase == CallPhase.ended || st.phase == CallPhase.incoming) return null
        if (c.sideOf(user) != null) return null
        if (c.members.size + 1 >= MAX_PEOPLE) return L.s(R.string.vc_full, MAX_PEOPLE)
        if (!isContact(user)) return L.s(R.string.s0405)
        scope.launch {
            val side = try { addSide(c.idHex, user) } catch (e: Exception) {
                if (cur === c) update { it.copy(error = (e as? ApiException)?.arabic ?: L.s(R.string.s0516)) }; return@launch
            }
            if (cur !== c) return@launch
            val others = roster(c)   // before the new person: they hear about them below
            c.members[side] = user; c.addedAt[side] = System.currentTimeMillis()
            publish(c)
            val video = st.video || st.cameraOn
            signalTo(user, c, "invite", buildJsonObject {
                put("secret", Prim.b64(c.secret)); put("media", if (video) "video" else "audio")
                put("side", side); put("from", c.side)
                put("members", JsonArray(others + buildJsonObject { put("u", "") ; put("s", c.side) }))
            })
            for (o in others) { val u = (o as JsonObject).str("u") ?: continue; signalTo(u, c, "member", buildJsonObject { put("u", user); put("s", side) }) }
        }
        return null
    }

    // MARK: 1.9.23 group voice chat (drop in, leave any time, no ringing)

    fun joinVoiceChat(gid: String, title: String): String? {
        if (cur != null) return L.s(R.string.s1029)
        val link = voice ?: return null
        val mine = Prim.random(32)
        state.value = CallState(title, true, CallPhase.connecting, group = gid)
        serviceControl?.invoke(true)
        watchRoutes()
        scope.launch {
            try {
                val j = link.join(gid, Prim.random(16).toHex())
                val idHex = j.str("callId") ?: throw ApiException("bad_response", 200)
                val side = j["side"]?.jsonPrimitive?.intOrNull ?: throw ApiException("bad_response", 200)
                val started = j["started"]?.jsonPrimitive?.booleanOrNull == true
                val secret = link.secret(gid, idHex, started, mine) ?: throw ApiException("vc_key", 0)
                val cid = ByteArray(16) { i -> idHex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
                val c = Active(cid, title, true, secret, side, gid)
                (j["sides"] as? JsonObject)?.forEach { (u, s) -> val n = s.jsonPrimitive.intOrNull ?: return@forEach; if (n != side) c.members[n] = u }
                if (state.value?.group != gid || state.value?.phase == CallPhase.ended) { link.leave(gid); return@launch }
                cur = c
                publish(c)
                openRelay(c, side)
                update { it.copy(phase = CallPhase.active, connectedAt = System.currentTimeMillis(), space = SpaceState(host = j.str("host") ?: "")) }
                j["speakers"]?.let { applySpace(gid, j, myName ?: "") }
                startMedia()
                startSpeakingPoll(c)
            } catch (e: Exception) {
                runCatching { link.leave(gid) }
                val msg = if ((e as? ApiException)?.code == "vc_key") L.s(R.string.vc_nokey) else (e as? ApiException)?.arabic ?: L.s(R.string.s0516)
                state.value = state.value?.copy(phase = CallPhase.ended, endedReason = msg)
                serviceControl?.invoke(false); routes.stop()
                delay(1500); if (cur == null) state.value = null
            }
        }
        return null
    }

    fun voiceSecret(gid: String, idHex: String): ByteArray? = cur?.takeIf { it.gid == gid && it.idHex == idHex }?.secret

    /** Our username (for roles); set by Core. */
    var myName: String? = null

    /** The space changed (server push): who is in it, who speaks, raised hands; our own role follows. */
    fun applySpace(gid: String, o: JsonObject, mine: String) {
        myName = mine
        val c = cur ?: return
        if (c.gid != gid || state.value?.phase == CallPhase.ended) return
        if (o["removed"]?.jsonPrimitive?.booleanOrNull == true) { finish(CallOutcome.completed, L.s(R.string.sp_removed)); return }
        if (o["live"]?.jsonPrimitive?.booleanOrNull == false) { finish(CallOutcome.completed, L.s(R.string.sp_ended)); return }
        fun list(k: String) = (o[k] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
        val sides = (o["sides"] as? JsonObject)?.mapNotNull { (u, s) -> s.jsonPrimitive.intOrNull?.let { u to it } }?.toMap() ?: emptyMap()
        for ((u, s) in sides) if (u != mine && c.members[s] != u) { c.members[s] = u; c.addedAt[s] = System.currentTimeMillis() }
        for ((s, u) in c.members.toMap()) if (sides[u] != s) memberGone(c, s)
        publish(c)
        val old = state.value?.space
        val sp = (old ?: SpaceState()).copy(host = o.str("host") ?: old?.host ?: "", speakers = list("speakers"), hands = list("hands"),
            invited = list("invited"), muted = list("muted"), members = list("members"))
        val wasSpeaker = old?.isSpeaker(mine) == true || (old == null)
        update { it.copy(space = sp, muted = if (mine in sp.muted) true else it.muted) }
        // role changed: the microphone comes on (speaker) or goes off completely (listener)
        val nowSpeaker = sp.isSpeaker(mine)
        if (audio != null && (audio?.listenOnly == nowSpeaker)) {
            audio?.let { a -> Thread({ runCatching { a.stop() } }, "pm.call.stop").start() }; audio = null
            if (nowSpeaker) update { it.copy(muted = false) }
            startMedia()
        } else if (mine in sp.muted) audio?.muted = true
        if (!wasSpeaker && nowSpeaker) vibrate(30)
    }

    /** an emoji reaction in a space (ours or someone's), shown for a few seconds */
    fun reaction(gid: String, idHex: String, user: String, emoji: String) {
        val c = cur ?: return
        if (c.gid != gid || c.idHex != idHex) return
        val now = System.currentTimeMillis()
        update { st -> st.space?.let { sp -> st.copy(space = sp.copy(reactions = (sp.reactions.filter { now - it.at < 3_000 } + SpaceState.Reaction(user, emoji, now)).takeLast(30))) } ?: st }
    }

    fun setMinimized(on: Boolean) = update { it.copy(minimized = on) }

    /** speaking rings: who we heard lately (and ourselves while our mic picks something up) */
    private fun startSpeakingPoll(c: Active) {
        watchdog?.cancel()
        watchdog = scope.launch {
            while (cur === c) {
                delay(250)
                val st = state.value ?: break
                if (st.phase == CallPhase.ended) break
                val sides = audio?.speaking() ?: emptySet()
                val now = System.currentTimeMillis()
                val who = sides.mapNotNull { c.members[it] }.toMutableSet()
                if (!st.muted && audio?.listenOnly == false && level.value > 0.08f) myName?.let { who.add(it) }
                val sp = st.space ?: continue
                val r = sp.reactions.filter { now - it.at < 3_000 }
                if (sp.speaking != who || r.size != sp.reactions.size) update { s -> s.copy(space = s.space?.copy(speaking = who, reactions = r)) }
            }
        }
    }

    // MARK: incoming signaling (from Core.apply, main-safe)

    fun handleSignal(p: JsonObject, peer: String) {
        val op = when (val o = p.str("op")?.lowercase() ?: return) { "hangup", "bye", "ended" -> "end"; else -> o }
        val idHex = p.str("id")?.lowercase()?.replace("-", "") ?: return
        if (idHex.length != 32) return
        val ts = (p["ts"] as? JsonPrimitive)?.longOrNull ?: 0L
        // 1.9.23: in a call with more people, anyone in it may signal: a new person, or someone leaving
        cur?.takeIf { it.idHex == idHex && it.gid == null && it.sideOf(peer) != null && (it.members.size > 1 || op == "member" || peer != it.peer) }?.let { m ->
            when (op) {
                "member" -> {
                    val u = p.str("u") ?: return; val s = (p["s"] as? JsonPrimitive)?.intOrNull ?: return
                    if (s !in 0 until MAX_PEOPLE || s == m.side || m.members.containsKey(s)) return
                    m.members[s] = u; m.addedAt[s] = System.currentTimeMillis(); publish(m)
                }
                "end", "cancel", "decline", "busy" -> m.sideOf(peer)?.let { memberGone(m, it) }
            }
            if (op != "accept" && op != "ringing") return
        }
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
                    scope.launch { signalTo(peer, busy, "busy") }
                    logCall(CallRecord(idHex, peer, false, video = video, date = ts, outcome = CallOutcome.missed)); return
                }
                // 1.9.23: added to a call already going: our side and who else is in it come with the invite
                val mySide = (p["side"] as? JsonPrimitive)?.intOrNull ?: 1
                if (mySide !in 1 until MAX_PEOPLE) return
                val a = Active(cid, peer, false, secret, mySide)
                (p["members"] as? JsonArray)?.let { arr ->
                    a.members.clear()
                    for (e in arr) {
                        val o = e as? JsonObject ?: continue
                        val s = (o["s"] as? JsonPrimitive)?.intOrNull ?: continue
                        val u = o.str("u").let { if (it.isNullOrEmpty()) peer else it }
                        if (s in 0 until MAX_PEOPLE && s != mySide) a.members[s] = u
                    }
                    if (a.sideOf(peer) == null) a.members[(p["from"] as? JsonPrimitive)?.intOrNull ?: 0] = peer
                }
                cur = a
                state.value = CallState(peer, false, CallPhase.incoming, video = video, speaker = video)
                publish(a)
                ring(true)
                ringNotifier?.invoke(peer)
                watchRoutes()
                scope.launch { signalTo(peer, a, "ringing") }
                arm(RING_TIMEOUT_MS) { if (cur === a && state.value?.phase == CallPhase.incoming) finish(CallOutcome.missed, L.s(R.string.s0978)) }
            }
            "ringing" -> if (c != null) update { it.copy(peerRinging = true) }
            "accept" -> {
                if (c == null || !c.outgoing || state.value?.phase != CallPhase.calling) return
                update { it.copy(phase = CallPhase.connecting) }
                CallTones.stop(ctx, restoreMode = false)   // call media takes over the audio mode
                startMedia()
                // 1.9.30: the ringing preview goes live at «accept» (the callee's relay is open by then), not at the
                // first remote audio packet (iOS does this since 2.10.13); and we start asking for their keyframe
                if (state.value?.cameraOn == true) tx?.goLive()
                if (state.value?.video == true) rx?.expectVideo()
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
                openRelay(c, c.side)
                // 1.7.4: answered a video call: the camera and encoder warm up while the media connects, so the first
                // keyframe goes out as soon as it does (it used to start cold only after media arrived: 1–2 s of black)
                if (state.value?.video == true && cur === c) { startCamera(); rx?.expectVideo() }   // 1.9.30 ask for their keyframe
                signalTo(c.peer, c, "accept")
                startMedia()
            } catch (e: Exception) {
                signal(c, "end"); finish(CallOutcome.failed, L.s(R.string.s0516)); return@launch
            }
            arm(CONNECT_TIMEOUT_MS) { if (cur === c && state.value?.phase == CallPhase.connecting) { signal(c, "end"); finish(CallOutcome.failed, L.s(R.string.s0516)) } }
        }
    }

    fun hangUp() {
        val c = cur ?: run {
            val st = state.value
            // a voice chat still joining: it notices the ended state and leaves
            state.value = if (st?.group != null) st.copy(phase = CallPhase.ended, endedReason = L.s(R.string.vc_left)) else null
            if (st?.group != null) scope.launch { delay(1500); if (cur == null && state.value?.phase == CallPhase.ended) state.value = null }
            return
        }
        c.gid?.let { gid ->
            relay?.sendByeAndStop(); relay = null
            scope.launch(NonCancellable) { runCatching { voice?.leave(gid) } }
            finish(CallOutcome.completed, L.s(R.string.vc_left)); return
        }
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
                // 1.9.23: with more people, each one is watched: silent 10 s (or ringing 50 s unanswered) = gone
                if (c.gid != null) continue      // a space: the server says who is in it (listeners are never heard)
                if (c.members.size > 1) {
                    val now = System.currentTimeMillis()
                    val gone = c.members.keys.filter { s ->
                        val seen = c.lastSeen[s]
                        if (seen != null) now - seen > 10_000 else now - (c.addedAt[s] ?: now) > RING_TIMEOUT_MS + 5_000
                    }
                    if (gone.isNotEmpty()) withContext(Dispatchers.Main) { gone.forEach { memberGone(c, it) } }
                    continue
                }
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
        a.listenOnly = st.space != null && !st.space.isSpeaker(myName ?: "")   // 1.9.24: listeners have no microphone
        a.onEncoded = { pkt -> r.send(MediaRelay.OPUS, pkt) }
        a.onLevel = { l -> level.value = l }
        a.muted = st.muted || (st.space?.muted?.contains(myName ?: "") == true)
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
        rxs.values.forEach { it.close() }; rxs.clear(); multiNow = false
        relay?.stop(); relay = null
        mediaConnected = false
        level.value = 0f
        serviceControl?.invoke(false)
        val dur = st.connectedAt?.let { (System.currentTimeMillis() - it) / 1000.0 } ?: 0.0
        if (c.gid == null) logCall(CallRecord(c.idHex, c.peer, c.outgoing, video = st.video || st.cameraOn,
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
    /** 1.9.23: the video tile of one person in a bigger call */
    fun setTileSurface(side: Int, s: android.view.Surface?) {
        if (s == null) tileSurfaces.remove(side) else tileSurfaces[side] = s
        val c = cur
        if (c != null && side == c.primarySide) setRemoteSurface(s) else rxs[side]?.setSurface(s)
    }
    fun dropTileSurface(side: Int, s: android.view.Surface?) { if (tileSurfaces[side] === s) setTileSurface(side, null) }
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
