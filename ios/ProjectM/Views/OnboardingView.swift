// Copyright © 2026 za7ef
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct OnboardingView: View {
    enum Mode: Hashable { case signUp, login }

    @Environment(AppModel.self) private var model
    @State private var mode: Mode = .signUp
    @State private var username = ""
    @State private var password = ""
    @State private var confirm = ""
    @State private var busy = false
    @State private var accepted = false
    @State private var restoreFile: Data?
    @State private var restoreName: String?
    @State private var pickFile = false

    var nameOK: Bool { username.range(of: "^[a-z0-9_]{3,24}$", options: .regularExpression) != nil }
    var nameHint: String? {
        if username.isEmpty { return nil }
        if username.range(of: "^[a-z0-9_]*$", options: .regularExpression) == nil { return "المسموح: حروف إنجليزية صغيرة وأرقام والشرطة السفلية (_) فقط." }
        if username.count < 3 { return "اسم المستخدم 3 أحرف على الأقل." }
        if username.count > 24 { return "اسم المستخدم 24 حرفًا كحد أقصى." }
        return nil
    }
    var passwordHint: String? {
        guard mode == .signUp else { return nil }
        if !password.isEmpty && password.count < AppModel.minPasswordLength { return "كلمة المرور \(AppModel.minPasswordLength) أحرف على الأقل." }
        if !confirm.isEmpty && confirm != password { return "كلمتا المرور غير متطابقتين." }
        return nil
    }
    var valid: Bool {
        switch mode {
        case .signUp: nameOK && password.count >= AppModel.minPasswordLength && confirm == password && accepted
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
                    Text("Project M").font(Theme.plex("Bold", 34))
                    Text("رسائل مشفّرة من طرف لطرف على خادم خاص. لا يستطيع الخادم قراءة أي رسالة.")
                        .multilineTextAlignment(.center).foregroundStyle(.secondary)

                    Picker("", selection: $mode.animation(.smooth)) {
                        Text("إنشاء حساب").tag(Mode.signUp)
                        Text("تسجيل الدخول").tag(Mode.login)
                    }
                    .pickerStyle(.segmented)
                    .onChange(of: mode) { model.lastError = nil; confirm = "" }

                    VStack(spacing: 12) {
                        field("اسم المستخدم", text: $username, placeholder: "a-z 0-9 _")
                            .onChange(of: username) { _, v in
                                let l = v.lowercased().replacingOccurrences(of: " ", with: "")
                                if l != v { username = l }
                            }
                        if mode == .signUp {
                            hint(nameHint ?? "من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _", error: nameHint != nil)
                        }
                        field("كلمة المرور", text: $password, placeholder: "••••••••", secure: true,
                              content: mode == .signUp ? .newPassword : .password)
                        if mode == .signUp {
                            field("تأكيد كلمة المرور", text: $confirm, placeholder: "••••••••", secure: true, content: .newPassword)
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
                            Label(restoreName.map { "سيُستعاد من: \($0)" } ?? "استعادة من ملف", systemImage: "doc.badge.arrow.up")
                        }
                        .buttonStyle(.glass)
                        if restoreName != nil {
                            Button("إلغاء الملف واستخدام نسخة الخادم") { restoreFile = nil; restoreName = nil }
                                .font(Theme.plex("Regular", 13))
                        }
                    }

                    if let e = model.lastError {
                        Text(e).foregroundStyle(.red).font(Theme.plex("Regular", 14)).multilineTextAlignment(.center)
                    }
                    Button {
                        busy = true
                        Task {
                            if mode == .signUp { await model.signUp(username: username, password: password) }
                            else { await model.login(username: username, password: password, restoreFile: restoreFile) }
                            busy = false
                        }
                    } label: {
                        Group {
                            if busy { ProgressView() }
                            else { Text(mode == .signUp ? "إنشاء الحساب" : "تسجيل الدخول").font(Theme.plex("SemiBold", 17)) }
                        }
                        .frame(maxWidth: .infinity, minHeight: 30)
                    }
                    .buttonStyle(.glassProminent)
                    .disabled(!valid || busy)
                    Text(mode == .signUp
                         ? "تُنشأ مفاتيح التشفير على هذا الجهاز، وتُحفظ على الخادم نسخة مشفّرة منها بكلمة المرور."
                         : "يستعيد تسجيل الدخول جهات الاتصال ومفاتيح التشفير، والمحادثات إذا كان النسخ الاحتياطي مفعّلًا.")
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
                    model.lastError = "الملف ليس نسخة احتياطية من Project M."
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
