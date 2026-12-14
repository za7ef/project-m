// Copyright © 2026 za7ef
// Project M Admin 1.1: moving admin to a new phone. The new phone makes its own keys (Secure Enclave signing key + box
// key) and shows a QR of the public halves and proof; the old phone scans it, re-seals the open reports to the new box
// key, signs /rekey, then forgets its own keys. Apple frameworks only: SwiftUI, CryptoKit, CoreImage, VisionKit.
import CoreImage.CIFilterBuiltins
import CryptoKit
import SwiftUI
import VisionKit

// MARK: - model actions

extension AdminModel {
    func enrollFirst() async {
        error = nil
        do {
            _ = try await AdminAPI.call("POST", "/enroll", try AdminKeys.shared.create(), signed: false)
            AdminKeys.shared.markEnrolled()
            enrolled = true
        } catch { self.error = error.localizedDescription }
    }
}

// MARK: - enroll screen (first phone, or a new phone)

struct EnrollView: View {
    @Environment(AdminModel.self) private var model
    @State private var busy = false
    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(spacing: 12) {
                        Image(systemName: "key.viewfinder").font(.system(size: 56)).foregroundStyle(.indigo.gradient)
                        Text("ربط هذا الجوال بالخادم").font(.title2.bold())
                        Text("يُنشأ على هذا الجوال مفتاحان: مفتاح توقيع داخل Secure Enclave لا يخرج منه أبدًا، ومفتاح لفك تشفير البلاغات. يحفظ الخادم الجزء العام فقط، ولا يقبل أي أمر إدارة إلا موقّعًا من هذا الجوال بعد Face ID.")
                            .multilineTextAlignment(.center).foregroundStyle(.secondary).font(.callout)
                    }.frame(maxWidth: .infinity).padding(.vertical, 8)
                }
                if let e = model.error { Section { Label(e, systemImage: "exclamationmark.triangle.fill").foregroundStyle(.red) } }
                Section {
                    Button { busy = true; Task { await model.enrollFirst(); busy = false } } label: {
                        HStack { Label("ربط أول جوال", systemImage: "link.badge.plus"); Spacer(); if busy { ProgressView() } }
                    }.disabled(busy)
                } footer: { Text("لأول مرة فقط؛ أول جهاز يُربط هو الوحيد المقبول.") }
                Section {
                    NavigationLink { TransferReceiveView() } label: { Label("نقل من الجوال القديم (رمز QR)", systemImage: "qrcode") }
                } header: { Text("جوال جديد") } footer: {
                    Text("مفتاح الإدارة لا يخرج من الجوال، فلا يُنقل إلا من الجوال القديم نفسه. إذا ضاع الجوال القديم فلا يمكن نقل الإدارة من التطبيق.")
                }
            }
            .navigationTitle("Project M Admin")
        }
    }
}

// MARK: - new phone: show QR, wait for the old phone

/// What the QR carries: the new phone's public keys and its proof of possession. No secret.
struct TransferOffer: Codable {
    var pmadmin = 1
    let signPub: String
    let boxPub: String
    let proof: String
    var code: String { Self.code(signPub) }
    static func code(_ signPub: String) -> String {
        let f = AdminKeys.fp(signPub) ?? ""
        return String(f.prefix(4)) + " " + String(f.dropFirst(4).prefix(4))
    }
}

struct TransferReceiveView: View {
    @Environment(AdminModel.self) private var model
    @State private var offer: TransferOffer?
    @State private var qr: UIImage?
    var body: some View {
        List {
            Section {
                VStack(spacing: 14) {
                    if let qr {
                        Image(uiImage: qr).interpolation(.none).resizable().scaledToFit().frame(maxWidth: 260)
                            .padding(12).background(.white, in: .rect(cornerRadius: 16))
                    } else { ProgressView() }
                    if let offer {
                        Text("رمز التحقق").font(.caption).foregroundStyle(.secondary)
                        Text(offer.code).font(.system(size: 30, weight: .bold, design: .monospaced)).environment(\.layoutDirection, .leftToRight)
                    }
                    HStack(spacing: 8) { ProgressView(); Text("بانتظار الجوال القديم…").foregroundStyle(.secondary) }
                }.frame(maxWidth: .infinity).padding(.vertical, 8)
            } footer: {
                Text("على الجوال القديم: المزيد ← «نقل الإدارة لجوال جديد» ← امسح الرمز، وتأكد أن رمز التحقق نفسه يظهر على الجهازين. الرمز يحمل المفاتيح العامة فقط.")
            }
            if let e = model.error { Section { Text(e).foregroundStyle(.red) } }
        }
        .navigationTitle("نقل من الجوال القديم")
        .task {
            do {
                let b = try AdminKeys.shared.create()
                let o = TransferOffer(signPub: b["signPub"]!, boxPub: b["boxPub"]!, proof: b["proof"]!)
                offer = o
                qr = QRCode.image(String(decoding: try JSONEncoder().encode(o), as: UTF8.self))
                let mine = AdminKeys.fp(o.signPub)
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(2))
                    if let info = try? await AdminAPI.call("GET", "/info", signed: false), info["signFp"] as? String == mine {
                        AdminKeys.shared.markEnrolled()
                        model.enrolled = true
                        return
                    }
                }
            } catch { model.error = error.localizedDescription }
        }
    }
}

enum QRCode {
    static func image(_ text: String) -> UIImage? {
        let f = CIFilter.qrCodeGenerator()
        f.message = Data(text.utf8)
        f.correctionLevel = "M"
        guard let out = f.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let cg = CIContext().createCGImage(out, from: out.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

// MARK: - old phone: transfer to a new phone

struct MoveAdminView: View {
    @Environment(AdminModel.self) private var model
    @State private var scanning = false
    @State private var offer: TransferOffer?
    @State private var progress: String?
    @State private var busy = false
    @State private var done = false
    var body: some View {
        Form {
            Section {
                Text("1. على الجوال الجديد ثبّت Project M Admin واختر «نقل من الجوال القديم (رمز QR)».\n2. هنا: امسح الرمز وطابِق رمز التحقق.\n3. يُعاد تشفير البلاغات المحفوظة لمفتاح الجوال الجديد، ثم يُسلَّم المفتاح ويمسح هذا الجوال مفاتيحه.")
                    .font(.callout)
            }
            if let offer {
                Section("رمز التحقق") {
                    Text(offer.code).font(.system(size: 30, weight: .bold, design: .monospaced)).environment(\.layoutDirection, .leftToRight)
                        .frame(maxWidth: .infinity)
                    Text("تأكد أنه نفس الرمز الظاهر على الجوال الجديد قبل المتابعة.").font(.footnote).foregroundStyle(.secondary)
                }
                Section {
                    Button(role: .destructive) { Task { await move(offer) } } label: {
                        HStack { Text("نقل الإدارة الآن"); Spacer(); if busy { ProgressView() } }
                    }.disabled(busy)
                } footer: {
                    Text("ردودك السابقة المحفوظة نصًّا على هذا الجوال لا تنتقل. بعد النقل لا يقبل الخادم هذا الجوال.")
                }
            } else {
                Section {
                    Button { scanning = true } label: { Label("مسح رمز الجوال الجديد", systemImage: "qrcode.viewfinder") }
                        .disabled(!(DataScannerViewController.isSupported && DataScannerViewController.isAvailable))
                } footer: {
                    if !(DataScannerViewController.isSupported && DataScannerViewController.isAvailable) {
                        Text("الكاميرا غير متاحة. فعّل إذن الكاميرا من الإعدادات.")
                    }
                }
            }
            if let progress { Section { Text(progress).foregroundStyle(.secondary) } }
            if let e = model.error { Section { Text(e).foregroundStyle(.red) } }
        }
        .navigationTitle("نقل الإدارة لجوال جديد")
        .sheet(isPresented: $scanning) {
            QRScanner { text in
                scanning = false
                guard let o = try? JSONDecoder().decode(TransferOffer.self, from: Data(text.utf8)), o.pmadmin == 1 else {
                    model.error = AdminError(code: "bad_offer").localizedDescription; return
                }
                model.error = nil; offer = o
            }.ignoresSafeArea()
        }
        .alert("تم نقل الإدارة", isPresented: $done) {
            Button("حسنًا") { model.didForgetKeys() }
        } message: { Text(progress ?? "") }
    }

    private func move(_ o: TransferOffer) async {
        busy = true; defer { busy = false }
        model.error = nil
        do {
            try await AdminKeys.confirm(String(localized: "نقل إدارة Project M لجوال جديد"))
            guard let raw = Data(base64Encoded: o.boxPub), let pub = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: raw) else {
                throw AdminError(code: "bad_keys")
            }
            // re-seal every report this phone can open; the server swaps them in only together with /rekey
            let list = try await AdminAPI.call("GET", "/reports")["reports"] as? [[String: Any]] ?? []
            var moved = 0, skipped = 0
            for (i, r) in list.enumerated() {
                progress = "إعادة تشفير البلاغات \(i + 1) من \(list.count)…"
                guard r["readable"] as? Bool != false, let id = r["id"] as? String else { skipped += 1; continue }
                do {
                    let full = try await AdminAPI.call("GET", "/reports/\(id)")
                    let plain = try AdminKeys.shared.openReport(full["sealed"] as? String ?? "")
                    let sealed = try Seal.seal(plain, to: pub, info: Seal.reportInfo)
                    _ = try await AdminAPI.call("POST", "/reports/\(id)/reseal", ["sealed": sealed.base64EncodedString(), "to": o.boxPub])
                    moved += 1
                } catch { skipped += 1 }
            }
            progress = String(localized: "تسليم المفتاح…")
            let r = try await AdminAPI.call("POST", "/rekey", ["signPub": o.signPub, "boxPub": o.boxPub, "proof": o.proof])
            let ok = r["resealed"] as? Int ?? moved
            AdminKeys.shared.forget()
            progress = "صار الجوال الجديد هو جوال الإدارة. انتقل \(ok) بلاغ" + (skipped > 0 ? "، وبقي \(skipped) مختومًا بمفتاح قديم لا يُقرأ." : ".") + String(localized: " مُسحت مفاتيح هذا الجوال.")
            done = true
        } catch { model.error = error.localizedDescription }
    }
}

struct QRScanner: UIViewControllerRepresentable {
    let found: (String) -> Void
    func makeUIViewController(context: Context) -> DataScannerViewController {
        let v = DataScannerViewController(recognizedDataTypes: [.barcode(symbologies: [.qr])], qualityLevel: .balanced,
                                          isHighlightingEnabled: true)
        v.delegate = context.coordinator
        try? v.startScanning()
        return v
    }
    func updateUIViewController(_ v: DataScannerViewController, context: Context) {}
    func makeCoordinator() -> C { C(found) }
    @MainActor final class C: NSObject, DataScannerViewControllerDelegate {
        let found: (String) -> Void
        var fired = false
        init(_ f: @escaping (String) -> Void) { found = f }
        func dataScanner(_ s: DataScannerViewController, didAdd items: [RecognizedItem], allItems: [RecognizedItem]) {
            for case .barcode(let b) in items { if let t = b.payloadStringValue, !fired { fired = true; s.stopScanning(); found(t) } }
        }
    }
}
