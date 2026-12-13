// Copyright © 2026 za7ef
// 2.5 «التحديثات»: 24-hour statuses. Each status is sealed with its own random key (same AES-GCM format as
// attachments); the key goes to each viewer inside PM1. The server keeps ciphertext and the audience only.
import Foundation

struct StatusItem: Codable, Identifiable, Equatable {
    enum Kind: String, Codable { case text, image, video }

    var id: String                 // server id (32 hex)
    var owner: String
    var created: Date
    var expires: Date
    var key: Data
    var sha256: String
    // filled after download (or at once for our own)
    var kind: Kind?
    var text: String?
    var bg: RGBA?
    var mediaFile: String?         // MediaStore
    var duration: Double?
    var failed: Bool?
    // viewer side
    var seen: Bool?
    // owner side
    var audience: [String]?
    var viewers: [String: Date]?   // who opened it (only if their read receipts are on)

    var ready: Bool { kind != nil }
    var expired: Bool { expires <= Date() }

    static let maxText = 700
    static let maxVideoSeconds = 30.0
    static let backgrounds: [RGBA] = [RGBA(0.36, 0.25, 0.85), RGBA(0.05, 0.45, 0.85), RGBA(0.95, 0.40, 0.35),
                                      RGBA(0.15, 0.60, 0.45), RGBA(0.12, 0.13, 0.16), RGBA(0.95, 0.62, 0.20)]
}

/// Plaintext before sealing: "S1" | u32 BE json length | JSON {kind, text?, bg?, dur?, v} | media bytes.
enum StatusCodec {
    static let magic = Data("S1".utf8)

    static func pack(kind: StatusItem.Kind, text: String?, bg: RGBA?, duration: Double?, media: Data?) throws -> Data {
        var j: [String: Any] = ["kind": kind.rawValue, "v": 1]
        if let text, !text.isEmpty { j["text"] = String(text.prefix(StatusItem.maxText)) }
        if let bg { j["bg"] = [bg.r, bg.g, bg.b] }
        if let duration { j["dur"] = duration }
        let jd = try JSONSerialization.data(withJSONObject: j)
        var n = UInt32(jd.count).bigEndian
        return magic + Data(bytes: &n, count: 4) + jd + (media ?? Data())
    }

    struct Unpacked { var kind: StatusItem.Kind; var text: String?; var bg: RGBA?; var duration: Double?; var media: Data? }

    static func unpack(_ d: Data) -> Unpacked? {
        let b = Data(Array(d))   // zero-based indices
        guard b.count >= 6, b.prefix(2) == magic else { return nil }
        let n = Int(b[2]) << 24 | Int(b[3]) << 16 | Int(b[4]) << 8 | Int(b[5])
        guard n > 0, n <= 16_384, b.count >= 6 + n,
              let j = try? JSONSerialization.jsonObject(with: b.subdata(in: 6..<(6 + n))) as? [String: Any],
              let kind = (j["kind"] as? String).flatMap(StatusItem.Kind.init(rawValue:)) else { return nil }
        let media = b.count > 6 + n ? b.subdata(in: (6 + n)..<b.count) : nil
        if kind != .text && media == nil { return nil }
        var bg: RGBA?
        if let c = j["bg"] as? [Double], c.count == 3, c.allSatisfy({ (0...1).contains($0) }) { bg = RGBA(c[0], c[1], c[2]) }
        let text = (j["text"] as? String).map { String($0.prefix(StatusItem.maxText)) }
        if kind == .text && (text ?? "").isEmpty { return nil }
        return Unpacked(kind: kind, text: text, bg: bg, duration: (j["dur"] as? Double).map { min($0, StatusItem.maxVideoSeconds + 1) }, media: media)
    }
}

extension LocalStore {
    static var statusesURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("statuses.json") }
}
