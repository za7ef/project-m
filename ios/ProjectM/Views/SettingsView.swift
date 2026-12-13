// Copyright © 2026 za7ef
import SwiftUI

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var confirmDelete = false

    var body: some View {
        NavigationStack {
            List {
                if let s = model.secrets {
                    Section {
                        HStack(spacing: 14) {
                            Avatar(name: s.username, size: 60)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(s.username).font(Theme.plex("SemiBold", 20))
                                Label(model.connected ? "متصل" : "غير متصل", systemImage: model.connected ? "checkmark.circle.fill" : "xmark.circle")
                                    .font(Theme.plex("Regular", 13)).foregroundStyle(model.connected ? .green : .secondary)
                            }
                        }.padding(.vertical, 6)
                    }
                    Section("الخادم") {
                        Text(s.serverURL).font(.system(.footnote, design: .monospaced)).environment(\.layoutDirection, .leftToRight)
                    }
                }
                Section("الأمان") {
                    Label("تشفير من طرف لطرف: X3DH + Double Ratchet", systemImage: "lock.fill")
                    Label("المفاتيح الخاصة محفوظة في سلسلة المفاتيح على هذا الجهاز فقط", systemImage: "key.fill")
                }.font(Theme.plex("Regular", 14))
                Section {
                    NavigationLink { AboutView() } label: { Label("حول التطبيق", systemImage: "info.circle") }
                    NavigationLink { PolicyView(kind: .terms) } label: { Label("سياسة الاستخدام", systemImage: "doc.text") }
                    NavigationLink { PolicyView(kind: .privacy) } label: { Label("سياسة الخصوصية", systemImage: "hand.raised") }
                }
                Section {
                    Button("حذف الحساب", role: .destructive) { confirmDelete = true }
                } footer: {
                    Text("يحذف الحساب من الخادم وكل المحادثات والمفاتيح من هذا الجهاز نهائيًا.")
                }
            }
            .navigationTitle("الإعدادات")
            .confirmationDialog("حذف الحساب نهائيًا؟", isPresented: $confirmDelete, titleVisibility: .visible) {
                Button("حذف", role: .destructive) { Task { await model.deleteAccount() } }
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
                Avatar(name: peer, size: 72)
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
            Section { Text("Copyright © 2026 za7ef").frame(maxWidth: .infinity).foregroundStyle(.secondary) }
        }
        .font(Theme.plex("Regular", 15))
        .navigationTitle("حول التطبيق")
    }
}
