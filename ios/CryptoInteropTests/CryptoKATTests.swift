// Copyright © 2026 za7ef
// Known-answer tests for every primitive the app uses (spec/crypto_kat.json, generated and checked against the RFC
// texts by spec/crypto_kat.py): X25519 RFC 7748, Ed25519 RFC 8032, HKDF RFC 5869, HMAC-SHA256 RFC 4231,
// PBKDF2-SHA256 RFC 7914 (CommonCrypto, through PM1Vault), AES-256-GCM NIST test cases 13–16, SHA-256/512 FIPS 180-4.
// Note: CryptoKit Ed25519 signatures are randomized, so RFC 8032 signatures are checked by verification and the
// app's own signatures by round trip (PM1 never relies on deterministic signatures).
import CryptoKit
import XCTest
@testable import ProjectM

final class CryptoKATTests: XCTestCase {
    var k: [String: Any] = [:]

    override func setUpWithError() throws {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "crypto_kat", withExtension: "json"))
        k = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
    }

    func hx(_ s: String) -> Data { Data(hex: s)! }
    func hex(_ d: Data) -> String { d.hex }
    func obj(_ key: String) -> [String: Any] { k[key] as! [String: Any] }
    func list(_ any: Any?) -> [[String: Any]] { any as! [[String: Any]] }
    func s(_ o: [String: Any], _ key: String) -> String { o[key] as! String }
    func n(_ o: [String: Any], _ key: String) -> Int { (o[key] as! NSNumber).intValue }

    /// X25519 scalar multiplication through the same CryptoKit calls as PM1.dh (without the length guard).
    func scalarMult(_ scalar: Data, _ u: Data) throws -> Data {
        try PM1.dh(scalar, u)
    }

    func testX25519RFC7748ScalarMult() throws {
        for c in list(obj("x25519")["scalarmult"]) {
            XCTAssertEqual(hex(try scalarMult(hx(s(c, "k")), hx(s(c, "u")))), s(c, "out"))
        }
    }

    func testX25519RFC7748Iterated() throws {
        var want: [Int: String] = [:]
        for c in list(obj("x25519")["iterated"]) { want[n(c, "iterations")] = s(c, "k") }
        var kk = Data([9] + [UInt8](repeating: 0, count: 31)), u = kk
        for i in 1...want.keys.max()! {
            let r = try scalarMult(kk, u); u = kk; kk = r
            if let w = want[i] { XCTAssertEqual(hex(kk), w, "after \(i) iterations") }
        }
    }

    func testX25519RFC7748DiffieHellman() throws {
        let d = obj("x25519")["dh"] as! [String: Any]
        XCTAssertEqual(hex(try PM1.publicKey(hx(s(d, "alice_priv")))), s(d, "alice_pub"))
        XCTAssertEqual(hex(try PM1.publicKey(hx(s(d, "bob_priv")))), s(d, "bob_pub"))
        XCTAssertEqual(hex(try PM1.dh(hx(s(d, "alice_priv")), hx(s(d, "bob_pub")))), s(d, "shared"))
        XCTAssertEqual(hex(try PM1.dh(hx(s(d, "bob_priv")), hx(s(d, "alice_pub")))), s(d, "shared"))
    }

    /// Android rejects an all-zero shared secret; iOS must too, or the two clients would accept different bundles.
    func testX25519RejectsLowOrderPoints() throws {
        let d = obj("x25519")["dh"] as! [String: Any]
        for u in obj("x25519")["low_order_u"] as! [String] {
            XCTAssertThrowsError(try PM1.dh(hx(s(d, "alice_priv")), hx(u)), "low-order u accepted: \(u)")
        }
    }

    func testEd25519RFC8032() throws {
        for c in list(obj("ed25519")["sign"]) {
            let name = s(c, "name")
            let sk = try Curve25519.Signing.PrivateKey(rawRepresentation: hx(s(c, "sk")))
            XCTAssertEqual(hex(sk.publicKey.rawRepresentation), s(c, "pk"), name)
            let pk = try Curve25519.Signing.PublicKey(rawRepresentation: hx(s(c, "pk")))
            XCTAssertTrue(pk.isValidSignature(hx(s(c, "sig")), for: hx(s(c, "msg"))), name)
            XCTAssertTrue(pk.isValidSignature(try sk.signature(for: hx(s(c, "msg"))), for: hx(s(c, "msg"))), name + " own signature")
        }
    }

    func testEd25519RejectsForgeriesAndMalleability() throws {
        for c in list(obj("ed25519")["must_reject"]) {
            let pk = try Curve25519.Signing.PublicKey(rawRepresentation: hx(s(c, "pk")))
            XCTAssertFalse(pk.isValidSignature(hx(s(c, "sig")), for: hx(s(c, "msg"))), s(c, "name"))
        }
    }

    func testHKDFRFC5869() {
        for c in list(k["hkdf_sha256"]) {
            XCTAssertEqual(hex(PM1.hkdf(hx(s(c, "ikm")), salt: hx(s(c, "salt")), info: hx(s(c, "info")), count: n(c, "length"))),
                           s(c, "okm"), s(c, "name"))
            let salt = hx(s(c, "salt")).isEmpty ? Data(count: 32) : hx(s(c, "salt"))
            XCTAssertEqual(hex(Data(HMAC<SHA256>.authenticationCode(for: hx(s(c, "ikm")), using: SymmetricKey(data: salt)))),
                           s(c, "prk"), s(c, "name") + " PRK")
        }
    }

    func testHMACSHA256RFC4231() {
        for c in list(k["hmac_sha256"]) {
            let mac = HMAC<SHA256>.authenticationCode(for: hx(s(c, "data")), using: SymmetricKey(data: hx(s(c, "key"))))
            XCTAssertEqual(hex(Data(mac)), s(c, "mac"), s(c, "name"))
        }
        // PM1.hmac (chain steps) is HMAC over a single byte
        let key = Data(repeating: 0x31, count: 32)
        XCTAssertEqual(PM1.hmac(key, 1), Data(HMAC<SHA256>.authenticationCode(for: Data([1]), using: SymmetricKey(data: key))))
    }

    func testPBKDF2SHA256RFC7914() throws {
        for c in list(k["pbkdf2_sha256"]) {
            let keys = try PM1Vault.derive(password: s(c, "password"), salt: hx(s(c, "salt")), iterations: n(c, "iterations"))
            XCTAssertEqual(hex(keys.master), String(s(c, "dk").prefix(64)))   // first PBKDF2 block = first 32 bytes
        }
    }

    func testAES256GCMNIST() throws {
        for c in list(k["aes256gcm"]) {
            let name = s(c, "name")
            let key = SymmetricKey(data: hx(s(c, "key"))), nonce = try AES.GCM.Nonce(data: hx(s(c, "iv")))
            let box = try AES.GCM.seal(hx(s(c, "pt")), using: key, nonce: nonce, authenticating: hx(s(c, "aad")))
            XCTAssertEqual(hex(box.ciphertext), s(c, "ct"), name)
            XCTAssertEqual(hex(box.tag), s(c, "tag"), name)
            XCTAssertEqual(hex(try AES.GCM.open(box, using: key, authenticating: hx(s(c, "aad")))), s(c, "pt"), name)
            var badTag = hx(s(c, "tag")); badTag[badTag.startIndex] ^= 1
            let bad = try AES.GCM.SealedBox(nonce: nonce, ciphertext: hx(s(c, "ct")), tag: badTag)
            XCTAssertThrowsError(try AES.GCM.open(bad, using: key, authenticating: hx(s(c, "aad"))), name)
            XCTAssertThrowsError(try AES.GCM.open(box, using: key, authenticating: hx(s(c, "aad")) + Data([0])), name)
        }
    }

    func testSHAFIPS180() {
        let c = obj("sha")
        XCTAssertEqual(hex(Data(SHA256.hash(data: hx(s(c, "msg"))))), s(c, "sha256"))
        XCTAssertEqual(hex(Data(SHA512.hash(data: hx(s(c, "msg"))))), s(c, "sha512"))
    }
}
