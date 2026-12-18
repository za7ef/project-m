// Copyright © 2026 za7ef
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct OnboardingView: View {
    enum Mode: Hashable { case signUp, login }

    @Environment(AppModel.self) private var model
    @State private var mode: Mode = .signUp
    @State private var username = ""      // private login name
    @State private var handle = ""        // public @handle (sign-up step 2)
    @State private var nickname = ""
    @State private var invite = ""        // 2.9: only when the server asks for an invite code
    @State private var step = 1
    @State private var handleFree: Bool?
    @State private var checkTask: Task<Void, Never>?
    @State private var password = ""
    @State private var confirm = ""
    @State private var busy = false
    @State private var accepted = false
    @State private var restoreFile: Data?
    @State private var restoreName: String?
    @State private var pickFile = false

    var nameOK: Bool { username.range(of: AppModel.loginRegex, options: .regularExpression) != nil }
    var nameHint: String? {
        if username.isEmpty { return nil }
        if username.range(of: "^[a-z0-9_.]*$", options: .regularExpression) == nil { return String(localized: "المسموح: حروف إنجليزية صغيرة وأرقام والنقطة والشرطة السفلية (_) فقط.") }
        if username.count < 3 { return String(localized: "اسم الدخول 3 أحرف على الأقل.") }
        if username.count > 32 { return String(localized: "اسم الدخول 32 حرفًا كحد أقصى.") }
        return nil
    }
    var shownHandle: String { handle.isEmpty ? String(localized: "المعرّف") : handle }
    var handleOK: Bool { handle.range(of: AppModel.handleRegex, options: .regularExpression) != nil }
    var handleHint: (String, Bool) {
        if handle.isEmpty { return (String(localized: "من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _"), false) }
        if !handleOK { return (String(localized: "المعرّف من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _ فقط."), true) }
        // 2.11: offensive or reserved handles (the server enforces the same list)
        switch NameFilter.checkHandle(handle) {
        case .reserved: return (String(localized: "هذا المعرّف محجوز ولا يمكن استخدامه."), true)
        case .offensive: return (String(localized: "هذا الاسم غير مسموح لأنه يحتوي على كلمة مسيئة."), true)
        case nil: break
        }
        if handleFree == false { return (String(localized: "هذا المعرّف محجوز أو مستخدم."), true) }
        if handle == username { return (String(localized: "يُفضَّل أن يختلف المعرّف عن اسم الدخول، حتى لا يعرف أحد نصف بيانات دخولك."), false) }
        if handleFree == true { return (String(localized: "المعرّف متاح ✓"), false) }
        return ("", false)
    }
    var passwordHint: String? {
        guard mode == .signUp else { return nil }
        if !confirm.isEmpty && confirm != password { return String(localized: "كلمتا المرور غير متطابقتين.") }
        return nil
    }
    var valid: Bool {
        switch mode {
        case .signUp: step == 1
            ? nameOK && PasswordPolicy.acceptable(password) && confirm == password && accepted
            : handleOK && handleFree != false && NameFilter.checkHandle(handle) == nil && !NameFilter.textBad(nickname)
        case .login: nameOK && !password.isEmpty
        }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 22) {
                    Image(systemName: "lock.shield.fill")
                        .font(.system(size: 64)).foregroundStyle(Theme.accent.gradient)
                        .padding(28).glassEffect(.regular, in: .circle)
                        .padding(.top, 30)
                    Text("Wasm Chat").font(Theme.plex("Bold", 34))
                    Text("رسائل مشفّرة من طرف لطرف على خادم خاص. لا يستطيع الخادم قراءة أي رسالة.")
                        .multilineTextAlignment(.center).foregroundStyle(.secondary)

                    Picker("", selection: $mode.animation(.smooth)) {
                        Text("إنشاء حساب").tag(Mode.signUp)
                        Text("تسجيل الدخول").tag(Mode.login)
                    }
                    .pickerStyle(.segmented)
                    .onChange(of: mode) { model.lastError = nil; confirm = ""; step = 1 }

                    if mode == .signUp && step == 2 {
                        VStack(spacing: 12) {
                            field(String(localized: "المعرّف العام"), text: $handle, placeholder: String(localized: "@اسم_المستخدم"), content: .nickname)
                                .onChange(of: handle) { _, v in
                                    let l = v.lowercased().replacingOccurrences(of: " ", with: "").replacingOccurrences(of: "@", with: "")
                                    if l != v { handle = l; return }
                                    handleFree = nil
                                    checkTask?.cancel()
                                    guard handleOK else { return }
                                    checkTask = Task {
                                        try? await Task.sleep(for: .milliseconds(450))
                                        if Task.isCancelled { return }
                                        let free = await model.handleAvailable(l)
                                        if !Task.isCancelled && l == handle { handleFree = free }
                                    }
                                }
                            hint(handleHint.0, error: handleHint.1)
                            Text("المعرّف هو ما يبحث به الآخرون لإضافتك، ويظهر بصيغة @\(shownHandle). يمكن تغييره لاحقًا مرة كل 14 يومًا. اسم الدخول لا يظهر لأحد.")
                                .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).frame(maxWidth: .infinity, alignment: .leading)
                            VStack(alignment: .leading, spacing: 6) {
                                Text("اللقب (اختياري)").font(Theme.plex("Medium", 13)).foregroundStyle(.secondary)
                                TextField("مثل: محمد 🌙", text: $nickname)
                                    .onChange(of: nickname) { _, v in if v.count > Profile.maxName { nickname = String(v.prefix(Profile.maxName)) } }
                                    .padding(14)
                                    .glassEffect(.regular.interactive(), in: .rect(cornerRadius: 18))
                                if NameFilter.textBad(nickname) { hint(String(localized: "الاسم أو الحالة تحتوي على كلمة غير مسموحة."), error: true) }
                                Text("يظهر لجهات اتصالك فقط. الصورة والحالة من الإعدادات بعد إنشاء الحساب.")
                                    .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                            }
                            if model.inviteNeeded || !invite.isEmpty {
                                field(String(localized: "رمز الدعوة"), text: $invite, placeholder: "XXXXXXXX")
                            }
                            Button("رجوع") { step = 1; model.lastError = nil }.font(Theme.plex("Regular", 14))
                        }
                    } else {
                    VStack(spacing: 12) {
                        field(String(localized: "اسم الدخول"), text: $username, placeholder: "a-z 0-9 _ .")
                            .onChange(of: username) { _, v in
                                let l = v.lowercased().replacingOccurrences(of: " ", with: "")
                                if l != v { username = l }
                            }
                        if mode == .signUp {
                            hint(nameHint ?? String(localized: "اسم خاص للدخول فقط، لا يراه أحد غيرك. من 3 إلى 32 حرفًا."), error: nameHint != nil)
                        }
                        field(String(localized: "كلمة المرور"), text: $password, placeholder: "••••••••", secure: true,
                              content: mode == .signUp ? .newPassword : .password)
                        if mode == .signUp {
                            PasswordStrengthView(password: password)
                            field(String(localized: "تأكيد كلمة المرور"), text: $confirm, placeholder: "••••••••", secure: true, content: .newPassword)
                            if let h = passwordHint { hint(h, error: true) }
                        }
                    }

                    if mode == .signUp {
                        Label {
                            Text("لا يمكن استعادة كلمة المرور إذا نُسيت. هي وحدها تفتح مفاتيح التشفير والنسخة الاحتياطية، ولا يملك الخادم أي نسخة منها. نسيانها يعني فقدان الحساب والمحادثات نهائيًا.")
                        } icon: { Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange) }
                        .font(Theme.plex("Regular", 13))
                        .padding(14)
                        .glassEffect(.regular, in: .rect(cornerRadius: 18))

                        HStack(spacing: 16) {
                            NavigationLink("سياسة الاستخدام") { PolicyView(kind: .terms) }
                            NavigationLink("سياسة الخصوصية") { PolicyView(kind: .privacy) }
                        }.font(Theme.plex("Medium", 14))
                        Toggle("الموافقة على سياسة الاستخدام وسياسة الخصوصية", isOn: $accepted)
                            .font(Theme.plex("Regular", 14))
                    }

                    if mode == .login {
                        Button { pickFile = true } label: {
                            Label(restoreName.map { String(localized: "سيُستعاد من: \(String(describing: $0))") } ?? String(localized: "استعادة من ملف"), systemImage: "doc.badge.arrow.up")
                        }
                        .buttonStyle(.glass)
                        if restoreName != nil {
                            Button("إلغاء الملف واستخدام نسخة الخادم") { restoreFile = nil; restoreName = nil }
                                .font(Theme.plex("Regular", 13))
                        }
                        Text("الحسابات المنشأة قبل الإصدار 2.3: اسم الدخول هو اسم المستخدم الأصلي.")
                            .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                    }
                    }

                    if let e = model.lastError {
                        Text(e).foregroundStyle(.red).font(Theme.plex("Regular", 14)).multilineTextAlignment(.center)
                    }
                    Button {
                        busy = true
                        Task {
                            if mode == .signUp && step == 1 { model.lastError = nil; step = 2 }
                            else if mode == .signUp { await model.signUp(login: username, username: handle, password: password, nickname: nickname, invite: invite) }
                            else { await model.login(login: username, password: password, restoreFile: restoreFile) }
                            busy = false
                        }
                    } label: {
                        Group {
                            if busy { ProgressView() }
                            else { Text(mode == .login ? String(localized: "تسجيل الدخول") : step == 1 ? String(localized: "التالي") : String(localized: "إنشاء الحساب")).font(Theme.plex("SemiBold", 17)) }
                        }
                        .frame(maxWidth: .infinity, minHeight: 30)
                    }
                    .buttonStyle(.glassProminent)
                    .disabled(!valid || busy)
                    Text(mode == .signUp
                         ? String(localized: "تُنشأ مفاتيح التشفير على هذا الجهاز، وتُحفظ على الخادم نسخة مشفّرة منها بكلمة المرور.")
                         : String(localized: "يستعيد تسجيل الدخول جهات الاتصال ومفاتيح التشفير، والمحادثات إذا كان النسخ الاحتياطي مفعّلًا."))
                        .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                .padding(24)
            }
            .fileImporter(isPresented: $pickFile, allowedContentTypes: [.data]) { result in
                guard case .success(let url) = result else { return }
                let ok = url.startAccessingSecurityScopedResource()
                defer { if ok { url.stopAccessingSecurityScopedResource() } }
                if let d = try? Data(contentsOf: url), BackupFile.unwrap(d) != nil {
                    restoreFile = d; restoreName = url.lastPathComponent; model.lastError = nil
                } else {
                    model.lastError = String(localized: "الملف ليس نسخة احتياطية من Wasm Chat.")
                }
            }
        }
    }

    func hint(_ text: String, error: Bool) -> some View {
        Text(text)
            .font(Theme.plex("Regular", 12))
            .foregroundStyle(error ? Color.red : Color.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
    }

    func field(_ title: String, text: Binding<String>, placeholder: String, secure: Bool = false,
               content: UITextContentType = .username) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(Theme.plex("Medium", 13)).foregroundStyle(.secondary)
            Group {
                if secure { SecureField(placeholder, text: text) } else { TextField(placeholder, text: text).keyboardType(.asciiCapable) }
            }
            .textContentType(content)
            .textInputAutocapitalization(.never).autocorrectionDisabled()
            .environment(\.layoutDirection, .leftToRight)
            .padding(14)
            .glassEffect(.regular.interactive(), in: .rect(cornerRadius: 18))
        }
    }
}
