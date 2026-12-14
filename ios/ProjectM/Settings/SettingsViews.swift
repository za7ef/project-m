// Copyright © 2026 za7ef
// 2.4: appearance, privacy (read receipts, typing, Face ID lock) and chat settings, wallpapers, and the lock screen.
import LocalAuthentication
import PhotosUI
import SwiftUI

// MARK: المظهر

struct AppearanceSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var showWallpaper = false
    @AppStorage(TiltMotion.settingKey) private var tiltPhotos = true   // 2.10.7

    var body: some View {
        @Bindable var m = model
        List {
            Section { BubblePreview().listRowBackground(Color.clear).listRowInsets(EdgeInsets()) }
            Section("الوضع") {
                Picker("الوضع", selection: $m.settings.theme) {
                    ForEach(AppSettings.ThemeMode.allCases, id: \.self) { Text($0.title).tag($0) }
                }
                .pickerStyle(.segmented)
            }
            Section("لون الرسائل المرسلة") {
                ColorRow(selection: $m.settings.sentColor)
            }
            Section {
                Toggle("رمادي تلقائي", isOn: Binding(get: { m.settings.receivedColor == nil },
                                                    set: { m.settings.receivedColor = $0 ? nil : RGBA.lightGray }))
                if m.settings.receivedColor != nil {
                    ColorRow(selection: Binding(get: { m.settings.receivedColor ?? .lightGray }, set: { m.settings.receivedColor = $0 }),
                             extra: [.lightGray, .darkGray])
                }
            } header: { Text("لون الرسائل المستلمة") } footer: { Text("يتغيّر لون النص تلقائيًا ليبقى واضحًا.") }
            Section("لون التطبيق") {
                ColorRow(selection: $m.settings.accent)
            }
            Section("حجم النص") {
                HStack {
                    Text("أ").font(.system(size: 13))
                    Slider(value: $m.settings.textSize, in: 14...24, step: 1)
                    Text("أ").font(.system(size: 22))
                }
            }
            Section {
                Picker("كثافة القائمة", selection: $m.settings.density) {
                    ForEach(AppSettings.Density.allCases, id: \.self) { Text($0.title).tag($0) }
                }
                Toggle("معاينة آخر رسالة", isOn: $m.settings.showPreview)
            } header: { Text("قائمة المحادثات") }
            Section {
                Button { showWallpaper = true } label: { Label("خلفية المحادثات", systemImage: "photo.on.rectangle.angled") }
            } footer: { Text("يمكن اختيار خلفية مختلفة لكل محادثة من معلوماتها.") }
            Section {
                Toggle("حركة الصور مع الميلان", isOn: $tiltPhotos)
            } footer: { Text("تتحرك الصور في المحادثة قليلًا مع ميلان الجهاز. تتوقف تلقائيًا في وضع توفير الطاقة ومع «تقليل الحركة».") }
            Section {
                Button("استعادة الافتراضي", role: .destructive) {
                    let keep = m.settings
                    var d = AppSettings()
                    d.readReceipts = keep.readReceipts; d.typingIndicator = keep.typingIndicator; d.linkPreviews = keep.linkPreviews
                    d.appLock = keep.appLock; d.hideInSwitcher = keep.hideInSwitcher
                    d.enterToSend = keep.enterToSend
                    d.autoPhoto = keep.autoPhoto; d.autoVoice = keep.autoVoice; d.autoVideo = keep.autoVideo; d.autoFile = keep.autoFile
                    m.settings = d
                }
            }
        }
        .navigationTitle("المظهر")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
        .sheet(isPresented: $showWallpaper) { WallpaperPicker(chat: nil) }
    }
}

/// Swatches + the system color picker.
struct ColorRow: View {
    @Binding var selection: RGBA
    var extra: [RGBA] = []

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 12) {
                ForEach(Array((AppSettings.presets.map(\.1) + extra).enumerated()), id: \.offset) { _, c in
                    Button { selection = c } label: {
                        Circle().fill(c.color).frame(width: 34, height: 34)
                            .overlay { if close(c, selection) { Image(systemName: "checkmark").font(.system(size: 14, weight: .bold)).foregroundStyle(c.textColor) } }
                            .overlay(Circle().strokeBorder(.primary.opacity(0.12)))
                    }
                    .buttonStyle(.plain)
                }
                ColorPicker("", selection: Binding(get: { selection.color }, set: { selection = RGBA($0) }), supportsOpacity: false)
                    .labelsHidden()
                    .accessibilityLabel("لون مخصص")
            }
            .padding(.vertical, 4)
        }
    }

    func close(_ a: RGBA, _ b: RGBA) -> Bool { abs(a.r - b.r) + abs(a.g - b.g) + abs(a.b - b.b) < 0.02 }
}

/// Live preview of the current bubble colors, text size and wallpaper.
struct BubblePreview: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var scheme

    var body: some View {
        let s = model.settings
        VStack(spacing: 8) {
            bubble(String(localized: "مرحبًا! كيف الحال؟"), out: false, s: s)
            bubble(String(localized: "تمام، أجرّب الألوان الجديدة 🎨"), out: true, s: s)
        }
        .padding(16)
        .frame(maxWidth: .infinity)
        .background { WallpaperView(wallpaper: s.wallpaper) }
        .clipShape(.rect(cornerRadius: 22))
        .padding(.vertical, 4)
    }

    func bubble(_ t: String, out: Bool, s: AppSettings) -> some View {
        HStack {
            if out { Spacer(minLength: 40) }
            Text(t)
                .font(Theme.plex("Regular", s.textSize))
                .foregroundStyle(out ? s.sentColor.textColor : s.receivedText(scheme))
                .padding(.horizontal, 14).padding(.vertical, 9)
                .background(RoundedRectangle(cornerRadius: 18).fill(out ? AnyShapeStyle(s.sentColor.color.gradient) : AnyShapeStyle(s.receivedFill(scheme))))
            if !out { Spacer(minLength: 40) }
        }
    }
}

// MARK: wallpapers

/// Draws a wallpaper; `.none` shows nothing (the normal background).
struct WallpaperView: View {
    let wallpaper: Wallpaper
    var preview = false     // 2.10.7: animated swatches/preview move on their own
    var body: some View {
        ZStack {
            switch wallpaper.kind {
            case .none: Color.clear
            case .solid: (wallpaper.colors.first ?? RGBA.lightGray).color
            case .gradient: LinearGradient(colors: wallpaper.colors.map(\.color), startPoint: .topLeading, endPoint: .bottomTrailing)
            case .aurora, .mesh: AnimatedWallpaper(wallpaper: wallpaper, preview: preview)
            case .photo:
                if let f = wallpaper.photoFile, let img = UIImage(contentsOfFile: MediaStore.url(f).path) {
                    Image(uiImage: img).resizable().scaledToFill()
                } else { Color.clear }
            }
            if wallpaper.kind != .none && wallpaper.dim > 0 { Color.black.opacity(wallpaper.dim) }
        }
    }
}

/// The chat's own wallpaper if set, otherwise the default from المظهر.
struct ChatWallpaper: View {
    @Environment(AppModel.self) private var model
    let chat: String
    var body: some View {
        WallpaperView(wallpaper: model.chats[chat]?.wallpaper ?? model.settings.wallpaper)
    }
}

/// Picks the default wallpaper (`chat == nil`) or one chat's wallpaper.
struct WallpaperPicker: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let chat: String?
    @State private var item: PhotosPickerItem?
    @State private var showPicker = false

    var current: Wallpaper {
        if let chat { return model.chats[chat]?.wallpaper ?? model.settings.wallpaper }
        return model.settings.wallpaper
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    WallpaperView(wallpaper: current, preview: true).frame(height: 180).clipShape(.rect(cornerRadius: 18))
                        .listRowBackground(Color.clear).listRowInsets(EdgeInsets())
                }
                Section("ألوان") {
                    swatches(Wallpaper.solids.map { Wallpaper(kind: .solid, colors: [$0], dim: 0) })
                }
                Section("تدرّجات") {
                    swatches(Wallpaper.gradients.map { Wallpaper(kind: .gradient, colors: $0, dim: 0) })
                }
                Section {
                    swatches(Wallpaper.animated)
                } header: { Text("متحركة") } footer: { Text("تتحرك عند فتح المحادثة وعند ظهور لوحة المفاتيح أو اختفائها، ثم تهدأ وتتوقف.") }
                Section {
                    Button { showPicker = true } label: { Label("صورة من الألبوم", systemImage: "photo") }
                    if current.kind != .none {
                        VStack(alignment: .leading) {
                            Text("التعتيم").font(Theme.plex("Regular", 14))
                            Slider(value: Binding(get: { current.dim }, set: { var w = current; w.dim = $0; apply(w) }), in: 0...0.8)
                        }
                    }
                } footer: { Text("الصورة تبقى على هذا الجهاز فقط.") }
                Section {
                    if chat != nil && model.chats[chat ?? ""]?.wallpaper != nil {
                        Button("استخدام الخلفية الافتراضية") { reset() }
                    }
                    Button("بدون خلفية", role: .destructive) { apply(Wallpaper()) }
                }
            }
            .navigationTitle(chat == nil ? String(localized: "خلفية المحادثات") : String(localized: "خلفية هذه المحادثة"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("تم") { dismiss() } } }
            .photosPicker(isPresented: $showPicker, selection: $item, matching: .images)
            .onChange(of: item) { _, it in
                guard let it else { return }
                Task {
                    if let d = try? await it.loadTransferable(type: Data.self), let img = UIImage(data: d),
                       let jpeg = img.downscaled(maxSide: 2048).jpegData(compressionQuality: 0.85),
                       let name = try? MediaStore.save(jpeg, id: "wallpaper-" + UUID().uuidString, ext: "jpg") {
                        apply(Wallpaper(kind: .photo, colors: [], photoFile: name, dim: 0.15))
                    }
                    item = nil
                }
            }
        }
        .scrollEdgeEffectStyle(.soft, for: .all)
    }

    func swatches(_ list: [Wallpaper]) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                ForEach(Array(list.enumerated()), id: \.offset) { _, w in
                    Button { apply(w) } label: {
                        WallpaperView(wallpaper: w, preview: true).frame(width: 54, height: 80).clipShape(.rect(cornerRadius: 10))
                            .contentShape(.rect(cornerRadius: 10))
                            .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(w.colors == current.colors && w.kind == current.kind ? Theme.accent : .clear, lineWidth: 3))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.vertical, 4)
        }
    }

    func apply(_ w: Wallpaper) {
        let old = current
        if let chat { model.chats[chat]?.wallpaper = w; model.persist() } else { model.settings.wallpaper = w }
        if old.photoFile != w.photoFile { model.deleteWallpaperFileIfUnused(old.photoFile) }
    }

    func reset() {
        guard let chat else { return }
        let old = model.chats[chat]?.wallpaper
        model.chats[chat]?.wallpaper = nil
        model.persist()
        model.deleteWallpaperFileIfUnused(old?.photoFile)
    }
}

extension AppModel {
    func deleteWallpaperFileIfUnused(_ f: String?) {
        guard let f else { return }
        if settings.wallpaper.photoFile == f || chats.values.contains(where: { $0.wallpaper?.photoFile == f }) { return }
        MediaStore.delete(f)
    }
}

extension UIImage {
    func downscaled(maxSide: CGFloat) -> UIImage {
        let m = max(size.width, size.height)
        guard m > maxSide else { return self }
        let s = maxSide / m
        let fmt = UIGraphicsImageRendererFormat(); fmt.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: size.width * s, height: size.height * s), format: fmt).image { _ in
            draw(in: CGRect(origin: .zero, size: CGSize(width: size.width * s, height: size.height * s)))
        }
    }
}

// MARK: الخصوصية

struct PrivacySettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var bioError: String?

    var biometryName: String {
        let c = LAContext()
        _ = c.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
        switch c.biometryType { case .faceID: return "Face ID"; case .touchID: return "Touch ID"; case .opticID: return "Optic ID"; default: return String(localized: "رمز الجهاز") }
    }

    var body: some View {
        @Bindable var m = model
        List {
            Section {
                Toggle("إشعارات القراءة", isOn: $m.settings.readReceipts)
            } footer: { Text("عند إيقافها لا تُرسل إشعارات قراءتك، ولا ترى إشعارات قراءة الآخرين. لا تؤثّر على المجموعات للمرسل نفسه.") }
            Section {
                Toggle("معاينة الروابط", isOn: $m.settings.linkPreviews)
            } footer: { Text("يجلب جهازك معاينة الرابط أثناء الكتابة، وتُرسل مشفّرة مع الرسالة، فلا يفتح المستلم الرابط أبدًا. لا تظهر المعاينات في الدردشات المقيّدة.") }
            Section {
                Picker("آخر ظهور والاتصال", selection: Binding(get: { m.settings.presenceHidden }, set: { m.settings.presenceHidden = $0; model.sendPresenceConfig() })) {
                    Text("جهات الاتصال").tag(false)
                    Text("لا أحد").tag(true)
                }
            } footer: { Text("إذا اخترت «لا أحد» فلن ترى آخر ظهور واتصال الآخرين أيضًا. «يكتب…» يتبع إعداد مؤشر الكتابة.") }
            Section {
                Toggle("مؤشر الكتابة", isOn: $m.settings.typingIndicator)
            } footer: { Text("عند إيقافه لا يُرسل «يكتب…» ولا يظهر من الآخرين.") }
            Section {
                Toggle("قفل التطبيق بـ\(biometryName)", isOn: Binding(get: { m.settings.appLock }, set: { v in toggleLock(v) }))
                Toggle("إخفاء المحتوى في مبدّل التطبيقات", isOn: $m.settings.hideInSwitcher)
            } header: { Text("القفل") } footer: {
                if let bioError { Text(bioError).foregroundStyle(.red) }
                else { Text("يُطلب القفل عند فتح التطبيق. المكالمات الواردة تظهر عادي.") }
            }
        }
        .navigationTitle("الخصوصية")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
    }

    /// Turning the lock on or off asks for Face ID first, so someone holding an unlocked phone can't flip it.
    func toggleLock(_ on: Bool) {
        bioError = nil
        Task {
            if await AppLock.authenticate(reason: on ? String(localized: "تفعيل قفل التطبيق") : String(localized: "إيقاف قفل التطبيق")) {
                model.settings.appLock = on
            } else {
                bioError = String(localized: "لم يتم التحقق.")
            }
        }
    }
}

// MARK: المحادثات

struct ChatsSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var confirmClear = false

    var body: some View {
        @Bindable var m = model
        List {
            Section {
                Toggle("الإرسال بزر الإدخال", isOn: $m.settings.enterToSend)
            } footer: { Text("زر الإدخال في لوحة المفاتيح يرسل الرسالة بدل سطر جديد.") }
            Section {
                Toggle("حفظ الوسائط الواردة في الصور", isOn: $m.settings.saveToPhotos)
                Toggle("أصوات الإرسال والاستلام", isOn: $m.settings.chatSounds)
            } footer: { Text("الإعداد الافتراضي لكل المحادثات، ويمكن تغييره لكل محادثة من معلومات جهة الاتصال. لا يُحفظ شيء من الدردشات المقيّدة.") }
            Section("التنزيل التلقائي") {
                autoRow(String(localized: "الصور"), $m.settings.autoPhoto)
                autoRow(String(localized: "الرسائل الصوتية"), $m.settings.autoVoice)
                autoRow(String(localized: "الفيديو"), $m.settings.autoVideo)
                autoRow(String(localized: "الملفات"), $m.settings.autoFile)
            }
            Section {
                LabeledContent("مساحة الوسائط", value: ByteCountFormatter.string(fromByteCount: Int64(MediaStore.totalBytes), countStyle: .file))
                Button("مسح كل المحادثات", role: .destructive) { confirmClear = true }
            } footer: { Text("يحذف الرسائل والوسائط من هذا الجهاز فقط. جهات الاتصال والمجموعات تبقى.") }
        }
        .navigationTitle("المحادثات")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
        .confirmationDialog("مسح كل المحادثات من هذا الجهاز؟", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("مسح", role: .destructive) { model.clearAllChats() }
        }
    }

    func autoRow(_ title: String, _ b: Binding<AutoDownload>) -> some View {
        Picker(title, selection: b) { ForEach(AutoDownload.allCases, id: \.self) { Text($0.title).tag($0) } }
    }
}

extension AppModel {
    /// Empties every chat (messages + media) but keeps the chats of groups and lists, and wallpapers.
    func clearAllChats() {
        for (k, c) in chats {
            for msg in c.messages { MediaStore.delete(msg.attachment?.localFile) }
            if ChatID.isDirect(k) { chats.removeValue(forKey: k) } else { chats[k]?.messages = []; chats[k]?.unread = 0 }
        }
        persist()
    }
}

// MARK: lock

enum AppLock {
    /// Face ID / Touch ID, falling back to the device passcode.
    @MainActor static func authenticate(reason: String) async -> Bool {
        let c = LAContext()
        c.localizedFallbackTitle = String(localized: "رمز الجهاز")
        var err: NSError?
        guard c.canEvaluatePolicy(.deviceOwnerAuthentication, error: &err) else { return false }
        return (try? await c.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)) ?? false
    }
}

struct LockScreen: View {
    @Environment(AppModel.self) private var model
    @State private var trying = false
    @Environment(\.scenePhase) private var phase

    var body: some View {
        ZStack {
            Rectangle().fill(.ultraThinMaterial).ignoresSafeArea()
            VStack(spacing: 18) {
                Image(systemName: "lock.fill").font(.system(size: 44)).foregroundStyle(Theme.accent)
                Text("Project M مقفل").font(Theme.plex("SemiBold", 20))
                Button("فتح") { unlock() }.buttonStyle(.glassProminent).disabled(trying)
            }
        }
        .task { if phase == .active { unlock() } }
        .onChange(of: phase) { _, p in if p == .active { unlock() } }
    }

    func unlock() {
        guard !trying else { return }
        trying = true
        Task {
            if await AppLock.authenticate(reason: String(localized: "فتح Project M")) { model.locked = false }
            trying = false
        }
    }
}

/// Covers the content in the app switcher.
struct PrivacyCover: View {
    var body: some View {
        ZStack {
            Rectangle().fill(.regularMaterial).ignoresSafeArea()
            Image(systemName: "lock.shield.fill").font(.system(size: 54)).foregroundStyle(.secondary)
        }
    }
}
