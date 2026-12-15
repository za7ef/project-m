// Copyright © 2026 za7ef
import SwiftUI

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var confirmDelete = false
    @State private var confirmLogout = false
    @State private var showPassword = false

    @State private var showMyQR = false   // 2.10.20
    var body: some View {
        NavigationStack {
            List {
                if let s = model.secrets {
                    Section {
                        NavigationLink { ProfileEditView() } label: {
                        HStack(spacing: 14) {
                            PeerAvatar(peer: s.username, size: 60)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(model.displayName(s.username)).font(Theme.plex("SemiBold", 20))
                                Text("@" + s.username).font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
                                if let st = model.status(s.username) {
                                    Text(st).font(Theme.plex("Regular", 13)).foregroundStyle(.secondary).lineLimit(1)
                                }
                                Label(model.connected ? String(localized: "متصل") : String(localized: "غير متصل"), systemImage: model.connected ? "checkmark.circle.fill" : "xmark.circle")
                                    .font(Theme.plex("Regular", 13)).foregroundStyle(model.connected ? .green : .secondary)
                            }
                        }.padding(.vertical, 6)
                        }
                    } footer: { Text("اضغط لتعديل الصورة واللقب والحالة.") }
                }
                if model.suggestSeparateHandle {
                    Section {
                        VStack(alignment: .leading, spacing: 8) {
                            Label("معرّفك العام هو نفسه اسم الدخول", systemImage: "person.badge.shield.checkmark").font(Theme.plex("SemiBold", 15))
                            Text("أي شخص يعرف معرّفك يعرف نصف بيانات دخولك. يُفضَّل اختيار معرّف عام مختلف، ويبقى اسم الدخول كما هو.")
                                .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary)
                            HStack {
                                NavigationLink("اختيار معرّف جديد") { HandleChangeView() }.buttonStyle(.glassProminent)
                                Button("لاحقًا") { model.dismissHandlePrompt() }.buttonStyle(.glass)
                            }
                        }.padding(.vertical, 4)
                    }
                }
                Section {
                    NavigationLink { HandleChangeView() } label: {
                        LabeledContent { Text("@" + (model.secrets?.username ?? "")).environment(\.layoutDirection, .leftToRight) } label: {
                            Label("المعرّف العام", systemImage: "at")
                        }
                    }
                    Button { showMyQR = true } label: { Label("رمز QR الخاص بي", systemImage: "qrcode") }   // 2.10.20
                    LabeledContent {
                        Text(model.loginName ?? "").environment(\.layoutDirection, .leftToRight).foregroundStyle(.secondary)
                    } label: { Label("اسم الدخول", systemImage: "person.text.rectangle") }
                } header: { Text("الهوية") } footer: {
                    Text("المعرّف يبحث به الآخرون لإضافتك. اسم الدخول لا يظهر إلا لك هنا، ويُستخدم مع كلمة المرور لتسجيل الدخول.")
                }
                Section {
                    NavigationLink { BackupView() } label: { Label("النسخ الاحتياطي", systemImage: "externaldrive.badge.icloud") }
                        .disabled(model.secrets?.vaultKey == nil)
                    Button { showPassword = true } label: {
                        Label(model.secrets?.vaultKey == nil ? String(localized: "تعيين كلمة مرور") : String(localized: "تغيير كلمة المرور"), systemImage: "key.horizontal")
                    }
                } header: { Text("الحساب") } footer: {
                    if model.secrets?.vaultKey == nil {
                        Text("هذا الحساب أُنشئ دون كلمة مرور. عيّن كلمة مرور لتتمكن من تسجيل الدخول لاحقًا واستعادة جهات الاتصال والمحادثات.")
                    }
                }
                Section {
                    NavigationLink { AppearanceSettingsView() } label: { Label("المظهر", systemImage: "paintpalette") }
                    NavigationLink { PrivacySettingsView() } label: { Label("الخصوصية", systemImage: "hand.raised.fill") }
                    NavigationLink { ChatsSettingsView() } label: { Label("المحادثات", systemImage: "bubble.left.and.bubble.right") }
                }
                Section("الأمان") {
                    Label("تشفير من طرف لطرف: X3DH + Double Ratchet", systemImage: "lock.fill")
                    Label("المفاتيح الخاصة محفوظة في سلسلة المفاتيح على هذا الجهاز فقط", systemImage: "key.fill")
                }.font(Theme.plex("Regular", 14))
                // 2.9
                Section("المساعدة") {
                    NavigationLink { OfficialNoticesView() } label: {
                        Label("رسائل Project M", systemImage: "checkmark.seal").badge(model.unreadNotices)
                    }
                    NavigationLink { ReportFormView(kind: "problem") } label: { Label("الإبلاغ عن مشكلة", systemImage: "ladybug") }
                }
                Section {
                    NavigationLink { AboutView() } label: { Label("حول التطبيق", systemImage: "info.circle") }
                    NavigationLink { PolicyView(kind: .terms) } label: { Label("سياسة الاستخدام", systemImage: "doc.text") }
                    NavigationLink { PolicyView(kind: .privacy) } label: { Label("سياسة الخصوصية", systemImage: "hand.raised") }
                }
                Section {
                    Button("تسجيل الخروج") { confirmLogout = true }
                        .disabled(model.secrets?.vaultKey == nil)
                } footer: {
                    if model.secrets?.vaultKey == nil { Text("عيّن كلمة مرور أولًا، وإلا لن يمكن الدخول إلى الحساب مرة أخرى.") }
                }
                Section {
                    Button("حذف الحساب", role: .destructive) { confirmDelete = true }
                } footer: {
                    Text("يحذف الحساب من الخادم وكل المحادثات والمفاتيح من هذا الجهاز نهائيًا.")
                }
            }
            .navigationTitle("الإعدادات")
            .scrollEdgeEffectStyle(.soft, for: .all)
            .sheet(isPresented: $showPassword) { PasswordSheet(hasPassword: model.secrets?.vaultKey != nil) }
            .sheet(isPresented: $showMyQR) { MyQRView() }
            .confirmationDialog("تسجيل الخروج؟", isPresented: $confirmLogout, titleVisibility: .visible) {
                Button("تسجيل الخروج", role: .destructive) { Task { await model.logout() } }
            } message: {
                Text(model.backupEnabled
                     ? String(localized: "تُرفع نسخة احتياطية مشفّرة أخيرة، ثم تُمسح البيانات من هذا الجهاز. يعيدها تسجيل الدخول بكلمة المرور.")
                     : String(localized: "النسخ الاحتياطي متوقف: ستُحذف المحادثات من هذا الجهاز ولن تعود. جهات الاتصال تعود عند تسجيل الدخول."))
            }
            .confirmationDialog("حذف الحساب نهائيًا؟", isPresented: $confirmDelete, titleVisibility: .visible) {
                Button("حذف", role: .destructive) { Task { await model.deleteAccount() } }
            }
        }
    }
}

struct PasswordSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let hasPassword: Bool
    @State private var old = ""
    @State private var new = ""
    @State private var confirm = ""
    @State private var busy = false
    @State private var error: String?

    var valid: Bool { (!hasPassword || !old.isEmpty) && new.count >= AppModel.minPasswordLength && new == confirm }

    var body: some View {
        NavigationStack {
            Form {
                if hasPassword {
                    SecureField("كلمة المرور الحالية", text: $old).textContentType(.password)
                }
                Section {
                    SecureField("كلمة المرور الجديدة", text: $new).textContentType(.newPassword)
                    SecureField("تأكيد كلمة المرور", text: $confirm).textContentType(.newPassword)
                } footer: {
                    VStack(alignment: .leading, spacing: 8) {
                        if !new.isEmpty && new.count < AppModel.minPasswordLength { Text("\(AppModel.minPasswordLength) أحرف على الأقل.").foregroundStyle(.red) }
                        if !confirm.isEmpty && confirm != new { Text("كلمتا المرور غير متطابقتين.").foregroundStyle(.red) }
                        if let error { Text(error).foregroundStyle(.red) }
                        Label("لا يمكن استعادة كلمة المرور إذا نُسيت؛ نسيانها يعني فقدان الحساب والمحادثات نهائيًا. تُسجَّل الأجهزة الأخرى خارج الحساب بعد التغيير.",
                              systemImage: "exclamationmark.triangle.fill")
                    }
                }
            }
            .environment(\.layoutDirection, L10n.direction)
            .navigationTitle(hasPassword ? String(localized: "تغيير كلمة المرور") : String(localized: "تعيين كلمة مرور"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy { ProgressView() } else {
                        Button("حفظ") {
                            busy = true
                            Task {
                                error = await model.changePassword(old: hasPassword ? old : nil, new: new)
                                busy = false
                                if error == nil { dismiss() }
                            }
                        }.disabled(!valid)
                    }
                }
            }
        }
    }
}

struct SafetyNumberView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let peer: String

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                PeerAvatar(peer: peer, size: 72)
                if let n = model.safetyNumber(for: peer) {
                    let groups = stride(from: 0, to: n.count, by: 5).map { i -> String in
                        let a = n.index(n.startIndex, offsetBy: i)
                        return String(n[a..<n.index(a, offsetBy: 5)])
                    }
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 4), spacing: 12) {
                        ForEach(Array(groups.enumerated()), id: \.offset) { Text($0.element) }
                    }
                    .font(.system(.title3, design: .monospaced))
                    .environment(\.layoutDirection, .leftToRight)
                    .padding(20)
                    .glassEffect(.regular, in: .rect(cornerRadius: 24))
                    Text("قارن هذا الرقم مع \(peer) وجهًا لوجه أو عبر مكالمة. إذا تطابق، فالمحادثة آمنة من أي طرف وسيط.")
                        .multilineTextAlignment(.center).foregroundStyle(.secondary)
                } else {
                    Text("يظهر رقم الأمان بعد أول رسالة متبادلة.").foregroundStyle(.secondary)
                }
                Spacer()
            }
            .padding(24)
            .navigationTitle("رقم الأمان")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("تم") { dismiss() } } }
        }
    }
}

struct AboutView: View {
    var body: some View {
        List {
            Section {
                VStack(spacing: 10) {
                    Image(systemName: "lock.shield.fill").font(.system(size: 54)).foregroundStyle(Theme.accent.gradient)
                        .padding(22).glassEffect(.regular, in: .circle)
                    Text("Project M").font(Theme.plex("Bold", 26))
                    Text("الإصدار \(AppInfo.version) (Build \(AppInfo.build))").foregroundStyle(.secondary)
                }.frame(maxWidth: .infinity).padding(.vertical, 10)
            }
            Section("عن التطبيق") {
                Text("تطبيق تواصل خاص بتشفير من طرف لطرف. تعمل الرسائل عبر خادم ذاتي الاستضافة لا يرى إلا بيانات مشفّرة. التشفير مبني على مواصفات X3DH وDouble Ratchet المنشورة علنًا، ومنفَّذ بالكامل بمكتبة CryptoKit المدمجة في iOS دون أي مكتبات خارجية.")
            }
            Section("المطوّر") {
                Link(destination: AppInfo.developerURL) { Label("github.com/za7ef", systemImage: "link") }
            }
            Section("الشكر والتراخيص") {
                Text("يعتمد التطبيق على أطر Apple المدمجة فقط (SwiftUI وCryptoKit وFoundation وSecurity). المواصفات المرجعية: X3DH وDouble Ratchet المنشورتان من Signal في الملك العام.")
            }
            Section { NavigationLink("سجل التشخيص") { CallDiagView() } }   // 2.10.9
            Section { Text("Copyright © 2026 za7ef").frame(maxWidth: .infinity).foregroundStyle(.secondary) }
        }
        .font(Theme.plex("Regular", 15))
        .navigationTitle("حول التطبيق")
    }
}


/// 2.10.9: the last call events with times (ringback, CallKit, audio session), to screenshot when a call misbehaves.
struct CallDiagView: View {
    @State private var lines = CallDiag.lines
    var body: some View {
        List {
            if lines.isEmpty { Text("لا توجد أحداث بعد.").foregroundStyle(.secondary) }
            ForEach(Array(lines.enumerated().reversed()), id: \.offset) { _, l in
                Text(l).font(.system(size: 11, design: .monospaced)).textSelection(.enabled)
                    .environment(\.layoutDirection, .leftToRight).frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .navigationTitle("سجل التشخيص")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu { 
                    Button("نسخ", systemImage: "doc.on.doc") { UIPasteboard.general.string = lines.joined(separator: "\n") }
                    Button("مسح", systemImage: "trash", role: .destructive) { CallDiag.clear(); lines = [] }
                } label: { Image(systemName: "ellipsis.circle") }
            }
        }
        .refreshable { lines = CallDiag.lines }
    }
}
