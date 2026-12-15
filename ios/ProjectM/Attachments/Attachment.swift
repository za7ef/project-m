// Copyright © 2026 za7ef
// Attachments, Signal-style: each file is sealed on the phone with its own random AES-256-GCM key.
// The server stores only the ciphertext; key, digest, type and a tiny thumbnail travel inside the PM1 message.
import CryptoKit
import Foundation

enum AttachmentKind: String, Codable { case image, video, file, voice, location, sticker, gif }   // 2.8: sticker, gif

struct Attachment: Codable, Equatable {
    var kind: AttachmentKind
    var blobId: String?          // nil for location, or before upload finishes
    var key: Data?               // 32 bytes, only inside the E2E message and the encrypted backup
    var sha256: String?          // hex digest of the ciphertext
    var mime: String = "application/octet-stream"
    var size: Int = 0            // plaintext bytes
    var name: String?
    var width: Int?
    var height: Int?
    var duration: Double?
    var thumb: Data?             // small JPEG (≤ ~6 KB), shown before download
    var waveform: [UInt8]?       // voice notes: 0...255 levels
    var lat: Double?
    var lon: Double?
    var place: String?
    var album: String?           // 2.10.6: photos/videos sent together share it (shown as a stack); older apps ignore it
    var live: LivePart?          // 2.10.6: Live Photo motion (its own encrypted blob); older apps show only the still
    // local only (not sent)
    var localFile: String?       // file name inside MediaStore when the plaintext is on this phone
    var failed: Bool?

    /// Fields sent inside the PM1 message (no local state).
    var wire: [String: Any] {
        var d: [String: Any] = ["kind": kind.rawValue, "mime": mime, "size": size]
        if let blobId { d["id"] = blobId }
        if let key { d["key"] = key.base64EncodedString() }
        if let sha256 { d["sha256"] = sha256 }
        if let name { d["name"] = String(name.prefix(200)) }
        if let width { d["w"] = width }
        if let height { d["h"] = height }
        if let duration { d["dur"] = duration }
        if let thumb { d["thumb"] = thumb.base64EncodedString() }
        if let waveform { d["wave"] = Data(waveform).base64EncodedString() }
        if let lat, let lon { d["lat"] = lat; d["lon"] = lon }
        if let place { d["place"] = String(place.prefix(200)) }
        if let album { d["album"] = String(album.prefix(64)) }
        if let live, let id = live.blobId, let k = live.key, let sha = live.sha256 {
            d["live"] = ["id": id, "key": k.base64EncodedString(), "sha256": sha, "size": live.size]
        }
        return d
    }

    init(kind: AttachmentKind) { self.kind = kind }

    init?(wire d: [String: Any]) {
        guard let k = (d["kind"] as? String).flatMap(AttachmentKind.init(rawValue:)) else { return nil }
        kind = k
        mime = String((d["mime"] as? String ?? "application/octet-stream").prefix(100))
        size = d["size"] as? Int ?? 0
        name = (d["name"] as? String).map { String($0.prefix(200)) }
        width = d["w"] as? Int; height = d["h"] as? Int; duration = d["dur"] as? Double
        thumb = (d["thumb"] as? String).flatMap { Data(base64Encoded: $0) }.flatMap { $0.count <= 16_384 ? $0 : nil }
        waveform = (d["wave"] as? String).flatMap { Data(base64Encoded: $0) }.map { Array($0.prefix(200)) }
        lat = d["lat"] as? Double; lon = d["lon"] as? Double
        place = (d["place"] as? String).map { String($0.prefix(200)) }
        album = (d["album"] as? String).map { String($0.prefix(64)) }
        if k == .image, let l = d["live"] as? [String: Any], let id = l["id"] as? String, id.count == 32, id.allSatisfy(\.isHexDigit),
           let kb = l["key"] as? String, let lk = Data(base64Encoded: kb), lk.count == 32,
           let sha = l["sha256"] as? String, sha.count == 64 {
            var p = LivePart(); p.blobId = id; p.key = lk; p.sha256 = sha; p.size = min(l["size"] as? Int ?? 0, 30_000_000)
            live = p
        }
        if k != .location {
            guard let id = d["id"] as? String, id.count == 32, id.allSatisfy(\.isHexDigit),
                  let kb = d["key"] as? String, let key = Data(base64Encoded: kb), key.count == 32,
                  let sha = d["sha256"] as? String, sha.count == 64 else { return nil }
            blobId = id; self.key = key; sha256 = sha
        } else {
            guard let lat, let lon, abs(lat) <= 90, abs(lon) <= 180 else { return nil }
        }
    }
}

/// 2.10.6: the short video of a Live Photo, sealed with its own key like any attachment.
struct LivePart: Codable, Equatable {
    var blobId: String?
    var key: Data?
    var sha256: String?
    var size: Int = 0
    var localFile: String?       // local only
}

enum AttachmentCrypto {
    static let aad = Data("ProjectM_Attachment_v1".utf8)

    /// Returns (blob = nonce | ciphertext | tag, key, sha256 hex of blob).
    static func seal(_ plain: Data, key: SymmetricKey = SymmetricKey(size: .bits256), nonce: AES.GCM.Nonce = AES.GCM.Nonce()) throws -> (Data, Data, String) {
        let box = try AES.GCM.seal(plain, using: key, nonce: nonce, authenticating: aad)
        let blob = Data(nonce) + box.ciphertext + box.tag
        return (blob, key.withUnsafeBytes { Data($0) }, hex(SHA256.hash(data: blob)))
    }

    static func open(_ blob: Data, key: Data, sha256: String) throws -> Data {
        guard blob.count >= 28, hex(SHA256.hash(data: blob)) == sha256.lowercased() else { throw PM1Error.badMessage }
        let b = Data(blob)
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: b.prefix(12)), ciphertext: b.subdata(in: 12..<(b.count - 16)), tag: b.suffix(16))
        return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: aad)
    }

    static func hex<D: Sequence>(_ d: D) -> String where D.Element == UInt8 { d.map { String(format: "%02x", $0) }.joined() }
}

/// Decrypted media on this phone: Application Support/media, protected by iOS Data Protection, not in iCloud backup.
enum MediaStore {
    static var dir: URL {
        let d = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("media", isDirectory: true)
        if !FileManager.default.fileExists(atPath: d.path) {
            try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
            var u = d; var rv = URLResourceValues(); rv.isExcludedFromBackup = true; try? u.setResourceValues(rv)
        }
        return d
    }

    /// 2.10.21: plain file names inside media/ only.
    static func url(_ name: String) -> URL {
        let safe = name.isEmpty || name.contains("/") || name.contains("\\") || name == "." || name == ".." ? "invalid" : name
        return dir.appendingPathComponent(safe, isDirectory: false)
    }

    private static func plain(_ s: String, max: Int, extra: Set<Character> = []) -> Bool {
        !s.isEmpty && s.count <= max && s.allSatisfy { ($0.isASCII && ($0.isLetter || $0.isNumber)) || extra.contains($0) }
    }

    /// Saves plaintext; the name keeps the extension so Quick Look and players recognise the type.
    static func save(_ data: Data, id: String, ext: String) throws -> String {
        let safeId = plain(id, max: 96, extra: ["-", "_"]) ? id : UUID().uuidString
        let safeExt = ext.isEmpty ? "" : (plain(ext, max: 10) ? ext.lowercased() : "bin")
        let name = safeId + (safeExt.isEmpty ? "" : "." + safeExt)
        try data.write(to: url(name), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        return name
    }

    static func delete(_ name: String?) { if let name { try? FileManager.default.removeItem(at: url(name)) } }
    static func wipe() { try? FileManager.default.removeItem(at: dir) }

    static var totalBytes: Int {
        (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.fileSizeKey]))?
            .reduce(0) { $0 + ((try? $1.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0) } ?? 0
    }
}

extension ChatMessage {
    /// One-line summary for the chat list.
    var preview: String {
        if deleted == true { return String(localized: "🚫 تم حذف هذه الرسالة") }
        guard let a = attachment else { return text }
        let label: String
        switch a.kind {
        case .image: label = String(localized: "📷 صورة")
        case .video: label = String(localized: "🎥 فيديو")
        case .file: label = "📄 " + (a.name ?? String(localized: "ملف"))
        case .voice: label = String(localized: "🎙️ رسالة صوتية")
        case .location: label = String(localized: "📍 موقع")
        case .sticker: label = String(localized: "ملصق")
        case .gif: label = "GIF"
        }
        return text.isEmpty ? label : label + ": " + text
    }
}
