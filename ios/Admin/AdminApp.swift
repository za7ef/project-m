// Copyright © 2026 za7ef
// Project M Admin: owner-only control panel for the Project M server. Not listed in Wasm.
import SwiftUI

@main
struct ProjectMAdminApp: App {
    @State private var model = AdminModel()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            Group {
                if !model.unlocked { LockView() }
                else if !model.enrolled { EnrollView() }
                else { AdminRoot() }
            }
            .environment(model)
            .environment(\.layoutDirection, L10n.direction)
            .environment(\.locale, L10n.locale)
            .tint(.indigo)
            .task { model.update = await AdminUpdate.check() }
            .onChange(of: phase) { _, p in if p == .background { model.lock() } }
        }
    }
}

@Observable
@MainActor
final class AdminModel {
    var unlocked = false
    var enrolled = AdminKeys.shared.hasKeys
    var error: String?
    var update: (String, Int, URL)?

    func unlock() async {
        error = nil
        do { try await AdminKeys.shared.unlock(); unlocked = true } catch { self.error = error.localizedDescription }
    }
    func lock() { AdminKeys.shared.lock(); unlocked = false }

    /// This phone handed admin to another phone: back to the enroll screen.
    func didForgetKeys() { enrolled = false; unlocked = false; error = nil }

    /// Runs an admin call and turns failures into the visible error line.
    @discardableResult
    func run(_ method: String, _ path: String, _ body: [String: Any]? = nil) async -> [String: Any]? {
        do { error = nil; return try await AdminAPI.call(method, path, body) }
        catch { self.error = error.localizedDescription; return nil }
    }
}

struct LockView: View {
    @Environment(AdminModel.self) private var model
    var body: some View {
        VStack(spacing: 18) {
            Spacer()
            Image(systemName: "shield.lefthalf.filled").font(.system(size: 64)).foregroundStyle(.indigo.gradient)
                .padding(26).glassEffect(.regular, in: .circle)
            Text("Project M Admin").font(.title.bold())
            Text("لوحة الإدارة مقفلة بـFace ID ومفتاح هذا الجهاز.").foregroundStyle(.secondary)
            if let e = model.error { Text(e).foregroundStyle(.red).multilineTextAlignment(.center).padding(.horizontal) }
            Button { Task { await model.unlock() } } label: { Label("فتح بـFace ID", systemImage: "faceid").padding(.horizontal, 20).padding(.vertical, 6) }
                .buttonStyle(.glassProminent)
            Spacer()
        }
        .padding()
        .task { if model.error == nil { await model.unlock() } }
    }
}

struct AdminRoot: View {
    @Environment(AdminModel.self) private var model
    @State private var problems = 0
    @State private var userReports = 0
    var body: some View {
        TabView {
            Tab("الإحصائيات", systemImage: "chart.bar.xaxis") { StatsView() }
            Tab("الحسابات", systemImage: "person.2") { UsersView() }
            Tab("البلاغات", systemImage: "flag") { ReportsView(kind: "user", title: String(localized: "البلاغات")) }.badge(userReports)
            Tab("الأخطاء", systemImage: "ladybug") { ReportsView(kind: "problem", title: String(localized: "الأخطاء")) }.badge(problems)
            Tab("المزيد", systemImage: "ellipsis.circle") { MoreView() }
        }
        .tabBarMinimizeBehavior(.onScrollDown)
        .scrollEdgeEffectStyle(.soft, for: .all)
        .overlay(alignment: .top) {
            if let u = model.update {
                Link(destination: u.2) {
                    Label("تحديث متوفر: \(u.0) (Build \(u.1))", systemImage: "arrow.down.circle").padding(12)
                }.glassEffect(.regular.interactive(), in: .capsule).padding(.top, 4)
            }
        }
        .task {
            for k in ["problem", "user"] {
                let n = (await model.run("GET", "/reports?status=new&kind=\(k)"))?["reports"] as? [Any]
                if k == "problem" { problems = n?.count ?? 0 } else { userReports = n?.count ?? 0 }
            }
        }
    }
}

/// 1.2: a horizontally scrolling row of filter chips (full labels, sized to content, RTL order), pinned above a list.
struct FilterChips: View {
    let items: [(String, String)]   // (tag, label)
    @Binding var selection: String
    var body: some View {
        ScrollViewReader { proxy in
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(items, id: \.0) { it in
                    Button { selection = it.0 } label: {
                        Text(it.1).font(.subheadline.weight(selection == it.0 ? .semibold : .regular))
                            .lineLimit(1).fixedSize()
                            .padding(.horizontal, 14).padding(.vertical, 7)
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(selection == it.0 ? Color.white : Color.primary)
                    .background(selection == it.0 ? AnyShapeStyle(Color.indigo) : AnyShapeStyle(.thinMaterial), in: .capsule)
                    .accessibilityAddTraits(selection == it.0 ? .isSelected : [])
                    .id(it.0)
                }
            }
            .padding(.horizontal, 16).padding(.vertical, 6)
        }
        .scrollClipDisabled()
        // 1.2.1: in RTL the row must open at its first chip (on the right), and keep the selected chip in view
        .defaultScrollAnchor(.leading)
        .onAppear { proxy.scrollTo(items.first?.0 ?? selection, anchor: .leading) }
        .onChange(of: selection) { _, v in withAnimation(.snappy) { proxy.scrollTo(v, anchor: .center) } }
        }
    }
}

/// The last failure, shown at the top of any admin list.
struct ErrorRow: View {
    @Environment(AdminModel.self) private var model
    var body: some View {
        if let e = model.error {
            Section { Label(e, systemImage: "exclamationmark.triangle.fill").foregroundStyle(.red).font(.callout) }
        }
    }
}

extension Int {
    var bytes: String { ByteCountFormatter.string(fromByteCount: Int64(self), countStyle: .file) }
}
func dateText(_ ms: Any?) -> String {
    guard let v = ms as? Double ?? (ms as? Int).map(Double.init), v > 0 else { return "—" }
    return Date(timeIntervalSince1970: v / 1000).formatted(date: .abbreviated, time: .shortened)
}
func relText(_ ms: Any?) -> String {
    guard let v = ms as? Double ?? (ms as? Int).map(Double.init), v > 0 else { return "—" }
    return Date(timeIntervalSince1970: v / 1000).formatted(.relative(presentation: .named))
}
