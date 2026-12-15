import Foundation
import NaturalLanguage
import Speech
import SwiftUI
import Translation
import UIKit

// 2.10.17: «رد», «إعادة توجيه», «ترجمة», «تحويل إلى نص», «ترجمة تلقائية».
// Translation and transcription run on this phone only (Apple's on-device models); nothing is sent anywhere.

func pmToolsLog(_ s: String) { print("[PMTools] \(s)") }

struct TranslateJob: Equatable {
    var cid: String
    var chat: String
    var text: String
    var source: String          // BCP-47 language code detected on-device
    var manual: Bool            // from the menu: may show the system's language download prompt
}

extension AppModel {
    // MARK: reply / forward

    func replyRef(for m: ChatMessage, chat: String) -> ReplyRef {
        let text = m.text.isEmpty ? (m.attachment.map { ReplyRef.label($0.kind.rawValue) } ?? "") : m.text
        return ReplyRef(id: m.id, text: String(text.prefix(200)), sender: m.outgoing ? me : (m.sender ?? (ChatID.gid(chat) == nil ? chat : nil)),
                        kind: m.attachment?.kind.rawValue)
    }

    /// Sends a copy of `m` to every chat in `targets`, marked «تمت إعادة التوجيه». Media is re-encrypted with a new key per send.
    func forward(_ m: ChatMessage, to targets: [String]) async {
        pmToolsLog("forward \(m.id) → \(targets.count) chats kind=\(m.attachment?.kind.rawValue ?? "text")")
        for chat in targets where canSend(in: chat) {
            if let a = m.attachment {
                if a.kind == .location, let lat = a.lat, let lon = a.lon {
                    await sendLocation(lat: lat, lon: lon, place: a.place, to: chat)
                    if let last = chats[chat]?.messages.last { updateMessage(last.id, chat) { $0.forwarded = true } }
                    continue
                }
                guard let u = localURL(a), let data = try? Data(contentsOf: u) else { pmToolsLog("forward skip: media not downloaded"); continue }
                var meta = Attachment(kind: a.kind)
                meta.mime = a.mime; meta.name = a.name; meta.width = a.width; meta.height = a.height
                meta.duration = a.duration; meta.thumb = a.thumb; meta.waveform = a.waveform
                await sendAttachment(data, meta, caption: m.text, to: chat, forwarded: true)
            } else if !m.text.isEmpty {
                await send(m.text, to: chat, forwarded: true)
            }
        }
    }

    // MARK: translation

    /// The phone/app language the text is translated into.
    var translateTarget: Locale.Language { Locale.Language(identifier: L10n.language) }

    /// Detects off the main thread; queues a job when the language differs from the app's.
    func requestTranslation(_ m: ChatMessage, chat: String, manual: Bool) {
        let text = m.text, id = m.id, target = L10n.language
        guard !text.isEmpty, !translating.contains(id), manual || !translateSkip.contains(id) else { return }
        translating.insert(id)
        Task.detached(priority: .utility) {
            let src = Self.detect(text)
            await MainActor.run {
                guard let src, !Self.same(src, target) else {
                    self.translating.remove(id); self.translateSkip.insert(id)
                    if manual { self.showToast(String(localized: "الرسالة بلغة التطبيق نفسها.")) }
                    pmToolsLog("translate skip \(id) src=\(src ?? "nil")")
                    return
                }
                Task {
                    let st = await LanguageAvailability().status(from: Locale.Language(identifier: src), to: self.translateTarget)
                    pmToolsLog("translate \(id) \(src)→\(target) status=\(st) manual=\(manual)")
                    if st == .unsupported || (!manual && st != .installed) {
                        // auto-translate never pops the download sheet; the menu item does
                        self.translating.remove(id); self.translateSkip.insert(id)
                        if manual { self.showToast(String(localized: "الترجمة غير متاحة لهذه اللغة على الجهاز.")) }
                        return
                    }
                    pmToolsLog("translate \(id): queued (source \(src))")
                    self.translatePending.append(TranslateJob(cid: id, chat: chat, text: text, source: src, manual: manual))
                }
            }
        }
    }

    nonisolated static func detect(_ text: String) -> String? {
        // emoji / digits / symbols only → nothing to translate
        guard text.unicodeScalars.contains(where: { CharacterSet.letters.contains($0) && !$0.properties.isEmojiPresentation }) else { return nil }
        let r = NLLanguageRecognizer(); r.processString(text)
        guard let (lang, p) = r.languageHypotheses(withMaximum: 1).first, p > 0.5 else { return nil }
        return lang.rawValue
    }

    /// 2.10.19: the menu hides «ترجمة» for a message already in the app language (checked once, cheap).
    func canTranslate(_ m: ChatMessage) -> Bool {
        guard !m.text.isEmpty, !translateSkip.contains(m.id) else { return false }
        guard let src = Self.detect(m.text) else { return false }
        return !Self.same(src, L10n.language)
    }

    func showToast(_ s: String) {
        pmToolsLog("toast: \(s)")
        toast = s
        Task { try? await Task.sleep(for: .seconds(2.2)); if toast == s { toast = nil } }
    }

    nonisolated static func same(_ a: String, _ b: String) -> Bool {
        a.split(separator: "-").first?.lowercased() == b.split(separator: "-").first?.lowercased()
    }

    func applyTranslations(_ results: [(String, String)], chat: String) {
        for (id, t) in results {
            updateMessage(id, chat) { $0.translation = t; $0.showOriginal = nil }
            translating.remove(id)
        }
        persist()
    }

    func toggleOriginal(_ id: String, chat: String) {
        updateMessage(id, chat) { $0.showOriginal = $0.showOriginal == true ? nil : true }
        persist()
    }

    /// «ترجمة تلقائية»: incoming text in the visible history (latest 150) not yet translated.
    func autoTranslateScan(_ chat: String) {
        guard chats[chat]?.autoTranslate == true, let msgs = chats[chat]?.messages else { return }
        for m in msgs.suffix(150) where !m.outgoing && m.translation == nil && m.deleted != true && m.system != true
            && !m.text.isEmpty && m.game == nil && !translateSkip.contains(m.id) && !translating.contains(m.id) {
            requestTranslation(m, chat: chat, manual: false)
        }
    }

    func setAutoTranslate(_ on: Bool, chat: String) {
        chats[chat, default: Conversation(peer: chat)].autoTranslate = on ? true : nil
        persist()
        pmToolsLog("autoTranslate \(chat) = \(on)")
        if on { autoTranslateScan(chat) }
    }

    // MARK: transcription

    func transcribe(_ m: ChatMessage, chat: String) {
        guard let u = localURL(m.attachment), !transcribing.contains(m.id) else {
            if localURL(m.attachment) == nil { showToast(String(localized: "نزّل الرسالة الصوتية أولًا.")) }
            return
        }
        transcribing.insert(m.id)
        let id = m.id
        Task {
            defer { transcribing.remove(id) }
            let auth = await withCheckedContinuation { c in SFSpeechRecognizer.requestAuthorization { c.resume(returning: $0) } }
            guard auth == .authorized else { showToast(String(localized: "اسمح بالتعرّف على الكلام من الإعدادات.")); pmToolsLog("transcribe denied \(auth.rawValue)"); return }
            // app language first, then Arabic / English
            var locales = [L10n.language.hasPrefix("ar") ? "ar-SA" : L10n.language]
            for l in ["ar-SA", "en-US"] where !locales.contains(l) { locales.append(l) }
            for l in locales {
                guard let r = SFSpeechRecognizer(locale: Locale(identifier: l)), r.supportsOnDeviceRecognition else {
                    pmToolsLog("transcribe \(l): no on-device model"); continue
                }
                let req = SFSpeechURLRecognitionRequest(url: u)
                req.requiresOnDeviceRecognition = true
                req.addsPunctuation = true
                req.shouldReportPartialResults = false
                let text: String? = await withCheckedContinuation { c in
                    var done = false
                    r.recognitionTask(with: req) { res, err in
                        if done { return }
                        if let err { done = true; pmToolsLog("transcribe \(l) error \(err.localizedDescription)"); c.resume(returning: nil); return }
                        if let res, res.isFinal { done = true; c.resume(returning: res.bestTranscription.formattedString) }
                    }
                }
                pmToolsLog("transcribe \(id) \(l) → \(text?.count ?? -1) chars")
                if let text, !text.isEmpty {
                    updateMessage(id, chat) { $0.transcript = text }
                    persist()
                    return
                }
            }
            showToast(String(localized: "تعذّر تحويل الرسالة إلى نص على الجهاز."))
        }
    }
}

extension ReplyRef {
    static func label(_ kind: String) -> String {
        switch kind {
        case "image": return String(localized: "📷 صورة")
        case "video": return String(localized: "🎥 فيديو")
        case "voice": return String(localized: "🎤 رسالة صوتية")
        case "location": return String(localized: "📍 الموقع")
        case "sticker": return String(localized: "ملصق")
        case "gif": return "GIF"
        default: return String(localized: "📄 ملف")
        }
    }
}

/// Runs queued translations with one TranslationSession per source language. Lives invisibly in the chat screen;
/// the system shows its own download sheet when a menu translation needs a language that is not installed.
struct TranslationRunner: View {
    @Environment(AppModel.self) private var model
    let chat: String
    @State private var config: TranslationSession.Configuration?
    @State private var source: String?

    var body: some View {
        Color.clear.frame(width: 0, height: 0)
            .translationTask(config) { session in
                guard let source else { return }
                let jobs = model.translatePending.filter { $0.source == source }
                guard !jobs.isEmpty else { return }
                do {
                    if jobs.contains(where: \.manual) { try await session.prepareTranslation() }
                    let reqs = jobs.map { TranslationSession.Request(sourceText: $0.text, clientIdentifier: $0.cid) }
                    let res = try await session.translations(from: reqs)
                    var out: [String: [(String, String)]] = [:]
                    for r in res { if let id = r.clientIdentifier, let j = jobs.first(where: { $0.cid == id }) { out[j.chat, default: []].append((id, r.targetText)) } }
                    for (c, list) in out { model.applyTranslations(list, chat: c) }
                    pmToolsLog("translated \(res.count) from \(source)")
                } catch {
                    pmToolsLog("translate failed \(source): \(error.localizedDescription)")
                    for j in jobs { model.translating.remove(j.cid); model.translateSkip.insert(j.cid) }
                    if jobs.contains(where: \.manual) { model.showToast(String(localized: "تعذّرت الترجمة على الجهاز.")) }
                }
                let ids = Set(jobs.map(\.cid))
                model.translatePending.removeAll { ids.contains($0.cid) }
                self.source = nil
                next()
            }
            .onChange(of: model.translatePending) { next() }
            .onAppear { model.autoTranslateScan(chat) }
            .onChange(of: model.chats[chat]?.messages.count) { model.autoTranslateScan(chat) }
    }

    func next() {
        guard source == nil, let j = model.translatePending.first else { return }
        pmToolsLog("runner: session for \(j.source) (\(model.translatePending.count) pending)")
        source = j.source
        let c = TranslationSession.Configuration(source: Locale.Language(identifier: j.source), target: model.translateTarget)
        if config?.source == c.source && config?.target == c.target { config?.invalidate() } else { config = c }
    }
}

/// «تمت الترجمة · إظهار الأصل» / «النص الأصلي · إظهار الترجمة» inside the bubble (2.10.19: the action in blue).
struct TranslatedTag: View {
    let original: Bool
    let color: Color
    var outgoing = false
    let toggle: () -> Void
    var body: some View {
        HStack(spacing: 6) {
            Label(original ? String(localized: "النص الأصلي") : String(localized: "تمت الترجمة"), systemImage: "translate")
                .foregroundStyle(color.opacity(0.6))
            Button(action: toggle) {
                Text(original ? String(localized: "إظهار الترجمة") : String(localized: "إظهار الأصل"))
                    .fontWeight(.semibold)
                    .foregroundStyle(outgoing ? Color.white.opacity(0.95) : Color(red: 0.04, green: 0.52, blue: 1))
            }.buttonStyle(.plain)
        }
        .font(Theme.plex("Regular", 11))
    }
}

/// Quoted message at the top of a reply bubble.
struct ReplyQuote: View {
    @Environment(AppModel.self) private var model
    let ref: ReplyRef
    let color: Color
    var nameColor: Color {
        guard let s = ref.sender, s != model.me else { return Theme.accent }
        return Theme.avatarGradients[abs(s.unicodeScalars.reduce(0) { $0 &+ Int($1.value) }) % Theme.avatarGradients.count][1]
    }
    var body: some View {
        HStack(spacing: 8) {
            RoundedRectangle(cornerRadius: 2).fill(nameColor).frame(width: 3)
            VStack(alignment: .leading, spacing: 1) {
                // 2.10.18: the member's own name color (same as the sender row in groups); «أنت» for own messages
                Text(ref.sender == model.me ? String(localized: "أنت") : ref.sender.map { model.displayName($0) } ?? "")
                    .font(Theme.plex("SemiBold", 12)).foregroundStyle(nameColor)
                Text(ref.text).font(Theme.plex("Regular", 12)).foregroundStyle(color.opacity(0.75)).lineLimit(2)
            }
            Spacer(minLength: 0)
        }
        .padding(8)
        .frame(maxWidth: 260, alignment: .leading)
        .background(color.opacity(0.08), in: .rect(cornerRadius: 10))
    }
}

/// Bar above the composer while replying.
struct ReplyBar: View {
    @Environment(AppModel.self) private var model
    let ref: ReplyRef
    let cancel: () -> Void
    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "arrowshape.turn.up.left").foregroundStyle(Theme.accent)
            VStack(alignment: .leading, spacing: 1) {
                Text(ref.sender == model.me ? String(localized: "الرد على نفسك") : String(localized: "الرد على ") + (ref.sender.map { model.displayName($0) } ?? ""))
                    .font(Theme.plex("SemiBold", 13))
                Text(ref.text).font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer()
            Button(action: cancel) { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                .accessibilityLabel("إلغاء الرد")
        }
        .padding(.horizontal, 14).padding(.vertical, 8)
        .glassEffect(.regular, in: .rect(cornerRadius: 18))
        .padding(.horizontal, 12)
    }
}

/// «إعادة توجيه»: pick one or more chats.
struct ForwardSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let message: ChatMessage
    @State private var picked: Set<String> = []
    @State private var query = ""

    var body: some View {
        NavigationStack {
            List(model.sortedChats.filter { model.canSend(in: $0.peer) && (query.isEmpty || model.chatTitle($0.peer).localizedCaseInsensitiveContains(query)) }) { c in
                Button {
                    if picked.contains(c.peer) { picked.remove(c.peer) } else { picked.insert(c.peer) }
                } label: {
                    HStack {
                        Text(model.chatTitle(c.peer)).foregroundStyle(.primary)
                        Spacer()
                        Image(systemName: picked.contains(c.peer) ? "checkmark.circle.fill" : "circle")
                            .foregroundStyle(picked.contains(c.peer) ? Theme.accent : .secondary)
                    }
                }
            }
            .searchable(text: $query)
            .navigationTitle("إعادة توجيه")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("إرسال") {
                        let m = message, t = Array(picked)
                        Task { await model.forward(m, to: t) }
                        dismiss()
                    }.disabled(picked.isEmpty)
                }
            }
        }
        .environment(\.layoutDirection, L10n.direction)
    }
}

/// Voice note transcript under the waveform; tap to collapse / expand.
struct TranscriptView: View {
    let text: String
    let color: Color
    @State private var open = true
    var body: some View {
        Button { withAnimation(.smooth(duration: 0.2)) { open.toggle() } } label: {
            VStack(alignment: .leading, spacing: 2) {
                Label(open ? String(localized: "إخفاء النص") : String(localized: "عرض النص"), systemImage: open ? "chevron.up" : "text.quote")
                    .font(Theme.plex("Regular", 11)).foregroundStyle(color.opacity(0.6))
                if open { Text(text).font(Theme.plex("Regular", 13)).foregroundStyle(color.opacity(0.9)).multilineTextAlignment(.leading) }
            }
            .frame(width: 210, alignment: .leading)
            .padding(.horizontal, 10).padding(.bottom, 6)
        }.buttonStyle(.plain)
    }
}

struct MemberRef: Identifiable { let id: String }

/// 2.10.18: groups: the sender's avatar (28 pt) beside incoming bubbles, on the screen's right (the bubbles' outer side),
/// only on the last bubble of a run; the other rows keep an equal blank so the bubbles line up. 1:1 and own rows pass through.
struct GroupAvatarLane<Content: View>: View {
    let member: String?
    let show: Bool
    let dir: LayoutDirection
    let onTap: (String) -> Void
    @ViewBuilder let content: () -> Content
    var body: some View {
        if let member {
            HStack(alignment: .bottom, spacing: 4) {
                content().environment(\.layoutDirection, dir).frame(maxWidth: .infinity)
                Group {
                    if show { PeerAvatar(peer: member, size: 28).onTapGesture { onTap(member) } }
                    else { Color.clear }
                }
                .frame(width: 28, height: 28).padding(.trailing, 6).padding(.bottom, 2)
            }
            .environment(\.layoutDirection, .leftToRight)
        } else {
            content()
        }
    }
}

/// 2.10.19: short glass notice at the top of the chat (same-language, failures).
struct ToastHUD: View {
    let text: String
    var body: some View {
        Text(text).font(Theme.plex("Medium", 14)).padding(.horizontal, 16).padding(.vertical, 10)
            .glassEffect(.regular, in: .capsule).padding(.top, 8)
            .transition(.move(edge: .top).combined(with: .opacity))
    }
}

/// 2.10.19: the focused text field/view behind the composer (SwiftUI TextField → UITextField / UITextView).
enum ComposerField {
    @MainActor static func clear() {
        guard let r = firstResponder() else { return }
        if let tv = r as? UITextView {
            if tv.markedTextRange != nil { tv.unmarkText(); pmToolsLog("dictation: unmarked text view") }
            tv.text = ""
        } else if let tf = r as? UITextField {
            if tf.markedTextRange != nil { tf.unmarkText(); pmToolsLog("dictation: unmarked text field") }
            tf.text = ""
        }
    }
    @MainActor private static func firstResponder() -> UIView? {
        let windows = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows)
        for w in windows where w.isKeyWindow { if let v = find(w) { return v } }
        return nil
    }
    @MainActor private static func find(_ v: UIView) -> UIView? {
        if v.isFirstResponder { return v }
        for s in v.subviews { if let f = find(s) { return f } }
        return nil
    }
}
