// Copyright © 2026 za7ef
// Server connection: REST for keys and accounts, WebSocket for encrypted messages. URLSession only.
import CryptoKit
import Foundation

struct APIError: Error, LocalizedError {
    let code: String
    let status: Int
    var info: [String: Any] = [:]
    var until: Date? { (info["until"] as? Double).map { Date(timeIntervalSince1970: $0 / 1000) } }
    var errorDescription: String? {
        if let m = AppModel.blockedMessage(code, until: until, reason: info["reason"] as? String) { return m }
        switch code {
        case "device_banned": return String(localized: "لا يمكن إنشاء حساب جديد من هذا الجهاز لأن حسابًا سابقًا عليه محظور.")
        case "restricted": return AppModel.restrictionMessage(info["action"] as? String ?? "", until: until)
        case "username_taken": return String(localized: "اسم المستخدم محجوز، جرّب اسمًا آخر.")
        case "bad_username": return String(localized: "اسم المستخدم: من 3 إلى 24 حرفًا إنجليزيًا صغيرًا أو أرقامًا أو _.")
        case "not_found": return String(localized: "المستخدم غير موجود.")
        case "rate_limited": return String(localized: "محاولات كثيرة، حاول بعد قليل.")
        case "unauthorized": return String(localized: "انتهت صلاحية الجلسة. سجّل الدخول من جديد.")
        case "bad_credentials": return String(localized: "اسم المستخدم أو كلمة المرور غير صحيحة.")
        case "not_contact": return String(localized: "يمكن المراسلة بعد قبول طلب الإضافة فقط.")
        case "no_request": return String(localized: "لم يعد الطلب موجودًا.")
        case "too_large": return String(localized: "الملف أكبر من الحد المسموح (100 ميجابايت).")
        case "quota": return String(localized: "امتلأت مساحة المرفقات المعلّقة (1 جيجابايت). انتظر حتى يستلمها الطرف الآخر.")
        case "blob_gone": return String(localized: "لم يعد الملف متاحًا على الخادم.")
        case "not_member": return String(localized: "لست عضوًا في هذه المجموعة.")
        case "not_admin": return String(localized: "هذا الإجراء للمشرفين فقط.")
        case "admins_only": return String(localized: "الإرسال في هذه المجموعة للمشرفين فقط.")
        case "too_many_members": return String(localized: "الحد الأقصى 256 عضوًا.")
        case "too_many_statuses": return String(localized: "وصلت للحد الأقصى (30 تحديثًا خلال 24 ساعة).")
        case "registration_closed": return String(localized: "التسجيل مغلق حاليًا.")
        case "invite_required": return String(localized: "التسجيل حاليًا برمز دعوة فقط. أدخل رمز الدعوة.")
        case "bad_invite": return String(localized: "رمز الدعوة غير صحيح أو مستخدم.")
        case "weak_password": return String(localized: "كلمة المرور ضعيفة: يلزم 8 أحرف على الأقل، وحرف إنجليزي كبير، ورقم، ورمز.")
        case "name_not_allowed": return String(localized: "هذا الاسم غير مسموح لأنه يحتوي على كلمة مسيئة.")
        case "name_reserved": return String(localized: "هذا المعرّف محجوز ولا يمكن استخدامه.")
        default: return String(localized: "تعذّر الاتصال بالخادم (\(String(describing: code))).")
        }
    }
}

struct KeyBundle: Decodable {
    struct SPK: Decodable { let id: UInt32; let pub: String; let sig: String }
    struct PK: Decodable { let id: UInt32; let pub: String }
    let username: String
    let identityKey: String
    let signedPreKey: SPK
    let preKey: PK?
}

final class APIClient {
    let base: URL
    var token: String?
    private let session: URLSession

    init(base: URL, token: String?) {
        self.base = base
        self.token = token
        let cfg = URLSessionConfiguration.default
        cfg.timeoutIntervalForRequest = 20
        cfg.waitsForConnectivity = false
        self.session = URLSession(configuration: cfg)
    }

    func request(_ method: String, _ path: String, body: [String: Any]? = nil, auth: Bool = true) async throws -> Data {
        // 2.9: paths may carry a query ("v1/notices?since=3"); appendingPathComponent would escape the "?"
        let parts = path.split(separator: "?", maxSplits: 1).map(String.init)
        var comps = URLComponents(url: base.appendingPathComponent(parts[0]), resolvingAgainstBaseURL: false)!
        if parts.count > 1 { comps.percentEncodedQuery = parts[1] }
        var req = URLRequest(url: comps.url!)
        req.httpMethod = method
        req.setValue("application/json", forHTTPHeaderField: "content-type")
        if auth, let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        if let body { req.httpBody = try JSONSerialization.data(withJSONObject: body) }
        if parts[0].hasPrefix("v1/register") || parts[0] == "v1/login" { req.setValue(DeviceID.hash, forHTTPHeaderField: "x-device") }
        let (data, resp) = try await session.data(for: req)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if status >= 400 {
            let j = (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
            let code = j["error"] as? String ?? "http_\(status)"
            DiagLog.add("\(method) \(parts[0]) -> \(status) \(code)")
            throw APIError(code: code, status: status, info: j)
        }
        return data
    }

    /// Raw upload/download for encrypted attachments (long timeouts, ciphertext only).
    func uploadBlob(_ data: Data, to recipients: [String], gid: String? = nil, progress: (@Sendable (Double) -> Void)? = nil) async throws -> String {
        var comps = URLComponents(url: base.appendingPathComponent("v1/blobs"), resolvingAgainstBaseURL: false)!
        comps.queryItems = [URLQueryItem(name: "to", value: recipients.joined(separator: ","))]
        if let gid { comps.queryItems?.append(URLQueryItem(name: "gid", value: gid)) }
        var req = URLRequest(url: comps.url!, timeoutInterval: 600)
        req.httpMethod = "PUT"
        req.setValue("application/octet-stream", forHTTPHeaderField: "content-type")
        if let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        // 2.8.6: real upload progress (the task's own Progress, observed per task)
        let (d, resp) = try await session.upload(for: req, from: data, delegate: progress.map { TaskProgress($0) })
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any]
        if status >= 400 { throw APIError(code: j?["error"] as? String ?? "http_\(status)", status: status) }
        guard let id = j?["id"] as? String else { throw APIError(code: "bad_response", status: status) }
        return id
    }

    /// 2.10.24: downloads the sealed blob to a temporary file the caller owns (never read into memory).
    func downloadBlobFile(_ id: String, expected: Int = 0, progress: (@Sendable (Double) -> Void)? = nil) async throws -> URL {
        var req = URLRequest(url: base.appendingPathComponent("v1/blobs/\(id)"), timeoutInterval: 600)
        if let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        let (file, resp) = try await session.download(for: req, delegate: progress.map { TaskProgress($0) })
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        let cap = 110 * 1024 * 1024
        let limit = expected > 0 && expected < cap ? AttachmentCrypto.sealedSize(expected) + 4096 : cap
        let bytes = (try? FileManager.default.attributesOfItem(atPath: file.path))?[.size] as? Int
        guard status < 400, let bytes, bytes <= limit else {
            try? FileManager.default.removeItem(at: file)
            if status >= 400 { throw APIError(code: status == 404 ? "blob_gone" : "http_\(status)", status: status) }
            throw APIError(code: "too_large", status: 0)
        }
        // the system deletes its own temporary file when this call returns, so it is moved somewhere we own
        let own = FileManager.default.temporaryDirectory.appendingPathComponent("dl-" + UUID().uuidString)
        try FileManager.default.moveItem(at: file, to: own)
        return own
    }

    /// `expected`: plaintext size from the message (2.10.21); a larger blob is refused before it is read into memory.
    func downloadBlob(_ id: String, expected: Int = 0, progress: (@Sendable (Double) -> Void)? = nil) async throws -> Data {
        var req = URLRequest(url: base.appendingPathComponent("v1/blobs/\(id)"), timeoutInterval: 600)
        if let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        // 2.8.6: a download task so its Progress reports real bytes
        let (file, resp) = try await session.download(for: req, delegate: progress.map { TaskProgress($0) })
        defer { try? FileManager.default.removeItem(at: file) }
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if status >= 400 { throw APIError(code: status == 404 ? "blob_gone" : "http_\(status)", status: status) }
        let cap = 110 * 1024 * 1024
        let limit = expected > 0 && expected < cap ? AttachmentCrypto.sealedSize(expected) + 4096 : cap
        guard let bytes = (try? FileManager.default.attributesOfItem(atPath: file.path))?[.size] as? Int, bytes <= limit
        else { throw APIError(code: "too_large", status: 0) }
        return try Data(contentsOf: file, options: .mappedIfSafe)
    }

    func putRaw(_ path: String, _ data: Data) async throws -> Data {
        var req = URLRequest(url: base.appendingPathComponent(path))
        req.httpMethod = "PUT"
        req.setValue("application/octet-stream", forHTTPHeaderField: "content-type")
        if let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        let (d, resp) = try await session.upload(for: req, from: data)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if status >= 400 {
            let code = (try? JSONSerialization.jsonObject(with: d) as? [String: Any])?["error"] as? String ?? "http_\(status)"
            throw APIError(code: code, status: status)
        }
        return d
    }

    func getRaw(_ path: String) async throws -> Data {
        var req = URLRequest(url: base.appendingPathComponent(path))
        if let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        let (d, resp) = try await session.data(for: req)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if status >= 400 { throw APIError(code: "http_\(status)", status: status) }
        return d
    }

    func health() async -> Bool {
        guard let d = try? await request("GET", "v1/health", auth: false),
              let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else { return false }
        return j["ok"] as? Bool == true
    }

    func bundle(for user: String) async throws -> KeyBundle {
        try JSONDecoder().decode(KeyBundle.self, from: await request("GET", "v1/keys/\(user)"))
    }

    func preKeyCount() async throws -> Int {
        let j = try JSONSerialization.jsonObject(with: await request("GET", "v1/keys/count")) as? [String: Any]
        return j?["preKeyCount"] as? Int ?? 0
    }

    func webSocket() -> URLSessionWebSocketTask {
        var comps = URLComponents(url: base.appendingPathComponent("v1/ws"), resolvingAgainstBaseURL: false)!
        comps.scheme = comps.scheme == "http" ? "ws" : "wss"
        var req = URLRequest(url: comps.url!)
        if let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        return session.webSocketTask(with: req)
    }
}

/// 2.8.6: per-task delegate that forwards the task's fractionCompleted (upload or download).
final class TaskProgress: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    private let report: @Sendable (Double) -> Void
    private var observation: NSKeyValueObservation?
    init(_ report: @escaping @Sendable (Double) -> Void) {
        // 2.10.22: at most ~5 updates a second (and the final one), so the UI isn't flooded on big files
        let gate = ProgressGate()
        self.report = { p in if gate.pass(p) { report(p) } }
    }
    func urlSession(_ session: URLSession, didCreateTask task: URLSessionTask) {
        observation = task.progress.observe(\.fractionCompleted, options: [.new]) { [report] p, _ in report(p.fractionCompleted) }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64, totalBytesSent: Int64, totalBytesExpectedToSend: Int64) {
        if totalBytesExpectedToSend > 0 { report(Double(totalBytesSent) / Double(totalBytesExpectedToSend)) }
    }
}

/// 2.10.22: lets a progress value through at most every 0.2 s (always the final one).
final class ProgressGate: @unchecked Sendable {
    private let lock = NSLock()
    private var last: CFAbsoluteTime = 0
    func pass(_ p: Double) -> Bool {
        let now = CFAbsoluteTimeGetCurrent()
        lock.lock(); defer { lock.unlock() }
        guard p >= 1 || now - last >= 0.2 else { return false }
        last = now; return true
    }
}

/// 2.9: a random id kept in this phone's Keychain (survives reinstalling the app, never leaves as-is).
/// Only its SHA-256 is sent, so the server can refuse sign-ups from a device whose account was banned.
/// It is not a hardware id: erasing the phone resets it.
enum DeviceID {
    static let hash: String = {
        var raw = Keychain.load(account: "device-id")
        if raw == nil {
            let r = Data((0..<32).map { _ in UInt8.random(in: 0...255) })
            Keychain.save(r, account: "device-id")
            raw = r
        }
        return SHA256.hash(data: raw!).map { String(format: "%02x", $0) }.joined()
    }()
}
