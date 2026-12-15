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
    static let aad2 = Data("ProjectM_Attachment_v2".utf8)
    static let magic = Data("PMA2".utf8)
    static let chunk = 65536
    static let headSize = 16

    /// Upper bound of the sealed size for a file of `plainSize` bytes (download size checks).
    static func sealedSize(_ plainSize: Int) -> Int { headSize + plainSize + 16 * (plainSize / chunk + 1) }

    private static func be32(_ v: UInt32) -> Data { withUnsafeBytes(of: v.bigEndian) { Data($0) } }
    private static func chunkAAD(_ head: Data, _ i: UInt32, _ last: Bool) -> Data { aad2 + head + be32(i) + Data([last ? 1 : 0]) }

    /// 2.10.24 chunked format: "PMA2" | chunk u32 | base nonce(8) | pieces, each AES-256-GCM(ct|tag) with
    /// nonce = base|u32 index and aad = label|header|u32 index|last flag. Returns (blob, key, sha256 hex of blob).
    static func seal(_ plain: Data, key: SymmetricKey = SymmetricKey(size: .bits256), base fixedBase: Data? = nil, chunk: Int = AttachmentCrypto.chunk) throws -> (Data, Data, String) {
        let base = fixedBase ?? SymmetricKey(size: SymmetricKeySize(bitCount: 64)).withUnsafeBytes { Data($0) }   // random 8 bytes
        let head = magic + be32(UInt32(chunk)) + base
        let p = Data(plain)
        let n = p.isEmpty ? 1 : (p.count + chunk - 1) / chunk
        var out = Data(capacity: headSize + p.count + 16 * n)
        out.append(head)
        for i in 0..<n {
            let from = i * chunk, to = min(p.count, from + chunk)
            let nonce = try AES.GCM.Nonce(data: base + be32(UInt32(i)))
            let box = try AES.GCM.seal(p.subdata(in: from..<to), using: key, nonce: nonce, authenticating: chunkAAD(head, UInt32(i), i == n - 1))
            out.append(box.ciphertext); out.append(box.tag)
        }
        return (out, key.withUnsafeBytes { Data($0) }, hex(SHA256.hash(data: out)))
    }

    /// In-memory open (small items: statuses). Old single-piece blobs still open.
    static func open(_ blob: Data, key: Data, sha256: String) throws -> Data {
        let b = Data(blob)
        guard hex(SHA256.hash(data: b)) == sha256.lowercased() else { throw PM1Error.badMessage }
        if b.count >= headSize, b.prefix(4) == magic {
            var out = Data(capacity: b.count)
            var pos = 0
            try decode(key: SymmetricKey(data: key), read: { n in
                let end = min(b.count, pos + n); defer { pos = end }
                return b.subdata(in: pos..<end)
            }, write: { out.append($0) })
            return out
        }
        guard b.count >= 28 else { throw PM1Error.badMessage }
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: b.prefix(12)), ciphertext: b.subdata(in: 12..<(b.count - 16)), tag: b.suffix(16))
        return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: aad)
    }

    /// Streaming open: checks the digest of `src`, then writes the plaintext to `dst` one piece at a time.
    static func openFile(_ src: URL, key: Data, sha256: String, to dst: URL) throws {
        let h = try FileHandle(forReadingFrom: src)
        defer { try? h.close() }
        var hasher = SHA256()
        while let d = try h.read(upToCount: chunk * 4), !d.isEmpty { hasher.update(data: d) }
        guard hex(hasher.finalize()) == sha256.lowercased() else { throw PM1Error.badMessage }
        try h.seek(toOffset: 0)
        let first = try h.read(upToCount: 4) ?? Data()
        guard first == magic else {
            // a single-piece blob from an older version: small enough to open in memory
            let size = (try? FileManager.default.attributesOfItem(atPath: src.path))?[.size] as? Int ?? 0
            guard size <= 16 * 1024 * 1024 else { throw PM1Error.badMessage }
            let plain = try open(try Data(contentsOf: src), key: key, sha256: sha256)
            try plain.write(to: dst, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]); return
        }
        try h.seek(toOffset: 0)
        FileManager.default.createFile(atPath: dst.path, contents: nil, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        let w = try FileHandle(forWritingTo: dst)
        do {
            try decode(key: SymmetricKey(data: key), read: { n in (try h.read(upToCount: n)) ?? Data() }, write: { try w.write(contentsOf: $0) })
            try w.close()
        } catch { try? w.close(); try? FileManager.default.removeItem(at: dst); throw error }
    }

    private static func readFully(_ read: (Int) throws -> Data, _ n: Int) throws -> Data {
        var out = Data()
        while out.count < n { let d = try read(n - out.count); if d.isEmpty { break }; out.append(d) }
        return out
    }

    private static func decode(key: SymmetricKey, read: (Int) throws -> Data, write: (Data) throws -> Void) throws {
        let head = try readFully(read, headSize)
        guard head.count == headSize, head.prefix(4) == magic else { throw PM1Error.badMessage }
        let hb = [UInt8](head)
        let cs = Int(UInt32(hb[4]) << 24 | UInt32(hb[5]) << 16 | UInt32(hb[6]) << 8 | UInt32(hb[7]))
        guard cs >= 1024, cs <= 1024 * 1024 else { throw PM1Error.badMessage }
        let base = Data(hb[8..<16])
        let full = cs + 16
        var cur = try readFully(read, full)
        var idx: UInt32 = 0
        while true {
            guard cur.count >= 16 else { throw PM1Error.badMessage }
            // the last piece is the one followed by end of data
            let next = cur.count == full ? try readFully(read, full) : Data()
            let last = next.isEmpty
            let c = Data(cur)
            let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: base + be32(idx)),
                                            ciphertext: c.prefix(c.count - 16), tag: c.suffix(16))
            try write(try AES.GCM.open(box, using: key, authenticating: chunkAAD(head, idx, last)))
            if last { return }
            guard cur.count == full else { throw PM1Error.badMessage }
            cur = next; idx += 1
        }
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

    /// 2.10.24: moves a finished temporary file into place under a safe name.
    static func saveFile(_ src: URL, id: String, ext: String) throws -> String {
        let safeId = plain(id, max: 96, extra: ["-", "_"]) ? id : UUID().uuidString
        let safeExt = ext.isEmpty ? "" : (plain(ext, max: 10) ? ext.lowercased() : "bin")
        let name = safeId + (safeExt.isEmpty ? "" : "." + safeExt)
        let dst = url(name)
        try? FileManager.default.removeItem(at: dst)
        try FileManager.default.moveItem(at: src, to: dst)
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
