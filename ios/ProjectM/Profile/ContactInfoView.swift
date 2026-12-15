// Copyright © 2026 za7ef
// 2.8: WhatsApp-style contact info page (tap the chat header).
import SwiftUI
import UIKit

struct ContactInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let peer: String
    var onSearch: () -> Void = {}
    @State private var scrolled = false
    @State private var showPhoto = false
    @State private var copied = false
    @State private var confirmClear = false
    @State private var confirmBlock = false
    @State private var confirmRemove = false
    @State private var lockError: String?

    var conv: Conversation { model.chats[peer] ?? Conversation(peer: peer) }
    var mediaCount: Int { conv.messages.filter { $0.deleted != true && ($0.attachment != nil || LinkScan.links(in: $0.text).count > 0) }.count }
    var starCount: Int { conv.messages.filter { $0.starred == true }.count }

    var body: some View {
        NavigationStack {
            List {
                Section { header }.listRowBackground(Color.clear).listRowInsets(EdgeInsets())
                Section {
                    NavigationLink { MediaLinksDocsView(peer: peer) } label: {
                        row(String(localized: "وسائط وروابط ومستندات"), "photo", value: mediaCount == 0 ? String(localized: "لا شيء") : "\(mediaCount)")
                    }
                    NavigationLink { StarredMessagesView(peer: peer) } label: {
                        row(String(localized: "مميزة بنجمة"), "star", value: starCount == 0 ? String(localized: "لا يوجد") : "\(starCount)")
                    }
                }
                Section {
                    NavigationLink { MuteSettingsView(peer: peer) } label: {
                        row(String(localized: "الإشعارات"), "bell", value: conv.isMuted ? String(localized: "مكتومة") : "")
                    }
                    NavigationLink { ChatThemeView(peer: peer) } label: { row(String(localized: "سمة الدردشة"), "paintpalette", value: "") }
                    NavigationLink { SaveMediaView(peer: peer) } label: {
                        row(String(localized: "حفظ في الصور"), "square.and.arrow.down", value: conv.saveMedia?.title ?? String(localized: "الافتراضي"))
                    }
                }
                privacySection
                dangerSection
            }
            .listStyle(.insetGrouped)
            .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top > 300 } action: { _, v in
                withAnimation(.smooth(duration: 0.2)) { scrolled = v }
            }
            .navigationTitle(scrolled ? model.displayName(peer) : String(localized: "معلومات جهة الاتصال"))
            .navigationBarTitleDisplayMode(.inline)
            .scrollEdgeEffectStyle(.soft, for: .all)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Image(systemName: "chevron.forward") }.accessibilityLabel("رجوع")
                }
            }
            .fullScreenCover(isPresented: $showPhoto) { PhotoFullScreen(peer: peer) }
            .confirmationDialog("مسح كل رسائل هذه المحادثة من هذا الجهاز؟", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("مسح المحادثة", role: .destructive) { model.clearChat(peer) }
            }
            .confirmationDialog("حظر @\(peer)؟", isPresented: $confirmBlock, titleVisibility: .visible) {
                Button("حظر", role: .destructive) { Task { await model.contact(.block, peer); dismiss() } }
            } message: { Text("لن يُبلَّغ بالحظر، ولن تصلك رسائله أو طلباته.") }
            .confirmationDialog("حذف @\(peer) من جهات الاتصال؟", isPresented: $confirmRemove, titleVisibility: .visible) {
                Button("حذف جهة الاتصال", role: .destructive) { Task { await model.contact(.remove, peer); dismiss() } }
            } message: { Text("لن تتمكنا من المراسلة أو الاتصال حتى تُرسل طلب إضافة جديدًا.") }
            .task { await model.fetchProfile(peer) }
        }
    }

    // MARK: header

    var header: some View {
        VStack(spacing: 10) {
            if let st = model.status(peer) {
                StatusSpeechBubble(text: st)
            }
            PeerAvatar(peer: peer, size: 150)
                .onTapGesture { if model.photo(peer) != nil { showPhoto = true } }
                .accessibilityLabel("الصورة الشخصية")
            Text(model.displayName(peer)).font(Theme.plex("Bold", 28)).multilineTextAlignment(.center)
            Button {
                UIPasteboard.general.string = "@" + peer
                withAnimation { copied = true }
                Task { try? await Task.sleep(for: .seconds(1.5)); withAnimation { copied = false } }
            } label: {
                Text(copied ? String(localized: "تم النسخ") : "@" + peer).font(Theme.plex("Medium", 17)).foregroundStyle(.secondary)
                    .environment(\.layoutDirection, .leftToRight)
            }
            .buttonStyle(.plain)
            .accessibilityHint(String(localized: "اضغط للنسخ"))
            actionButtons.padding(.top, 10)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 20).padding(.bottom, 6)
    }

    var actionButtons: some View {
        let canCall = model.isContact(peer) && model.call == nil && model.connected
        return GlassEffectContainer {
            HStack(spacing: 0) {
                circleButton(String(localized: "مكالمة صوتية"), "phone", enabled: canCall) { dismiss(); model.startCall(to: peer) }
                circleButton(String(localized: "مكالمة فيديو"), "video", enabled: canCall) { dismiss(); model.startCall(to: peer, video: true) }
                circleButton(String(localized: "بحث"), "magnifyingglass", enabled: true) { onSearch() }
            }
        }
    }

    func circleButton(_ title: String, _ icon: String, enabled: Bool, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack(spacing: 8) {
                Image(systemName: icon).font(.system(size: 22, weight: .regular))
                    .frame(width: 66, height: 52)
                    .glassEffect(.regular.interactive(), in: .capsule)
                Text(title).font(Theme.plex("Regular", 14)).foregroundStyle(.primary)
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.4)
    }

    func row(_ title: String, _ icon: String, value: String) -> some View {
        HStack {
            Label { Text(title).font(Theme.plex("Regular", 17)) } icon: { Image(systemName: icon) }
            Spacer()
            if !value.isEmpty { Text(value).font(Theme.plex("Regular", 16)).foregroundStyle(.secondary) }
        }
    }

    // MARK: privacy

    @ViewBuilder var privacySection: some View {
        Section {
            NavigationLink { DisappearingView(peer: peer) } label: {
                row(String(localized: "الرسائل ذاتية الاختفاء"), "timer", value: DisappearTimer.title(conv.disappear))
            }
            Toggle(isOn: Binding(get: { conv.locked == true }, set: { v in toggleLock(v) })) {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("قفل الدردشة").font(Theme.plex("Regular", 17))
                        Text(lockError ?? String(localized: "اقفل هذه الدردشة وأخفِها على هذا الجهاز.")).font(Theme.plex("Regular", 12))
                            .foregroundStyle(lockError == nil ? Color.secondary : Color.red)
                    }
                } icon: { Image(systemName: "lock.rectangle.stack") }
            }
            // 2.10.17 «ترجمة تلقائية»: this phone only, into this phone's language; nothing is sent to the other side
            Toggle(isOn: Binding(get: { conv.autoTranslate == true }, set: { model.setAutoTranslate($0, chat: peer) })) {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("ترجمة تلقائية").font(Theme.plex("Regular", 17))
                        Text("تُترجم الرسائل الواردة بلغة أخرى إلى لغة التطبيق على جهازك فقط.").font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                    }
                } icon: { Image(systemName: "translate") }
            }
            NavigationLink { RestrictedChatView(peer: peer) } label: {
                row(String(localized: "دردشة مقيّدة"), "checkerboard.shield", value: conv.restricted == true ? String(localized: "مفعّلة") : String(localized: "متوقفة"))
            }
            NavigationLink { EncryptionView(peer: peer) } label: {
                Label {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("التشفير").font(Theme.plex("Regular", 17))
                        Text(conv.verified == true && !conv.keyChanged ? String(localized: "تم التحقق من رقم الأمان.") : String(localized: "الرسائل والمكالمات مشفّرة تمامًا بين الطرفين. اضغط للتحقق."))
                            .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                    }
                } icon: { Image(systemName: conv.verified == true && !conv.keyChanged ? "checkmark.seal" : "lock") }
            }
        }
    }

    /// Face ID first, both ways, so someone holding an unlocked phone can't flip it.
    func toggleLock(_ on: Bool) {
        lockError = nil
        Task {
            if await AppLock.authenticate(reason: on ? String(localized: "قفل الدردشة") : String(localized: "إلغاء قفل الدردشة")) {
                model.updateChat(peer) { $0.locked = on ? true : nil }
                if on { dismiss() }
            } else {
                lockError = String(localized: "لم يتم التحقق.")
            }
        }
    }

    @ViewBuilder var dangerSection: some View {
        Section {
            Button(role: .destructive) { confirmClear = true } label: { Label("مسح المحادثة", systemImage: "trash") }
            if model.isContact(peer) {
                Button(role: .destructive) { confirmBlock = true } label: { Label("حظر \(model.displayName(peer))", systemImage: "hand.raised") }
                Button(role: .destructive) { confirmRemove = true } label: { Label("حذف جهة الاتصال", systemImage: "person.badge.minus") }
            }
            // 2.9: report an abusive account to the developer (sealed, the server cannot read it)
            NavigationLink { ReportFormView(kind: "user", target: peer) } label: {
                Label("الإبلاغ عن @\(peer)", systemImage: "exclamationmark.bubble")
            }
        }
        .foregroundStyle(.red)
    }
}

/// The contact's status as a speech bubble pointing down at the avatar.
struct StatusSpeechBubble: View {
    let text: String
    var body: some View {
        Text(text)
            .font(Theme.plex("Regular", 15)).multilineTextAlignment(.center).lineLimit(3)
            .padding(.horizontal, 16).padding(.vertical, 10)
            .glassEffect(.regular, in: .rect(cornerRadius: 22))
            .overlay(alignment: .bottom) {
                Circle().fill(.ultraThinMaterial).frame(width: 12, height: 12).offset(y: 10)
            }
            .padding(.horizontal, 30)
            .padding(.bottom, 6)
    }
}

/// Profile photo full screen.
struct PhotoFullScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let peer: String
    var body: some View {
        NavigationStack {
            ZStack {
                Color.black.ignoresSafeArea()
                if let img = model.photo(peer) { Image(uiImage: img).resizable().scaledToFit() }
            }
            .navigationTitle(model.displayName(peer))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("إغلاق", systemImage: "xmark") { dismiss() } } }
            .environment(\.colorScheme, .dark)
        }
    }
}

/// Finds http(s) links in text.
enum LinkScan {
    static let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue)
    static func links(in text: String) -> [URL] {
        guard !text.isEmpty, text.contains("."), let d = detector else { return [] }
        return d.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap(\.url)
            .filter { $0.scheme == "http" || $0.scheme == "https" }
    }
}

// MARK: وسائط وروابط ومستندات

struct MediaLinksDocsView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    enum Tab: String, CaseIterable { case media = "وسائط", links = "روابط", docs = "مستندات", audio = "صوتيات" }
    @State private var tab: Tab = .media
    @State private var viewer: ChatMessage?

    var messages: [ChatMessage] { (model.chats[peer]?.messages ?? []).filter { $0.deleted != true }.reversed() }

    var body: some View {
        VStack(spacing: 0) {
            Picker("", selection: $tab) { ForEach(Tab.allCases, id: \.self) { Text($0.rawValue).tag($0) } }
                .pickerStyle(.segmented).padding()
            content
        }
        .navigationTitle("وسائط وروابط ومستندات")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
    }

    @ViewBuilder var content: some View {
        switch tab {
        case .media:
            let kinds: [AttachmentKind] = [.image, .video, .gif, .sticker]
            let items = messages.filter { m in m.attachment.map { kinds.contains($0.kind) } ?? false }
            if items.isEmpty { empty(String(localized: "لا توجد وسائط")) } else {
                ScrollView {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 2), count: 3), spacing: 2) {
                        ForEach(items) { m in
                            AttachmentContent(message: m, peer: peer, gridThumb: true)
                        }
                    }
                }
            }
        case .links:
            let items = messages.flatMap { m in LinkScan.links(in: m.text).map { (m.id + $0.absoluteString, $0) } }
            if items.isEmpty { empty(String(localized: "لا توجد روابط")) } else {
                List(items, id: \.0) { item in
                    Link(destination: item.1) {
                        Label(item.1.host() ?? item.1.absoluteString, systemImage: "link")
                    }
                }
            }
        case .docs:
            let items = messages.filter { $0.attachment?.kind == .file }
            if items.isEmpty { empty(String(localized: "لا توجد مستندات")) } else {
                List(items) { m in AttachmentContent(message: m, peer: peer) }
            }
        case .audio:
            let items = messages.filter { $0.attachment?.kind == .voice }
            if items.isEmpty { empty(String(localized: "لا توجد صوتيات")) } else {
                List(items) { m in
                    VStack(alignment: .leading, spacing: 4) {
                        Text((m.outgoing ? String(localized: "أنت") : model.displayName(peer)) + " · " + m.date.formatted(date: .abbreviated, time: .shortened))
                            .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                        VoiceNoteView(message: m, peer: peer)
                    }
                }
            }
        }
    }

    func empty(_ t: String) -> some View {
        ContentUnavailableView(t, systemImage: "tray").frame(maxHeight: .infinity)
    }
}

// MARK: مميزة بنجمة

struct StarredMessagesView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    var items: [ChatMessage] { (model.chats[peer]?.messages ?? []).filter { $0.starred == true }.reversed() }
    var body: some View {
        List {
            ForEach(items) { m in
                VStack(alignment: .leading, spacing: 4) {
                    Text((m.outgoing ? String(localized: "أنت") : model.displayName(peer)) + " · " + m.date.formatted(date: .abbreviated, time: .shortened))
                        .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                    if m.attachment != nil { AttachmentContent(message: m, peer: peer) }
                    else { Text(m.text).font(Theme.plex("Regular", 16)) }
                }
                .swipeActions {
                    Button("إلغاء التمييز", systemImage: "star.slash") { model.toggleStar(m.id, chat: peer) }.tint(.orange)
                }
            }
        }
        .overlay { if items.isEmpty { ContentUnavailableView("لا توجد رسائل مميزة بنجمة", systemImage: "star", description: Text("اضغط مطولًا على أي رسالة واختر «تمييز بنجمة».")) } }
        .navigationTitle("مميزة بنجمة")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
    }
}

// MARK: الإشعارات

struct MuteSettingsView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    @State private var custom = Date().addingTimeInterval(3600)
    @State private var showCustom = false
    var conv: Conversation { model.chats[peer] ?? Conversation(peer: peer) }

    var body: some View {
        List {
            Section {
                if conv.isMuted {
                    LabeledContent("مكتومة حتى", value: conv.mutedUntil == .distantFuture ? String(localized: "دائمًا") : (conv.mutedUntil ?? Date()).formatted(date: .abbreviated, time: .shortened))
                    Button("إلغاء الكتم") { set(nil) }
                } else {
                    Button("كتم 8 ساعات") { set(Date().addingTimeInterval(8 * 3600)) }
                    Button("كتم أسبوع") { set(Date().addingTimeInterval(7 * 86400)) }
                    Button("كتم دائمًا") { set(.distantFuture) }
                    Button("مدة مخصّصة…") { showCustom.toggle() }
                    if showCustom {
                        DatePicker(String(localized: "حتى"), selection: $custom, in: Date()..., displayedComponents: [.date, .hourAndMinute])
                        Button("كتم") { set(custom) }
                    }
                }
            } footer: {
                Text("الكتم يوقف الاهتزاز والتنبيه داخل التطبيق لرسائل هذه المحادثة. لا يستخدم التطبيق إشعارات Push حاليًا، وعند إضافتها سيُطبّق هذا الإعداد عليها تلقائيًا.")
            }
        }
        .navigationTitle("الإشعارات")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
    }

    func set(_ d: Date?) { model.updateChat(peer) { $0.mutedUntil = d }; showCustom = false }
}

// MARK: سمة الدردشة

struct ChatThemeView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    @State private var showWallpaper = false
    var conv: Conversation { model.chats[peer] ?? Conversation(peer: peer) }

    var body: some View {
        List {
            Section { BubblePreviewFor(peer: peer).listRowBackground(Color.clear) }
            Section("الخلفية") {
                Button { showWallpaper = true } label: { Label("خلفية المحادثة", systemImage: "photo.on.rectangle.angled") }
            }
            Section("لون رسائلك") { swatches(conv.sentColor) { c in model.updateChat(peer) { $0.sentColor = c } } }
            Section("لون رسائل الطرف الآخر") { swatches(conv.receivedColor, gray: true) { c in model.updateChat(peer) { $0.receivedColor = c } } }
            Section {
                Button("استخدام ألوان التطبيق") { model.updateChat(peer) { $0.sentColor = nil; $0.receivedColor = nil } }
            } footer: { Text("تُطبّق هذه السمة على هذه المحادثة في جهازك فقط.") }
        }
        .navigationTitle("سمة الدردشة")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
        .sheet(isPresented: $showWallpaper) { WallpaperPicker(chat: peer) }
    }

    func swatches(_ current: RGBA?, gray: Bool = false, _ pick: @escaping (RGBA?) -> Void) -> some View {
        let options: [RGBA] = (gray ? [RGBA.lightGray, RGBA.darkGray] : []) + AppSettings.presets.map(\.1)
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 12) {
                ForEach(options, id: \.self) { c in
                    Circle().fill(c.color).frame(width: 36, height: 36)
                        .overlay { if current == c { Image(systemName: "checkmark").font(.system(size: 14, weight: .bold)).foregroundStyle(c.textColor) } }
                        .onTapGesture { pick(c) }
                }
            }
            .padding(.vertical, 4)
        }
    }
}

struct BubblePreviewFor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var scheme
    let peer: String
    var body: some View {
        VStack(spacing: 6) {
            HStack {
                Text("السلام عليكم 👋").padding(.horizontal, 14).padding(.vertical, 9)
                    .foregroundStyle(model.receivedRGBA(peer)?.textColor ?? .primary)
                    .background(Capsule().fill(model.receivedRGBA(peer)?.color ?? model.settings.receivedFill(scheme)))
                Spacer()
            }
            HStack {
                Spacer()
                Text("وعليكم السلام").padding(.horizontal, 14).padding(.vertical, 9)
                    .foregroundStyle(model.sentRGBA(peer).textColor)
                    .background(Capsule().fill(model.sentRGBA(peer).color.gradient))
            }
        }
        .font(Theme.plex("Regular", 16))
        .padding(12)
        .background { ChatWallpaper(chat: peer).clipShape(.rect(cornerRadius: 18)) }
    }
}

// MARK: حفظ في الصور

struct SaveMediaView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    var body: some View {
        let cur = model.chats[peer]?.saveMedia
        List {
            Section {
                choice(String(localized: "الافتراضي (\(String(describing: model.settings.saveToPhotos ? String(localized: "تشغيل") : String(localized: "إيقاف"))))"), cur == nil) { model.updateChat(peer) { $0.saveMedia = nil } }
                choice(String(localized: "دائمًا"), cur == .always) { model.updateChat(peer) { $0.saveMedia = .always } }
                choice(String(localized: "أبدًا"), cur == .never) { model.updateChat(peer) { $0.saveMedia = .never } }
            } footer: { Text("يحفظ الصور والفيديو الواردة في تطبيق الصور تلقائيًا بعد تنزيلها. لا يعمل في الدردشات المقيّدة.") }
        }
        .navigationTitle("حفظ في الصور")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
    }

    func choice(_ t: String, _ on: Bool, _ a: @escaping () -> Void) -> some View {
        Button(action: a) {
            HStack { Text(t).foregroundStyle(.primary); Spacer(); if on { Image(systemName: "checkmark").foregroundStyle(Theme.accent) } }
        }
    }
}

// MARK: الرسائل ذاتية الاختفاء

struct DisappearingView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    var body: some View {
        let cur = model.chats[peer]?.disappear ?? 0
        List {
            Section {
                ForEach(DisappearTimer.options, id: \.self) { s in
                    Button {
                        Task { await model.setDisappear(s, chat: peer) }
                    } label: {
                        HStack { Text(DisappearTimer.title(s)).foregroundStyle(.primary); Spacer(); if cur == s { Image(systemName: "checkmark").foregroundStyle(Theme.accent) } }
                    }
                    .disabled(!model.isContact(peer) || !model.connected)
                }
            } header: { Text("مؤقّت الرسائل") } footer: {
                Text("عند التفعيل تختفي الرسائل الجديدة ووسائطها من الجهازين بعد المدة المختارة. يتغيّر الإعداد لدى الطرفين، ويظهر تنبيه في المحادثة. يستطيع الطرف الآخر تصوير الشاشة أو نسخ الرسالة قبل اختفائها.")
            }
        }
        .navigationTitle("الرسائل ذاتية الاختفاء")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
    }
}

// MARK: دردشة مقيّدة

struct RestrictedChatView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    var body: some View {
        List {
            Section {
                Toggle("دردشة مقيّدة", isOn: Binding(get: { model.chats[peer]?.restricted == true },
                                                     set: { v in Task { await model.setRestricted(v, chat: peer) } }))
                    .disabled(!model.isContact(peer) || !model.connected)
            } footer: {
                Text("عند التفعيل يُمنع الطرفان داخل التطبيق من حفظ الوسائط في الصور ومن مشاركتها أو تصديرها، ويتوقف الحفظ التلقائي، ويُبلَّغ الطرف الآخر إذا التقط أحدكما لقطة شاشة. هذا ليس حماية مطلقة: يمكن دائمًا تصوير الشاشة بجهاز آخر أو نسخ النص.")
            }
        }
        .navigationTitle("دردشة مقيّدة")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
    }
}

// MARK: التشفير

struct EncryptionView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    @State private var scanning = false
    @State private var result: String?
    @State private var confirmReset = false   // 2.8.4

    var conv: Conversation { model.chats[peer] ?? Conversation(peer: peer) }

    var body: some View {
        List {
            if let n = model.safetyNumber(for: peer) {
                Section {
                    VStack(spacing: 16) {
                        if let qr = SafetyQR.image(SafetyQR.payload(number: n)) {
                            Image(uiImage: qr).interpolation(.none).resizable().scaledToFit()
                                .frame(width: 200, height: 200).padding(12)
                                .background(Color.white, in: .rect(cornerRadius: 16))
                        }
                        Text(SafetyQR.grouped(n)).font(.system(.body, design: .monospaced)).multilineTextAlignment(.center)
                            .environment(\.layoutDirection, .leftToRight)
                    }
                    .frame(maxWidth: .infinity).padding(.vertical, 8)
                } footer: {
                    Text("قارن هذا الرقم مع \(model.displayName(peer)) وجهًا لوجه، أو امسح رمز QR من جهازه. إذا تطابق فلا يوجد طرف وسيط في المحادثة.")
                }
                Section {
                    Button { scanning = true } label: { Label("مسح رمز QR", systemImage: "qrcode.viewfinder") }
                    Toggle("تم التحقق", isOn: Binding(get: { conv.verified == true && !conv.keyChanged },
                                                     set: { v in model.updateChat(peer) { $0.verified = v ? true : nil } }))
                    if let result { Text(result).foregroundStyle(result.hasPrefix("✓") ? Color.green : Color.red) }
                }
            } else {
                Section { Text("يظهر رقم الأمان بعد أول رسالة متبادلة.").foregroundStyle(.secondary) }
            }
            // 2.8.4: fixes a stuck session (e.g. different safety numbers on the two phones)
            Section {
                Button { confirmReset = true } label: { Label("إعادة ضبط التشفير", systemImage: "arrow.triangle.2.circlepath") }
            } footer: {
                Text("يبدأ جلسة تشفير جديدة مع \(model.displayName(peer)) بمفتاحه الحالي من الخادم. استخدمه إذا تعذّر فك الرسائل أو اختلف رقم الأمان بين الجهازين.")
            }
            .confirmationDialog("إعادة ضبط التشفير؟", isPresented: $confirmReset, titleVisibility: .visible) {
                Button("إعادة الضبط") { Task { await model.resetEncryption(peer) } }
            }
        }
        .navigationTitle("التشفير")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
        .fullScreenCover(isPresented: $scanning) {
            QRScannerView { code in
                scanning = false
                guard let n = model.safetyNumber(for: peer) else { return }
                if code == SafetyQR.payload(number: n) {
                    model.updateChat(peer) { $0.verified = true }
                    result = String(localized: "✓ تطابق الرمز. تم التحقق.")
                    UINotificationFeedbackGenerator().notificationOccurred(.success)
                } else {
                    result = String(localized: "الرمز لا يطابق. لا تعتبر المحادثة متحقَّقًا منها.")
                    UINotificationFeedbackGenerator().notificationOccurred(.error)
                }
            }
        }
    }
}
