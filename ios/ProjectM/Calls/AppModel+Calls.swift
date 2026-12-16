// Copyright © 2026 za7ef
// 1:1 voice calls. Signaling ("call" payloads) travels inside the PM1 end-to-end session, so the server
// only sees encrypted messages. Media goes through the UDP relay, sealed with a per-call key from that signaling.
import AVFoundation
import CallKit
import Foundation
import UIKit

extension AppModel {
    static let ringTimeout: Double = 45
    static let connectTimeout: Double = 20

    static func random(_ n: Int) -> Data {
        var b = [UInt8](repeating: 0, count: n)
        _ = SecRandomCopyBytes(kSecRandomDefault, n, &b)
        return Data(b)
    }

    func signal(_ peer: String, _ op: String, _ c: ActiveCall, extra: [String: Any] = [:]) async {
        var p: [String: Any] = ["kind": "call", "op": op, "id": c.callIdHex, "ts": Int(Date().timeIntervalSince1970 * 1000), "v": 1]
        p.merge(extra) { $1 }
        // 2.10.25: in a call with more people, leaving reaches everyone in it; ringing/accept/busy/invite stay one-to-one
        let toAll = peer == c.peer && c.gid == nil && c.members.count > 1 && !["ringing", "accept", "busy", "invite"].contains(op)
        let to = toAll ? Array(Set(c.members.values)) : [peer]
        for u in to { try? await encryptAndSend(peer: u, payload: p) }
    }

    // MARK: outgoing

    func startCall(to peer: String, video: Bool = false) {
        CallTones.shared.finishBusyNow()
        guard call == nil, isContact(peer) else { return }
        guard AVAudioApplication.shared.recordPermission != .denied else {
            lastError = String(localized: "اسمح للتطبيق باستخدام الميكروفون من «الإعدادات» لإجراء المكالمات."); return
        }
        let c = ActiveCall(callId: Self.random(16), peer: peer, outgoing: true, secret: Self.random(32))
        c.video = video
        c.speaker = video            // video calls start on the loudspeaker, like FaceTime
        call = c
        publishMembers(c)
        callKit.startOutgoing(c.uuid, peer: peer, video: video)
        Task {
            guard await AVAudioApplication.requestRecordPermission() else { finishCall(.failed, reason: String(localized: "الميكروفون غير مسموح")); return }
            do {
                try await openRelay(c, side: 0)
                await signal(peer, "invite", c, extra: ["secret": c.secret.base64EncodedString(), "media": video ? "video" : "audio"])
                if video { self.startCamera() }      // our preview shows while it rings; frames flow once the relay connects
                // 2.10.6: the ringback no longer waits for CallKit's didActivate (it comes only once the call connects,
                // so the caller heard silence). With the invite out and the call still ringing, start it now; if CallKit
                // hasn't activated the session, activate it here (CallKit takes it over at connect).
                // 2.10.9: the real cause: CallKit activates an outgoing call's audio session only once the app reports
                // the call as connecting. We reported that at «accept», so while it rang the session belonged to a
                // pending CallKit call: our own setActive was refused and nothing could sound. Now the call is reported
                // connecting as soon as the invite is out; CallKit then sends didActivate, which starts the ringback.
                pmCallLog.info("invite sent; callKit session active: \(self.callAudioActive); reporting connecting")
                if let cur = self.call, cur === c, cur.phase == .calling { self.callKit.reportConnecting(c.uuid); c.reportedConnecting = true }
                // fallback only if CallKit still hasn't activated it after 1.5 s
                if !self.callAudioActive { try? await Task.sleep(for: .milliseconds(1500)) }
                if let cur = self.call, cur === c, cur.phase == .calling, !CallTones.shared.isPlaying {
                    pmCallLog.info("ringback check after invite; callKit session active: \(self.callAudioActive)")
                    if self.callAudioActive || CallTones.shared.activateSessionForRingback() {
                        self.applyRoute(c)
                        CallTones.shared.ringbackWanted = { [weak self, weak c] in
                            guard let self, let c, let cur = self.call, cur === c else { return false }
                            return cur.phase == .calling && self.callAudio == nil
                        }
                        CallTones.shared.startRingback()
                    }
                }
            } catch {
                finishCall(.failed, reason: (error as? APIError)?.errorDescription ?? String(localized: "تعذّر بدء المكالمة"))
                return
            }
            armTimer(Self.ringTimeout) { [weak self] in
                guard let self, let cur = self.call, cur === c, cur.phase == .calling else { return }
                Task { await self.signal(peer, "cancel", c) }
                self.callKit.reportEnded(c.uuid, .unanswered)
                self.finishCall(.noAnswer, reason: String(localized: "لم يُرَد"))
            }
        }
    }

    func openRelay(_ c: ActiveCall, side: UInt8) async throws {
        guard let api else { throw APIError(code: "unauthorized", status: 401) }
        // a group voice chat: the server knows the group, the name never leaves the phone
        let d = try await api.request("POST", "v1/call/ticket", body: ["peer": c.gid != nil ? "" : c.peer, "callId": c.callIdHex, "side": Int(side)])
        guard let j = try JSONSerialization.jsonObject(with: d) as? [String: Any], let host = j["host"] as? String,
              let port = j["port"] as? Int, let expiry = j["expiry"] as? Int,
              let tb = j["ticket"] as? String, let ticket = Data(base64Encoded: tb) else { throw PM1Error.badMessage }
        let r = MediaRelay(host: host, port: UInt16(port), callId: c.callId, side: side, expiry: UInt32(expiry), ticket: ticket, secret: c.secret)
        // runs on the relay queue: touch only the thread-safe sink, then hop to the main actor for UI state
        let sink = callSink
        // 2.6 screen share: both directions exist for the whole call
        let rx = ScreenReceiver()
        // 2.10.25: with more people, keyframe requests and reports go only to the side we watch
        rx.sendCtl = { [weak r] d in
            let (p, multi) = sink.roster()
            if multi && p >= 0 { r?.send(.videoCtlTo, Data([UInt8(p)]) + d) } else { r?.send(.videoCtl, d) }
        }
        rx.onActive = { [weak c] on in Task { @MainActor in c?.remoteSharing = on } }
        rx.onRotation = { [weak c] rot in Task { @MainActor in c?.remoteRotation = rot } }
        rx.onCamera = { [weak c] cam in Task { @MainActor in c?.remoteCamera = cam } }
        let tx = ScreenSender(relay: r)
        tx.onState = { [weak c] on in Task { @MainActor in c?.sharing = on } }
        tx.onCamera = { [weak c] session in Task { @MainActor in c?.cameraOn = session != nil; c?.previewSession = session } }
        sink.screenRx = rx; sink.screenTx = tx; sink.relay = r
        screenReceiver = rx; screenSender = tx
        r.onPacket = { kind, from, _, data in
            // 2.10.25: packets carry who sent them; the person we called keeps the main receiver
            guard let first = sink.touch(from) else { return }       // not (yet) someone we know in this call
            if first { Task { @MainActor [weak self] in self?.publishMembers(c) } }
            let (primary, _) = sink.roster()
            let main = from == primary
            let other = main ? nil : sink.receiver(from)
            switch kind {
            case .opus: sink.audio?.play(data, side: from)
            case .video: if main { sink.screenRx?.fragment(data) } else { other?.fragment(data) }
            case .videoCtl where data.first == ScreenWire.bye && data.count == 1:
                Task { @MainActor [weak self] in self?.memberGone(c, side: from) }
                return
            case .videoCtl:
                // PLI and reports are for our sender; start/stop are about the other side's stream
                if let op = data.first, op == ScreenWire.pli || op == ScreenWire.report { sink.screenTx?.control(data) }
                else if main { sink.screenRx?.control(data) } else { other?.control(data) }
            case .hello: if main { sink.screenRx?.tick() } else { other?.tick() }
            case .videoCtlTo: break      // MediaRelay already unwrapped the ones for us
            }
            sink.lastPacket = Date()
            if !sink.connected {
                sink.connected = true
                Task { @MainActor [weak self] in self?.mediaArrived(c) }
            }
        }
        r.start()
        callRelay = r
    }

    // MARK: incoming signaling

    func handleCallSignal(_ p: [String: Any], from peer: String) {
        // 2.8.2: tolerant parsing for other clients (Android): op case-insensitive with aliases, id hex in any case,
        // ts as any JSON number or numeric string.
        guard let rawOp = p["op"] as? String, let rawId = p["id"] as? String else { return }
        let idHex = rawId.lowercased().replacingOccurrences(of: "-", with: "")
        guard idHex.count == 32 else { return }
        var op = rawOp.lowercased()
        let endAliases: [String] = ["hangup", "hang_up", "bye", "leave", "ended"]
        if endAliases.contains(op) { op = "end" }
        let tsMs: Double = (p["ts"] as? NSNumber)?.doubleValue ?? Double(p["ts"] as? String ?? "") ?? 0
        let ts = Date(timeIntervalSince1970: tsMs / 1000)
        // 2.10.25: in a call with more people, anyone in it may signal: a new person, or someone leaving
        if let m = call, m.callIdHex == idHex, m.gid == nil, let from = m.sideOf(peer), m.members.count > 1 || op == "member" || peer != m.peer {
            switch op {
            case "member":
                guard let u = p["u"] as? String, let s = (p["s"] as? NSNumber)?.intValue,
                      (0..<MediaRelay.maxSides).contains(s), s != m.side, m.members[s] == nil else { return }
                m.members[s] = u; m.addedAt[s] = Date(); publishMembers(m)
            case "end", "cancel", "decline", "busy": memberGone(m, side: from)
            default: break
            }
            if op != "accept" && op != "ringing" { return }
        }
        var current = call.flatMap { $0.peer == peer && $0.callIdHex == idHex ? $0 : nil }
        // a hang-up from the peer we are in a call with ends it even if its id doesn't match ours (one call at a time)
        let stopOps: [String] = ["end", "cancel", "decline", "busy"]
        if current == nil, stopOps.contains(op), let c = call, c.peer == peer, !c.isEnded { current = c }

        switch op {
        case "invite":
            guard let sb = p["secret"] as? String, let secret = Data(base64Encoded: sb), secret.count == 32,
                  let cid = Data(hexString: idHex) else { return }
            // signaling is stored while offline: an old invite is only a missed call
            if ts.timeIntervalSinceNow < -Self.ringTimeout || !isContact(peer) {
                logCall(CallRecord(id: idHex, peer: peer, outgoing: false, video: (p["media"] as? String) == "video", date: ts, outcome: .missed)); return
            }
            if call != nil {
                let busy = ActiveCall(callId: cid, peer: peer, outgoing: false, secret: secret)
                Task { await signal(peer, "busy", busy) }
                logCall(CallRecord(id: idHex, peer: peer, outgoing: false, date: ts, outcome: .missed)); return
            }
            // 2.10.25: added to a call already going: our side and who else is in it come with the invite
            let mySide = (p["side"] as? NSNumber)?.intValue ?? 1
            guard (1..<MediaRelay.maxSides).contains(mySide) else { return }
            let c = ActiveCall(callId: cid, peer: peer, outgoing: false, secret: secret, side: mySide)
            if let arr = p["members"] as? [[String: Any]] {
                c.members = [:]
                for o in arr {
                    guard let s = (o["s"] as? NSNumber)?.intValue, (0..<MediaRelay.maxSides).contains(s), s != mySide else { continue }
                    let u = (o["u"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? peer
                    c.members[s] = u
                }
                if c.sideOf(peer) == nil { c.members[(p["from"] as? NSNumber)?.intValue ?? 0] = peer }
            }
            c.video = (p["media"] as? String) == "video"
            c.speaker = c.video
            call = c
            publishMembers(c)
            callKit.reportIncoming(c.uuid, peer: peer, video: c.video)
            Task { await signal(peer, "ringing", c) }
            armTimer(Self.ringTimeout) { [weak self] in
                guard let self, let cur = self.call, cur === c, cur.phase == .incoming else { return }
                self.callKit.reportEnded(c.uuid, .unanswered)
                self.finishCall(.missed, reason: String(localized: "مكالمة فائتة"))
            }
        case "ringing":
            pmCallLog.info("peer ringing")
            current?.peerRinging = true
        case "accept":
            guard let c = current, c.outgoing, c.phase == .calling else { return }
            c.phase = .connecting
            pmCallLog.info("accept received")
            CallTones.shared.stop()
            if !c.reportedConnecting { callKit.reportConnecting(c.uuid) }
            startMediaIfReady()
            // 2.10.13: the caller's ringing preview goes live at «accept» (the callee's relay is open by then),
            // not at the first remote audio packet, so the callee's first keyframe isn't held back by audio start-up
            if c.cameraOn { screenSender?.cameraGoLive() }
            if c.video { screenReceiver?.expectVideo() }   // 2.10.34
            if callSink.connected { mediaArrived(c); return }   // packets raced ahead of the accept message
            armTimer(Self.connectTimeout) { [weak self] in
                guard let self, let cur = self.call, cur === c, cur.phase == .connecting else { return }
                Task { await self.signal(peer, "end", c) }
                self.callKit.reportEnded(c.uuid, .failed)
                self.finishCall(.failed, reason: String(localized: "تعذّر الاتصال"))
            }
        case "decline", "busy":
            guard let c = current else { return }
            if !(c.outgoing && c.isCalling) {                       // after answer: treat as a hang-up
                callKit.reportEnded(c.uuid, .remoteEnded)
                finishCall(c.connectedAt == nil ? .failed : .completed, reason: String(localized: "انتهت المكالمة")); return
            }
            // 2.10.3: busy tone first; CallKit hears about the end once it finishes (keeps the audio session alive)
            finishCall(op == "busy" ? .busy : .declined, reason: op == "busy" ? String(localized: "مشغول") : String(localized: "رُفضت المكالمة"), busyTone: true)
        case "cancel":
            if let c = current, !c.isIncoming, !(c.outgoing && c.isCalling) {
                callKit.reportEnded(c.uuid, .remoteEnded)          // a «cancel» after answer still ends the call
                finishCall(c.connectedAt == nil ? .failed : .completed, reason: String(localized: "انتهت المكالمة"))
            } else if let c = current, !c.outgoing, c.phase == .incoming {
                callKit.reportEnded(c.uuid, .remoteEnded)
                finishCall(.missed, reason: String(localized: "مكالمة فائتة"))
            } else if current == nil, !callLog.contains(where: { $0.id == idHex }) {
                logCall(CallRecord(id: idHex, peer: peer, outgoing: false, date: ts, outcome: .missed))
            }
        case "end":
            guard let c = current else { return }
            callKit.reportEnded(c.uuid, .remoteEnded)
            if c.isIncoming { finishCall(.missed, reason: String(localized: "مكالمة فائتة")) }
            else { finishCall(c.connectedAt == nil ? .failed : .completed, reason: String(localized: "انتهت المكالمة")) }
        default: break
        }
    }

    // MARK: answering, hanging up

    /// Answer button on our screen: goes through CallKit so the system UI and audio session stay in sync.
    func answerFromUI() { if let c = call, c.phase == .incoming { callKit.requestAnswer(c.uuid) } }

    /// CallKit answered (from our screen or the system UI).
    func acceptIncomingCall() {
        guard let c = call, !c.outgoing, c.phase == .incoming else { return }
        c.phase = .connecting
        callTimer?.cancel()
        Task {
            guard await AVAudioApplication.requestRecordPermission() else {
                await signal(c.peer, "decline", c); callKit.reportEnded(c.uuid, .failed)
                finishCall(.failed, reason: String(localized: "الميكروفون غير مسموح")); return
            }
            do {
                try await openRelay(c, side: UInt8(c.side))
                // 2.8.7: answered a video call: the camera and encoder warm up while the media connects (preview only),
                // so the first keyframe goes out as soon as it does; it used to start cold only after media arrived
                if c.video, call === c { startCamera(live: true); screenReceiver?.expectVideo() }   // 2.10.13 live right away; 2.10.34 ask for their keyframe
                await signal(c.peer, "accept", c)
                startMediaIfReady()
            } catch {
                await signal(c.peer, "end", c)
                callKit.reportEnded(c.uuid, .failed)
                finishCall(.failed, reason: String(localized: "تعذّر الاتصال")); return
            }
            armTimer(Self.connectTimeout) { [weak self] in
                guard let self, let cur = self.call, cur === c, cur.phase == .connecting else { return }
                Task { await self.signal(c.peer, "end", c) }
                self.callKit.reportEnded(c.uuid, .failed)
                self.finishCall(.failed, reason: String(localized: "تعذّر الاتصال"))
            }
        }
    }

    /// End button on our screen.
    func endFromUI() {
        guard let c = call else { return }
        if case .ended = c.phase { CallTones.shared.finishBusyNow(); call = nil; return }
        // 2.8.5: haptic so a registered tap is felt; end locally FIRST, then tell CallKit (its action finds the call ended)
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        hangUp(fromSystem: false)
        callKit.requestEnd(c.uuid)
        // safety net: whatever happens above, the call screen never stays up after the end button
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(2))
            if self.call === c {
                if case .ended = c.phase {} else { c.phase = .ended(String(localized: "انتهت المكالمة")) }
                self.call = nil
            }
        }
    }

    /// CallKit ended the call (our button, the system UI, or the lock screen).
    func hangUp(fromSystem: Bool) {
        guard let c = call else { return }
        if case .ended = c.phase { CallTones.shared.finishBusyNow(); return }   // 2.10.3: end tapped during the busy tone
        if let gid = c.gid {      // 2.10.25 leaving a group voice chat
            Task { _ = try? await api?.request("POST", "v1/groups/\(gid)/voice/leave", body: [:]) }
            finishCall(.completed, reason: String(localized: "غادرت المجموعة الصوتية المباشرة")); return
        }
        switch c.phase {
        case .calling:
            Task { await signal(c.peer, "cancel", c) }; finishCall(.cancelled, reason: String(localized: "أُلغيت المكالمة"))
        case .incoming:
            Task { await signal(c.peer, "decline", c) }; finishCall(.declined, reason: String(localized: "رُفضت المكالمة"))
        default:
            Task { await signal(c.peer, "end", c) }
            finishCall(c.connectedAt == nil ? .cancelled : .completed, reason: String(localized: "انتهت المكالمة"))
        }
    }

    func callEndedBySystem() { hangUp(fromSystem: true) }

    /// CallKit refused a request (rare, e.g. restricted device): run the call without it.
    func callKitUnavailable(_ action: String) {
        guard let c = call else { return }
        switch action {
        case "start", "answer":
            try? CallAudio.configureSession()
            try? AVAudioSession.sharedInstance().setActive(true)
            if action == "answer" { acceptIncomingCall() }
            audioSessionActivated()
        case "end": hangUp(fromSystem: true)
        case "mute": setMuted(!c.muted, fromSystem: true)
        default: break
        }
    }

    func setMuted(_ on: Bool, fromSystem: Bool) {
        guard let c = call else { return }
        if !fromSystem { callKit.requestMute(c.uuid, on); return }
        c.muted = on
        callAudio?.muted = on
    }

    func toggleSpeaker() {
        guard let c = call else { return }
        c.speaker.toggle()
        CallAudio.setSpeaker(c.speaker)
        CallRoutes.shared.refresh()
    }

    /// 2.10.2: earpiece/loudspeaker per the call, unless a headset or car audio is in use (it keeps the call).
    private func applyRoute(_ c: ActiveCall) {
        if CallRoutes.shared.externalInUse { c.speaker = false; return }
        CallAudio.setSpeaker(c.speaker)
        CallRoutes.shared.refresh()
    }

    /// 2.10.2: a choice from the audio output menu (earpiece, loudspeaker, a headset).
    func selectRoute(_ r: AudioRoute) {
        guard let c = call else { return }
        c.speaker = r.kind == .speaker
        CallRoutes.shared.select(r)
    }

    // MARK: media

    func audioSessionActivated() {
        pmCallLog.info("callKit didActivate; phase calling: \(self.call?.phase == .calling)")
        CallTones.shared.sessionTakenByCallKit()
        callAudioActive = true
        CallRoutes.shared.refresh()
        CallRoutes.shared.onRouteChange = { [weak self] onSpeaker in self?.call?.speaker = onSpeaker }
        // 2.10.2: the caller hears a ringback while the other side rings (CallKit plays none for app calls)
        if let c = call, c.outgoing, c.phase == .calling {
            applyRoute(c)
            CallTones.shared.ringbackWanted = { [weak self, weak c] in
                guard let self, let c, let cur = self.call, cur === c else { return false }
                return cur.phase == .calling && self.callAudio == nil
            }
            CallTones.shared.startRingback()
        }
        startMediaIfReady()
    }

    /// Audio starts once the call is accepted, the relay is open, and CallKit activated the audio session.
    func startMediaIfReady() {
        guard let c = call, c.phase == .connecting || c.phase == .active, callAudioActive,
              let relay = callRelay, callAudio == nil else { return }
        CallTones.shared.stop()      // the call's own engine takes over the session
        pmCallLog.info("call media starting")
        let audio = CallAudio()
        // 2.10.26 a space listener plays only; the microphone opens when they become a speaker
        if let gid = c.gid { audio.listenOnly = !(voiceChats[gid]?.speakers.contains(me) ?? false) }
        audio.onEncoded = { [weak relay] pkt in relay?.send(.opus, pkt) }
        audio.muted = c.muted
        do {
            try audio.start()
            callAudio = audio
            callSink.audio = audio
            applyRoute(c)
        } catch {
            Task { await signal(c.peer, "end", c) }
            callKit.reportEnded(c.uuid, .failed)
            finishCall(.failed, reason: error.localizedDescription)
        }
    }

    private func mediaArrived(_ c: ActiveCall) {
        guard call === c, c.phase == .connecting else { return }
        c.phase = .active
        c.connectedAt = Date()
        screenSender?.listen()      // the broadcast extension may connect from now on
        if c.video && !c.outgoing { startCamera() }   // answered a video call: our camera joins
        else if c.cameraOn { screenSender?.cameraGoLive() }   // caller: the ringing preview starts sending
        callTimer?.cancel()
        if c.outgoing { callKit.reportConnected(c.uuid) }
        startMediaWatchdog(c)
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
    }

    /// 2.8.2: the peer sent relay «bye» (5) → end like a signaling «end».
    private func remoteBye(_ c: ActiveCall) {
        guard call === c, !c.isEnded else { return }
        callKit.reportEnded(c.uuid, .remoteEnded)
        finishCall(c.connectedAt == nil ? .failed : .completed, reason: String(localized: "انتهت المكالمة"))
    }

    /// 2.8.2: no packet at all (audio, video or the 1 s relay hello) for 10 s → the other side is gone.
    /// Sends «end» (in case signaling still reaches them) and closes with «انقطع الاتصال».
    func startMediaWatchdog(_ c: ActiveCall) {
        let sink = callSink
        sink.lastPacket = Date()
        Task { @MainActor [weak self] in
            while true {
                try? await Task.sleep(for: .seconds(1))
                guard let self, self.call === c, c.isActive else { return }
                // 2.10.25: with more people each one is watched: silent 10 s (or ringing 50 s unanswered) = gone
                if c.gid != nil { continue }      // a space: the server says who is in it (listeners are never heard)
                if c.members.count > 1 {
                    let now = Date()
                    let gone = c.members.keys.filter { s in
                        if let seen = sink.seenAt(s) { return now.timeIntervalSince(seen) > 10 }
                        return now.timeIntervalSince(c.addedAt[s] ?? now) > Self.ringTimeout + 5
                    }
                    for s in gone { self.memberGone(c, side: s) }
                    continue
                }
                if Date().timeIntervalSince(sink.lastPacket) > 10 {
                    Task { await self.signal(c.peer, "end", c, extra: ["reason": "timeout"]) }
                    self.callKit.reportEnded(c.uuid, .failed)
                    self.finishCall(.completed, reason: String(localized: "انقطع الاتصال"))
                    return
                }
            }
        }
    }

    private func armTimer(_ seconds: Double, _ fire: @escaping @MainActor () -> Void) {
        callTimer?.cancel()
        callTimer = Task { @MainActor in
            try? await Task.sleep(for: .seconds(seconds))
            if !Task.isCancelled { fire() }
        }
    }

    /// Stops media, writes the call to the log, shows the reason briefly, then closes the call screen.
    func finishCall(_ outcome: CallOutcome, reason: String, busyTone: Bool = false) {
        pmCallLog.info("finish: \(reason)")
        guard let c = call else { return }
        if case .ended = c.phase { return }
        callTimer?.cancel(); callTimer = nil
        CallTones.shared.stop()
        CallRoutes.shared.onRouteChange = nil
        CallRoutes.shared.reset()
        // 2.8.3: stopping AVAudioEngine / voice processing can block for a while: not on the main thread
        if let a = callAudio { DispatchQueue.global(qos: .userInitiated).async { a.stop() } }
        callAudio = nil
        callSink.audio = nil; callSink.connected = false
        screenSender?.close(); screenSender = nil
        callSink.screenTx = nil; callSink.screenRx = nil; screenReceiver = nil
        _ = callSink.resetMembers()
        tileReceivers = [:]
        // 2.8.2: every local end (button, CallKit, failure, timeout) tells the peer over the relay too
        if c.phase == .active || c.phase == .connecting { callRelay?.byeAndStop() } else { callRelay?.stop() }
        callRelay = nil
        // 2.10.6: the session may be ours (ringback before CallKit activated it): the busy tone can play in it too
        let ownSession = !callAudioActive && CallTones.shared.ownsSession
        let callKitSessionLive = callAudioActive || ownSession
        callAudioActive = false
        // harmless if CallKit already ended it; needed when we fail before CallKit hears about it
        let endReason: CXCallEndedReason = outcome == .failed ? .failed : (outcome == .missed || outcome == .noAnswer) ? .unanswered : .remoteEnded
        if busyTone && callKitSessionLive {
            let uuid = c.uuid
            CallTones.shared.playBusy { [weak self] in
                self?.callKit.reportEnded(uuid, endReason)
                if ownSession { CallTones.shared.releaseOwnedSession() }
            }
        } else {
            callKit.reportEnded(c.uuid, endReason)
            if ownSession { CallTones.shared.releaseOwnedSession() }
        }
        c.outcome = outcome
        let dur = c.connectedAt.map { Date().timeIntervalSince($0) } ?? 0
        if c.gid == nil { logCall(CallRecord(id: c.callIdHex, peer: c.peer, outgoing: c.outgoing, video: c.video || c.cameraOn, date: Date().addingTimeInterval(-dur), duration: dur, outcome: outcome)) }   // voice chats aren't calls in the log
        c.cameraOn = false; c.previewSession = nil; c.remoteCamera = false
        c.phase = .ended(reason)
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(1.5))
            if self.call === c { self.call = nil }
        }
    }

    // MARK: 2.8 video

    /// Camera on (also how a voice call becomes video). Asks for camera access once.
    func startCamera(live forceLive: Bool = false) {
        guard let c = call else { return }
        Task {
            switch AVCaptureDevice.authorizationStatus(for: .video) {
            case .authorized: break
            case .notDetermined:
                guard await AVCaptureDevice.requestAccess(for: .video) else { return }
            default:
                lastError = String(localized: "اسمح للتطبيق باستخدام الكاميرا من «الإعدادات» لمكالمات الفيديو."); return
            }
            guard call === c else { return }
            if c.sharing { stopScreenShare() }
            if !c.speaker && !CallRoutes.shared.externalInUse { c.speaker = true; CallAudio.setSpeaker(true); CallRoutes.shared.refresh() }
            screenSender?.startCamera(front: c.frontCamera, live: forceLive || c.phase == .active)
        }
    }

    func stopCamera() { screenSender?.stopCamera() }

    func toggleCamera() { if call?.cameraOn == true { stopCamera() } else { startCamera() } }

    func flipCamera() {
        guard let c = call else { return }
        c.frontCamera.toggle()
        screenSender?.switchCamera(front: c.frontCamera)
    }

    // MARK: 2.6 screen share

    func stopScreenShare() { screenSender?.stopSharing() }

    /// Fallback when the broadcast extension isn't installed: shares Project M's own screen only.
    func startInAppScreenShare() {
        guard let tx = screenSender, call?.phase == .active else { return }
        tx.startInApp { ok in
            Task { @MainActor [weak self] in if !ok { self?.lastError = String(localized: "تعذّر بدء مشاركة الشاشة.") } }
        }
    }

    func logCall(_ r: CallRecord) {
        guard !callLog.contains(where: { $0.id == r.id && $0.outgoing == r.outgoing }) else { return }
        var r = r
        if r.outgoing { r.seen = true }
        callLog.insert(r, at: 0)
        LocalStore.saveCalls(callLog)
        // 2.10.6: a call bubble in the chat, like WhatsApp. Each device writes its own from its call state,
        // so nothing extra travels and calls stay end-to-end encrypted.
        let mid = "call-" + r.id + (r.outgoing ? "-o" : "-i")
        if chats[r.peer]?.messages.contains(where: { $0.id == mid }) != true {
            var m = ChatMessage(id: mid, text: r.video ? String(localized: "🎥 مكالمة فيديو") : String(localized: "📞 مكالمة صوتية"),
                                outgoing: r.outgoing, date: r.date, status: .read)
            m.call = r
            var c = chats[r.peer, default: Conversation(peer: r.peer)]
            // keep the timeline in order (the record's date is the call's start)
            let i = c.messages.lastIndex(where: { $0.date <= r.date }).map { $0 + 1 } ?? 0
            c.messages.insert(m, at: i)
            chats[r.peer] = c
            persist()
        }
        scheduleBackup()
    }

    func clearCallLog() { callLog = []; LocalStore.saveCalls([]); scheduleBackup() }
    func deleteCall(_ id: String) { callLog.removeAll { $0.id == id }; LocalStore.saveCalls(callLog); scheduleBackup() }
}

/// Shared between the main actor and the relay queue.
final class CallSink: @unchecked Sendable {
    var audio: CallAudio?
    var screenTx: ScreenSender?
    var screenRx: ScreenReceiver?
    weak var relay: MediaRelay?
    var connected = false
    var lastPacket = Date()     // 2.8.2 no-media watchdog (written on the relay queue)

    // 2.10.25 calls with more people (read on the relay queue, written on the main actor)
    private let lock = NSLock()
    private var known: Set<Int> = []
    private var primary = -1
    private var multi = false
    private var seen: [Int: Date] = [:]
    private var rxs: [Int: ScreenReceiver] = [:]

    func setRoster(_ sides: Set<Int>, primary p: Int, multi m: Bool, receivers: [Int: ScreenReceiver]) {
        lock.lock(); known = sides; primary = p; multi = m; rxs = receivers; lock.unlock()
    }
    func roster() -> (Int, Bool) { lock.lock(); defer { lock.unlock() }; return (primary, multi) }
    /// nil: a side we don't know; true: their first packet
    func touch(_ side: Int) -> Bool? {
        lock.lock(); defer { lock.unlock() }
        guard known.contains(side) else { return nil }
        let first = seen[side] == nil
        seen[side] = Date()
        return first
    }
    func seenAt(_ side: Int) -> Date? { lock.lock(); defer { lock.unlock() }; return seen[side] }
    func receiver(_ side: Int) -> ScreenReceiver? { lock.lock(); defer { lock.unlock() }; return rxs[side] }
    func forget(_ side: Int) { lock.lock(); seen[side] = nil; known.remove(side); lock.unlock() }
    func resetMembers() -> [ScreenReceiver] {
        lock.lock(); defer { lock.unlock() }
        let all = Array(rxs.values)
        known = []; primary = -1; multi = false; seen = [:]; rxs = [:]
        return all
    }
}

extension Data {
    init?(hexString s: String) {
        guard s.count % 2 == 0 else { return nil }
        var out = Data(capacity: s.count / 2)
        var i = s.startIndex
        while i < s.endIndex {
            let j = s.index(i, offsetBy: 2)
            guard let b = UInt8(s[i..<j], radix: 16) else { return nil }
            out.append(b); i = j
        }
        self = out
    }
}

// 2.8.2 phase helpers (CallPhase has an associated value, so no == on the ended case)
extension ActiveCall {
    var isEnded: Bool { if case .ended = phase { return true }; return false }
    var isIncoming: Bool { if case .incoming = phase { return true }; return false }
    var isCalling: Bool { if case .calling = phase { return true }; return false }
    var isActive: Bool { if case .active = phase { return true }; return false }
}
