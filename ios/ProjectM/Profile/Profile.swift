// Copyright © 2026 za7ef
// Profiles, Signal-style: name, status and photo are sealed with a per-user profile key.
// The server stores only the ciphertext; the key is shared with accepted contacts inside PM1 messages.
import CryptoKit
import Foundation
import UIKit

struct Profile: Codable, Equatable {
    var name: String?
    var status: String?
    var photo: Data?             // JPEG, 512×512
    var v = 1

    static let maxName = 32
    static let maxStatus = 140
    static let statusPresets = [String(localized: "متاح"), String(localized: "مشغول"), String(localized: "في العمل"), String(localized: "لا أستطيع الكلام، راسلني"), String(localized: "في اجتماع"), String(localized: "نائم 😴")]

    var trimmedName: String? { name.map { String($0.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.maxName)) }.flatMap { $0.isEmpty ? nil : $0 } }
    var trimmedStatus: String? { status.map { String($0.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Self.maxStatus)) }.flatMap { $0.isEmpty ? nil : $0 } }
}

enum ProfileCrypto {
    static func aad(_ username: String) -> Data { Data("ProjectM_Profile_v1|\(username)".utf8) }

    static func seal(_ p: Profile, key: Data, username: String, nonce: AES.GCM.Nonce = AES.GCM.Nonce()) throws -> Data {
        try sealRaw(JSONEncoder().encode(p), key: key, username: username, nonce: nonce)
    }

    static func sealRaw(_ plain: Data, key: Data, username: String, nonce: AES.GCM.Nonce) throws -> Data {
        let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: nonce, authenticating: aad(username))
        return Data(nonce) + box.ciphertext + box.tag
    }

    static func openRaw(_ blob: Data, key: Data, username: String) throws -> Data {
        let b = Data(blob)
        guard b.count >= 28 else { throw PM1Error.badMessage }
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: b.prefix(12)), ciphertext: b.subdata(in: 12..<(b.count - 16)), tag: b.suffix(16))
        return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: aad(username))
    }

    static func open(_ blob: Data, key: Data, username: String) throws -> Profile {
        var p = try JSONDecoder().decode(Profile.self, from: openRaw(blob, key: key, username: username))
        p.name = p.trimmedName; p.status = p.trimmedStatus
        if let ph = p.photo, ph.count > 1_100_000 || UIImage(data: ph) == nil { p.photo = nil }
        return p
    }

    /// Square 512 px JPEG, shrinking quality until it fits ~1 MB (usually ~60–120 KB).
    static func photoData(_ img: UIImage) -> Data? {
        let size = CGSize(width: 512, height: 512)
        let fmt = UIGraphicsImageRendererFormat(); fmt.scale = 1
        let out = UIGraphicsImageRenderer(size: size, format: fmt).image { _ in
            let s = img.size, scale = max(size.width / s.width, size.height / s.height)
            let w = s.width * scale, h = s.height * scale
            img.draw(in: CGRect(x: (size.width - w) / 2, y: (size.height - h) / 2, width: w, height: h))
        }
        for q in [0.82, 0.7, 0.55, 0.4] as [CGFloat] {
            if let d = out.jpegData(compressionQuality: q), d.count <= 1_000_000 { return d }
        }
        return nil
    }
}
