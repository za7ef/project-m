// Copyright © 2026 za7ef
// Group encryption, Signal-style Sender Keys: each member has a chain key and a signing key, shared with the
// other members one by one inside PM1. A message is encrypted once and the server fans it out.
// Name and photo are sealed with a separate group key. See PROTOCOL.md §Groups.
import CryptoKit
import Foundation

/// One member's sender key for one group.
struct SenderKey: Codable, Equatable {
    var keyId: UInt32
    var chainKey: Data          // current chain key
    var iteration: UInt32       // index of the next message
    var sigPub: Data            // Ed25519 public key (raw, 32 bytes)
    var sigPriv: Data?          // only on our own key
    var skipped: [UInt32: Data]? // iteration -> message key, for messages that arrive out of order

    static let maxSkip: UInt32 = 2000

    static func generate() -> SenderKey {
        let sig = Curve25519.Signing.PrivateKey()
        var id: UInt32 = 0
        _ = withUnsafeMutableBytes(of: &id) { SecRandomCopyBytes(kSecRandomDefault, 4, $0.baseAddress!) }
        return SenderKey(keyId: id & 0x7FFF_FFFF, chainKey: Data(SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }),
                         iteration: 0, sigPub: sig.publicKey.rawRepresentation, sigPriv: sig.rawRepresentation)
    }

    /// The copy we hand to other members: current chain state, no private signing key.
    var distribution: [String: Any] {
        ["keyId": keyId, "chain": chainKey.base64EncodedString(), "iter": iteration, "sigPub": sigPub.base64EncodedString()]
    }

    init(keyId: UInt32, chainKey: Data, iteration: UInt32, sigPub: Data, sigPriv: Data? = nil) {
        self.keyId = keyId; self.chainKey = chainKey; self.iteration = iteration; self.sigPub = sigPub; self.sigPriv = sigPriv
    }

    init?(distribution d: [String: Any]) {
        guard let id = (d["keyId"] as? NSNumber)?.uint32Value, let ck = (d["chain"] as? String).flatMap({ Data(base64Encoded: $0) }),
              let it = (d["iter"] as? NSNumber)?.uint32Value, let sp = (d["sigPub"] as? String).flatMap({ Data(base64Encoded: $0) }),
              ck.count == 32, sp.count == 32 else { return nil }
        self.init(keyId: id, chainKey: ck, iteration: it, sigPub: sp)
    }
}

enum GroupCrypto {
    static let magic = Data("G1".utf8)
    static let headerSize = 2 + 16 + 4 + 4

    static func step(_ ck: Data) -> (messageKey: Data, next: Data) {
        let k = SymmetricKey(data: ck)
        return (Data(HMAC<SHA256>.authenticationCode(for: Data([1]), using: k)), Data(HMAC<SHA256>.authenticationCode(for: Data([2]), using: k)))
    }

    static func keys(_ mk: Data) -> (SymmetricKey, AES.GCM.Nonce) {
        let okm = HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: mk), salt: Data(count: 32),
                                         info: Data("ProjectM_SenderKey_v1".utf8), outputByteCount: 44).withUnsafeBytes { Data($0) }
        return (SymmetricKey(data: okm.prefix(32)), try! AES.GCM.Nonce(data: okm.suffix(12)))
    }

    static func header(gid: Data, keyId: UInt32, iteration: UInt32) -> Data {
        var h = magic + gid
        withUnsafeBytes(of: keyId.bigEndian) { h.append(contentsOf: $0) }
        withUnsafeBytes(of: iteration.bigEndian) { h.append(contentsOf: $0) }
        return h
    }

    /// Encrypts with our own sender key and advances it.
    static func seal(_ plain: Data, gid: Data, key: inout SenderKey) throws -> Data {
        guard let sp = key.sigPriv else { throw PM1Error.badKey }
        let (mk, next) = step(key.chainKey)
        let body = try sealBody(plain, gid: gid, keyId: key.keyId, iteration: key.iteration, messageKey: mk)
        let sig = try Curve25519.Signing.PrivateKey(rawRepresentation: sp).signature(for: body)
        key.chainKey = next
        key.iteration &+= 1
        return body + sig
    }

    /// Header + ciphertext + tag (everything the signature covers). Deterministic, used by the test vectors.
    static func sealBody(_ plain: Data, gid: Data, keyId: UInt32, iteration: UInt32, messageKey: Data) throws -> Data {
        let h = header(gid: gid, keyId: keyId, iteration: iteration)
        let (k, n) = keys(messageKey)
        let box = try AES.GCM.seal(plain, using: k, nonce: n, authenticating: h)
        return h + box.ciphertext + box.tag
    }

    /// Reads gid, keyId and iteration without decrypting.
    static func parse(_ wire: Data) -> (gid: Data, keyId: UInt32, iteration: UInt32)? {
        let w = Data(wire)
        guard w.count >= headerSize + 16 + 64, w.prefix(2) == magic else { return nil }
        let gid = w.subdata(in: 2..<18)
        let id = w.subdata(in: 18..<22).reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
        let it = w.subdata(in: 22..<26).reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
        return (gid, id, it)
    }

    /// Verifies the signature, then decrypts with the sender's key (skipping forward if needed).
    static func open(_ wire: Data, key: inout SenderKey) throws -> Data {
        let w = Data(wire)
        guard let p = parse(w), p.keyId == key.keyId else { throw PM1Error.badKey }
        let it = p.iteration
        let body = w.prefix(w.count - 64), sig = w.suffix(64)
        guard try Curve25519.Signing.PublicKey(rawRepresentation: key.sigPub).isValidSignature(sig, for: body) else { throw PM1Error.badSignature }
        var k = key
        let mk: Data
        if it < k.iteration {
            guard let saved = k.skipped?[it] else { throw PM1Error.badMessage }   // replay or too old
            mk = saved
            k.skipped?.removeValue(forKey: it)
        } else {
            guard it - k.iteration <= SenderKey.maxSkip else { throw PM1Error.tooManySkipped }
            var ck = k.chainKey
            while k.iteration < it {
                let (m, n) = step(ck)
                k.skipped = k.skipped ?? [:]
                k.skipped?[k.iteration] = m
                ck = n; k.iteration += 1
            }
            let (m, n) = step(ck)
            mk = m; k.chainKey = n; k.iteration = it + 1
            if let s = k.skipped, s.count > Int(SenderKey.maxSkip) {
                k.skipped = s.filter { $0.key + SenderKey.maxSkip >= k.iteration }
            }
        }
        let h = body.prefix(headerSize)
        let (aes, nonce) = keys(mk)
        let box = try AES.GCM.SealedBox(nonce: nonce, ciphertext: body.subdata(in: headerSize..<(body.count - 16)), tag: body.suffix(16))
        let plain = try AES.GCM.open(box, using: aes, authenticating: h)
        key = k
        return plain
    }

    // MARK: group state (name, photo, description)

    static func stateAAD(_ gidHex: String) -> Data { Data("ProjectM_Group_v1|\(gidHex)".utf8) }

    static func sealState(_ plain: Data, key: Data, gidHex: String, nonce: AES.GCM.Nonce = AES.GCM.Nonce()) throws -> Data {
        let box = try AES.GCM.seal(plain, using: SymmetricKey(data: key), nonce: nonce, authenticating: stateAAD(gidHex))
        return Data(nonce) + box.ciphertext + box.tag
    }

    static func openState(_ blob: Data, key: Data, gidHex: String) throws -> Data {
        let b = Data(blob)
        guard b.count >= 28 else { throw PM1Error.badMessage }
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: b.prefix(12)), ciphertext: b.subdata(in: 12..<(b.count - 16)), tag: b.suffix(16))
        return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: stateAAD(gidHex))
    }
}

extension Data {
    init?(hex: String) {
        guard hex.count % 2 == 0 else { return nil }
        var d = Data(capacity: hex.count / 2), i = hex.startIndex
        while i < hex.endIndex {
            let j = hex.index(i, offsetBy: 2)
            guard let b = UInt8(hex[i..<j], radix: 16) else { return nil }
            d.append(b); i = j
        }
        self = d
    }
    var hex: String { map { String(format: "%02x", $0) }.joined() }
}
