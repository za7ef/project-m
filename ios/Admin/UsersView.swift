// Copyright © 2026 za7ef
import SwiftUI

struct UsersView: View {
    @Environment(AdminModel.self) private var model
    @State private var q = ""
    @State private var filter = ""
    @State private var users: [[String: Any]] = []

    var body: some View {
        NavigationStack {
            // 1.2.1: one structure for empty and filled: chips under the title, then the list (empty state as an overlay)
            VStack(spacing: 0) {
                FilterChips(items: [("", String(localized: "الكل")), ("online", String(localized: "متصل")), ("suspended", String(localized: "موقوف")), ("banned", String(localized: "محظور")),
                                    ("restricted", String(localized: "مقيّد")), ("rename", String(localized: "تغيير المعرّف"))], selection: $filter)
                List {
                    ErrorRow()
                    Section {
                        ForEach(users.indices, id: \.self) { i in
                            let u = users[i]
                            NavigationLink { UserDetailView(username: u["username"] as? String ?? "") } label: { UserRow(u: u) }
                        }
                    }
                }
                .contentMargins(.top, 4, for: .scrollContent)
                .overlay {
                    if users.isEmpty && model.error == nil {
                        ContentUnavailableView(q.isEmpty ? String(localized: "لا حسابات هنا") : String(localized: "لا نتائج"), systemImage: q.isEmpty ? "person.2.slash" : "magnifyingglass",
                                               description: Text(q.isEmpty ? String(localized: "لا توجد حسابات بهذه التصفية.") : String(localized: "لا يوجد معرّف يطابق البحث.")))
                    }
                }
            }
            .navigationTitle("الحسابات")
            .searchable(text: $q, placement: .navigationBarDrawer(displayMode: .always), prompt: String(localized: "بحث بالمعرّف"))
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
            .task(id: q + "|" + filter) {
                try? await Task.sleep(for: .milliseconds(300))
                let qq = q.lowercased().addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
                users = (await model.run("GET", "/users?q=\(qq)&filter=\(filter)"))?["users"] as? [[String: Any]] ?? users
            }
        }
    }
}

struct UserRow: View {
    let u: [String: Any]
    var body: some View {
        HStack {
            Circle().fill(u["online"] as? Bool == true ? Color.green : Color.gray.opacity(0.4)).frame(width: 9, height: 9)
            VStack(alignment: .leading) {
                Text("@" + (u["username"] as? String ?? "")).environment(\.layoutDirection, .leftToRight)
                Text("انضم \(dateText(u["createdAt"]))").font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            if let st = u["state"] as? String { Text(st == "banned" ? String(localized: "محظور") : String(localized: "موقوف")).font(.caption.bold()).foregroundStyle(.red) }
            else if u["restrictions"] is [String: Any] { Text("مقيّد").font(.caption.bold()).foregroundStyle(.orange) }
            if u["mustRename"] as? Bool == true { Image(systemName: "character.cursor.ibeam").foregroundStyle(.orange) }
        }
    }
}

/// Durations offered for bans, suspensions and restrictions (hours). nil = permanent / no end.
let durations: [(String, Int?)] = [(String(localized: "ساعة"), 1), (String(localized: "24 ساعة"), 24), (String(localized: "7 أيام"), 168), (String(localized: "30 يومًا"), 720), (String(localized: "مخصّص"), -1), (String(localized: "دائم"), nil)]
let restrictionNames: [(String, String)] = [
    ("dm_strangers", String(localized: "مراسلة من ليسوا في جهات اتصاله")), ("add_contacts", String(localized: "إضافة جهات اتصال جديدة")),
    ("create_groups", String(localized: "إنشاء مجموعات")), ("post_status", String(localized: "نشر التحديثات")), ("calls", String(localized: "المكالمات")), ("media", String(localized: "إرسال الوسائط والملفات")),
]

struct DurationPicker: View {
    let title: String
    let allowPermanent: Bool
    @Binding var choice: Int
    @Binding var customHours: Int
    var body: some View {
        Picker(title, selection: $choice) {
            ForEach(durations.indices, id: \.self) { i in
                if allowPermanent || durations[i].1 != nil { Text(durations[i].0).tag(i) }
            }
        }
        if durations[choice].1 == -1 {
            Stepper("المدة: \(customHours < 48 ? "\(customHours) ساعة" : "\(customHours / 24) يوم")", value: $customHours,
                    in: 1...8760, step: customHours < 48 ? 1 : 24)
        }
    }
}
func hoursFor(_ choice: Int, _ custom: Int) -> Int? { durations[choice].1 == -1 ? custom : durations[choice].1 }

struct UserDetailView: View {
    @Environment(AdminModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let username: String
    @State private var u: [String: Any] = [:]
    @State private var confirm: String?
    @State private var reason = ""
    @State private var banChoice = 5
    @State private var suspendChoice = 2
    @State private var customHours = 72
    @State private var flags: Set<String> = []
    @State private var restrictChoice = 5
    @State private var restrictHours = 72

    var state: String? { u["state"] as? String }
    var restrictions: [String: Any]? { u["restrictions"] as? [String: Any] }

    var body: some View {
        List {
            ErrorRow()
            Section {
                LabeledContent("المعرّف") { Text("@" + username).environment(\.layoutDirection, .leftToRight) }
                LabeledContent("المعرّف الداخلي") { Text(u["uid"] as? String ?? "—").font(.caption.monospaced()).textSelection(.enabled) }
                LabeledContent("الحالة") { Text(stateText).foregroundStyle(state == nil ? Color.primary : .red) }
                if let r = u["stateReason"] as? String { LabeledContent("السبب") { Text(r) } }
                if state != nil { LabeledContent("منذ") { Text(dateText(u["stateAt"])) } }
                LabeledContent("متصل") { Text(u["online"] as? Bool == true ? String(localized: "الآن") : relText(u["lastSeen"])) }
                LabeledContent("انضم") { Text(dateText(u["createdAt"])) }
                LabeledContent("جهات الاتصال") { Text("\(u["contacts"] as? Int ?? 0)") }
                LabeledContent("المجموعات") { Text("\(u["groups"] as? Int ?? 0)") }
                LabeledContent("رسائل بانتظاره") { Text("\(u["pending"] as? Int ?? 0)") }
                LabeledContent("مرفقات معلّقة") { Text((u["storage"] as? Int ?? 0).bytes) }
                LabeledContent("نسخة احتياطية") { Text(u["hasBackup"] as? Bool == true ? String(localized: "موجودة (مشفّرة)") : String(localized: "لا")) }
                LabeledContent("بلاغات عنه") { Text("\(u["reports"] as? Int ?? 0)") }
                LabeledContent("بصمة الجهاز") { Text(u["deviceKnown"] as? Bool == true ? String(localized: "معروفة (يُحظر الجهاز مع الحظر الدائم)") : String(localized: "غير معروفة بعد")) }
            }

            if state != nil {
                Section {
                    Button(state == "banned" ? String(localized: "إلغاء الحظر") : String(localized: "إلغاء الإيقاف")) { act(state == "banned" ? "unban" : "unsuspend") }
                }
            } else {
                Section {
                    TextField("السبب (يظهر للمستخدم)", text: $reason, axis: .vertical)
                    DurationPicker(title: String(localized: "مدة الحظر"), allowPermanent: true, choice: $banChoice, customHours: $customHours)
                    Button("حظر", role: .destructive) { confirm = "ban" }
                } header: { Text("الحظر") } footer: {
                    Text("يُمنع الحساب من الدخول وتُقطع اتصالاته فورًا، ويرى رسالة «تم حظر هذا الحساب» مع السبب والمدة المتبقية. الحظر الدائم يمنع أيضًا إنشاء حساب جديد من نفس الجهاز، ويبقى المعرّف محجوزًا.")
                }
                Section("إيقاف مؤقت") {
                    DurationPicker(title: String(localized: "مدة الإيقاف"), allowPermanent: false, choice: $suspendChoice, customHours: $customHours)
                    Button("إيقاف مؤقت") { confirm = "suspend" }
                }
            }

            Section {
                ForEach(restrictionNames, id: \.0) { f in
                    Toggle(f.1, isOn: Binding(get: { flags.contains(f.0) }, set: { if $0 { flags.insert(f.0) } else { flags.remove(f.0) } }))
                }
                DurationPicker(title: String(localized: "مدة القيود"), allowPermanent: true, choice: $restrictChoice, customHours: $restrictHours)
                Button("تطبيق القيود") { restrict() }.disabled(flags.isEmpty)
                if restrictions != nil { Button("إزالة كل القيود", role: .destructive) { act("unrestrict") } }
            } header: { Text("تقييد جزئي") } footer: {
                if let r = restrictions {
                    Text("مطبّق الآن" + ((r["until"] as? Double).map { " حتى \(dateText($0))" } ?? String(localized: " بلا مدة")) + String(localized: ". يدخل حسابه عاديًا، لكن الميزات المحددة تُرفض من الخادم."))
                } else { Text("يدخل حسابه عاديًا، لكن الميزات المحددة تُرفض من الخادم ويرى سبب الرفض.") }
            }

            Section("أخرى") {
                Button(u["mustRename"] as? Bool == true ? String(localized: "بانتظار تغيير المعرّف…") : String(localized: "إلزامه بتغيير المعرّف")) { confirm = "force-rename" }
                    .disabled(u["mustRename"] as? Bool == true)
                Button("حذف الحساب نهائيًا", role: .destructive) { confirm = "delete" }
            }
        }
        .navigationTitle("@" + username)
        .task { await load() }
        .refreshable { await load() }
        .confirmationDialog(confirmTitle, isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }), titleVisibility: .visible) {
            Button("تأكيد", role: .destructive) { if let c = confirm { act(c) } }
        }
    }

    var stateText: String {
        let until = u["stateUntil"] as? Double
        switch state {
        case "suspended": return "موقوف حتى \(dateText(until))"
        case "banned": return until == nil ? "محظور نهائيًا" : "محظور حتى \(dateText(until))"
        default: return restrictions == nil ? String(localized: "نشِط") : String(localized: "نشِط مع قيود")
        }
    }
    func durText(_ h: Int?) -> String { h.map { $0 < 48 ? "\($0) ساعة" : "\($0 / 24) يوم" } ?? String(localized: "نهائيًا") }
    var confirmTitle: String {
        switch confirm {
        case "suspend": "إيقاف @\(username) لمدة \(durText(hoursFor(suspendChoice, customHours)))؟ ينقطع اتصاله فورًا."
        case "ban": "حظر @\(username) \(hoursFor(banChoice, customHours) == nil ? "نهائيًا" : "لمدة " + durText(hoursFor(banChoice, customHours)))؟"
        case "force-rename": "إلزام @\(username) بتغيير معرّفه؟ يظهر له طلب إلزامي، ويُعفى من مهلة 14 يومًا."
        case "delete": "حذف @\(username) وكل بياناته من الخادم نهائيًا؟ يُحجز المعرّف 14 يومًا."
        default: ""
        }
    }

    func load() async {
        if let r = await model.run("GET", "/users/\(username)") {
            u = r
            flags = Set((r["restrictions"] as? [String: Any])?["flags"] as? [String] ?? [])
        }
    }
    func act(_ a: String) {
        var body: [String: Any] = [:]
        let r = reason.trimmingCharacters(in: .whitespacesAndNewlines)
        if a == "ban" { if let h = hoursFor(banChoice, customHours) { body["hours"] = h }; if !r.isEmpty { body["reason"] = r } }
        if a == "suspend" { body["hours"] = hoursFor(suspendChoice, customHours) ?? 24; if !r.isEmpty { body["reason"] = r } }
        let payload = body
        Task {
            let res = await model.run("POST", "/users/\(username)/\(a)", payload)
            if a == "delete", res != nil { dismiss() } else if let res { u = res; if a == "unrestrict" { flags = [] } }
        }
    }
    func restrict() {
        var body: [String: Any] = ["flags": Array(flags)]
        if let h = hoursFor(restrictChoice, restrictHours) { body["hours"] = h }
        let payload = body
        Task { if let res = await model.run("POST", "/users/\(username)/restrict", payload) { u = res } }
    }
}

struct BannedView: View {
    @Environment(AdminModel.self) private var model
    @State private var list: [[String: Any]] = []
    var body: some View {
        List {
            ErrorRow()
            ForEach(list.indices, id: \.self) { i in
                let b = list[i]
                let name = b["username"] as? String ?? ""
                NavigationLink { UserDetailView(username: name) } label: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("@" + name).environment(\.layoutDirection, .leftToRight)
                        Text(b["reason"] as? String ?? String(localized: "بلا سبب")).font(.callout)
                        Text("منذ \(dateText(b["at"]))" + ((b["until"] as? Double).map { " · حتى \(dateText($0))" } ?? String(localized: " · نهائي")))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
                .swipeActions {
                    Button("إلغاء الحظر") { Task { _ = await model.run("POST", "/users/\(name)/unban"); await load() } }.tint(.green)
                }
            }
            if list.isEmpty { Text("لا يوجد محظورون").foregroundStyle(.secondary) }
        }
        .navigationTitle("المحظورون")
        .task { await load() }
        .refreshable { await load() }
    }
    func load() async { list = (await model.run("GET", "/banned"))?["banned"] as? [[String: Any]] ?? list }
}
