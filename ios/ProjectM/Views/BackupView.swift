// Copyright © 2026 za7ef
import SwiftUI
import UniformTypeIdentifiers

/// The exported file: raw bytes, already sealed with the vault key.
struct BackupDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.data] }
    var data: Data
    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws { data = configuration.file.regularFileContents ?? Data() }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}

struct BackupView: View {
    @Environment(AppModel.self) private var model
    @State private var exportDoc: BackupDocument?
    @State private var pickFolder = false
    @State private var message: String?

    var body: some View {
        @Bindable var m = model
        let hasVault = model.secrets?.vaultKey != nil
        List {
            Section {
                Toggle(isOn: $m.backupEnabled) { Label("على الخادم (مشفّر)", systemImage: "server.rack") }
                    .disabled(!hasVault)
            } footer: {
                Text("تُشفَّر النسخة على هذا الجهاز بمفتاح مشتق من كلمة المرور قبل رفعها، فلا يستطيع الخادم قراءتها. " + (model.backupStatus ?? ""))
            }

            Section {
                Button { if let d = model.localBackupData() { exportDoc = BackupDocument(data: d) } else { message = String(localized: "تعذّر إنشاء النسخة.") } } label: {
                    Label("إنشاء نسخة الآن", systemImage: "square.and.arrow.down")
                }
                Toggle(isOn: Binding(get: { model.secrets?.localAutoDaily == true },
                                     set: { on in if on { pickFolder = true } else { model.disableLocalAuto() } })) {
                    Label("نسخة تلقائية يومية", systemImage: "clock.arrow.circlepath")
                }
                if model.secrets?.localAutoDaily == true {
                    LabeledContent("المجلد", value: model.localFolderName ?? "—")
                    Button("تغيير المجلد") { pickFolder = true }
                }
                if let d = model.secrets?.lastLocalBackup {
                    LabeledContent("آخر نسخة على الجهاز", value: d.formatted(date: .abbreviated, time: .shortened))
                }
            } header: { Text("على الجهاز") } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    Text("احفظ الملف في تطبيق «الملفات» (على iPhone أو أي مجلد تختاره). البيانات داخل التطبيق نفسه تُحذف مع حذف التطبيق، أما الملف المحفوظ في «الملفات» فيبقى.")
                    Text("الملف مشفّر بكلمة المرور الحالية، ويُستعاد من شاشة «تسجيل الدخول» عبر «استعادة من ملف». النسخة التلقائية تستبدل الملف نفسه مرة كل يوم عند فتح التطبيق أو إغلاقه.")
                    if let message { Text(message).foregroundStyle(.red) }
                }
            }
            .disabled(!hasVault)
        }
        .navigationTitle("النسخ الاحتياطي")
        .fileExporter(isPresented: Binding(get: { exportDoc != nil }, set: { if !$0 { exportDoc = nil } }),
                      document: exportDoc, contentType: .data, defaultFilename: model.localBackupFileName) { result in
            switch result {
            case .success: model.markLocalBackupDone(); message = nil
            case .failure: message = String(localized: "لم يُحفظ الملف.")
            }
        }
        .fileImporter(isPresented: $pickFolder, allowedContentTypes: [.folder]) { result in
            if case .success(let url) = result { message = model.setLocalFolder(url) }
        }
    }
}
