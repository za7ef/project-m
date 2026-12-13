// Copyright © 2026 za7ef
import SwiftUI
import UIKit

struct OnboardingView: View {
    @Environment(AppModel.self) private var model
    @State private var server = ""
    @State private var username = ""
    @State private var busy = false
    @State private var accepted = false

    var valid: Bool {
        username.range(of: "^[a-z0-9_]{3,24}$", options: .regularExpression) != nil && server.count > 8 && accepted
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

                    VStack(spacing: 12) {
                        field("عنوان الخادم", text: $server, placeholder: "https://example.sslip.io", keyboard: .URL)
                        field("اسم المستخدم", text: $username, placeholder: "a-z 0-9 _", keyboard: .asciiCapable)
                    }
                    HStack(spacing: 16) {
                        NavigationLink("سياسة الاستخدام") { PolicyView(kind: .terms) }
                        NavigationLink("سياسة الخصوصية") { PolicyView(kind: .privacy) }
                    }.font(Theme.plex("Medium", 14))
                    Toggle("الموافقة على سياسة الاستخدام وسياسة الخصوصية", isOn: $accepted)
                        .font(Theme.plex("Regular", 14))
                    if let e = model.lastError {
                        Text(e).foregroundStyle(.red).font(Theme.plex("Regular", 14)).multilineTextAlignment(.center)
                    }
                    Button {
                        busy = true
                        Task { await model.register(server: server, username: username); busy = false }
                    } label: {
                        Group { if busy { ProgressView() } else { Text("إنشاء الحساب").font(Theme.plex("SemiBold", 17)) } }
                            .frame(maxWidth: .infinity, minHeight: 30)
                    }
                    .buttonStyle(.glassProminent)
                    .disabled(!valid || busy)
                    Text("تُنشأ مفاتيح التشفير على هذا الجهاز ولا تغادره. حذف التطبيق يعني فقدان المحادثات.")
                        .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                .padding(24)
            }
        }
    }

    func field(_ title: String, text: Binding<String>, placeholder: String, keyboard: UIKeyboardType) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(Theme.plex("Medium", 13)).foregroundStyle(.secondary)
            TextField(placeholder, text: text)
                .keyboardType(keyboard).textInputAutocapitalization(.never).autocorrectionDisabled()
                .environment(\.layoutDirection, .leftToRight)
                .padding(14)
                .glassEffect(.regular.interactive(), in: .rect(cornerRadius: 18))
        }
    }
}
