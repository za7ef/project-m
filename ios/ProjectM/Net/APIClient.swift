// Copyright © 2026 za7ef
// Server connection: REST for keys and accounts, WebSocket for encrypted messages. URLSession only.
import Foundation

struct APIError: Error, LocalizedError {
    let code: String
    let status: Int
    var errorDescription: String? {
        switch code {
        case "username_taken": return "اسم المستخدم محجوز، جرّب اسمًا آخر."
        case "bad_username": return "اسم المستخدم: من 3 إلى 24 حرفًا إنجليزيًا صغيرًا أو أرقامًا أو _."
        case "not_found": return "المستخدم غير موجود."
        case "rate_limited": return "محاولات كثيرة، حاول بعد قليل."
        case "unauthorized": return "انتهت صلاحية الجلسة. سجّل الدخول من جديد."
        case "bad_credentials": return "اسم المستخدم أو كلمة المرور غير صحيحة."
        case "not_contact": return "يمكن المراسلة بعد قبول طلب الإضافة فقط."
        case "no_request": return "لم يعد الطلب موجودًا."
        case "too_large": return "الملف أكبر من الحد المسموح (100 ميجابايت)."
        case "quota": return "امتلأت مساحة المرفقات المعلّقة (1 جيجابايت). انتظر حتى يستلمها الطرف الآخر."
        case "blob_gone": return "لم يعد الملف متاحًا على الخادم."
        case "not_member": return "لست عضوًا في هذه المجموعة."
        case "not_admin": return "هذا الإجراء للمشرفين فقط."
        case "admins_only": return "الإرسال في هذه المجموعة للمشرفين فقط."
        case "too_many_members": return "الحد الأقصى 256 عضوًا."
        case "too_many_statuses": return "وصلت للحد الأقصى (30 تحديثًا خلال 24 ساعة)."
        default: return "تعذّر الاتصال بالخادم (\(code))."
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
        var req = URLRequest(url: base.appendingPathComponent(path))
        req.httpMethod = method
        req.setValue("application/json", forHTTPHeaderField: "content-type")
        if auth, let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        if let body { req.httpBody = try JSONSerialization.data(withJSONObject: body) }
        let (data, resp) = try await session.data(for: req)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if status >= 400 {
            let code = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String ?? "http_\(status)"
            throw APIError(code: code, status: status)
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

    func downloadBlob(_ id: String, progress: (@Sendable (Double) -> Void)? = nil) async throws -> Data {
        var req = URLRequest(url: base.appendingPathComponent("v1/blobs/\(id)"), timeoutInterval: 600)
        if let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        // 2.8.6: a download task so its Progress reports real bytes
        let (file, resp) = try await session.download(for: req, delegate: progress.map { TaskProgress($0) })
        defer { try? FileManager.default.removeItem(at: file) }
        let d = try Data(contentsOf: file)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if status >= 400 { throw APIError(code: status == 404 ? "blob_gone" : "http_\(status)", status: status) }
        return d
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
    init(_ report: @escaping @Sendable (Double) -> Void) { self.report = report }
    func urlSession(_ session: URLSession, didCreateTask task: URLSessionTask) {
        observation = task.progress.observe(\.fractionCompleted, options: [.new]) { [report] p, _ in report(p.fractionCompleted) }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didSendBodyData bytesSent: Int64, totalBytesSent: Int64, totalBytesExpectedToSend: Int64) {
        if totalBytesExpectedToSend > 0 { report(Double(totalBytesSent) / Double(totalBytesExpectedToSend)) }
    }
}
