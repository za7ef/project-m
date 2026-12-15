// Copyright © 2026 za7ef
import CryptoKit
import XCTest
@testable import ProjectM

final class PM1Tests: XCTestCase {
    struct V: Decodable {
        struct Party: Decodable {
            let ik_dh_priv: String; let ik_sig_priv: String; let identity: String; let username: String
            let first_ratchet_priv: String?; let ek_priv: String?
            let spk_id: UInt32?; let spk_priv: String?; let spk_pub: String?; let spk_sig: String?
            let opk_id: UInt32?; let opk_priv: String?; let opk_pub: String?
        }
        struct Msg: Decodable { let from: String; let type: Int; let plaintext: String; let wire: String }
        let alice: Party; let bob: Party
        let ratchet_privs_in_order: [String]
        let messages: [Msg]
        let safety_number: String
        let hkdf_check: String
        struct Vault: Decodable {
            let password: String; let salt: String; let iterations: Int; let username: String
            let master: String; let auth_key: String; let vault_key: String
            let id_plain: String; let id_nonce: String; let id_blob: String
        }
        let vault: Vault
    }

    func d(_ s: String) -> Data { Data(base64Encoded: s)! }

    func loadVectors() throws -> V {
        let url = Bundle(for: PM1Tests.self).url(forResource: "pm1_vectors", withExtension: "json")!
        return try JSONDecoder().decode(V.self, from: Data(contentsOf: url))
    }

    func testAttachmentMatchesReference() throws {
        let j = try JSONSerialization.jsonObject(with: Data(contentsOf: Bundle(for: Self.self).url(forResource: "pm1_vectors", withExtension: "json")!)) as! [String: Any]
        let v = j["attachment"] as! [String: Any]
        let b = { (k: String) in Data(base64Encoded: v[k] as! String)! }
        // older single-piece blobs still open
        let blob = b("blob"), key = b("key"), sha = v["sha256"] as! String
        XCTAssertEqual(try AttachmentCrypto.open(blob, key: key, sha256: sha), b("plain"))
        // chunked format: byte-exact with the reference, in memory and streamed
        let a2 = j["attachment2"] as! [String: Any]
        let k2 = Data(base64Encoded: a2["key"] as! String)!, base2 = Data(base64Encoded: a2["base"] as! String)!
        for c in a2["cases"] as! [[String: Any]] {
            let plain = Data(base64Encoded: c["plain"] as! String)!, want = Data(base64Encoded: c["blob"] as! String)!
            let (got, _, sha2) = try AttachmentCrypto.seal(plain, key: SymmetricKey(data: k2), base: base2, chunk: a2["chunk"] as! Int)
            XCTAssertEqual(got, want); XCTAssertEqual(sha2, c["sha256"] as! String)
            XCTAssertEqual(try AttachmentCrypto.open(got, key: k2, sha256: sha2), plain)
            let src = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            let dst = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try got.write(to: src)
            try AttachmentCrypto.openFile(src, key: k2, sha256: sha2, to: dst)
            XCTAssertEqual(try Data(contentsOf: dst), plain)
        }
        var bad = blob; bad[bad.count - 1] ^= 1
        XCTAssertThrowsError(try AttachmentCrypto.open(bad, key: key, sha256: sha))      // digest mismatch
        XCTAssertThrowsError(try AttachmentCrypto.open(blob, key: Data(repeating: 1, count: 32), sha256: sha))
        // wire round trip keeps only sent fields
        var a = Attachment(kind: .image); a.blobId = String(repeating: "a", count: 32); a.key = key; a.sha256 = sha; a.localFile = "x.jpg"
        let back = Attachment(wire: a.wire)
        XCTAssertEqual(back?.key, key); XCTAssertNil(back?.localFile)
    }

    func testProfileMatchesReference() throws {
        let j = try JSONSerialization.jsonObject(with: Data(contentsOf: Bundle(for: Self.self).url(forResource: "pm1_vectors", withExtension: "json")!)) as! [String: Any]
        let v = j["profile"] as! [String: Any]
        let b = { (k: String) in Data(base64Encoded: v[k] as! String)! }
        let user = v["username"] as! String
        let blob = try ProfileCrypto.sealRaw(b("plain"), key: b("key"), username: user, nonce: try AES.GCM.Nonce(data: b("nonce")))
        XCTAssertEqual(blob, b("blob"))
        let p = try ProfileCrypto.open(blob, key: b("key"), username: user)
        XCTAssertEqual(p.name, "قمر 🌙"); XCTAssertEqual(p.status, "متاح")
        XCTAssertThrowsError(try ProfileCrypto.open(blob, key: b("key"), username: "someone"))   // bound to the username
    }

    func testCallPacketMatchesReference() throws {
        let j = try JSONSerialization.jsonObject(with: Data(contentsOf: Bundle(for: Self.self).url(forResource: "pm1_vectors", withExtension: "json")!)) as! [String: Any]
        let v = j["call"] as! [String: Any]
        let b = { (k: String) in Data(base64Encoded: v[k] as! String)! }
        let secret = b("secret"), cid = b("call_id")
        XCTAssertEqual(CallCrypto.key(secret: secret, callId: cid, side: 0).withUnsafeBytes { Data($0) }, b("key0"))
        XCTAssertEqual(CallCrypto.key(secret: secret, callId: cid, side: 1).withUnsafeBytes { Data($0) }, b("key1"))
        let k0 = CallCrypto.key(secret: secret, callId: cid, side: 0)
        let pkt = try CallCrypto.seal(key: k0, side: 0, seq: UInt64(v["seq"] as! Int), header: b("header"), kind: 1, data: b("data"))
        XCTAssertEqual(pkt, b("packet"))
        let (side, seq, kind, data) = try CallCrypto.open(key: k0, packet: pkt)
        XCTAssertEqual(side, 0); XCTAssertEqual(seq, 7); XCTAssertEqual(kind, 1); XCTAssertEqual(data, b("data"))
        // the other direction's key, or a changed relay header, must fail
        XCTAssertThrowsError(try CallCrypto.open(key: CallCrypto.key(secret: secret, callId: cid, side: 1), packet: pkt))
        var bad = pkt; bad[20] ^= 1
        XCTAssertThrowsError(try CallCrypto.open(key: k0, packet: bad))
    }

    func testVaultMatchesReference() throws {
        let v = try loadVectors().vault
        let k = try PM1Vault.derive(password: v.password, salt: d(v.salt), iterations: v.iterations)
        XCTAssertEqual(k.master, d(v.master))
        XCTAssertEqual(k.auth, d(v.auth_key))
        XCTAssertEqual(k.vault, d(v.vault_key))
        XCTAssertNotEqual(k.auth, k.vault)
        let blob = try PM1Vault.seal(d(v.id_plain), key: k.vault, kind: "IdBlob", username: v.username, nonce: d(v.id_nonce))
        XCTAssertEqual(blob, d(v.id_blob))
        let id = try PM1Vault.openIdentity(d(v.id_blob), key: k.vault, username: v.username)
        XCTAssertEqual(id.dhPriv + id.sigPriv, d(v.id_plain))
    }

    func testVaultRejectsWrongPasswordOrUser() throws {
        let salt = PM1Vault.newSalt()
        let good = try PM1Vault.derive(password: "correct horse", salt: salt, iterations: 1000)
        let bad = try PM1Vault.derive(password: "correct horsE", salt: salt, iterations: 1000)
        let id = PM1Identity.generate()
        let blob = try PM1Vault.sealIdentity(id, key: good.vault, username: "u1")
        XCTAssertEqual(try PM1Vault.openIdentity(blob, key: good.vault, username: "u1"), id)
        XCTAssertThrowsError(try PM1Vault.openIdentity(blob, key: bad.vault, username: "u1"))
        XCTAssertThrowsError(try PM1Vault.openIdentity(blob, key: good.vault, username: "u2"))
    }

    func testHKDFMatchesRFC5869Case1() {
        let out = PM1.hkdf(Data(repeating: 0x0b, count: 22), salt: Data(0..<13), info: Data(0xf0..<0xfa), count: 42)
        XCTAssertEqual(out.map { String(format: "%02x", $0) }.joined(),
                       "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")
    }

    /// Byte-exact compatibility with the Python reference (spec/pm1_reference.py).
    func testVectorsMatchReference() throws {
        let v = try loadVectors()
        let alice = PM1Identity(dhPriv: d(v.alice.ik_dh_priv), sigPriv: d(v.alice.ik_sig_priv))
        let bob = PM1Identity(dhPriv: d(v.bob.ik_dh_priv), sigPriv: d(v.bob.ik_sig_priv))
        XCTAssertEqual(try alice.blob(), d(v.alice.identity))
        XCTAssertEqual(try bob.blob(), d(v.bob.identity))
        XCTAssertEqual(try PM1.publicKey(d(v.bob.spk_priv!)), d(v.bob.spk_pub!))

        var queue = v.ratchet_privs_in_order.map(d)
        PM1Session.keySource = { queue.removeFirst() }
        defer { PM1Session.keySource = { PM1.newPrivateKey() } }

        var a = try PM1Session.initiate(identity: alice, ekPriv: d(v.alice.ek_priv!), ratchetPriv: d(v.alice.first_ratchet_priv!),
                                        bundleIdentity: d(v.bob.identity), spkId: v.bob.spk_id!, spkPub: d(v.bob.spk_pub!),
                                        spkSig: d(v.bob.spk_sig!), opkId: v.bob.opk_id!, opkPub: d(v.bob.opk_pub!))
        var b: PM1Session?
        for m in v.messages {
            if m.from == "A" {
                let (t, wire) = try a.encrypt(Data(m.plaintext.utf8))
                XCTAssertEqual(t, m.type)
                XCTAssertEqual(wire, d(m.wire), "wire mismatch: \(m.plaintext)")
                var body = wire
                if t == 3 {
                    let (info, rest) = try PM1Session.parsePreKey(wire)
                    XCTAssertEqual(info.identity, d(v.alice.identity))
                    if b == nil {
                        b = try PM1Session.respond(identity: bob, spkPriv: d(v.bob.spk_priv!), opkPriv: d(v.bob.opk_priv!), info: info)
                    }
                    body = rest
                }
                XCTAssertEqual(String(decoding: try b!.decrypt(body), as: UTF8.self), m.plaintext)
            } else {
                let (t, wire) = try b!.encrypt(Data(m.plaintext.utf8))
                XCTAssertEqual(t, m.type)
                XCTAssertEqual(wire, d(m.wire), "wire mismatch: \(m.plaintext)")
                XCTAssertEqual(String(decoding: try a.decrypt(wire), as: UTF8.self), m.plaintext)
            }
        }
        XCTAssertEqual(PM1Safety.number(myBlob: d(v.alice.identity), myUser: "alice", theirBlob: d(v.bob.identity), theirUser: "bob"),
                       v.safety_number)
        XCTAssertEqual(PM1Safety.number(myBlob: d(v.bob.identity), myUser: "bob", theirBlob: d(v.alice.identity), theirUser: "alice"),
                       v.safety_number)
    }

    func makePair() throws -> (PM1Session, PM1Session) {
        let alice = PM1Identity.generate(), bob = PM1Identity.generate()
        let spk = PM1.newPrivateKey(), opk = PM1.newPrivateKey()
        let sig = try bob.signPreKey(try PM1.publicKey(spk))
        var a = try PM1Session.initiate(identity: alice, bundleIdentity: try bob.blob(), spkId: 1, spkPub: try PM1.publicKey(spk),
                                        spkSig: sig, opkId: 7, opkPub: try PM1.publicKey(opk))
        let (_, first) = try a.encrypt(Data("hi".utf8))
        let (info, rest) = try PM1Session.parsePreKey(first)
        XCTAssertEqual(info.opkId, 7)
        var b = try PM1Session.respond(identity: bob, spkPriv: spk, opkPriv: opk, info: info)
        XCTAssertEqual(try b.decrypt(rest), Data("hi".utf8))
        return (a, b)
    }

    func testOutOfOrderAndRatchet() throws {
        var (a, b) = try makePair()
        var wires: [Data] = []
        for i in 0..<5 { wires.append(try a.encrypt(Data("m\(i)".utf8)).wire) }
        for i in [0, 3, 1, 4, 2] {
            let w = try PM1Session.parsePreKey(wires[i]).1 // all still PreKey messages: no reply yet
            XCTAssertEqual(try b.decrypt(w), Data("m\(i)".utf8))
        }
        let r = try b.encrypt(Data("reply".utf8))
        XCTAssertEqual(r.type, 2)
        XCTAssertEqual(try a.decrypt(r.wire), Data("reply".utf8))
        XCTAssertEqual(try a.encrypt(Data("x".utf8)).type, 2, "after a reply, messages are normal")
    }

    func testTamperAndReplayRejected() throws {
        var (a, b) = try makePair()
        _ = try b.encrypt(Data("r".utf8)) // b can send
        var (_, w) = try a.encrypt(Data("secret".utf8))
        w = try PM1Session.parsePreKey(w).1
        var bad = w; bad[bad.endIndex - 1] ^= 1
        XCTAssertThrowsError(try b.decrypt(bad))
        XCTAssertEqual(try b.decrypt(w), Data("secret".utf8), "failed decrypt must not corrupt state")
        XCTAssertThrowsError(try b.decrypt(w), "replay must fail")
    }

    func testForgedSignedPreKeyRejected() throws {
        let bob = PM1Identity.generate()
        let sig = try bob.signPreKey(try PM1.publicKey(PM1.newPrivateKey()))
        XCTAssertThrowsError(try PM1Session.initiate(identity: .generate(), bundleIdentity: try bob.blob(), spkId: 1,
                                                     spkPub: try PM1.publicKey(PM1.newPrivateKey()), spkSig: sig, opkId: nil, opkPub: nil)) {
            XCTAssertEqual($0 as? PM1Error, .badSignature)
        }
    }

    func testSessionSurvivesCodableRoundTrip() throws {
        var (a, b) = try makePair()
        b = try JSONDecoder().decode(PM1Session.self, from: JSONEncoder().encode(b))
        let r = try b.encrypt(Data("after restart".utf8))
        XCTAssertEqual(try a.decrypt(r.wire), Data("after restart".utf8))
    }

    func testTooManySkippedRejected() throws {
        var (a, b) = try makePair()
        var last = Data()
        for _ in 0..<1002 { last = try a.encrypt(Data("x".utf8)).wire }
        last = try PM1Session.parsePreKey(last).1
        XCTAssertThrowsError(try b.decrypt(last))
    }

    // 2.4: Sender Keys and sealed group state match the Python reference (spec/pm1_reference.py)
    func testGroupMatchesReference() throws {
        let j = try JSONSerialization.jsonObject(with: Data(contentsOf: Bundle(for: Self.self).url(forResource: "pm1_vectors", withExtension: "json")!)) as! [String: Any]
        let v = j["group"] as! [String: Any]
        let b = { (k: String) in Data(base64Encoded: v[k] as! String)! }
        let wire = b("wire"), gid = b("gid")
        // skip forward from chain 0 to message #3
        var ck = b("chain0")
        for _ in 0..<3 { ck = GroupCrypto.step(ck).next }
        let body = try GroupCrypto.sealBody(b("plain"), gid: gid, keyId: 7, iteration: 3, messageKey: GroupCrypto.step(ck).messageKey)
        XCTAssertEqual(body, wire.prefix(wire.count - 64))
        XCTAssertEqual(try Curve25519.Signing.PrivateKey(rawRepresentation: b("sig_priv")).publicKey.rawRepresentation, b("sig_pub"))
        var recv = SenderKey(keyId: 7, chainKey: b("chain0"), iteration: 0, sigPub: b("sig_pub"))
        XCTAssertEqual(try GroupCrypto.open(wire, key: &recv), b("plain"))
        XCTAssertEqual(recv.iteration, 4)
        XCTAssertEqual(recv.skipped?.count, 3)
        XCTAssertThrowsError(try GroupCrypto.open(wire, key: &recv))     // replay
        var tampered = wire; tampered[30] ^= 1
        var fresh = SenderKey(keyId: 7, chainKey: b("chain0"), iteration: 0, sigPub: b("sig_pub"))
        XCTAssertThrowsError(try GroupCrypto.open(tampered, key: &fresh))  // signature
        // group state
        let st = try GroupCrypto.sealState(b("state_plain"), key: b("state_key"), gidHex: gid.hex, nonce: try AES.GCM.Nonce(data: b("state_nonce")))
        XCTAssertEqual(st, b("state_blob"))
        XCTAssertEqual(try GroupCrypto.openState(st, key: b("state_key"), gidHex: gid.hex), b("state_plain"))
    }

    func testSenderKeyRoundTripOutOfOrder() throws {
        var mine = SenderKey.generate()
        let gid = Data(repeating: 9, count: 16)
        var theirs = SenderKey(distribution: mine.distribution)!
        let w0 = try GroupCrypto.seal(Data("0".utf8), gid: gid, key: &mine)
        let w1 = try GroupCrypto.seal(Data("1".utf8), gid: gid, key: &mine)
        XCTAssertEqual(try GroupCrypto.open(w1, key: &theirs), Data("1".utf8))
        XCTAssertEqual(try GroupCrypto.open(w0, key: &theirs), Data("0".utf8))
    }
}
