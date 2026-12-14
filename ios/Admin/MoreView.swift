// Copyright © 2026 za7ef
import SwiftUI

struct MoreView: View {
    @Environment(AdminModel.self) private var model
    var body: some View {
        NavigationStack {
            List {
                Section {
                    NavigationLink { BannedView() } label: { Label("المحظورون", systemImage: "nosign") }
                    NavigationLink { AnnouncementsView() } label: { Label("الإعلانات", systemImage: "megaphone") }
                    NavigationLink { RegistrationView() } label: { Label("التسجيل والدعوات", systemImage: "person.crop.circle.badge.plus") }
                }
                // 1.1: keep admin access across phones
                Section {
                    NavigationLink { MoveAdminView() } label: { Label("نقل الإدارة لجوال جديد", systemImage: "iphone.and.arrow.forward") }
                } header: { Text("مفتاح الإدارة") } footer: { Text("انقل الإدارة قبل تغيير جوالك؛ المفتاح لا يخرج من هذا الجوال ولا يمكن استرجاعه إذا ضاع.") }
                Section {
                    NavigationLink { AdminAboutView() } label: { Label("حول التطبيق", systemImage: "info.circle") }
                    NavigationLink { AdminPolicyView(terms: true) } label: { Label("سياسة الاستخدام", systemImage: "doc.text") }
                    NavigationLink { AdminPolicyView(terms: false) } label: { Label("سياسة الخصوصية", systemImage: "hand.raised") }
                }
                Section {
                    Button("قفل الآن") { model.lock() }
                }
            }
            .navigationTitle("المزيد")
        }
    }
}

struct AnnouncementsView: View {
    @Environment(AdminModel.self) private var model
    @State private var text = ""
    @State private var list: [[String: Any]] = []
    @State private var confirm = false

    var body: some View {
        List {
            ErrorRow()
            Section {
                TextField("مثل: نزل تحديث جديد، حدّث التطبيق من وسم", text: $text, axis: .vertical).lineLimit(3...10)
                Button("إرسال لكل المستخدمين") { confirm = true }.disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            } header: { Text("إعلان جديد") } footer: { Text("يصل لكل المستخدمين في «رسائل Project M». الإعلان نص عام غير مشفّر لأنه للجميع.") }
            Section("المرسلة") {
                ForEach(list.indices, id: \.self) { i in
                    VStack(alignment: .leading) {
                        Text(list[i]["text"] as? String ?? "")
                        Text(dateText(list[i]["ts"])).font(.caption).foregroundStyle(.secondary)
                    }
                    .swipeActions {
                        Button("حذف", role: .destructive) {
                            Task { _ = await model.run("DELETE", "/announcements/\(list[i]["id"] as? Int ?? 0)"); await load() }
                        }
                    }
                }
            }
        }
        .navigationTitle("الإعلانات")
        .task { await load() }
        .confirmationDialog("إرسال الإعلان لكل المستخدمين؟", isPresented: $confirm, titleVisibility: .visible) {
            Button("إرسال") {
                Task {
                    if await model.run("POST", "/announcements", ["text": text.trimmingCharacters(in: .whitespacesAndNewlines)]) != nil { text = "" }
                    await load()
                }
            }
        }
    }
    func load() async { list = (await model.run("GET", "/announcements"))?["announcements"] as? [[String: Any]] ?? list }
}

struct RegistrationView: View {
    @Environment(AdminModel.self) private var model
    @State private var mode = ""
    @State private var invites: [[String: Any]] = []

    var body: some View {
        List {
            ErrorRow()
            Section {
                Picker("التسجيل", selection: Binding(get: { mode }, set: { set($0) })) {
                    Text("مفتوح").tag("open"); Text("بدعوة").tag("invite"); Text("مغلق").tag("closed")
                }.pickerStyle(.segmented)
            } header: { Text("التسجيل") } footer: { Text("«بدعوة»: لا يُنشأ حساب جديد إلا برمز دعوة يُستخدم مرة واحدة. الحسابات الموجودة لا تتأثر.") }
            Section("رموز الدعوة") {
                Button("إنشاء رمز دعوة") { Task { _ = await model.run("POST", "/invites", ["count": 1]); await load() } }
                ForEach(invites.indices, id: \.self) { i in
                    let inv = invites[i]
                    let code = inv["code"] as? String ?? ""
                    HStack {
                        Text(code).font(.body.monospaced()).textSelection(.enabled)
                        Spacer()
                        if let by = inv["usedBy"] as? String { Text("استخدمه @\(by)").font(.caption).foregroundStyle(.secondary) }
                        else { ShareLink(item: "رمز الدعوة إلى Project M: \(code)") { Image(systemName: "square.and.arrow.up") } }
                    }
                    .swipeActions {
                        if inv["usedBy"] as? String == nil {
                            Button("حذف", role: .destructive) { Task { _ = await model.run("DELETE", "/invites/\(code)"); await load() } }
                        }
                    }
                }
            }
        }
        .navigationTitle("التسجيل والدعوات")
        .task { await load() }
    }
    func load() async {
        if let s = await model.run("GET", "/stats") { mode = s["registration"] as? String ?? "" }
        invites = (await model.run("GET", "/invites"))?["invites"] as? [[String: Any]] ?? invites
    }
    func set(_ m: String) {
        Task { if let r = await model.run("POST", "/registration", ["mode": m]) { mode = r["mode"] as? String ?? m } }
    }
}

struct AdminAboutView: View {
    var body: some View {
        List {
            Section {
                VStack(spacing: 10) {
                    Image(systemName: "shield.lefthalf.filled").font(.system(size: 54)).foregroundStyle(.indigo.gradient)
                        .padding(22).glassEffect(.regular, in: .circle)
                    Text("Project M Admin").font(.title.bold())
                    Text("الإصدار \(AdminInfo.version) (Build \(AdminInfo.build))").foregroundStyle(.secondary)
                }.frame(maxWidth: .infinity).padding(.vertical, 10)
            }
            Section("عن التطبيق") {
                Text("لوحة إدارة خادم Project M، لصاحب الخادم وحده. كل أمر إدارة موقّع بمفتاح داخل Secure Enclave في هذا الجوال، ولا يعمل إلا بعد Face ID. البلاغات تصل مشفّرة لمفتاح هذا الجوال، فلا يقرؤها الخادم. ولا يستطيع هذا التطبيق قراءة رسائل المستخدمين أو وسائطهم لأنها مشفّرة من طرف لطرف.")
            }
            Section("المطوّر") { Link(destination: AdminInfo.developerURL) { Label("github.com/za7ef", systemImage: "link") } }
            Section("الشكر والتراخيص") { Text("مبني بأطر Apple المدمجة فقط: SwiftUI وCryptoKit وLocalAuthentication وSecurity وVisionKit وCoreImage وFoundation.") }
            Section { Text("Copyright © 2026 za7ef").frame(maxWidth: .infinity).foregroundStyle(.secondary) }
        }
        .navigationTitle("حول التطبيق")
    }
}

struct AdminPolicyView: View {
    let terms: Bool
    static let termsText: [(String, String)] = [
        (String(localized: "الغرض"), String(localized: "Project M Admin أداة لإدارة خادم Project M، مخصّصة لمشغّل الخادم فقط، ولا تُوزَّع للعامة.")),
        (String(localized: "الصلاحيات"), String(localized: "تتيح الأداة: عرض إحصائيات الخادم وحالة النسخ الاحتياطية، والبحث عن الحسابات بالمعرّف، وإيقافها مؤقتًا أو حظرها أو حذفها أو إلزامها بتغيير المعرّف، ومراجعة البلاغات والرد عليها، وإرسال الإعلانات، والتحكم في التسجيل ورموز الدعوة.")),
        (String(localized: "الاستخدام المسؤول"), String(localized: "تُستخدم هذه الصلاحيات لتطبيق سياسة استخدام Project M فقط، وبعد التحقق من البلاغ. حذف الحساب نهائي ولا يمكن التراجع عنه.")),
        (String(localized: "الأمان"), String(localized: "مفتاح الإدارة مربوط بهذا الجوال وFace ID ولا يمكن استخراجه. يُنقل لجوال جديد من هذا الجوال فقط عبر «نقل الإدارة لجوال جديد» برمز QR. فقدان الجوال أو حذف التطبيق قبل النقل يعني فقدان المفتاح، ولا يُعاد الربط إلا بإعادة ضبط المفتاح من الخادم نفسه.")),
        (String(localized: "حدود المسؤولية"), String(localized: "تُقدَّم الأداة «كما هي» دون أي ضمانات. Copyright © 2026 za7ef.")),
    ]
    static let privacyText: [(String, String)] = [
        (String(localized: "ما يبقى على هذا الجوال"), String(localized: "مفتاح التوقيع (داخل Secure Enclave ولا يمكن استخراجه)، ومفتاح فك البلاغات (في سلسلة المفاتيح، لهذا الجهاز فقط، ويحتاج Face ID)، ونسخة نصية من ردودك على البلاغات.")),
        (String(localized: "ما يُرسل للخادم"), String(localized: "أوامر الإدارة مع توقيعها، والجزء العام من المفتاحين عند الربط أو النقل، والبلاغات بعد إعادة تشفيرها لمفتاح الجوال الجديد عند النقل، والردود مشفّرة لمفتاح المستخدم. الكاميرا تُستخدم لمسح رمز النقل فقط.")),
        (String(localized: "بيانات المستخدمين"), String(localized: "تعرض الأداة بيانات الحساب التي يحتاجها الخادم أصلًا (المعرّف، تاريخ الانضمام، آخر ظهور، عدد جهات الاتصال والمجموعات، المساحة). البلاغات تُفك على هذا الجوال فقط. لا يمكن الاطلاع على الرسائل أو الوسائط أو كلمات المرور أو أسماء الدخول.")),
        (String(localized: "التتبع"), String(localized: "لا تحليلات ولا تتبع ولا مكتبات خارجية. التحقق من التحديثات يتم عبر GitHub فقط.")),
    ]
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Text("آخر تحديث: 14 ديسمبر 2026 (الإصدار 1.0)").font(.footnote).foregroundStyle(.secondary)
                ForEach(terms ? Self.termsText : Self.privacyText, id: \.0) { s in
                    VStack(alignment: .leading, spacing: 6) {
                        Text(s.0).font(.headline)
                        Text(s.1).foregroundStyle(.secondary)
                    }
                }
            }.padding(20).frame(maxWidth: .infinity, alignment: .leading)
        }
        .navigationTitle(terms ? String(localized: "سياسة الاستخدام") : String(localized: "سياسة الخصوصية"))
    }
}
