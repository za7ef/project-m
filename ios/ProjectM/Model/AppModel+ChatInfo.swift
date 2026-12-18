// Copyright © 2026 za7ef
// 2.8: contact info settings, synced chat controls (disappearing / restricted), stars, presence.
import Foundation
import Photos
import UIKit

/// Last seen / online for one contact, as the server reported it (never stored).
struct PresenceInfo: Equatable {
    var online = false
    var lastSeen: Date?
    var hidden = false
}

/// «الرسائل ذاتية الاختفاء» choices, in seconds.
enum DisappearTimer {
    static let options: [Int] = [0, 86_400, 604_800, 7_776_000]
    static func title(_ s: Int?) -> String {
        switch s ?? 0 {
        case 86_400: return String(localized: "24 ساعة")
        case 604_800: return String(localized: "7 أيام")
        case 7_776_000: return String(localized: "90 يومًا")
        case 0: return String(localized: "متوقفة")
        default: let h = Int(max(1, (s ?? 0) / 3600)); return String(localized: "\(h) ساعة")
        }
    }
}

extension AppModel {
    // MARK: presence

    /// Watches one contact while their chat is open (nil stops). The server answers right away and on every change.
    func watchPresence(_ chat: String?) {
        let sub: Any = chat.flatMap { ChatID.isDirect($0) && isContact($0) ? $0 : nil } ?? NSNull()
        Task { try? await sendFrame(["t": "presence", "sub": sub]) }
    }

    /// «آخر ظهور والاتصال»: contacts or nobody (reciprocal: hiding yours hides everyone's from you).
    func sendPresenceConfig() {
        let hidden = settings.presenceHidden
        if hidden { presence = [:] }
        Task {
            try? await sendFrame(["t": "presence_cfg", "hidden": hidden])
            if let p = activePeer { watchPresence(p) }
        }
    }

    func handlePresence(_ obj: [String: Any]) {
        guard let user = obj["user"] as? String else { return }
        var p = PresenceInfo()
        p.hidden = obj["hidden"] as? Bool ?? false
        p.online = !p.hidden && (obj["online"] as? Bool ?? false)
        if !p.hidden, let ms = obj["lastSeen"] as? Double { p.lastSeen = Date(timeIntervalSince1970: ms / 1000) }
        presence[user] = p
    }

    /// «متصل الآن» / «آخر ظهور اليوم 10:45 م» / «آخر ظهور أمس 9:02 ص» / «آخر ظهور 12/3/2026». Empty when unknown or hidden.
    func presenceText(_ peer: String) -> String {
        guard !settings.presenceHidden, let p = presence[peer], !p.hidden else { return "" }
        if p.online { return String(localized: "متصل الآن") }
        guard let d = p.lastSeen else { return "" }
        let time = Self.presenceTime.string(from: d)
        let cal = Calendar.current
        if cal.isDateInToday(d) { return String(localized: "آخر ظهور اليوم \(String(describing: time))") }
        if cal.isDateInYesterday(d) { return String(localized: "آخر ظهور أمس \(String(describing: time))") }
        return String(localized: "آخر ظهور \(String(describing: Self.presenceDate.string(from: d)))")
    }

    static let presenceTime: DateFormatter = {
        let f = DateFormatter()
        f.locale = L10n.latnLocale
        f.dateFormat = "h:mm a"
        return f
    }()
    static let presenceDate: DateFormatter = {
        let f = DateFormatter()
        f.locale = L10n.latnLocale
        f.dateFormat = "d/M/yyyy"
        return f
    }()

    // MARK: synced chat controls (end-to-end encrypted «chatctl» payloads)

    func setDisappear(_ seconds: Int, chat: String) async {
        guard ChatID.isDirect(chat) else { return }
        applyDisappear(seconds, chat: chat, byMe: true, date: Date())
        try? await encryptAndSend(peer: chat, payload: ["kind": "chatctl", "disappear": seconds, "v": 1])
    }

    func setRestricted(_ on: Bool, chat: String) async {
        guard ChatID.isDirect(chat) else { return }
        applyRestricted(on, chat: chat, byMe: true, date: Date())
        try? await encryptAndSend(peer: chat, payload: ["kind": "chatctl", "restrict": on, "v": 1])
    }

    /// Restricted chats tell the other side about screenshots (iOS only reports them after the fact; it can't block them).
    func reportScreenshot(chat: String) {
        guard ChatID.isDirect(chat), chats[chat]?.restricted == true else { return }
        addNote(chat, String(localized: "التقطتَ لقطة شاشة"), date: Date())
        Task { try? await encryptAndSend(peer: chat, payload: ["kind": "chatctl", "shot": true, "v": 1]) }
    }

    func handleChatControl(_ p: [String: Any], from peer: String, date: Date) {
        if let s = p["disappear"] as? Int { applyDisappear(s, chat: peer, byMe: false, date: date) }
        if let r = p["restrict"] as? Bool { applyRestricted(r, chat: peer, byMe: false, date: date) }
        if p["shot"] as? Bool == true { addNote(peer, String(localized: "\(String(describing: displayName(peer))) التقط لقطة شاشة"), date: date) }
        persist()
    }

    private func applyDisappear(_ seconds: Int, chat: String, byMe: Bool, date: Date) {
        let s = DisappearTimer.options.contains(seconds) ? seconds : 0
        var c = chats[chat] ?? Conversation(peer: chat)
        guard (c.disappear ?? 0) != s else { return }
        c.disappear = s == 0 ? nil : s
        c.disappearSince = s == 0 ? nil : date
        chats[chat] = c
        let who = byMe ? String(localized: "أنت") : displayName(chat)
        addNote(chat, s == 0 ? String(localized: "\(String(describing: who)) أوقف الرسائل ذاتية الاختفاء") : String(localized: "\(String(describing: who)) فعّل الرسائل ذاتية الاختفاء: \(String(describing: DisappearTimer.title(s)))"), date: date)
        persist()
    }

    private func applyRestricted(_ on: Bool, chat: String, byMe: Bool, date: Date) {
        var c = chats[chat] ?? Conversation(peer: chat)
        guard (c.restricted ?? false) != on else { return }
        c.restricted = on ? true : nil
        chats[chat] = c
        let who = byMe ? String(localized: "أنت") : displayName(chat)
        addNote(chat, on ? String(localized: "\(String(describing: who)) فعّل الدردشة المقيّدة") : String(localized: "\(String(describing: who)) أوقف الدردشة المقيّدة"), date: date)
        persist()
    }

    /// A centered system capsule in the chat.
    // MARK: 2.10.20 contact QR

    /// A scanned contact code carried the fingerprint of the person's public identity key. It is checked as soon as
    /// their key is known (now, or when the first session is made): match → verified; mismatch → a warning line.
    func noteQRPin(_ user: String, fp: String) {
        var pins = UserDefaults.standard.dictionary(forKey: "qrPins") as? [String: String] ?? [:]
        pins[user] = fp
        UserDefaults.standard.set(pins, forKey: "qrPins")
        if let known = secrets?.trusted[user] { checkQRPin(user, identity: known) }
    }

    func checkQRPin(_ peer: String, identity: Data) {
        var pins = UserDefaults.standard.dictionary(forKey: "qrPins") as? [String: String] ?? [:]
        guard let fp = pins[peer] else { return }
        pins.removeValue(forKey: peer)
        UserDefaults.standard.set(pins, forKey: "qrPins")
        if ContactQR.fingerprint(identity) == fp {
            updateChat(peer) { $0.verified = true; $0.keyChanged = false }
            addNote(peer, String(localized: "تم التحقق من التشفير عبر رمز QR."), date: Date())
            DiagLog.add("qr: pin matched, verified")
        } else {
            updateChat(peer) { $0.verified = nil }
            addNote(peer, String(localized: "⚠︎ مفتاح التشفير لا يطابق رمز QR الذي مسحته. تحقّق من رمز الأمان."), date: Date())
            DiagLog.add("qr: pin mismatch")
        }
        persist()
    }

    func addNote(_ chat: String, _ text: String, date: Date) {
        var c = chats[chat] ?? Conversation(peer: chat)
        var m = ChatMessage(id: UUID().uuidString, text: text, outgoing: false, date: date, status: .read)
        m.system = true
        c.messages.append(m)
        chats[chat] = c
    }

    /// Stamps new messages of chats with a timer, then deletes everything past its time (with its media).
    /// Runs on both sides with the same timer, so both copies go.
    func purgeExpired() {
        let now = Date()
        var changed = false
        for (k, c0) in chats {
            var c = c0
            var touched = false
            if let t = c.disappear, t > 0, let since = c.disappearSince {
                for i in c.messages.indices where c.messages[i].ttl == nil && c.messages[i].date >= since {
                    c.messages[i].ttl = t
                    touched = true
                }
            }
            let expired = c.messages.filter { m in m.ttl.map { m.date.addingTimeInterval(TimeInterval($0)) <= now } ?? false }
            if !expired.isEmpty {
                for m in expired { MediaStore.delete(m.attachment?.localFile) }
                let ids = Set(expired.map(\.id))
                c.messages.removeAll { ids.contains($0.id) }
                touched = true
            }
            if touched { chats[k] = c; changed = true }
        }
        if changed { persist() }
    }

    // MARK: per-chat settings (this device only)

    func updateChat(_ chat: String, _ f: (inout Conversation) -> Void) {
        var c = chats[chat] ?? Conversation(peer: chat)
        f(&c)
        chats[chat] = c
        persist()
    }

    func toggleStar(_ cid: String, chat: String) {
        guard var c = chats[chat], let i = c.messages.firstIndex(where: { $0.id == cid }) else { return }
        c.messages[i].starred = c.messages[i].starred == true ? nil : true
        chats[chat] = c
        UISelectionFeedbackGenerator().selectionChanged()
        persist()
    }

    /// «مسح المحادثة»: messages and media go, the chat and its settings stay.
    func clearChat(_ chat: String) {
        guard var c = chats[chat] else { return }
        for m in c.messages { MediaStore.delete(m.attachment?.localFile) }
        c.messages = []
        c.unread = 0
        chats[chat] = c
        persist()
    }

    /// Haptic for an incoming message, unless the chat is muted.
    func notifyIncoming(_ chat: String) {
        guard chats[chat]?.isMuted != true else { return }
        // 2.8: a soft «pop» in the open chat (like iMessage); a haptic for messages in other chats
        if activePeer == chat {
            if settings.chatSounds { ChatSounds.shared.playReceive() }
        } else {
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        }
    }

    /// 2.8: «swoosh» + light haptic when a message leaves the composer.
    func sendFeedback() {
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        if settings.chatSounds { ChatSounds.shared.playSend() }
    }

    /// Restricted chats: no save, export, share or forward, on either side.
    func canExport(_ chat: String) -> Bool { chats[chat]?.restricted != true }

    // MARK: «حفظ في الصور»

    func autoSaveIfNeeded(cid: String, chat: String) {
        guard let c = chats[chat], c.restricted != true,
              (c.saveMedia.map { $0 == .always } ?? settings.saveToPhotos),
              let m = c.messages.first(where: { $0.id == cid }), !m.outgoing,
              let a = m.attachment, a.kind == .image || a.kind == .video, let url = localURL(a) else { return }
        let video = a.kind == .video
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { st in
            guard st == .authorized || st == .limited else { return }
            PHPhotoLibrary.shared().performChanges({
                if video { PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url) }
                else { PHAssetChangeRequest.creationRequestForAssetFromImage(atFileURL: url) }
            })
        }
    }

    // MARK: «سمة الدردشة»

    func sentRGBA(_ chat: String) -> RGBA { chats[chat]?.sentColor ?? settings.sentColor }
    func receivedRGBA(_ chat: String) -> RGBA? { chats[chat]?.receivedColor ?? settings.receivedColor }

    // MARK: locked chats

    var lockedChats: [Conversation] { sortedChats.filter { $0.locked == true } }
}
