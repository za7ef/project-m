// Copyright © 2026 za7ef
// Reports are sealed on the user's phone to this device's key; they are opened here only.
import CryptoKit
import SwiftUI

let statusNames = ["new": String(localized: "جديد"), "progress": String(localized: "قيد العمل"), "solved": String(localized: "تم الحل"), "rejected": String(localized: "مرفوض"), "closed": String(localized: "مغلق")]
let statusColors: [String: Color] = ["new": .red, "progress": .orange, "solved": .green, "rejected": .pink, "closed": .gray]

struct ReportsView: View {
    @Environment(AdminModel.self) private var model
    let kind: String
    let title: String
    @State private var status = "new"
    @State private var list: [[String: Any]] = []

    var body: some View {
        NavigationStack {
            // 1.2.1: one structure for empty and filled: chips under the title, then the list (empty state as an overlay)
            VStack(spacing: 0) {
            FilterChips(items: [("new", String(localized: "جديد")), ("progress", String(localized: "قيد العمل")), ("solved", String(localized: "تم الحل")), ("rejected", String(localized: "مرفوض")),
                                ("closed", String(localized: "مغلق")), ("", String(localized: "الكل"))], selection: $status)
            List {
                ErrorRow()
                Section {
                ForEach(list.indices, id: \.self) { i in
                    let r = list[i]
                    NavigationLink { ReportDetailView(id: r["id"] as? String ?? "") } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            HStack {
                                Text("@" + (r["reporter"] as? String ?? "")).lineLimit(1).truncationMode(.middle).environment(\.layoutDirection, .leftToRight)
                                if let t = r["target"] as? String { Text("← @" + t).lineLimit(1).truncationMode(.middle).foregroundStyle(.red).environment(\.layoutDirection, .leftToRight) }
                                Spacer()
                                Text(statusNames[r["status"] as? String ?? ""] ?? "").font(.caption.bold()).foregroundStyle(statusColors[r["status"] as? String ?? ""] ?? .gray)
                                if r["readable"] as? Bool == false { Image(systemName: "lock.slash").font(.caption).foregroundStyle(.secondary) }
                            }
                            Text(dateText(r["ts"])).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
                }
            }
            .contentMargins(.top, 4, for: .scrollContent)
            .overlay {
                if list.isEmpty && model.error == nil {
                    ContentUnavailableView(kind == "problem" ? String(localized: "لا أخطاء هنا") : String(localized: "لا بلاغات هنا"), systemImage: kind == "problem" ? "ladybug" : "flag.slash",
                                           description: Text(status.isEmpty ? String(localized: "لم يصل شيء بعد.") : "لا شيء بحالة «\(statusNames[status] ?? status)»."))
                }
            }
            }
            .navigationTitle(title)
            .task(id: status) { await load() }
            .refreshable { await load() }
        }
    }
    func load() async {
        list = (await model.run("GET", "/reports?kind=\(kind)" + (status.isEmpty ? "" : "&status=\(status)")))?["reports"] as? [[String: Any]] ?? list
    }
}

struct ReportDetailView: View {
    @Environment(AdminModel.self) private var model
    let id: String
    @State private var r: [String: Any] = [:]
    @State private var plain: [String: Any]?
    @State private var openError: String?
    @State private var reply = ""
    @State private var sending = false

    var body: some View {
        List {
            ErrorRow()
            if let openError { Section { Label(openError, systemImage: "lock.trianglebadge.exclamationmark").foregroundStyle(.red) } }
            Section("الحالة") {
                Picker("الحالة", selection: Binding(get: { r["status"] as? String ?? "new" }, set: { setStatus($0) })) {
                    ForEach(["new", "progress", "solved", "rejected", "closed"], id: \.self) { Text(statusNames[$0] ?? $0).tag($0) }
                }.pickerStyle(.menu)
                // 1.2: the reporter sees this status under their report, with a line when it changes
                Text("يرى المُبلِّغ هذه الحالة تحت بلاغه، ويصله سطر عند تغييرها.").font(.caption).foregroundStyle(.secondary)
                LabeledContent("وصل") { Text(dateText(r["ts"])) }
            }
            if let p = plain {
                if let c = p["category"] as? String { Section("نوع البلاغ") { Text(c).font(.headline).foregroundStyle(.red) } }
                Section(r["kind"] as? String == "user" ? String(localized: "سبب البلاغ") : String(localized: "وصف المشكلة")) {
                    Text(p["text"] as? String ?? "").textSelection(.enabled)
                }
                Section("المُبلِّغ وجهازه") {
                    if let info = r["reporterInfo"] as? [String: Any] {
                        NavigationLink { UserDetailView(username: info["username"] as? String ?? "") } label: {
                            LabeledContent("الحساب") { Text("@" + (info["username"] as? String ?? "")).environment(\.layoutDirection, .leftToRight) }
                        }
                    }
                    if let t = r["target"] as? String {
                        NavigationLink { UserDetailView(username: t) } label: {
                            LabeledContent("المُبلَّغ عنه") { Text("@" + t).foregroundStyle(.red).environment(\.layoutDirection, .leftToRight) }
                        }
                    }
                    LabeledContent("الجهاز") { Text(DeviceNames.name(p["device"] as? String ?? "?")) }
                    ForEach(fields.indices, id: \.self) { i in
                        LabeledContent(fields[i].0) { Text(fields[i].1).environment(\.layoutDirection, .leftToRight) }
                    }
                }
                if !images.isEmpty {
                    Section("الصور المرفقة (\(images.count))") {
                        ForEach(images.indices, id: \.self) { i in
                            Image(uiImage: images[i]).resizable().scaledToFit()
                            ShareLink(item: Image(uiImage: images[i]), preview: SharePreview("صورة \(i + 1)", image: Image(uiImage: images[i])))
                        }
                    }
                }
                if let log = p["log"] as? [String], !log.isEmpty {
                    Section("سجل الأخطاء (\(log.count))") {
                        ForEach(log.indices, id: \.self) { Text(log[$0]).font(.system(size: 11, design: .monospaced)).environment(\.layoutDirection, .leftToRight) }
                        ShareLink(String(localized: "مشاركة السجل"), item: log.joined(separator: "\n"))
                    }
                }
                if let crashes = p["crashes"] as? [String], !crashes.isEmpty {
                    Section("تقارير الأعطال من MetricKit (\(crashes.count))") {
                        ForEach(crashes.indices, id: \.self) { i in
                            DisclosureGroup(crashTitle(crashes[i])) {
                                Text(crashes[i].prefix(6000)).font(.system(size: 10, design: .monospaced)).environment(\.layoutDirection, .leftToRight)
                                ShareLink(String(localized: "مشاركة التقرير"), item: crashes[i])
                            }
                        }
                    }
                }
                Section {
                    ForEach(replies.indices, id: \.self) { i in
                        VStack(alignment: .leading) {
                            Text(replies[i].1)
                            Text(dateText(replies[i].0)).font(.caption2).foregroundStyle(.secondary)
                        }
                    }
                    TextField("اكتب ردًا يصله في «رسائل Project M»", text: $reply, axis: .vertical).lineLimit(2...8)
                    Button { send() } label: { if sending { ProgressView() } else { Label("إرسال الرد", systemImage: "paperplane.fill") } }
                        .disabled(reply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || sending || p["replyPub"] == nil)
                } header: { Text("الرد الرسمي") } footer: { Text("يُشفَّر الرد على جوالك بمفتاح الرد الذي أرسله المستخدم مع بلاغه، فلا يقرؤه الخادم.") }
            }
            Section {
                Button("حذف البلاغ", role: .destructive) { Task { if await model.run("DELETE", "/reports/\(id)") != nil { r = [:]; plain = nil } } }
            }
        }
        .navigationTitle(r["kind"] as? String == "user" ? String(localized: "بلاغ عن حساب") : String(localized: "بلاغ مشكلة"))
        .task { await load() }
    }

    var images: [UIImage] {
        let list = (plain?["screenshots"] as? [String]) ?? [(plain?["screenshot"] as? String)].compactMap { $0 }
        return list.compactMap { Data(base64Encoded: $0).flatMap(UIImage.init(data:)) }
    }
    var fields: [(String, String)] {
        ((plain?["fields"] as? [[String: String]]) ?? []).compactMap { f in f["k"].map { ($0, f["v"] ?? "") } }
    }
    /// Replies sent so far are stored sealed for the user; this device keeps a local copy of their text.
    var replies: [(Int, String)] {
        (UserDefaults.standard.array(forKey: "replies." + id) as? [[String: Any]] ?? []).compactMap {
            guard let t = $0["t"] as? String, let at = $0["at"] as? Int else { return nil }
            return (at, t)
        }
    }

    func crashTitle(_ json: String) -> String {
        let crash = json.contains("crashDiagnostics") && !json.contains("\"crashDiagnostics\":[]")
        return (crash ? String(localized: "تعطّل") : String(localized: "تجمّد")) + " · \(json.count / 1024) KB"
    }

    func load() async {
        guard let x = await model.run("GET", "/reports/\(id)") else { return }
        r = x
        do {
            let d = try AdminKeys.shared.openReport(x["sealed"] as? String ?? "")
            plain = try JSONSerialization.jsonObject(with: d) as? [String: Any]
        } catch {
            // 1.1: sealed to an earlier admin phone and not re-sealed during the transfer
            openError = x["readable"] as? Bool == false
                ? String(localized: "مختوم بمفتاح جوال إدارة قديم، ولا يمكن فكّه على هذا الجوال. يبقى ظاهرًا لمعرفة المُبلِّغ ووقت البلاغ فقط.")
                : error.localizedDescription
        }
    }

    func setStatus(_ s: String) {
        Task { if await model.run("POST", "/reports/\(id)/status", ["status": s]) != nil { r["status"] = s } }
    }

    func send() {
        guard let pubB64 = plain?["replyPub"] as? String, let raw = Data(base64Encoded: pubB64),
              let pub = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: raw) else { return }
        let text = reply.trimmingCharacters(in: .whitespacesAndNewlines)
        sending = true
        Task {
            defer { sending = false }
            guard let sealed = try? Seal.seal(Data(text.utf8), to: pub, info: Seal.replyInfo) else { return }
            if await model.run("POST", "/reports/\(id)/reply", ["sealed": sealed.base64EncodedString()]) != nil {
                var list = UserDefaults.standard.array(forKey: "replies." + id) as? [[String: Any]] ?? []
                list.append(["t": text, "at": Int(Date().timeIntervalSince1970 * 1000)])
                UserDefaults.standard.set(list, forKey: "replies." + id)
                reply = ""
                if r["status"] as? String == "new" { r["status"] = "progress" }
            }
        }
    }
}
