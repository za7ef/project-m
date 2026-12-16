// Copyright © 2026 za7ef
import SwiftUI
import UserNotifications

@main
struct ProjectMApp: App {
    @State private var model = AppModel()
    @Environment(\.scenePhase) private var phase
    @State private var covered = false

    var body: some Scene {
        WindowGroup {
            Group {
                if model.isRegistered { RootView() } else { OnboardingView() }
            }
            .environment(model)
            .environment(\.layoutDirection, L10n.direction)
            .environment(\.locale, L10n.locale)
            .font(Theme.body)
            .tint(model.settings.accent.color)
            .preferredColorScheme(model.settings.theme.scheme)
            // 2.4: Face ID lock and app-switcher cover
            .overlay { if model.isRegistered && model.locked { LockScreen().environment(model) } }
            // 2.10.20: projectm://add?u=…&f=… (contact QR / shared link)
            .onOpenURL { url in if model.isRegistered, let p = ContactQR.parse(url.absoluteString) { model.qrAdd = p } }
            .sheet(item: Binding(get: { model.qrAdd }, set: { model.qrAdd = $0 })) { p in QRAddPreview(parsed: p).environment(model) }
            .overlay { if model.isRegistered && covered && !model.locked { PrivacyCover() } }
            .task { CrashCollector.shared.start(); await model.checkForUpdate() }
            .onChange(of: phase) { _, p in
                guard model.isRegistered else { return }
                if p != .active { model.persistNow() }   // 2.10.23: pending changes saved before leaving the screen
                covered = p != .active && model.settings.hideInSwitcher
                if p == .background, model.settings.appLock, model.call == nil { model.locked = true }
                if p == .active { model.connect(); model.autoLocalBackupIfDue() }
                // 2.10.34: coming back from outside the app (the Dynamic Island call pill, the status bar, the app
                // switcher) while a call is minimized opens its full screen right away, like WhatsApp
                if p == .background, let c = model.call, c.minimized { model.reopenCallOnReturn = true }
                if p == .active, model.reopenCallOnReturn {
                    model.reopenCallOnReturn = false
                    if let c = model.call, c.minimized, !c.isEnded { c.minimized = false }
                }
                else if p == .background, model.call == nil {
                    // final encrypted backup before iOS suspends the app
                    model.autoLocalBackupIfDue()
                    Task { await model.uploadBackupNow(); model.disconnect() }
                }
            }
        }
    }
}

enum Theme {
    /// 2.4: the accent is a setting; the app root re-applies it as the tint when it changes.
    nonisolated(unsafe) static var current = AppSettings()
    static var accent: Color { current.accent.color }
    // System font (SF Arabic): Apple's own typeface, no third-party font files.
    static let body = Font.body
    static func plex(_ weight: String, _ size: CGFloat, _ style: Font.TextStyle = .body) -> Font {
        let w: Font.Weight = ["Bold": .bold, "SemiBold": .semibold, "Medium": .medium][weight] ?? .regular
        return .system(size: size, weight: w)
    }
    static let avatarGradients: [[Color]] = [
        [Color(red: 1, green: 0.62, blue: 0.42), Color(red: 1, green: 0.37, blue: 0.38)],
        [Color(red: 0.48, green: 0.84, blue: 0.66), Color(red: 0.18, green: 0.71, blue: 0.49)],
        [Color(red: 0.62, green: 0.66, blue: 1), Color(red: 0.36, green: 0.42, blue: 1)],
        [Color(red: 1, green: 0.83, blue: 0.42), Color(red: 1, green: 0.69, blue: 0)],
        [Color(red: 0.85, green: 0.6, blue: 1), Color(red: 0.62, green: 0.32, blue: 0.95)],
    ]
}

/// Contact photo if shared, otherwise the gradient initial.
struct PeerAvatar: View {
    @Environment(AppModel.self) private var model
    let peer: String
    var size: CGFloat = 50
    var body: some View { Avatar(name: model.displayName(peer), size: size, image: model.photo(peer)) }
}

struct Avatar: View {
    let name: String
    var size: CGFloat = 50
    var image: UIImage? = nil
    var body: some View {
        if let image {
            Image(uiImage: image).resizable().scaledToFill().frame(width: size, height: size).clipShape(.circle)
        } else {
            initial
        }
    }
    @ViewBuilder var initial: some View {
        let g = Theme.avatarGradients[abs(name.unicodeScalars.reduce(0) { $0 &+ Int($1.value) }) % Theme.avatarGradients.count]
        Circle()
            .fill(LinearGradient(colors: g, startPoint: .top, endPoint: .bottom))
            .frame(width: size, height: size)
            .overlay(Text(String(name.prefix(1)).uppercased()).font(Theme.plex("SemiBold", size * 0.4)).foregroundStyle(.white))
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model
    var unreadChats: Int { model.chats.values.filter { $0.unread > 0 }.count }
    var unreadTotal: Int { model.chats.values.reduce(0) { $0 + $1.unread } }
    var body: some View {
        TabView {
            Tab("الدردشات", systemImage: "message.fill") { ChatListView() }
                .badge(unreadChats)   // 2.8.3: number of chats with unread messages, like WhatsApp
            Tab("جهات الاتصال", systemImage: "person.2.fill") { ContactsView() }
                .badge(model.contacts.incoming.count)
            Tab("المكالمات", systemImage: "phone.fill") { CallsView() }
                .badge(model.unseenMissedCalls)
            Tab("التحديثات", systemImage: "circle.dashed.inset.filled") { StatusTabView() }
                .badge(model.unseenStatusOwners)
            Tab("الإعدادات", systemImage: "gearshape.fill") { SettingsView() }
                .badge(model.unreadNotices)
        }
        .tabBarMinimizeBehavior(.onScrollDown)
        // 2.8.3: app icon badge = total unread messages (needs the notification permission the app already asks for)
        .onChange(of: unreadTotal, initial: true) { _, n in UNUserNotificationCenter.current().setBadgeCount(n) }
        // design rule: every top bar is a progressive blur over scrolling content, no hard edge or divider
        .scrollEdgeEffectStyle(.soft, for: .all)
        .overlay(alignment: .top) { UpdateBanner() }
        // 2.8.4: one device per account
        .alert(model.sessionRevoked ? "انتهت جلسة الدخول" : "تم تسجيل الدخول من جهاز آخر", isPresented: Binding(get: { model.signedInElsewhere }, set: { _ in })) {
            Button("حسنًا") { let keep = model.sessionRevoked; model.signedInElsewhere = false; model.sessionRevoked = false; model.resetLocal(rescue: keep) }
        } message: {
            Text(model.sessionRevoked ? "سجّل دخولك من جديد، وترجع محادثاتك على هذا الجهاز."
                 : "سُجّل الدخول إلى حسابك من جهاز آخر، فخرجت من هذا الجهاز. سجّل الدخول من جديد لاستخدامه هنا، وسيخرج الجهاز الآخر.")
        }
        // 2.9: account state set by the developer
        .alert("قيود على الحساب", isPresented: Binding(get: { model.restrictionsAlert }, set: { model.restrictionsAlert = $0 })) {
            Button("حسنًا", role: .cancel) {}
        } message: { Text(model.restrictionsNote ?? "") }
        .alert(model.accountBlocked?.hasPrefix(String(localized: "تم حظر")) == true ? String(localized: "الحساب محظور") : String(localized: "الحساب موقوف"), isPresented: Binding(get: { model.accountBlocked != nil }, set: { if !$0 { model.accountBlocked = nil } })) {
            Button("حسنًا") {}
        } message: { Text(model.accountBlocked ?? "") }
        .sheet(isPresented: Binding(get: { model.mustRename }, set: { _ in })) {
            NavigationStack {
                VStack(spacing: 0) {
                    Label("مطلوب تغيير معرّفك العام لأنه يخالف سياسة الاستخدام. اختر معرّفًا جديدًا للمتابعة.", systemImage: "exclamationmark.triangle")
                        .font(Theme.plex("Regular", 14)).padding()
                    HandleChangeView()
                }
                .navigationTitle("تغيير المعرّف")
            }
            .interactiveDismissDisabled()
            .onDisappear { Task { await model.checkAccountFlags() } }
        }
        // 2.10.33/34: a minimized call floats (bubble / video window / live voice group bubble) outside its own chat
        .overlay { MinimizedCallLayer() }
        .fullScreenCover(isPresented: Binding(get: { model.call.map { !$0.minimized } ?? false },
                                              set: { if !$0 { if let c = model.call, !c.isIncoming { c.minimized = true } else { model.endFromUI() } } })) {
            if let c = model.call { CallView(call: c) }
        }
    }
}

struct ComingSoonView: View {
    let title: String, icon: String, text: String
    var body: some View {
        NavigationStack {
            ContentUnavailableView {
                Label(title, systemImage: icon)
            } description: { Text(text) }
            .navigationTitle(title)
        }
    }
}

struct UpdateBanner: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    var body: some View {
        if let u = model.update {
            VStack(alignment: .leading, spacing: 8) {
                Text("تحديث جديد متوفر").font(Theme.plex("SemiBold", 17))
                Text("الإصدار \(u.version) (Build \(u.build))").font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
                if !u.notes.isEmpty {
                    Text("ما الجديد: " + u.notes).font(Theme.plex("Regular", 14)).lineLimit(4)
                }
                GlassEffectContainer {
                    HStack {
                        Button("لاحقًا") { withAnimation(.smooth) { model.update = nil } }.buttonStyle(.glass)
                        Button("تحديث") { openURL(u.url) }.buttonStyle(.glassProminent)
                    }
                }
            }
            .padding(18)
            .glassEffect(.regular, in: .rect(cornerRadius: 26))
            .padding()
            .transition(.move(edge: .top).combined(with: .opacity))
        }
    }
}
