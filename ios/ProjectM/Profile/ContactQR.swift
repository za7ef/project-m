// Copyright © 2026 za7ef
// 2.10.20: «رمز QR الخاص بي» (add a contact by QR / link) and the «التحقق من التشفير» screen.
// The contact code holds only the public @handle and a fingerprint of the PUBLIC identity key. No secrets.
import CoreImage
import CryptoKit
import PhotosUI
import SwiftUI
import UIKit

enum ContactQR {
    /// First 16 bytes of SHA-256 over the public identity blob, base64url (22 chars).
    static func fingerprint(_ identityBlob: Data) -> String {
        Data(SHA256.hash(data: identityBlob).prefix(16)).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    /// projectm://add?u=<handle>&f=<fingerprint>. The phone's camera app opens it in Project M too.
    static func link(username: String, identityBlob: Data) -> String {
        "projectm://add?u=\(username)&f=\(fingerprint(identityBlob))"
    }

    struct Parsed: Identifiable, Equatable { var id: String { user }; let user: String; let fp: String? }

    static func parse(_ text: String) -> Parsed? {
        guard let c = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
              c.scheme?.lowercased() == "projectm", c.host?.lowercased() == "add",
              let u = c.queryItems?.first(where: { $0.name == "u" })?.value?.lowercased(),
              u.range(of: "^[a-z0-9_]{3,24}$", options: .regularExpression) != nil else { return nil }
        return Parsed(user: u, fp: c.queryItems?.first(where: { $0.name == "f" })?.value)
    }

    /// Reads a QR code from a picked photo (Core Image detector).
    static func read(from image: UIImage) -> String? {
        guard let ci = CIImage(image: image),
              let det = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh]) else { return nil }
        return det.features(in: ci).compactMap { ($0 as? CIQRCodeFeature)?.messageString }.first
    }

    /// The shareable card: white rounded card, app mark on top (outside the modules, so every reader decodes it), @handle.
    @MainActor static func card(link: String, username: String) -> UIImage? {
        guard let qr = SafetyQR.image(link) else { return nil }
        let r = ImageRenderer(content: QRCard(qr: qr, username: username).frame(width: 340))
        r.scale = 3
        return r.uiImage
    }
}

struct QRCard: View {
    let qr: UIImage
    let username: String
    var body: some View {
        VStack(spacing: 14) {
            Image("LogoMark").resizable().frame(width: 56, height: 56).clipShape(.rect(cornerRadius: 14))
                .shadow(color: .black.opacity(0.15), radius: 6, y: 2)
            Image(uiImage: qr).interpolation(.none).resizable().scaledToFit().frame(width: 240, height: 240)
            Text("@" + username).font(.system(.headline, design: .rounded)).foregroundStyle(.black)
                .environment(\.layoutDirection, .leftToRight)
        }
        .padding(24)
        .background(Color.white, in: .rect(cornerRadius: 28))
    }
}

/// «رمز QR الخاص بي»: show / share / save my code, or scan someone else's (camera or a photo).
struct MyQRView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var scanning = false
    @State private var pick: PhotosPickerItem?
    @State private var note: String?
    @State private var found: ContactQR.Parsed?

    var link: String? {
        guard let s = model.secrets, let b = try? s.identity.blob() else { return nil }
        return ContactQR.link(username: s.username, identityBlob: b)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 22) {
                    if let link, let qr = SafetyQR.image(link) {
                        QRCard(qr: qr, username: model.secrets?.username ?? "")
                            .shadow(color: .black.opacity(0.12), radius: 18, y: 6)
                        Text("يستطيع من يمسح هذا الرمز إضافتك إلى جهات اتصاله. لا يحتوي الرمز إلا على معرّفك وبصمة مفتاحك العام.")
                            .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                        HStack(spacing: 12) {
                            if let img = ContactQR.card(link: link, username: model.secrets?.username ?? "") {
                                ShareLink(item: Image(uiImage: img), preview: SharePreview("Wasm Chat", image: Image(uiImage: img))) {
                                    Label("مشاركة", systemImage: "square.and.arrow.up").frame(maxWidth: .infinity)
                                }.buttonStyle(.glass)
                                Button {
                                    UIImageWriteToSavedPhotosAlbum(img, nil, nil, nil)
                                    note = String(localized: "تم الحفظ في الصور.")
                                } label: { Label("حفظ", systemImage: "square.and.arrow.down").frame(maxWidth: .infinity) }
                                .buttonStyle(.glass)
                            }
                        }
                        ShareLink(item: link) { Label("مشاركة الرابط", systemImage: "link") }.font(Theme.plex("Regular", 15))
                    }
                    Divider().padding(.vertical, 4)
                    Button { scanning = true } label: { Label("مسح رمز", systemImage: "qrcode.viewfinder").frame(maxWidth: .infinity) }
                        .buttonStyle(.glassProminent).controlSize(.large)
                    PhotosPicker(selection: $pick, matching: .images) { Label("مسح رمز من الصور", systemImage: "photo.on.rectangle") }
                    if let note { Text(note).font(Theme.plex("Regular", 13)).foregroundStyle(.secondary) }
                }
                .padding(24)
            }
            .navigationTitle("رمز QR الخاص بي")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("إغلاق", systemImage: "xmark") { dismiss() } } }
            .fullScreenCover(isPresented: $scanning) {
                QRScannerView { code in scanning = false; handle(code) }
            }
            .onChange(of: pick) { _, item in
                guard let item else { return }
                Task {
                    let img = (try? await item.loadTransferable(type: Data.self)).flatMap(UIImage.init(data:))
                    pick = nil
                    if let img, let code = ContactQR.read(from: img) { handle(code) } else { note = String(localized: "لم يُعثر على رمز في الصورة.") }
                }
            }
            .sheet(item: $found) { p in QRAddPreview(parsed: p) }
        }
    }

    func handle(_ code: String) {
        guard let p = ContactQR.parse(code) else {
            note = String(localized: "هذا الرمز ليس رمز Wasm Chat.")
            UINotificationFeedbackGenerator().notificationOccurred(.error)
            return
        }
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        found = p
    }
}

/// Preview after scanning a code or opening a link: @handle + «إضافة».
struct QRAddPreview: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let parsed: ContactQR.Parsed
    @State private var error: String?
    @State private var sent = false

    var body: some View {
        let c = model.contacts
        let u = parsed.user
        VStack(spacing: 18) {
            PeerAvatar(peer: u, size: 88).padding(.top, 30)
            Text(model.displayName(u)).font(Theme.plex("SemiBold", 22))
            Text("@" + u).foregroundStyle(.secondary).environment(\.layoutDirection, .leftToRight)
            if parsed.fp != nil {
                Label("يحتوي الرمز على بصمة المفتاح، وسيتم التحقق من التشفير تلقائيًا عند التطابق.", systemImage: "checkmark.shield")
                    .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary).multilineTextAlignment(.center).padding(.horizontal)
            }
            Spacer()
            Group {
                if u == model.secrets?.username {
                    Text("هذا رمزك أنت.").foregroundStyle(.secondary)
                } else if c.contacts.contains(u) {
                    Label("ضمن جهات الاتصال", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                } else if c.outgoing.contains(u) || sent {
                    Label("تم إرسال الطلب", systemImage: "paperplane.fill").foregroundStyle(.secondary)
                } else {
                    Button {
                        Task {
                            let action: AppModel.ContactAction = c.incoming.contains(u) ? .accept : .request
                            if let e = await model.contact(action, u) { error = e } else { sent = true }
                        }
                    } label: { Text("إضافة").frame(maxWidth: .infinity) }
                    .buttonStyle(.glassProminent).controlSize(.large)
                }
            }
            if let error { Text(error).foregroundStyle(.red).font(Theme.plex("Regular", 13)) }
        }
        .padding(24)
        .presentationDetents([.medium])
        .onAppear { if let fp = parsed.fp { model.noteQRPin(u, fp: fp) } }
    }
}

// MARK: «التحقق من التشفير»

struct EncryptionView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    @State private var showQR = false
    @State private var showNumber = false
    @State private var confirmReset = false

    var conv: Conversation { model.chats[peer] ?? Conversation(peer: peer) }
    var verified: Bool { conv.verified == true && !conv.keyChanged }

    var body: some View {
        List {
            Section {
                VStack(spacing: 14) {
                    ZStack {
                        Circle().fill(verified ? Color.green.opacity(0.15) : Color.accentColor.opacity(0.12)).frame(width: 120, height: 120)
                        Image(systemName: verified ? "checkmark.shield.fill" : "lock.shield.fill")
                            .font(.system(size: 54, weight: .regular)).foregroundStyle(verified ? Color.green : Color.accentColor)
                            .symbolEffect(.bounce, value: verified)
                    }
                    Text(verified ? String(localized: "تم التحقق من التشفير") : String(localized: "الرسائل والمكالمات مشفّرة تمامًا بين الطرفين"))
                        .font(Theme.plex("SemiBold", 17)).multilineTextAlignment(.center)
                    Text("لا يستطيع أحد خارج هذه المحادثة، ولا حتى Wasm Chat، قراءة الرسائل أو الاستماع إلى المكالمات. للتحقق امسح رمز QR الخاص بـ\(model.displayName(peer)) أو قارنا العدد المكون من 60 رقمًا.")
                        .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity).padding(.vertical, 12)
                .listRowBackground(Color.clear)
            }
            if model.safetyNumber(for: peer) != nil {
                Section {
                    Button { showQR = true } label: { Label("مسح رمز QR", systemImage: "qrcode.viewfinder") }
                    Button { showNumber = true } label: { Label("مقارنة العدد المكون من 60 رقمًا", systemImage: "number") }
                }
                if verified {
                    Section { Button("إلغاء التحقق", role: .destructive) { model.updateChat(peer) { $0.verified = nil } } }
                }
            } else {
                Section { Text("يظهر رمز الأمان بعد أول رسالة متبادلة.").foregroundStyle(.secondary) }
            }
            // fallback only: repair is automatic since 2.10.20
            Section {
                DisclosureGroup("خيارات متقدمة") {
                    Button { confirmReset = true } label: { Label("إعادة ضبط التشفير", systemImage: "arrow.triangle.2.circlepath") }
                    Text("لا تحتاجه عادةً: يُصلح التطبيق الجلسات تلقائيًا.").font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                }
            }
            .confirmationDialog("إعادة ضبط التشفير؟", isPresented: $confirmReset, titleVisibility: .visible) {
                Button("إعادة الضبط") { Task { await model.resetEncryption(peer) } }
            }
        }
        .navigationTitle("التحقق من التشفير")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
        .sheet(isPresented: $showQR) { SafetyQRSheet(peer: peer) }
        .sheet(isPresented: $showNumber) { SafetyNumberSheet(peer: peer) }
    }
}

/// My safety-number QR + scan theirs: match → green ✓ and verified; mismatch → red warning.
struct SafetyQRSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let peer: String
    @State private var scanning = false
    @State private var result: Bool?

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                if let n = model.safetyNumber(for: peer), let qr = SafetyQR.image(SafetyQR.payload(number: n)) {
                    Image(uiImage: qr).interpolation(.none).resizable().scaledToFit().frame(width: 230, height: 230)
                        .padding(16).background(Color.white, in: .rect(cornerRadius: 22))
                    Text("اطلب من \(model.displayName(peer)) مسح هذا الرمز من جهازه، أو امسح رمزه أنت.")
                        .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                if let result { VerifyBanner(ok: result, name: model.displayName(peer)) }
                Spacer()
                Button { scanning = true } label: { Label("مسح رمز QR", systemImage: "qrcode.viewfinder").frame(maxWidth: .infinity) }
                    .buttonStyle(.glassProminent).controlSize(.large)
            }
            .padding(24)
            .navigationTitle("مسح رمز QR").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("إغلاق", systemImage: "xmark") { dismiss() } } }
            .fullScreenCover(isPresented: $scanning) {
                QRScannerView { code in
                    scanning = false
                    guard let n = model.safetyNumber(for: peer) else { return }
                    let ok = code == SafetyQR.payload(number: n)
                    withAnimation(.smooth) { result = ok }
                    if ok { model.updateChat(peer) { $0.verified = true } }
                    UINotificationFeedbackGenerator().notificationOccurred(ok ? .success : .error)
                }
            }
        }
    }
}

struct VerifyBanner: View {
    let ok: Bool
    let name: String
    var body: some View {
        Label(ok ? String(localized: "تم التحقق. الرمز يطابق رمز \(name).") : String(localized: "الرمز لا يطابق. قد لا تكون المحادثة مع \(name) آمنة، أو أن أحدكما أعاد تثبيت التطبيق؛ تحقّقا مرة أخرى."),
              systemImage: ok ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
            .font(Theme.plex("Medium", 14)).foregroundStyle(ok ? Color.green : Color.red)
            .padding(14).frame(maxWidth: .infinity)
            .background((ok ? Color.green : Color.red).opacity(0.12), in: .rect(cornerRadius: 16))
    }
}

/// The 60-digit safety number: 12 groups of 5 in a 3-column grid, share button, «وضع علامة كمتحقَّق منه».
struct SafetyNumberSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let peer: String

    var groups: [String] {
        let d = Array((model.safetyNumber(for: peer) ?? "").filter(\.isNumber))
        return stride(from: 0, to: d.count, by: 5).map { String(d[$0..<min($0 + 5, d.count)]) }
    }

    var body: some View {
        let verified = model.chats[peer]?.verified == true && model.chats[peer]?.keyChanged != true
        NavigationStack {
            VStack(spacing: 22) {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 3), spacing: 14) {
                    ForEach(Array(groups.enumerated()), id: \.offset) { _, g in
                        Text(g).font(.system(size: 22, weight: .medium, design: .monospaced))
                    }
                }
                .environment(\.layoutDirection, .leftToRight)
                .padding(20).background(.quaternary.opacity(0.5), in: .rect(cornerRadius: 20))
                Text("قارن هذا العدد مع العدد الظاهر على جهاز \(model.displayName(peer)). إذا تطابق فلا يوجد طرف وسيط في المحادثة.")
                    .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                ShareLink(item: groups.joined(separator: " ")) { Label("مشاركة", systemImage: "square.and.arrow.up") }
                Spacer()
                Button {
                    model.updateChat(peer) { $0.verified = verified ? nil : true }
                } label: {
                    Label(verified ? String(localized: "إلغاء التحقق") : String(localized: "وضع علامة كمتحقَّق منه"),
                          systemImage: verified ? "xmark.shield" : "checkmark.shield").frame(maxWidth: .infinity)
                }
                .buttonStyle(.glassProminent).controlSize(.large).tint(verified ? .red : .green)
            }
            .padding(24)
            .navigationTitle("العدد المكون من 60 رقمًا").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("إغلاق", systemImage: "xmark") { dismiss() } } }
        }
    }
}
