// Copyright © 2026 za7ef
// 2.9: «الإبلاغ عن مشكلة», reporting a user, and «رسائل Project M» (official notices and replies).
import PhotosUI
import SwiftUI

struct ReportFormView: View {
    @Environment(AppModel.self) private var model
    let kind: String            // "problem" | "user"
    var target: String? = nil
    @State private var text = ""
    @State private var includeLog = true
    @State private var items: [PhotosPickerItem] = []
    @State private var screenshots: [Data] = []
    @State private var category = ""
    static let categories = [String(localized: "إزعاج / سبام"), String(localized: "تحرّش"), String(localized: "محتوى مسيء"), String(localized: "احتيال"), String(localized: "انتحال شخصية"), String(localized: "أخرى")]
    @State private var draft: DraftBox?

    var body: some View {
        Form {
            if kind == "user" {
                Section("نوع البلاغ") {
                    Picker("نوع البلاغ", selection: $category) {
                        Text("اختر…").tag("")
                        ForEach(Self.categories, id: \.self) { Text($0).tag($0) }
                    }
                }
            }
            Section {
                TextField(kind == "user" ? String(localized: "اشرح ما حدث مع هذا الحساب") : String(localized: "اشرح المشكلة: ماذا فعلت، وماذا حدث، وماذا توقعت"), text: $text, axis: .vertical)
                    .lineLimit(5...12)
            } header: { Text(kind == "user" ? String(localized: "سبب البلاغ") : String(localized: "وصف المشكلة")) } footer: {
                if kind == "user" { Text("لا تُرسل رسائلكما. يستطيع المطوّر إيقاف الحساب أو حظره أو إلزامه بتغيير معرّفه.") }
            }
            Section {
                PhotosPicker(selection: $items, maxSelectionCount: 4, matching: .images) {
                    Label(screenshots.isEmpty ? String(localized: "إرفاق صور شاشة (اختياري، حتى 4)") : String(localized: "تغيير الصور (\(String(describing: screenshots.count)))"), systemImage: "photo.on.rectangle")
                }
                if !screenshots.isEmpty {
                    ScrollView(.horizontal) {
                        HStack {
                            ForEach(screenshots.indices, id: \.self) { i in
                                if let img = UIImage(data: screenshots[i]) {
                                    Image(uiImage: img).resizable().scaledToFit().frame(height: 110).clipShape(.rect(cornerRadius: 10))
                                }
                            }
                        }
                    }
                    Button("إزالة الصور", role: .destructive) { screenshots = []; items = [] }
                }
                if kind == "problem" {
                    Toggle("إرفاق سجل الأخطاء وتقارير الأعطال", isOn: $includeLog)
                }
            } footer: {
                if kind == "problem" { Text("السجل فيه رموز أخطاء الاتصال فقط، بلا رسائل ولا أسماء جهات اتصال. وتقارير الأعطال من Apple (MetricKit).") }
            }
            Section {
                Button("مراجعة ما سيُرسل") {
                    draft = DraftBox(draft: model.makeReportDraft(kind: kind, text: text.trimmingCharacters(in: .whitespacesAndNewlines),
                                                  target: target, includeLog: kind == "problem" && includeLog, screenshots: screenshots,
                                                  category: kind == "user" ? category : nil))
                }
                .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).count < 3 || (kind == "user" && category.isEmpty))
            }
        }
        .navigationTitle(kind == "user" ? String(localized: "الإبلاغ عن حساب") : String(localized: "الإبلاغ عن مشكلة"))
        .navigationDestination(item: $draft) { box in
            ReportPreviewView(draft: box.draft)
        }
        .onChange(of: items) { _, list in
            Task {
                var out: [Data] = []
                for it in list {
                    // 4 images × ~250 KB keeps the sealed report under the server's 2 MB limit
                    if let d = try? await it.loadTransferable(type: Data.self), let img = UIImage(data: d),
                       let j = img.shrunk(maxSide: 1280).jpegData(compressionQuality: 0.55) { out.append(j) }
                }
                screenshots = out
            }
        }
    }
}

/// Identifiable wrapper so the preview can be pushed.
struct DraftBox: Identifiable, Hashable {
    let id = UUID()
    let draft: ReportDraft
    static func == (a: DraftBox, b: DraftBox) -> Bool { a.id == b.id }
    func hash(into h: inout Hasher) { h.combine(id) }
}

struct ReportPreviewView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let draft: ReportDraft
    @State private var busy = false
    @State private var error: String?
    @State private var sent = false

    var body: some View {
        List {
            Section {
                Label("هذا كل ما سيُرسل، ويُشفَّر على جوالك للمطوّر وحده. الخادم يخزّنه مشفّرًا ولا يستطيع قراءته.", systemImage: "lock.shield")
                    .font(Theme.plex("Regular", 14))
            }
            Section("النص") { Text(draft.text) }
            Section("معلومات تُرفق تلقائيًا") {
                ForEach(draft.fields, id: \.0) { f in
                    LabeledContent(f.0) { Text(f.1).environment(\.layoutDirection, .leftToRight) }
                }
                LabeledContent("مفتاح الرد") { Text("مفتاح لمرة واحدة ليصلك رد المطوّر مشفّرًا") }
            }
            if !draft.screenshots.isEmpty {
                Section("الصور المرفقة (\(draft.screenshots.count))") {
                    ForEach(draft.screenshots.indices, id: \.self) { i in
                        if let img = UIImage(data: draft.screenshots[i]) { Image(uiImage: img).resizable().scaledToFit().frame(maxHeight: 260) }
                    }
                }
            }
            if !draft.log.isEmpty {
                Section("سجل الأخطاء (\(draft.log.count) سطر)") {
                    ForEach(Array(draft.log.enumerated()), id: \.offset) { _, l in
                        Text(l).font(.system(size: 11, design: .monospaced)).environment(\.layoutDirection, .leftToRight)
                    }
                }
            } else if draft.kind == "problem" {
                Section("سجل الأخطاء") { Text("لا يُرفق سجل.").foregroundStyle(.secondary) }
            }
            if !draft.crashes.isEmpty {
                Section("تقارير الأعطال من Apple (\(draft.crashes.count))") {
                    ForEach(Array(draft.crashes.enumerated()), id: \.offset) { _, c in
                        DisclosureGroup(String(localized: "تقرير \(String(describing: c.count / 1024)) KB")) {
                            Text(c.prefix(4000)).font(.system(size: 10, design: .monospaced)).environment(\.layoutDirection, .leftToRight)
                        }
                    }
                }
            }
            if let error { Section { Text(error).foregroundStyle(.red) } }
            Section {
                Button {
                    busy = true
                    Task {
                        error = await model.sendReport(draft)
                        busy = false
                        if error == nil { sent = true }
                    }
                } label: {
                    HStack { Spacer(); if busy { ProgressView() } else { Text("إرسال البلاغ").bold() }; Spacer() }
                }
                .disabled(busy || sent)
            }
        }
        .navigationTitle("مراجعة البلاغ")
        .alert("وصل البلاغ", isPresented: $sent) {
            Button("حسنًا") { dismiss() }
        } message: { Text("يصلك رد المطوّر في «رسائل Project M» داخل الإعدادات.") }
    }
}

/// Official notices: announcements to everyone, and replies to this device's reports, shown as one thread.
struct OfficialNoticesView: View {
    @Environment(AppModel.self) private var model

    enum Item: Identifiable {
        case notice(OfficialNotice), report(SentReport)
        var id: String {
            switch self {
            case .notice(let n): return "n\(n.id)"
            case .report(let r): return "r" + r.id
            }
        }
        var date: Date {
            switch self {
            case .notice(let n): return n.date
            case .report(let r): return r.date
            }
        }
    }
    var items: [Item] { (model.notices.map(Item.notice) + model.sentReports.map(Item.report)).sorted { $0.date < $1.date } }

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 10) {
                if items.isEmpty {
                    ContentUnavailableView("لا رسائل بعد", systemImage: "checkmark.seal",
                                           description: Text("هنا تصلك إعلانات Project M الرسمية، وردود المطوّر على بلاغاتك."))
                }
                ForEach(items) { it in
                    switch it {
                    case .notice(let n) where n.kind == "status":
                        // 2.9.2: a small system line, like a date chip
                        Label(n.text, systemImage: "info.circle").font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                            .padding(.horizontal, 10).padding(.vertical, 4).background(Material.thinMaterial, in: .capsule)
                            .frame(maxWidth: .infinity)
                    case .notice(let n):
                        bubble(n.text, date: n.date, title: n.kind == "reply" ? String(localized: "رد على بلاغك") : String(localized: "إعلان"), mine: false,
                               quote: n.kind == "reply" ? quote(n.reportId) : nil)
                    case .report(let r):
                        bubble(r.text, date: r.date, title: r.kind == "user" ? String(localized: "بلاغ عن @\(String(describing: r.target ?? ""))") : String(localized: "بلاغ مشكلة"), mine: true, status: r.status)
                    }
                }
            }.padding()
        }
        .navigationTitle("رسائل Project M")
        .onAppear { model.markNoticesSeen() }
        .onChange(of: model.notices.count) { model.markNoticesSeen() }
        .task { await model.fetchNotices(); await model.fetchReportStatuses() }
        .refreshable { await model.fetchNotices(); await model.fetchReportStatuses() }
    }

    /// 2.9.2: which report a reply answers (its title and first line).
    func quote(_ reportId: String?) -> (String, String)? {
        guard let r = model.sentReports.first(where: { $0.id == reportId }) else { return nil }
        return (r.kind == "user" ? String(localized: "بلاغك عن @\(String(describing: r.target ?? ""))") : String(localized: "بلاغك"), r.text.split(separator: "\n").first.map(String.init) ?? "")
    }

    static func statusColor(_ s: String?) -> Color {
        switch s ?? "new" {
        case "progress": return .orange
        case "solved": return .green
        case "rejected": return .red
        case "closed": return .gray
        default: return .blue
        }
    }

    func bubble(_ text: String, date: Date, title: String, mine: Bool, quote: (String, String)? = nil, status: String? = nil) -> some View {
        HStack {
            if mine { Spacer(minLength: 40) }
            VStack(alignment: mine ? .trailing : .leading, spacing: 4) {
                VStack(alignment: .leading, spacing: 4) {
                    Label(title, systemImage: mine ? "paperplane" : "checkmark.seal.fill").font(Theme.plex("SemiBold", 12)).foregroundStyle(mine ? Color.white.opacity(0.85) : Theme.accent)
                    if let quote {
                        HStack(spacing: 6) {
                            RoundedRectangle(cornerRadius: 2).fill(Theme.accent).frame(width: 3)
                            VStack(alignment: .leading, spacing: 1) {
                                Text(quote.0).font(Theme.plex("SemiBold", 11)).foregroundStyle(Theme.accent)
                                Text(quote.1).font(Theme.plex("Regular", 12)).lineLimit(2).foregroundStyle(.secondary)
                            }
                        }
                        .padding(6).frame(maxWidth: .infinity, alignment: .leading)
                        .background(Theme.accent.opacity(0.12), in: .rect(cornerRadius: 8))
                    }
                    Text(text).font(Theme.plex("Regular", 15))
                    Text(date.formatted(date: .abbreviated, time: .shortened)).font(Theme.plex("Regular", 11)).opacity(0.7)
                }
                .padding(12)
                .foregroundStyle(mine ? Color.white : Color.primary)
                .background(mine ? AnyShapeStyle(Theme.accent.gradient) : AnyShapeStyle(Material.thinMaterial), in: .rect(cornerRadius: 18))
                if mine {
                    // 2.9.2: the report's current status under the bubble, like delivery ticks
                    Label(ReportStatus.name(status), systemImage: ReportStatus.icon(status))
                        .font(Theme.plex("SemiBold", 11)).foregroundStyle(Self.statusColor(status))
                        .padding(.horizontal, 8).padding(.vertical, 3)
                        .background(Self.statusColor(status).opacity(0.15), in: .capsule)
                }
            }
            if !mine { Spacer(minLength: 40) }
        }
    }
}

extension UIImage {
    func shrunk(maxSide: CGFloat) -> UIImage {
        let s = max(size.width, size.height)
        guard s > maxSide else { return self }
        let k = maxSide / s
        let sz = CGSize(width: size.width * k, height: size.height * k)
        return UIGraphicsImageRenderer(size: sz).image { _ in draw(in: CGRect(origin: .zero, size: sz)) }
    }
}
