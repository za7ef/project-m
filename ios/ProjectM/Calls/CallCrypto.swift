// Copyright © 2026 za7ef
// Call media packets: relay header (38 bytes) | seq (u64 BE) | AES-256-GCM(kind(1) | data) | tag(16).
// The call secret (32 random bytes) is created by the caller and sent inside the PM1 end-to-end session,
// so the relay server never sees it. Each direction has its own key, so nonces never repeat across sides.
import CryptoKit
import Foundation

enum CallCrypto {
    static let headerSize = 38
    static let info = Data("ProjectM_CallKey_v1".utf8)

    static func key(secret: Data, callId: Data, side: UInt8) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: secret), salt: callId,
                               info: info + Data([side]), outputByteCount: 32)
    }

    static func header(callId: Data, side: UInt8, expiry: UInt32, ticket: Data) -> Data {
        Data([0x50]) + callId + Data([side]) + PM1.be32(expiry) + ticket
    }

    static func nonce(side: UInt8, seq: UInt64) -> Data {
        Data([side, 0, 0, 0]) + withUnsafeBytes(of: seq.bigEndian) { Data($0) }
    }

    static func seal(key: SymmetricKey, side: UInt8, seq: UInt64, header: Data, kind: UInt8, data: Data) throws -> Data {
        let box = try AES.GCM.seal(Data([kind]) + data, using: key,
                                   nonce: AES.GCM.Nonce(data: nonce(side: side, seq: seq)), authenticating: header)
        return header + withUnsafeBytes(of: seq.bigEndian) { Data($0) } + box.ciphertext + box.tag
    }

    /// Returns (side, seq, kind, data); the key must be the sender side's key.
    static func open(key: SymmetricKey, packet p: Data) throws -> (UInt8, UInt64, UInt8, Data) {
        let b = Data(p)
        guard b.count >= headerSize + 8 + 1 + 16 else { throw PM1Error.badMessage }
        let header = b.prefix(headerSize)
        let side = b[17]
        let seq = b.subdata(in: headerSize..<(headerSize + 8)).reduce(UInt64(0)) { $0 << 8 | UInt64($1) }
        let ct = b.subdata(in: (headerSize + 8)..<(b.count - 16))
        let tag = b.suffix(16)
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: nonce(side: side, seq: seq)), ciphertext: ct, tag: tag)
        let pt = try AES.GCM.open(box, using: key, authenticating: header)
        guard let kind = pt.first else { throw PM1Error.badMessage }
        return (side, seq, kind, pt.dropFirst())
    }
}
