// Copyright © 2026 za7ef
import SwiftUI

/// Settings → change the public @handle.
struct HandleChangeView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var handle = ""
    @State private var free: Bool?
    @State private var next: Date?
    @State private var loaded = false
    @State private var busy = false
    @State private var error: String?
    @State private var confirm = false
    @State private var check: Task<Void, Never>?

    var current: String { model.secrets?.username ?? "" }
    var valid: Bool { handle.range(of: AppModel.handleRegex, options: .regularExpression) != nil && handle != current }

    var body: some View {
        Form {
            Section {
                LabeledContent("المعرّف الحالي") { Text("@" + current).environment(\.layoutDirection, .leftToRight) }
            }
            if let next {
                Section {
                    Label("يمكن تغيير المعرّف مرة كل 14 يومًا. التغيير القادم متاح \(next.formatted(.relative(presentation: .named))).", systemImage: "clock")
                        .foregroundStyle(.secondary)
                }
            } else if loaded {
                Section {
                    TextField("@المعرّف_الجديد", text: $handle)
                        .textInputAutocapitalization(.never).autocorrectionDisabled().keyboardType(.asciiCapable)
                        .environment(\.layoutDirection, .leftToRight)
                        .onChange(of: handle) { _, v in
                            let l = v.lowercased().replacingOccurrences(of: " ", with: "").replacingOccurrences(of: "@", with: "")
                            if l != v { handle = l; return }
                            free = nil; error = nil
                            check?.cancel()
                            guard valid else { return }
                            check = Task {
                                try? await Task.sleep(for: .milliseconds(450))
                                if Task.isCancelled { return }
                                let f = await model.handleAvailable(l)
                                if !Task.isCancelled && l == handle { free = f }
                            }
                        }
                    if free == true { Label("متاح", systemImage: "checkmark.circle.fill").foregroundStyle(.green) }
                    if free == false { Label("محجوز أو مستخدم", systemImage: "xmark.circle.fill").foregroundStyle(.red) }
                    if handle == model.loginName && valid {
                        Text("يُفضَّل ألا يطابق المعرّف اسم الدخول.").foregroundStyle(.orange)
                    }
                } footer: {
                    Text("من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _. جهات الاتصال والمحادثات تبقى كما هي وتنتقل للمعرّف الجديد تلقائيًا. المعرّف القديم يبقى محجوزًا لك 14 يومًا ثم يصبح متاحًا لغيرك. التغيير التالي بعد 14 يومًا.")
                }
                if let error { Section { Text(error).foregroundStyle(.red) } }
            } else {
                Section { ProgressView().frame(maxWidth: .infinity) }
            }
        }
        .navigationTitle("تغيير المعرّف")
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("حفظ") { confirm = true }.disabled(!valid || free == false || busy || next != nil)
            }
        }
        .confirmationDialog("تغيير المعرّف إلى @\(handle)؟", isPresented: $confirm, titleVisibility: .visible) {
            Button("تغيير") {
                busy = true
                Task {
                    error = await model.changeHandle(handle)
                    busy = false
                    if error == nil { dismiss() }
                }
            }
        } message: { Text("لن تتمكن من تغييره مرة أخرى قبل 14 يومًا.") }
        .task { next = await model.nextHandleChange(); loaded = true }
    }
}
