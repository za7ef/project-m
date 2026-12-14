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
            .environment(\.layoutDirection, .rightToLeft)
            .environment(\.locale, Locale(identifier: "ar"))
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

    func enroll() async {
        error = nil
        do {
            let body = try AdminKeys.shared.create()
            _ = try await AdminAPI.call("POST", "/enroll", body, signed: false)
            AdminKeys.shared.markEnrolled()
            enrolled = true
        } catch {
            if (error as? AdminError)?.code == "already_enrolled" { AdminKeys.shared.forget(); unlocked = false }
            self.error = error.localizedDescription
        }
    }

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

struct EnrollView: View {
    @Environment(AdminModel.self) private var model
    @State private var busy = false
    var body: some View {
        VStack(spacing: 16) {
            Spacer()
            Image(systemName: "key.viewfinder").font(.system(size: 60)).foregroundStyle(.indigo.gradient)
            Text("ربط هذا الجوال بالخادم").font(.title2.bold())
            Text("يُنشأ مفتاحان على هذا الجوال: مفتاح توقيع داخل Secure Enclave لا يخرج منه أبدًا، ومفتاح لفك تشفير البلاغات. يحفظ الخادم الجزء العام فقط، ولا يقبل أي أمر إدارة إلا موقّعًا من هذا الجوال بعد Face ID.\n\nأول جهاز يُربط هو الوحيد المقبول.")
                .multilineTextAlignment(.center).foregroundStyle(.secondary).padding(.horizontal)
            if let e = model.error { Text(e).foregroundStyle(.red).multilineTextAlignment(.center).padding(.horizontal) }
            Button { busy = true; Task { await model.enroll(); busy = false } } label: {
                if busy { ProgressView() } else { Text("ربط الجوال").padding(.horizontal, 24).padding(.vertical, 6) }
            }.buttonStyle(.glassProminent).disabled(busy)
            Spacer()
        }.padding()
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
            Tab("البلاغات", systemImage: "flag") { ReportsView(kind: "user", title: "البلاغات") }.badge(userReports)
            Tab("الأخطاء", systemImage: "ladybug") { ReportsView(kind: "problem", title: "مشاكل وأخطاء التطبيق") }.badge(problems)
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
