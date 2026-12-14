// PM1 — X3DH + Double Ratchet according to the published Signal specifications,
// implemented only with Apple's CryptoKit. No third-party code.
// Copyright © 2026 za7ef
//
// Documented deviation from the Signal spec: instead of XEdDSA (not available in CryptoKit)
// the identity is two keys: X25519 (key agreement) + Ed25519 (signing).
// Public identity blob = IKdh_pub(32) || IKsig_pub(32).
// The reference implementation and test vectors are in spec/ of the repository.

import Foundation
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif

public enum PM1Error: Error, Equatable {
    case badSignature, badMessage, tooManySkipped, decryptFailed, badKey, unsupportedVersion
}

public enum PM1 {
    public static let version: UInt8 = 1
    static let infoX3DH = Data("ProjectM_X3DH_v1".utf8)
    static let infoRK = Data("ProjectM_Ratchet_v1".utf8)
    static let infoMsg = Data("ProjectM_MsgKeys_v1".utf8)
    static let spkPrefix = Data("ProjectM_SPK_v1".utf8)
    static let maxSkip: UInt32 = 1000
    static let noOPK: UInt32 = 0xFFFF_FFFF
    static let zeros32 = Data(repeating: 0, count: 32)

    // MARK: primitives

    static func hkdf(_ ikm: Data, salt: Data, info: Data, count: Int) -> Data {
        let k = HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: ikm), salt: salt, info: info, outputByteCount: count)
        return k.withUnsafeBytes { Data($0) }
    }

    static func hmac(_ key: Data, _ byte: UInt8) -> Data {
        Data(HMAC<SHA256>.authenticationCode(for: Data([byte]), using: SymmetricKey(data: key)))
    }

    static func dh(_ priv: Data, _ pub: Data) throws -> Data {
        guard priv.count == 32, pub.count == 32 else { throw PM1Error.badKey }
        let k = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: priv)
        let p = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: pub)
        return try k.sharedSecretFromKeyAgreement(with: p).withUnsafeBytes { Data($0) }
    }

    static func kdfRK(_ rk: Data, _ dhOut: Data) -> (Data, Data) {
        let o = hkdf(dhOut, salt: rk, info: infoRK, count: 64)
        return (o.prefix(32), o.suffix(32))
    }

    /// returns (next chain key, message key)
    static func kdfCK(_ ck: Data) -> (Data, Data) { (hmac(ck, 0x02), hmac(ck, 0x01)) }

    static func messageKeys(_ mk: Data) -> (Data, Data) {
        let o = hkdf(mk, salt: zeros32, info: infoMsg, count: 44)
        return (o.prefix(32), o.suffix(12))
    }

    static func seal(_ mk: Data, _ pt: Data, ad: Data) throws -> Data {
        let (key, nonce) = messageKeys(mk)
        let box = try AES.GCM.seal(pt, using: SymmetricKey(data: key), nonce: try AES.GCM.Nonce(data: nonce), authenticating: ad)
        return box.ciphertext + box.tag
    }

    static func open(_ mk: Data, _ ct: Data, ad: Data) throws -> Data {
        guard ct.count >= 16 else { throw PM1Error.badMessage }
        let (key, nonce) = messageKeys(mk)
        do {
            let box = try AES.GCM.SealedBox(nonce: try AES.GCM.Nonce(data: nonce), ciphertext: ct.prefix(ct.count - 16), tag: ct.suffix(16))
            return try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: ad)
        } catch { throw PM1Error.decryptFailed }
    }

    static func be32(_ v: UInt32) -> Data { withUnsafeBytes(of: v.bigEndian) { Data($0) } }
    static func readBE32(_ d: Data, _ at: Int) -> UInt32 {
        let b = [UInt8](d[(d.startIndex + at)..<(d.startIndex + at + 4)])
        return UInt32(b[0]) << 24 | UInt32(b[1]) << 16 | UInt32(b[2]) << 8 | UInt32(b[3])
    }

    public static func newPrivateKey() -> Data { Curve25519.KeyAgreement.PrivateKey().rawRepresentation }
    public static func publicKey(_ priv: Data) throws -> Data {
        try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: priv).publicKey.rawRepresentation
    }
}

// MARK: identity

public struct PM1Identity: Codable, Equatable {
    public let dhPriv: Data
    public let sigPriv: Data

    public init(dhPriv: Data, sigPriv: Data) { self.dhPriv = dhPriv; self.sigPriv = sigPriv }

    public static func generate() -> PM1Identity {
        PM1Identity(dhPriv: PM1.newPrivateKey(), sigPriv: Curve25519.Signing.PrivateKey().rawRepresentation)
    }

    public func blob() throws -> Data {
        try PM1.publicKey(dhPriv) + Curve25519.Signing.PrivateKey(rawRepresentation: sigPriv).publicKey.rawRepresentation
    }

    public func signPreKey(_ spkPub: Data) throws -> Data {
        try Curve25519.Signing.PrivateKey(rawRepresentation: sigPriv).signature(for: PM1.spkPrefix + spkPub)
    }

    public static func verifyPreKey(identityBlob: Data, spkPub: Data, signature: Data) throws {
        guard identityBlob.count == 64 else { throw PM1Error.badKey }
        let pk = try Curve25519.Signing.PublicKey(rawRepresentation: identityBlob.suffix(32))
        guard pk.isValidSignature(signature, for: PM1.spkPrefix + spkPub) else { throw PM1Error.badSignature }
    }
}

// MARK: double ratchet session

public struct PM1Session: Codable {
    var dhsPriv: Data
    var dhr: Data?
    var rk: Data
    var cks: Data?
    var ckr: Data?
    var ns: UInt32 = 0
    var nr: UInt32 = 0
    var pn: UInt32 = 0
    var skipped: [String: Data] = [:]
    var ad: Data
    /// For the first outgoing messages until the peer replies: data that turns them into PreKey messages.
    var pendingPreKey: Data?
    public var remoteIdentity: Data
    /// Responder only: the initiator's ephemeral key, to recognise repeated PreKey messages of the same session.
    public var initEK: Data?

    /// Injectable key source (used by the test vectors only).
    public static var keySource: () -> Data = { PM1.newPrivateKey() }

    static func skipKey(_ dh: Data, _ n: UInt32) -> String { dh.base64EncodedString() + "|\(n)" }

    // MARK: X3DH

    /// Initiator: builds a session from the peer's bundle.
    public static func initiate(identity: PM1Identity, ekPriv: Data = PM1Session.keySource(), ratchetPriv: Data = PM1Session.keySource(),
                                bundleIdentity ib: Data, spkId: UInt32, spkPub: Data, spkSig: Data,
                                opkId: UInt32?, opkPub: Data?) throws -> PM1Session {
        try PM1Identity.verifyPreKey(identityBlob: ib, spkPub: spkPub, signature: spkSig)
        let ibDH = ib.prefix(32)
        var dhs = try PM1.dh(identity.dhPriv, spkPub)
        dhs += try PM1.dh(ekPriv, Data(ibDH))
        dhs += try PM1.dh(ekPriv, spkPub)
        if let opkPub { dhs += try PM1.dh(ekPriv, opkPub) }
        let sk = PM1.hkdf(Data(repeating: 0xFF, count: 32) + dhs, salt: PM1.zeros32, info: PM1.infoX3DH, count: 32)
        let myBlob = try identity.blob()
        let (rk, cks) = PM1.kdfRK(sk, try PM1.dh(ratchetPriv, spkPub))
        var s = PM1Session(dhsPriv: ratchetPriv, dhr: spkPub, rk: rk, cks: cks, ad: myBlob + ib, remoteIdentity: ib)
        s.pendingPreKey = myBlob + (try PM1.publicKey(ekPriv)) + PM1.be32(spkId) + PM1.be32(opkId ?? PM1.noOPK)
        return s
    }

    /// Parsed PreKey message prefix.
    public struct PreKeyInfo { public let identity: Data; public let ek: Data; public let spkId: UInt32; public let opkId: UInt32? }

    public static func parsePreKey(_ wire: Data) throws -> (PreKeyInfo, Data) {
        let d = Data(wire)
        guard d.count >= 1 + 64 + 32 + 8 + 40 + 16 else { throw PM1Error.badMessage }
        guard d[d.startIndex] == PM1.version else { throw PM1Error.unsupportedVersion }
        let b = d.dropFirst()
        let idb = Data(b.prefix(64)); let ek = Data(b.dropFirst(64).prefix(32))
        let spkId = PM1.readBE32(Data(b), 96); let opk = PM1.readBE32(Data(b), 100)
        let rest = Data([PM1.version]) + Data(b.dropFirst(104))
        return (PreKeyInfo(identity: idb, ek: ek, spkId: spkId, opkId: opk == PM1.noOPK ? nil : opk), rest)
    }

    /// Responder: builds a session from a received PreKey message.
    public static func respond(identity: PM1Identity, spkPriv: Data, opkPriv: Data?, info: PreKeyInfo) throws -> PM1Session {
        var dhs = try PM1.dh(spkPriv, Data(info.identity.prefix(32)))
        dhs += try PM1.dh(identity.dhPriv, info.ek)
        dhs += try PM1.dh(spkPriv, info.ek)
        if let opkPriv { dhs += try PM1.dh(opkPriv, info.ek) }
        let sk = PM1.hkdf(Data(repeating: 0xFF, count: 32) + dhs, salt: PM1.zeros32, info: PM1.infoX3DH, count: 32)
        var s = PM1Session(dhsPriv: spkPriv, dhr: nil, rk: sk, cks: nil, ad: info.identity + (try identity.blob()), remoteIdentity: info.identity)
        s.initEK = info.ek
        return s
    }

    // MARK: ratchet

    /// Encrypts; returns (wire type 2 or 3, wire bytes).
    public mutating func encrypt(_ plaintext: Data) throws -> (type: Int, wire: Data) {
        guard let ck = cks else { throw PM1Error.badMessage }
        let (next, mk) = PM1.kdfCK(ck)
        cks = next
        let header = (try PM1.publicKey(dhsPriv)) + PM1.be32(pn) + PM1.be32(ns)
        ns += 1
        let ct = try PM1.seal(mk, plaintext, ad: ad + header)
        if let p = pendingPreKey { return (3, Data([PM1.version]) + p + header + ct) }
        return (2, Data([PM1.version]) + header + ct)
    }

    mutating func skip(until: UInt32) throws {
        guard until <= nr + PM1.maxSkip else { throw PM1Error.tooManySkipped }
        guard var ck = ckr, let dhr else { return }
        // Bounded store: refuse the gap instead of wiping keys of messages still in flight.
        guard skipped.count + Int(until > nr ? until - nr : 0) <= Int(PM1.maxSkip) * 2 else { throw PM1Error.tooManySkipped }
        while nr < until {
            let (next, mk) = PM1.kdfCK(ck)
            ck = next
            skipped[Self.skipKey(dhr, nr)] = mk
            nr += 1
        }
        ckr = ck
    }

    /// Decrypts a type 2 body (ver | header | ct). Transactional: state changes only on success.
    public mutating func decrypt(_ wire: Data) throws -> Data {
        let d = Data(wire)
        guard d.count >= 1 + 40 + 16 else { throw PM1Error.badMessage }
        guard d[d.startIndex] == PM1.version else { throw PM1Error.unsupportedVersion }
        let header = Data(d.dropFirst().prefix(40))
        let ct = Data(d.dropFirst(41))
        let dhPub = Data(header.prefix(32))
        let pnIn = PM1.readBE32(header, 32), n = PM1.readBE32(header, 36)

        var s = self
        if let mk = s.skipped.removeValue(forKey: Self.skipKey(dhPub, n)) {
            let pt = try PM1.open(mk, ct, ad: s.ad + header)
            s.pendingPreKey = nil
            self = s
            return pt
        }
        if s.dhr != dhPub {
            try s.skip(until: pnIn)
            s.pn = s.ns; s.ns = 0; s.nr = 0; s.dhr = dhPub
            let (rk1, ckr) = PM1.kdfRK(s.rk, try PM1.dh(s.dhsPriv, dhPub))
            s.rk = rk1; s.ckr = ckr
            s.dhsPriv = Self.keySource()
            let (rk2, cks) = PM1.kdfRK(s.rk, try PM1.dh(s.dhsPriv, dhPub))
            s.rk = rk2; s.cks = cks
        }
        try s.skip(until: n)
        guard let ck = s.ckr else { throw PM1Error.badMessage }
        let (next, mk) = PM1.kdfCK(ck)
        s.ckr = next; s.nr += 1
        let pt = try PM1.open(mk, ct, ad: s.ad + header)
        s.pendingPreKey = nil // the peer has our session; stop sending PreKey messages
        self = s
        return pt
    }
}

// MARK: safety number

public enum PM1Safety {
    static func half(_ blob: Data, _ user: String) -> String {
        var d = Data(SHA512.hash(data: Data([0, 0]) + blob + Data(user.utf8)))
        for _ in 0..<5200 { d = Data(SHA512.hash(data: d + blob)) }
        let b = [UInt8](d)
        var out = ""
        for i in stride(from: 0, to: 30, by: 5) {
            var v: UInt64 = 0
            for j in 0..<5 { v = v << 8 | UInt64(b[i + j]) }
            out += String(format: "%05llu", v % 100000)
        }
        return out
    }

    public static func number(myBlob: Data, myUser: String, theirBlob: Data, theirUser: String) -> String {
        let a = half(myBlob, myUser), b = half(theirBlob, theirUser)
        return a < b ? a + b : b + a
    }
}
