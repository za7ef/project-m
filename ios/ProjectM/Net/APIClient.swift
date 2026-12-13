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
