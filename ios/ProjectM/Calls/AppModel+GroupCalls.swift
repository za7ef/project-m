// Copyright © 2026 za7ef
// 2.10.25 (Android Calls.kt 1.9.23): calls with more people, adding a person to a call, and group voice chats.
// The relay copies each phone's packets to everyone else in the room; every side has its own key from the call secret,
// which only ever travels inside the end-to-end sessions (a voice chat's: inside the group's).
import AVFoundation
import UserNotifications
import Foundation
import UIKit

extension AppModel {
    static let maxPeople = MediaRelay.maxSides

    /// Pushes who is in the call to the screen and to the relay queue.
    func publishMembers(_ c: ActiveCall) {
        guard call === c else { return }
        let old = Dictionary(uniqueKeysWithValues: c.participants.map { ($0.side, $0) })
        c.participants = c.members.keys.sorted().map { s in
            CallParticipant(user: c.members[s]!, side: s, joined: callSink.seenAt(s) != nil, camera: old[s]?.camera ?? false)
        }
        if c.participants.count > 1 { c.grouped = true }
        let multi = c.members.count > 1 || c.gid != nil
        // one video receiver per person, except the one we called (the main receiver)
        var rxs = tileReceivers
        for s in c.members.keys where s != c.primarySide && rxs[s] == nil {
            let rx = ScreenReceiver()
            let sink = callSink
            rx.sendCtl = { d in sink.relay?.send(.videoCtlTo, Data([UInt8(s)]) + d) }
            rx.onCamera = { [weak self, weak c] cam in
                Task { @MainActor in
                    guard let self, let c, self.call === c, let i = c.participants.firstIndex(where: { $0.side == s }) else { return }
                    c.participants[i].camera = cam
                }
            }
            rxs[s] = rx
        }
        for s in rxs.keys where c.members[s] == nil || s == c.primarySide { rxs[s] = nil }
        tileReceivers = rxs
        callSink.setRoster(Set(c.members.keys), primary: c.primarySide, multi: multi, receivers: rxs)
    }

    /// One person left (their end signal, relay bye, decline or silence). The pair call ends as before.
    func memberGone(_ c: ActiveCall, side: Int) {
        guard call === c, !c.isEnded else { return }
        if c.gid == nil && c.members.count <= 1 {
            callKit.reportEnded(c.uuid, .remoteEnded)
            if c.isIncoming { finishCall(.missed, reason: String(localized: "مكالمة فائتة")) }
            else { finishCall(c.connectedAt == nil ? .failed : .completed, reason: String(localized: "انتهت المكالمة")) }
            return
        }
        guard c.members.removeValue(forKey: side) != nil else { return }
        c.addedAt[side] = nil
        callSink.forget(side)
        callAudio?.dropSide(side)
        publishMembers(c)
        if c.gid == nil && c.members.isEmpty {
            callKit.reportEnded(c.uuid, .remoteEnded)
            finishCall(.completed, reason: String(localized: "انتهت المكالمة"))
        }
    }

    // MARK: add a person

    /// Adds a contact to the call (rings them). Returns an error to show, or nil.
    @discardableResult
    func addPerson(_ user: String) -> String? {
        guard let c = call, c.gid == nil, !c.isEnded, !c.isIncoming, c.sideOf(user) == nil else { return nil }
        if c.members.count + 1 >= Self.maxPeople { return String(localized: "المكالمة ممتلئة (الحد \(Self.maxPeople) أشخاص).") }
        guard isContact(user) else { return nil }
        Task {
            let side: Int
            do {
                let d = try await api?.request("POST", "v1/call/add", body: ["peer": user, "callId": c.callIdHex])
                guard let d, let j = try JSONSerialization.jsonObject(with: d) as? [String: Any], let s = (j["side"] as? NSNumber)?.intValue
                else { throw PM1Error.badMessage }
                side = s
            } catch {
                lastError = (error as? APIError)?.errorDescription ?? String(localized: "تعذّر الاتصال"); return
            }
            guard call === c, !c.isEnded else { return }
            let others: [[String: Any]] = c.members.map { ["u": $0.value, "s": $0.key] }   // before the new person
            c.members[side] = user; c.addedAt[side] = Date()
            publishMembers(c)
            let video = c.video || c.cameraOn
            await signal(user, "invite", c, extra: [
                "secret": c.secret.base64EncodedString(), "media": video ? "video" : "audio",
                "side": side, "from": c.side, "members": others + [["u": "", "s": c.side]],
            ])
            for o in others { if let u = o["u"] as? String { await signal(u, "member", c, extra: ["u": user, "s": side]) } }
        }
        return nil
    }

    // MARK: group voice chat (drop in, leave any time, no ringing)

    func joinVoiceChat(_ gid: String) {
        CallTones.shared.finishBusyNow()
        guard call == nil, let g = groups[gid], !g.left, g.voiceOff != true else { return }
        guard AVAudioApplication.shared.recordPermission != .denied else {
            lastError = String(localized: "اسمح للتطبيق باستخدام الميكروفون من «الإعدادات» لإجراء المكالمات."); return
        }
        Task {
            guard await AVAudioApplication.requestRecordPermission() else { return }
            guard let api, call == nil else { return }
            do {
                let d = try await api.request("POST", "v1/groups/\(gid)/voice/join", body: ["callId": Self.random(16).hex])
                guard let j = try JSONSerialization.jsonObject(with: d) as? [String: Any], let idHex = j["callId"] as? String,
                      let side = (j["side"] as? NSNumber)?.intValue, let cid = Data(hexString: idHex) else { throw PM1Error.badMessage }
                let started = j["started"] as? Bool ?? false
                guard let secret = await voiceSecret(gid, idHex, started: started) else {
                    _ = try? await api.request("POST", "v1/groups/\(gid)/voice/leave", body: [:])
                    lastError = String(localized: "تعذّر الانضمام للمجموعة الصوتية المباشرة الآن. حاول بعد لحظة."); return
                }
                guard call == nil else { _ = try? await api.request("POST", "v1/groups/\(gid)/voice/leave", body: [:]); return }
                let c = ActiveCall(callId: cid, peer: ChatID.group(gid), outgoing: true, secret: secret, side: side, gid: gid)
                c.title = g.name
                for (u, s) in (j["sides"] as? [String: Any] ?? [:]) { if let n = (s as? NSNumber)?.intValue, n != side { c.members[n] = u } }
                call = c
                publishMembers(c)
                callKit.startOutgoing(c.uuid, peer: g.name)
                try await openRelay(c, side: UInt8(side))
                applyVoiceState(j.merging(["gid": gid, "live": true]) { $1 })
                c.phase = .active
                c.connectedAt = Date()
                callKit.reportConnected(c.uuid)
                startMediaIfReady()
                startSpeakingPoll(c)
                UIImpactFeedbackGenerator(style: .light).impactOccurred()
            } catch {
                _ = try? await api.request("POST", "v1/groups/\(gid)/voice/leave", body: [:])
                if call?.gid == gid { finishCall(.failed, reason: (error as? APIError)?.errorDescription ?? String(localized: "تعذّر الاتصال")) }
                else { lastError = (error as? APIError)?.errorDescription ?? String(localized: "تعذّر الاتصال") }
            }
        }
    }

    /// The room secret: ours when we start it (sent to the group end-to-end), else asked from whoever is in it.
    private func voiceSecret(_ gid: String, _ idHex: String, started: Bool) async -> Data? {
        if started {
            let mine = Self.random(32)
            voiceKeys[idHex] = mine
            try? await groupSend(gid: gid, payload: ["kind": "vchat", "op": "key", "id": idHex, "secret": mine.base64EncodedString(), "start": true], cid: nil)
            return mine
        }
        if let k = voiceKeys[idHex] { return k }
        try? await groupSend(gid: gid, payload: ["kind": "vchat", "op": "ask", "id": idHex], cid: nil)
        for _ in 0..<40 {
            try? await Task.sleep(for: .milliseconds(200))
            if let k = voiceKeys[idHex] { return k }
        }
        return nil
    }

    func handleVoicePayload(_ p: [String: Any], from peer: String, gid: String) {
        guard let id = p["id"] as? String, id.count == 32, groups[gid]?.isMember(peer) == true else { return }
        switch p["op"] as? String {
        case "key":
            guard let s = p["secret"] as? String, let k = Data(base64Encoded: s), k.count == 32 else { return }
            if voiceKeys[id] == nil { voiceKeys[id] = k }
            if p["start"] as? Bool == true {
                appendEvent(ChatID.group(gid), String(localized: "🎙️ بدأ \(displayName(peer)) مجموعة صوتية مباشرة"))
                persist()
                notifySpaceStarted(gid, by: peer)
            }
        case "react":
            guard let e = p["e"] as? String, (1...16).contains(e.count) else { return }
            addReaction(gid, id, peer, e)
        case "ask":
            guard let c = call, c.gid == gid, c.callIdHex == id else { return }
            let k = c.secret
            Task { try? await groupSend(gid: gid, payload: ["kind": "vchat", "op": "key", "id": id, "secret": k.base64EncodedString()], cid: nil) }
        default: break
        }
    }

    /// Server push / fetch: who is in a group's voice chat.
    func applyVoiceState(_ o: [String: Any]) {
        guard let gid = o["gid"] as? String else { return }
        var st = VoiceChatState()
        st.live = o["live"] as? Bool ?? false
        st.callId = o["callId"] as? String
        st.members = o["members"] as? [String] ?? []
        for (u, s) in (o["sides"] as? [String: Any] ?? [:]) { if let n = (s as? NSNumber)?.intValue { st.sides[u] = n } }
        st.host = o["host"] as? String ?? ""
        st.speakers = o["speakers"] as? [String] ?? []
        st.hands = o["hands"] as? [String] ?? []
        st.invited = o["invited"] as? [String] ?? []
        st.muted = o["muted"] as? [String] ?? []
        let old = voiceChats[gid]
        voiceChats[gid] = st
        guard let c = call, c.gid == gid, !c.isEnded else { return }
        if o["removed"] as? Bool == true { finishCall(.completed, reason: String(localized: "أزالك المضيف من المجموعة الصوتية المباشرة")); return }
        if !st.live { finishCall(.completed, reason: String(localized: "انتهت المجموعة الصوتية المباشرة")); return }
        // new people get a side, people gone are dropped
        for (u, s) in st.sides where u != me && c.members[s] != u { c.members[s] = u; c.addedAt[s] = Date() }
        for (s, u) in c.members where st.sides[u] != s { memberGone(c, side: s) }
        publishMembers(c)
        // our role changed: the microphone comes on (speaker) or closes completely (listener)
        let speaker = st.speakers.contains(me)
        if let a = callAudio, a.listenOnly == speaker {
            DispatchQueue.global(qos: .userInitiated).async { a.stop() }
            callAudio = nil; callSink.audio = nil
            if speaker { c.muted = false }
            startMediaIfReady()
            if speaker, old?.speakers.contains(me) == false { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
        }
        if st.muted.contains(me) { c.muted = true; callAudio?.muted = true }
    }

    // MARK: 2.10.26 spaces

    func canHost(_ gid: String) -> Bool { voiceChats[gid]?.host == me || groups[gid]?.isAdmin(me) == true }

    /// host/speaker/listener actions; the server decides who may do what
    func spaceAction(_ gid: String, _ act: String, _ body: [String: Any] = [:]) {
        Task {
            do { _ = try await api?.request("POST", "v1/groups/\(gid)/voice/\(act)", body: body) }
            catch { lastError = (error as? APIError)?.errorDescription ?? String(localized: "تعذّر الاتصال") }
        }
    }

    func spaceReact(_ gid: String, _ e: String) {
        guard let c = call, c.gid == gid else { return }
        addReaction(gid, c.callIdHex, me, e)
        let id = c.callIdHex
        Task { try? await groupSend(gid: gid, payload: ["kind": "vchat", "op": "react", "id": id, "e": e], cid: nil) }
    }

    /// our mic in a space: a host's mute is lifted by turning it back on ourselves
    func spaceToggleMic(_ gid: String) {
        guard let c = call else { return }
        if voiceChats[gid]?.muted.contains(me) == true { spaceAction(gid, "unmute") }
        setMuted(!c.muted, fromSystem: false)
    }

    private func addReaction(_ gid: String, _ id: String, _ user: String, _ e: String) {
        guard let c = call, c.gid == gid, c.callIdHex == id else { return }
        let now = Date()
        c.reactions = Array((c.reactions.filter { now.timeIntervalSince($0.at) < 3 } + [SpaceReaction(user: user, emoji: e, at: now)]).suffix(30))
    }

    /// speaking rings: who we heard lately, and ourselves while our mic picks something up
    private func startSpeakingPoll(_ c: ActiveCall) {
        Task { @MainActor [weak self] in
            while true {
                try? await Task.sleep(for: .milliseconds(250))
                guard let self, self.call === c, !c.isEnded else { return }
                var who = Set((self.callAudio?.speaking() ?? []).compactMap { c.members[$0] })
                if !c.muted, self.callAudio?.listenOnly == false, (self.callAudio?.inputLevel ?? 0) > 0.08 { who.insert(self.me) }
                if c.speaking != who { c.speaking = who }
                let now = Date()
                if c.reactions.contains(where: { now.timeIntervalSince($0.at) >= 3 }) { c.reactions.removeAll { now.timeIntervalSince($0.at) >= 3 } }
            }
        }
    }

    func refreshVoice(_ gid: String) async {
        guard let api, let d = try? await api.request("GET", "v1/groups/\(gid)/voice"),
              let o = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else { return }
        if let off = o["off"] as? Bool, groups[gid]?.voiceOff != off { groups[gid]?.voiceOff = off }
        applyVoiceState(o)
    }

    /// «تنبيه الأعضاء»: a normal group message (the voice chat itself never rings anyone).
    func notifyVoiceChat(_ gid: String) {
        Task { await send(String(localized: "🎙️ انضموا للمجموعة الصوتية المباشرة"), to: ChatID.group(gid)) }
    }

    /// «X بدأ مساحة في المجموعة» as a local notification while the app is in the background but still running
    /// (no push service on iOS without a paid developer account, so a closed app cannot be told).
    func notifySpaceStarted(_ gid: String, by peer: String) {
        let chat = ChatID.group(gid)
        guard chats[chat]?.isMuted != true, peer != me, UIApplication.shared.applicationState != .active else { return }
        let c = UNMutableNotificationContent()
        c.title = groups[gid]?.name ?? String(localized: "مجموعة صوتية مباشرة")
        let gname = groups[gid]?.name ?? ""
        c.body = String(localized: "بدأ \(displayName(peer)) مجموعة صوتية مباشرة في \(gname)")
        c.sound = .default
        c.threadIdentifier = chat
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "space-" + gid, content: c, trigger: nil))
    }
}
