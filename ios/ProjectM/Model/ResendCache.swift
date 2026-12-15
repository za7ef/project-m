import Foundation
import CryptoKit

/// 2.10.20 automatic session repair (Signal/WhatsApp-style retry).
/// The plaintext payloads of recent outgoing 1:1 messages, kept ONLY on this device so a message the peer could not
/// decrypt can be re-encrypted over a fresh session and sent again. The file is sealed with AES-GCM under a random key
/// that lives in the Keychain (this device only) and has complete file protection. Nothing here ever leaves the phone:
/// a resend is a new PM1 ciphertext produced locally. Entries expire after 7 days; at most 400 are kept.
enum ResendCache {   // used from the main actor only
    struct Entry: Codable {
        var peer: String
        var payload: Data       // JSON payload as it was encrypted
        var at: Date
        var sid: String?        // the server's message id, from the «sent» reply
        var tries: Int          // how many times it was already re-sent (max 3)
    }
    static let maxTries = 3
    private static var entries: [String: Entry]?          // ref -> entry
    private static let skip: Set<String> = ["sync", "retry", "read", "call", "game", "profileKey", "gkeys", "status", "statusSeen", "statusDelete"]

    private static var url: URL { LocalStore.chatsURL.deletingLastPathComponent().appendingPathComponent("resend.bin") }

    private static func key() -> SymmetricKey {
        if let d = Keychain.load(account: "resendKey"), d.count == 32 { return SymmetricKey(data: d) }
        let k = SymmetricKey(size: .bits256)
        Keychain.save(k.withUnsafeBytes { Data($0) }, account: "resendKey")
        return k
    }

    private static func load() -> [String: Entry] {
        if let e = entries { return e }
        var out: [String: Entry] = [:]
        if let d = try? Data(contentsOf: url), let box = try? AES.GCM.SealedBox(combined: d),
           let plain = try? AES.GCM.open(box, using: key()), let e = try? JSONDecoder().decode([String: Entry].self, from: plain) { out = e }
        entries = out
        return out
    }

    private static func save(_ e: [String: Entry]) {
        entries = e
        guard let d = try? JSONEncoder().encode(e), let sealed = try? AES.GCM.seal(d, using: key()).combined else { return }
        try? sealed.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// Called just before a 1:1 payload is encrypted. Control messages are not kept.
    static func put(ref: String, peer: String, payload: [String: Any]) {
        guard let kind = payload["kind"] as? String, !skip.contains(kind),
              let d = try? JSONSerialization.data(withJSONObject: payload) else { return }
        var e = load()
        let cutoff = Date().addingTimeInterval(-7 * 24 * 3600)
        e = e.filter { $0.value.at > cutoff }
        if e.count >= 400 { for k in e.sorted(by: { $0.value.at < $1.value.at }).prefix(e.count - 399).map(\.key) { e.removeValue(forKey: k) } }
        e[ref] = Entry(peer: peer, payload: d, at: Date(), sid: nil, tries: payload["rtn"] as? Int ?? 0)
        save(e)
    }

    static func bind(ref: String, sid: String) {
        var e = load()
        guard e[ref] != nil else { return }
        e[ref]?.sid = sid
        save(e)
    }

    /// The payload the peer asked for again, or nil (unknown id, other peer, expired, or already re-sent 3 times).
    static func take(sid: String, peer: String) -> [String: Any]? {
        var e = load()
        guard let hit = e.first(where: { $0.value.sid == sid }), hit.value.peer == peer else { return nil }
        let ref = hit.key, entry = hit.value
        guard entry.tries < maxTries, entry.at > Date().addingTimeInterval(-7 * 24 * 3600),
              var p = try? JSONSerialization.jsonObject(with: entry.payload) as? [String: Any] else { return nil }
        e.removeValue(forKey: ref)   // the resend is cached again under its own ref/sid with tries + 1
        save(e)
        p["rt"] = sid
        p["rtn"] = entry.tries + 1
        return p
    }

    static func wipe() { entries = [:]; try? FileManager.default.removeItem(at: url); Keychain.delete(account: "resendKey") }
}
