// Copyright © 2026 za7ef
import SwiftUI

struct StatsView: View {
    @Environment(AdminModel.self) private var model
    @State private var s: [String: Any] = [:]
    @State private var health: Bool?

    func n(_ k: String, _ d: [String: Any]? = nil) -> Int { (d ?? s)[k] as? Int ?? 0 }
    var storage: [String: Any] { s["storage"] as? [String: Any] ?? [:] }
    var server: [String: Any] { s["server"] as? [String: Any] ?? [:] }
    var backup: [String: Any] { s["backup"] as? [String: Any] ?? [:] }

    var body: some View {
        NavigationStack {
            List {
                ErrorRow()
                Section {
                    HStack(spacing: 12) {
                        big("متصل الآن", n("online"), .green, "dot.radiowaves.left.and.right")
                        big("الحسابات المسجّلة", n("accounts"), .indigo, "person.3.fill")
                    }
                    .listRowInsets(EdgeInsets()).listRowBackground(Color.clear)
                } footer: { Text("تتحدّث تلقائيًا كل 10 ثوانٍ").frame(maxWidth: .infinity) }
                Section("الحسابات") {
                    tile("كل الحسابات", n("accounts"), "person.3.fill")
                    tile("متصل الآن", n("online"), "dot.radiowaves.left.and.right", note: "\(n("connections")) اتصال")
                    tile("نشِط آخر 24 ساعة", n("activeToday"), "clock")
                    tile("جديد اليوم / الأسبوع", n("newToday"), "person.badge.plus", note: "\(n("newWeek")) هذا الأسبوع")
                    tile("موقوف / محظور", n("suspended"), "hand.raised", note: "\(n("banned")) محظور")
                    tile("المجموعات", n("groups"), "person.3.sequence")
                    tile("رسائل بانتظار التسليم", n("pendingMessages"), "tray.full")
                }
                Section("المساحة") {
                    row("قاعدة البيانات", n("db", storage).bytes)
                    row("المرفقات المعلّقة", "\(n("blobs", storage).bytes) · \(n("blobFiles", storage)) ملف")
                    row("ملفات المرفقات على القرص", n("blobDir", storage).bytes)
                    row("نسخ المستخدمين الاحتياطية", n("backups", storage).bytes)
                    row("التحديثات (الحالات)", n("statuses", storage).bytes)
                    if let d = storage["disk"] as? [String: Any], let t = d["total"] as? Int, let f = d["free"] as? Int, t > 0 {
                        VStack(alignment: .leading) {
                            row("قرص السيرفر", "\((t - f).bytes) من \(t.bytes)")
                            ProgressView(value: Double(t - f), total: Double(t)).tint(Double(t - f) / Double(t) > 0.85 ? .red : .indigo)
                        }
                    }
                }
                Section("حالة السيرفر") {
                    LabeledContent("الاستجابة") {
                        Label(health == nil ? "…" : health! ? "يعمل" : "لا يستجيب", systemImage: health == true ? "checkmark.circle.fill" : "xmark.octagon.fill")
                            .foregroundStyle(health == true ? .green : .red)
                    }
                    row("مدة التشغيل", Duration.milliseconds(n("uptime", server)).formatted(.units(allowed: [.days, .hours, .minutes], width: .abbreviated)))
                    row("ذاكرة الخادم", n("rss", server).bytes)
                    if let mt = server["memTotal"] as? Int, let mf = server["memFree"] as? Int { row("ذاكرة الجهاز", "\((mt - mf).bytes) من \(mt.bytes)") }
                    if let l = server["load"] as? [Double], l.count == 3 { row("الحِمل (1/5/15 د)", l.map { String(format: "%.2f", $0) }.joined(separator: " · ")) }
                    row("Bun", server["bun"] as? String ?? "—")
                    row("التسجيل", ["open": "مفتوح للكل", "invite": "بدعوة فقط", "closed": "مغلق"][s["registration"] as? String ?? ""] ?? "—")
                }
                BackupSection(b: backup)
            }
            .navigationTitle("الإحصائيات")
            .refreshable { await load() }
            .task {
                while !Task.isCancelled {
                    await load()
                    try? await Task.sleep(for: .seconds(10))
                }
            }
        }
    }

    func big(_ t: String, _ v: Int, _ c: Color, _ icon: String) -> some View {
        VStack(spacing: 6) {
            Image(systemName: icon).font(.title2).foregroundStyle(c)
            Text("\(v)").font(.system(size: 44, weight: .bold, design: .rounded).monospacedDigit())
                .contentTransition(.numericText()).animation(.snappy, value: v)
            Text(t).font(.subheadline).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.8)
        }
        .frame(maxWidth: .infinity).padding(.vertical, 18)
        .glassEffect(.regular.tint(c.opacity(0.15)), in: .rect(cornerRadius: 22))
    }

    func load() async {
        if let r = await model.run("GET", "/stats") { s = r }
        let (_, resp) = (try? await URLSession.shared.data(from: AdminInfo.server.appendingPathComponent("v1/health"))) ?? (Data(), URLResponse())
        health = (resp as? HTTPURLResponse)?.statusCode == 200
    }

    func tile(_ t: String, _ v: Int, _ icon: String, note: String? = nil) -> some View {
        LabeledContent {
            VStack(alignment: .trailing) {
                Text("\(v)").font(.title3.bold().monospacedDigit())
                if let note { Text(note).font(.caption).foregroundStyle(.secondary) }
            }
        } label: { Label(t, systemImage: icon) }
    }
    func row(_ t: String, _ v: String) -> some View { LabeledContent(t) { Text(v).monospacedDigit() } }
}

struct BackupSection: View {
    let b: [String: Any]
    var body: some View {
        Section {
            if b["available"] as? Bool != true {
                Label("لا تصل معلومات النسخ من السيرفر بعد. تظهر بعد نشر الخادم بعشر دقائق.", systemImage: "questionmark.circle").foregroundStyle(.secondary)
            } else {
                let healthy = b["healthy"] as? Bool == true
                Label(healthy ? "النسخ اليومية تعمل" : "لا يوجد نشاط نسخ خلال آخر 26 ساعة",
                      systemImage: healthy ? "checkmark.shield.fill" : "exclamationmark.shield.fill")
                    .foregroundStyle(healthy ? .green : .orange)
                LabeledContent("آخر نشاط نسخ") { Text(relText(b["lastBackupActivity"])) }
                LabeledContent("آخر فحص") { Text(relText(b["snapshotAt"])) }
                if let cron = b["cron"] as? [String], !cron.isEmpty {
                    DisclosureGroup("المهام المجدولة (\(cron.count))") {
                        ForEach(cron, id: \.self) { Text($0).font(.caption.monospaced()).environment(\.layoutDirection, .leftToRight) }
                    }
                } else {
                    Label("لا توجد مهمة نسخ مجدولة في crontab", systemImage: "exclamationmark.triangle").foregroundStyle(.orange)
                }
                if let files = b["files"] as? [[String: Any]], !files.isEmpty {
                    DisclosureGroup("ملفات النسخ (\(files.count))") {
                        ForEach(files.indices, id: \.self) { i in
                            VStack(alignment: .leading) {
                                Text(files[i]["path"] as? String ?? "").font(.caption.monospaced()).environment(\.layoutDirection, .leftToRight)
                                Text("\(relText(files[i]["mtime"])) · \((files[i]["size"] as? Int ?? 0).bytes)").font(.caption2).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
                if let log = b["log"] as? [String], !log.isEmpty {
                    DisclosureGroup("آخر سجل النسخ") {
                        ForEach(log.indices, id: \.self) { Text(log[$0]).font(.caption2.monospaced()).environment(\.layoutDirection, .leftToRight) }
                    }
                }
            }
        } header: { Text("النسخ الاحتياطية") } footer: {
            Text("النسخة الأسبوعية لقرص السيرفر كامل تتم من داخل Oracle، ولا تظهر هنا. تُراجع من لوحة Oracle.")
        }
    }
}
