// Copyright © 2026 za7ef
// Project M Admin: device keys, signed requests, and report sealing. Apple frameworks only.
import CryptoKit
import Foundation
import LocalAuthentication
import Security

enum AdminInfo {
    static let server = URL(string: "https://193-122-65-216.sslip.io")!
    static let repo = "za7ef/project-m"
    static let developerURL = URL(string: "https://github.com/za7ef")!
    static var version: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0" }
    static var build: Int { Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "1") ?? 1 }
}

struct AdminError: Error, LocalizedError {
    let code: String
    var errorDescription: String? {
        switch code {
        case "unauthorized": return "الخادم رفض التوقيع. هذا الجهاز ليس مفتاح الإدارة المسجّل، أو وقت الجوال غير مضبوط."
        case "already_enrolled": return "الخادم مربوط بجوال إدارة آخر. انقل الإدارة من الجوال القديم: المزيد ← «نقل الإدارة لجوال جديد»."
        case "not_found": return "غير موجود."
        case "rate_limited": return "طلبات كثيرة، حاول بعد قليل."
        case "no_secure_enclave": return "هذا الجهاز لا يدعم Secure Enclave."
        case "auth_failed": return "لم يتم التحقق بـFace ID."
        case "no_keys": return "مفاتيح الإدارة غير موجودة على هذا الجهاز."
        case "bad_report": return "تعذّر فك تشفير البلاغ بمفتاح هذا الجهاز."
        case "same_key": return "هذا هو المفتاح الحالي نفسه."
        case "bad_keys": return "المفاتيح أو الإثبات غير صالح."
        case "bad_offer": return "هذا ليس رمز نقل إدارة Project M."
        default: return "خطأ من الخادم (\(code))."
        }
    }
}

/// Two keys made on this phone:
/// • signing (P-256 inside the Secure Enclave; using it needs Face ID): every admin request is signed with it
/// • box (X25519, Keychain, this device only, Face ID): opens the sealed reports
@MainActor
final class AdminKeys {
    static let shared = AdminKeys()
    private let service = "io.github.za7ef.projectm.admin"
    private(set) var context: LAContext?
    private var signer: SecureEnclave.P256.Signing.PrivateKey?
    private var box: Curve25519.KeyAgreement.PrivateKey?

    /// Set once the server accepted this device's keys.
    var hasKeys: Bool { UserDefaults.standard.bool(forKey: "admin.enrolled") }
    func markEnrolled() { UserDefaults.standard.set(true, forKey: "admin.enrolled") }

    /// 1.1: same 16-hex fingerprint the server reports (sha256 of the raw public key); the QR check code is its first 8.
    nonisolated static func fp(_ b64: String?) -> String? {
        guard let b64, let d = Data(base64Encoded: b64) else { return nil }
        return SHA256.hash(data: d).prefix(8).map { String(format: "%02x", $0) }.joined()
    }

    /// 1.1: a fresh Face ID check for the transfer, even inside the session's reuse window.
    nonisolated static func confirm(_ reason: String) async throws {
        let ctx = LAContext()
        do { try await ctx.evaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, localizedReason: reason) }
        catch { throw AdminError(code: "auth_failed") }
    }

    /// One Face ID check per session; the context is reused for signing (Apple's reuse window).
    func unlock() async throws {
        let ctx = LAContext()
        ctx.touchIDAuthenticationAllowableReuseDuration = LATouchIDAuthenticationMaximumAllowableReuseDuration
        ctx.localizedReason = String(localized: "فتح لوحة إدارة Project M")
        do { try await ctx.evaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, localizedReason: String(localized: "فتح لوحة إدارة Project M")) }
        catch { throw AdminError(code: "auth_failed") }
        context = ctx
        if let d = load("sign", context: ctx) { signer = try SecureEnclave.P256.Signing.PrivateKey(dataRepresentation: d, authenticationContext: ctx) }
        if let d = load("box", context: ctx) { box = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: d) }
    }

    func lock() { context?.invalidate(); context = nil; signer = nil; box = nil }

    /// Creates both keys; returns the public halves and proof of possession for /v1/admin/enroll.
    func create() throws -> [String: String] {
        guard SecureEnclave.isAvailable else { throw AdminError(code: "no_secure_enclave") }
        guard let ctx = context else { throw AdminError(code: "auth_failed") }
        var err: Unmanaged<CFError>?
        guard let ac = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenUnlockedThisDeviceOnly, [.privateKeyUsage, .biometryCurrentSet], &err)
        else { throw AdminError(code: "no_secure_enclave") }
        let s = try SecureEnclave.P256.Signing.PrivateKey(accessControl: ac, authenticationContext: ctx)
        let b = Curve25519.KeyAgreement.PrivateKey()
        save("sign", s.dataRepresentation)
        save("box", b.rawRepresentation)
        signer = s; box = b
        let boxPub = b.publicKey.rawRepresentation.base64EncodedString()
        let proof = try s.signature(for: Data(("enroll\n" + boxPub).utf8)).rawRepresentation.base64EncodedString()
        return ["signPub": s.publicKey.x963Representation.base64EncodedString(), "boxPub": boxPub, "proof": proof]
    }

    func forget() { for a in ["sign", "box"] { delete(a) }; UserDefaults.standard.removeObject(forKey: "admin.enrolled"); lock() }

    func sign(_ msg: String) throws -> String {
        guard let signer else { throw AdminError(code: "no_keys") }
        return try signer.signature(for: Data(msg.utf8)).rawRepresentation.base64EncodedString()
    }

    func openReport(_ sealedB64: String) throws -> Data {
        guard let box else { throw AdminError(code: "no_keys") }
        guard let d = Data(base64Encoded: sealedB64) else { throw AdminError(code: "bad_report") }
        do { return try Seal.open(d, with: box, info: Seal.reportInfo) } catch { throw AdminError(code: "bad_report") }
    }

    // MARK: keychain (box key and the Secure Enclave key's wrapped blob; this device only, Face ID to read)
    private func save(_ account: String, _ data: Data) {
        delete(account)
        var err: Unmanaged<CFError>?
        let ac = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenUnlockedThisDeviceOnly, .biometryCurrentSet, &err)!
        var q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: account, kSecValueData as String: data, kSecAttrAccessControl as String: ac]
        if let context { q[kSecUseAuthenticationContext as String] = context }
        SecItemAdd(q as CFDictionary, nil)
    }
    private func load(_ account: String, context: LAContext?) -> Data? {
        var q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: account, kSecReturnData as String: true]
        if let context { q[kSecUseAuthenticationContext as String] = context }
        var out: AnyObject?
        return SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess ? out as? Data : nil
    }
    private func delete(_ account: String) {
        SecItemDelete([kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account] as CFDictionary)
    }
}

/// Same HPKE suite as the Project M app (X25519 + SHA-256 + ChaCha20-Poly1305). Output: enc(32) ‖ ciphertext.
enum Seal {
    static let suite = HPKE.Ciphersuite.Curve25519_SHA256_ChachaPoly
    static let reportInfo = Data("ProjectM report v1".utf8)
    static let replyInfo = Data("ProjectM reply v1".utf8)
    static func seal(_ plain: Data, to pub: Curve25519.KeyAgreement.PublicKey, info: Data) throws -> Data {
        var s = try HPKE.Sender(recipientKey: pub, ciphersuite: suite, info: info)
        let ct = try s.seal(plain)
        return s.encapsulatedKey + ct
    }
    static func open(_ sealed: Data, with key: Curve25519.KeyAgreement.PrivateKey, info: Data) throws -> Data {
        guard sealed.count > 32 else { throw CryptoKitError.incorrectParameterSize }
        var r = try HPKE.Recipient(privateKey: key, ciphersuite: suite, info: info, encapsulatedKey: sealed.prefix(32))
        return try r.open(sealed.dropFirst(32))
    }
}

/// Signed REST: METHOD \n path?query \n ts \n nonce \n sha256(body), signature over it with the Secure Enclave key.
@MainActor
enum AdminAPI {
    static let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.timeoutIntervalForRequest = 20
        return URLSession(configuration: c)
    }()

    static func call(_ method: String, _ path: String, _ body: [String: Any]? = nil, signed: Bool = true) async throws -> [String: Any] {
        let parts = path.split(separator: "?", maxSplits: 1).map(String.init)
        var comps = URLComponents(url: AdminInfo.server.appendingPathComponent("v1/admin" + parts[0]), resolvingAgainstBaseURL: false)!
        if parts.count > 1 { comps.percentEncodedQuery = parts[1] }
        let url = comps.url!
        var req = URLRequest(url: url)
        req.httpMethod = method
        let raw = try body.map { try JSONSerialization.data(withJSONObject: $0) } ?? Data()
        if body != nil { req.httpBody = raw; req.setValue("application/json", forHTTPHeaderField: "content-type") }
        if signed {
            let ts = String(Int(Date().timeIntervalSince1970 * 1000))
            let nonce = (0..<16).map { _ in String(format: "%02x", UInt8.random(in: 0...255)) }.joined()
            let hash = SHA256.hash(data: raw).map { String(format: "%02x", $0) }.joined()
            let pathAndQuery = url.path + (url.query.map { "?" + $0 } ?? "")
            let sig = try AdminKeys.shared.sign("\(method)\n\(pathAndQuery)\n\(ts)\n\(nonce)\n\(hash)")
            req.setValue(ts, forHTTPHeaderField: "x-admin-ts")
            req.setValue(nonce, forHTTPHeaderField: "x-admin-nonce")
            req.setValue(sig, forHTTPHeaderField: "x-admin-sig")
        }
        let (d, resp) = try await session.data(for: req)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let j = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] ?? [:]
        if status >= 400 { throw AdminError(code: j["error"] as? String ?? "http_\(status)") }
        return j
    }
}

/// Hardware ids → names the admin recognises. Unknown ids are shown as-is.
enum DeviceNames {
    static let table: [String: String] = [
        "iPhone13,1": "iPhone 12 mini", "iPhone13,2": "iPhone 12", "iPhone13,3": "iPhone 12 Pro", "iPhone13,4": "iPhone 12 Pro Max",
        "iPhone14,4": "iPhone 13 mini", "iPhone14,5": "iPhone 13", "iPhone14,2": "iPhone 13 Pro", "iPhone14,3": "iPhone 13 Pro Max",
        "iPhone14,6": "iPhone SE (3rd gen)", "iPhone14,7": "iPhone 14", "iPhone14,8": "iPhone 14 Plus",
        "iPhone15,2": "iPhone 14 Pro", "iPhone15,3": "iPhone 14 Pro Max", "iPhone15,4": "iPhone 15", "iPhone15,5": "iPhone 15 Plus",
        "iPhone16,1": "iPhone 15 Pro", "iPhone16,2": "iPhone 15 Pro Max", "iPhone17,3": "iPhone 16", "iPhone17,4": "iPhone 16 Plus",
        "iPhone17,1": "iPhone 16 Pro", "iPhone17,2": "iPhone 16 Pro Max", "iPhone17,5": "iPhone 16e",
        "iPhone18,1": "iPhone 17 Pro", "iPhone18,2": "iPhone 17 Pro Max", "iPhone18,3": "iPhone 17", "iPhone18,4": "iPhone Air",
    ]
    static func name(_ id: String) -> String { table[id].map { "\($0) (\(id))" } ?? id }
}

enum AdminUpdate {
    /// Admin releases use tags "admin-v…" and titles "Project M Admin 1.0 (Build 1)"; they are never marked latest.
    static func check() async -> (String, Int, URL)? {
        var req = URLRequest(url: URL(string: "https://api.github.com/repos/\(AdminInfo.repo)/releases?per_page=30")!)
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "accept")
        guard let res = try? await URLSession.shared.data(for: req), (res.1 as? HTTPURLResponse)?.statusCode == 200,
              let list = try? JSONSerialization.jsonObject(with: res.0) as? [[String: Any]] else { return nil }
        for rel in list {
            guard let tag = rel["tag_name"] as? String, tag.hasPrefix("admin-v"), let title = rel["name"] as? String,
                  let m = title.range(of: #"([0-9.]+) \(Build ([0-9]+)\)"#, options: .regularExpression) else { continue }
            let part = String(title[m])
            let version = String(part.prefix { $0 != " " })
            guard let build = Int(part.split(separator: "(").last?.filter(\.isNumber) ?? ""),
                  let url = (rel["html_url"] as? String).flatMap(URL.init(string:)) else { continue }
            return build > AdminInfo.build ? (version, build, url) : nil
        }
        return nil
    }
}
