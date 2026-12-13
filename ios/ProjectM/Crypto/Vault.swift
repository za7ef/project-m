// Copyright © 2026 za7ef
// Account vault: the password never leaves the device.
// PBKDF2-HMAC-SHA256 (CommonCrypto, a system framework) -> master key -> HKDF:
//   authKey  -> sent to the server, which stores only an argon2id hash of it
//   vaultKey -> stays on the device; seals the identity keys and the chat backup (AES-256-GCM)
import CommonCrypto
import CryptoKit
import Foundation
import Security

public enum PM1Vault {
    public static let iterations = 600_000
    static let infoAuth = Data("ProjectM_Auth_v1".utf8)
    static let infoVault = Data("ProjectM_Vault_v1".utf8)

    public struct Keys { public let master: Data; public let auth: Data; public let vault: Data }

    public static func newSalt() -> Data {
        var b = [UInt8](repeating: 0, count: 16)
        _ = SecRandomCopyBytes(kSecRandomDefault, b.count, &b)
        return Data(b)
    }

    /// Slow on purpose (~0.3–0.6 s on iPhone); call off the main actor.
    public static func derive(password: String, salt: Data, iterations: Int = iterations) throws -> Keys {
        let pw = Array(password.precomposedStringWithCanonicalMapping.utf8)
        var out = [UInt8](repeating: 0, count: 32)
        let rc = salt.withUnsafeBytes { s in
            pw.withUnsafeBufferPointer { p in
                p.withMemoryRebound(to: Int8.self) { pi in
                    CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), pi.baseAddress, pw.count,
                                         s.bindMemory(to: UInt8.self).baseAddress, salt.count,
                                         CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), UInt32(iterations), &out, 32)
                }
            }
        }
        guard Int(rc) == kCCSuccess else { throw PM1Error.badKey }
        let master = Data(out)
        let zero = Data(repeating: 0, count: 32)
        return Keys(master: master,
                    auth: PM1.hkdf(master, salt: zero, info: infoAuth, count: 32),
                    vault: PM1.hkdf(master, salt: zero, info: infoVault, count: 32))
    }

    static func aad(_ kind: String, _ username: String) -> Data { Data("ProjectM_\(kind)_v1|\(username)".utf8) }

    /// Output: nonce(12) | ciphertext | tag(16)
    public static func seal(_ plain: Data, key: Data, kind: String, username: String, nonce: Data? = nil) throws -> Data {
        let n = try nonce.map { try AES.GCM.Nonce(data: $0) } ?? AES.GCM.Nonce()
        let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: n, authenticating: aad(kind, username))
        return box.combined!
    }

    public static func open(_ blob: Data, key: Data, kind: String, username: String) throws -> Data {
        guard blob.count >= 28 else { throw PM1Error.badMessage }
        return try AES.GCM.open(AES.GCM.SealedBox(combined: blob), using: SymmetricKey(data: key), authenticating: aad(kind, username))
    }

    public static func sealIdentity(_ id: PM1Identity, key: Data, username: String) throws -> Data {
        try seal(id.dhPriv + id.sigPriv, key: key, kind: "IdBlob", username: username)
    }

    public static func openIdentity(_ blob: Data, key: Data, username: String) throws -> PM1Identity {
        let p = try open(blob, key: key, kind: "IdBlob", username: username)
        guard p.count == 64 else { throw PM1Error.badKey }
        return PM1Identity(dhPriv: p.prefix(32), sigPriv: p.suffix(32))
    }
}
