// Copyright © 2026 za7ef
// Cross-implementation PM1 transcripts (spec/pm1_transcripts.py; the Android tests replay the same file):
// identical X3DH secret, identical ratchet state after every event (root/chain keys, DH keys, counters, skipped keys),
// byte-identical wires, out-of-order delivery, skipped keys across DH ratchet steps, tamper/replay/skip-limit rejection.
//
// Interop in CI: Interop/android_transcripts.json (made by the Android tests with random keys) is replayed here when
// present, and the same scripts are exported with fresh random keys for the reference and Android to replay
// (file in TEST_RUNNER_PM_INTEROP_OUT, and always one line "PM1_INTEROP_JSON:<base64>" in the test log).
import CryptoKit
import XCTest
@testable import ProjectM

private func b64(_ d: Data) -> String { d.base64EncodedString() }
private func ub(_ s: Any?) -> Data { Data(base64Encoded: s as! String)! }
private func canon(_ o: Any) -> String {
    String(decoding: try! JSONSerialization.data(withJSONObject: o, options: [.sortedKeys, .fragmentsAllowed]), as: UTF8.self)
}

final class TranscriptTests: XCTestCase {
    typealias J = [String: Any]

    /// Both parties of one PM1 conversation; ratchet keys come from `ks` in order (PM1Session.keySource).
    final class Runner {
        var ks: [Data]
        var used = 0
        var randomKeys = false
        var exhausted = false
        var generated: [Data] = []
        let alice: PM1Identity, bob: PM1Identity
        let spkPriv: Data, opkPriv: Data?
        var a: PM1Session
        var b: PM1Session?
        var wires: [String: (wire: Data, text: String, type: Int)] = [:]

        init(keys: J, keysource: [Data]) throws {
            ks = keysource
            let ak = keys["alice"] as! J, bk = keys["bob"] as! J
            let al = PM1Identity(dhPriv: ub(ak["ik_dh_priv"]), sigPriv: ub(ak["ik_sig_priv"]))
            let bo = PM1Identity(dhPriv: ub(bk["ik_dh_priv"]), sigPriv: ub(bk["ik_sig_priv"]))
            let spk = ub(bk["spk_priv"])
            let opk: Data? = bk["opk_priv"] == nil ? nil : ub(bk["opk_priv"])
            let spkPub = try PM1.publicKey(spk)
            let session = try PM1Session.initiate(identity: al, ekPriv: ub(ak["ek_priv"]), ratchetPriv: ub(ak["first_ratchet_priv"]),
                                                  bundleIdentity: try bo.blob(), spkId: (bk["spk_id"] as! NSNumber).uint32Value,
                                                  spkPub: spkPub, spkSig: try bo.signPreKey(spkPub),
                                                  opkId: (bk["opk_id"] as? NSNumber)?.uint32Value,
                                                  opkPub: try opk.map { try PM1.publicKey($0) })
            alice = al; bob = bo; spkPriv = spk; opkPriv = opk; a = session
            PM1Session.keySource = { [weak self] in self?.nextKey() ?? PM1.newPrivateKey() }
        }

        func nextKey() -> Data {
            if randomKeys && used >= ks.count { ks.append(PM1.newPrivateKey()) }
            guard used < ks.count else { exhausted = true; return PM1.newPrivateKey() }
            let key = ks[used]; used += 1
            if used > generated.count { generated.append(key) }
            return key
        }

        func encrypt(_ who: String, _ text: String) throws -> (type: Int, wire: Data) {
            if who == "A" { return try a.encrypt(Data(text.utf8)) }
            guard b != nil else { throw PM1Error.badMessage }
            return try b!.encrypt(Data(text.utf8))
        }

        /// Transactional like the app: on failure the session and the key source are unchanged.
        func decrypt(_ to: String, _ wire: Data, _ type: Int) throws -> Data {
            var body = wire
            if type == 3 {
                guard to == "B" else { throw PM1Error.badMessage }
                let (info, rest) = try PM1Session.parsePreKey(wire)
                if b == nil { b = try PM1Session.respond(identity: bob, spkPriv: spkPriv, opkPriv: info.opkId == nil ? nil : opkPriv, info: info) }
                body = rest
            }
            let mark = used
            do {
                if to == "A" { return try a.decrypt(body) }
                return try b!.decrypt(body)
            } catch { used = mark; throw error }
        }

        static func snap(_ s: PM1Session) -> J {
            func opt(_ d: Data?) -> Any { d.map { b64($0) } ?? NSNull() }
            return ["rk": b64(s.rk), "cks": opt(s.cks), "ckr": opt(s.ckr), "dhs_pub": b64(try! PM1.publicKey(s.dhsPriv)),
                    "dhr": opt(s.dhr), "ns": Int(s.ns), "nr": Int(s.nr), "pn": Int(s.pn), "skipped": s.skipped.keys.sorted()]
        }

        func state() -> J { ["A": Self.snap(a), "B": b.map { Self.snap($0) as Any } ?? NSNull()] }
    }

    override func tearDown() { PM1Session.keySource = { PM1.newPrivateKey() } }

    func fixed() throws -> [J] {
        let url = try XCTUnwrap(Bundle(for: Self.self).url(forResource: "pm1_transcripts", withExtension: "json"))
        let j = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? J)
        return j["transcripts"] as! [J]
    }

    func tamper(_ w: Data) -> Data { var x = w; x[x.endIndex - 1] ^= 1; return x }

    /// Replays a transcript; every wire and every state snapshot must match. Returns the number of events.
    @discardableResult
    func replay(_ t: J, file: StaticString = #filePath, line: UInt = #line) throws -> Int {
        let name = t["name"] as! String
        let r = try Runner(keys: t["keys"] as! J, keysource: (t["keysource"] as! [String]).map { ub($0) })
        let events = t["events"] as! [J]
        for (i, e) in events.enumerated() {
            let op = e["op"] as! String, at = "\(name) event \(i) (\(op))"
            switch op {
            case "send":
                let o = try r.encrypt(e["from"] as! String, e["plaintext"] as! String)
                XCTAssertEqual(o.type, (e["type"] as! NSNumber).intValue, at)
                XCTAssertEqual(b64(o.wire), e["wire"] as? String, at)
                r.wires[e["id"] as! String] = (o.wire, e["plaintext"] as! String, o.type)
            case "send_bulk":
                var outs: [(type: Int, wire: Data)] = []
                for j in 0..<(e["count"] as! NSNumber).intValue { outs.append(try r.encrypt(e["from"] as! String, "bulk \(j)")) }
                XCTAssertEqual(b64(outs.first!.wire), e["first_wire"] as? String, at)
                XCTAssertEqual(b64(outs.last!.wire), e["last_wire"] as? String, at)
                r.wires[e["first_id"] as! String] = (outs.first!.wire, "bulk 0", outs.first!.type)
                r.wires[e["last_id"] as! String] = (outs.last!.wire, "bulk \(outs.count - 1)", outs.last!.type)
            case "recv":
                let w = try XCTUnwrap(r.wires[e["id"] as! String], at)
                XCTAssertEqual(w.type, (e["type"] as! NSNumber).intValue, at)
                XCTAssertEqual(String(decoding: try r.decrypt(e["to"] as! String, w.wire, w.type), as: UTF8.self), e["plaintext"] as? String, at)
            case "recv_fail":
                let w: Data
                if e["wire"] != nil { w = ub(e["wire"]) } else { w = try XCTUnwrap(r.wires[e["id"] as! String], at).wire }
                let before = canon(r.state())
                XCTAssertThrowsError(try r.decrypt(e["to"] as! String, w, (e["type"] as! NSNumber).intValue), at)
                XCTAssertEqual(canon(r.state()), before, "\(at): failed decrypt changed the session")
            default:
                XCTFail("unknown op \(at)")
            }
            if let st = e["state"] { XCTAssertEqual(canon(r.state()), canon(st), "\(at): ratchet state", file: file, line: line) }
        }
        XCTAssertFalse(r.exhausted, "\(name): keysource exhausted")
        return events.count
    }

    func testFixedTranscriptsMatchReference() throws {
        for t in try fixed() {
            let r = try Runner(keys: t["keys"] as! J, keysource: [])
            XCTAssertEqual(b64(r.a.ad), t["ad"] as? String)
            XCTAssertGreaterThan(try replay(t), 0)
        }
    }

    func testX3DHSharedSecretMatchesReference() throws {
        for t in try fixed() {
            let keys = t["keys"] as! J, ak = keys["alice"] as! J, bk = keys["bob"] as! J
            let ek = ub(ak["ek_priv"]), spk = ub(bk["spk_priv"])
            var dh = try PM1.dh(ub(ak["ik_dh_priv"]), PM1.publicKey(spk))
            dh += try PM1.dh(ek, PM1.publicKey(ub(bk["ik_dh_priv"])))
            dh += try PM1.dh(ek, PM1.publicKey(spk))
            if bk["opk_priv"] != nil { dh += try PM1.dh(ek, PM1.publicKey(ub(bk["opk_priv"]))) }
            let sk = PM1.hkdf(Data(repeating: 0xFF, count: 32) + dh, salt: PM1.zeros32, info: PM1.infoX3DH, count: 32)
            XCTAssertEqual(b64(sk), t["x3dh_sk"] as? String, t["name"] as? String ?? "")
        }
    }

    /// Transcripts produced by the Android client (CI copies them into the test bundle's Interop folder).
    func testReplayTranscriptsFromAndroid() throws {
        guard let url = Bundle(for: Self.self).url(forResource: "android_transcripts", withExtension: "json", subdirectory: "Interop") else {
            throw XCTSkip("no Android transcripts in this build (only in the CI interop job)")
        }
        let j = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? J)
        let ts = j["transcripts"] as! [J]
        XCTAssertEqual(ts.count, try fixed().count)
        for t in ts {
            let count = try replay(t)
            print("Android transcript \(t["name"] ?? ""): \(count) events OK")
        }
    }

    /// Runs the same scripts with fresh random keys and exports them for the reference and Android to replay.
    func testExportRandomTranscriptsForInterop() throws {
        var out: [J] = []
        for t in try fixed() { out.append(try record(t, keys: randomKeys(withOPK: (t["keys"] as! J)["bob"].map { ($0 as! J)["opk_priv"] != nil } ?? true))) }
        for t in out { try replay(t) }
        let doc: J = ["protocol": "PM1", "producer": "ios", "transcripts": out]
        let data = try JSONSerialization.data(withJSONObject: doc, options: [.sortedKeys])
        if let path = ProcessInfo.processInfo.environment["PM_INTEROP_OUT"] {
            try? data.write(to: URL(fileURLWithPath: path))
        }
        print("PM1_INTEROP_JSON:" + data.base64EncodedString())
    }

    func randomKeys(withOPK: Bool) throws -> J {
        let alice = PM1Identity.generate(), bob = PM1Identity.generate()
        let spk = PM1.newPrivateKey(), opk = PM1.newPrivateKey()
        var b: J = ["ik_dh_priv": b64(bob.dhPriv), "ik_sig_priv": b64(bob.sigPriv), "identity": b64(try bob.blob()),
                    "spk_id": 5, "spk_priv": b64(spk), "spk_pub": b64(try PM1.publicKey(spk)),
                    "spk_sig": b64(try bob.signPreKey(try PM1.publicKey(spk)))]
        if withOPK { b["opk_id"] = 9; b["opk_priv"] = b64(opk); b["opk_pub"] = b64(try PM1.publicKey(opk)) }
        return ["alice": ["ik_dh_priv": b64(alice.dhPriv), "ik_sig_priv": b64(alice.sigPriv), "identity": b64(try alice.blob()),
                          "ek_priv": b64(PM1.newPrivateKey()), "first_ratchet_priv": b64(PM1.newPrivateKey())] as J,
                "bob": b]
    }

    /// Re-runs the op sequence of a fixed transcript with other keys and records what this implementation produces.
    func record(_ template: J, keys: J) throws -> J {
        let r = try Runner(keys: keys, keysource: [])
        r.randomKeys = true
        var events: [J] = []
        for e in template["events"] as! [J] {
            let op = e["op"] as! String
            var ev: J = ["op": op]
            switch op {
            case "send":
                let o = try r.encrypt(e["from"] as! String, e["plaintext"] as! String)
                r.wires[e["id"] as! String] = (o.wire, e["plaintext"] as! String, o.type)
                ev.merge(["from": e["from"]!, "id": e["id"]!, "plaintext": e["plaintext"]!, "type": o.type, "wire": b64(o.wire)]) { $1 }
            case "send_bulk":
                var outs: [(type: Int, wire: Data)] = []
                for j in 0..<(e["count"] as! NSNumber).intValue { outs.append(try r.encrypt(e["from"] as! String, "bulk \(j)")) }
                r.wires[e["first_id"] as! String] = (outs.first!.wire, "bulk 0", outs.first!.type)
                r.wires[e["last_id"] as! String] = (outs.last!.wire, "bulk \(outs.count - 1)", outs.last!.type)
                ev.merge(["from": e["from"]!, "count": outs.count, "plaintext_format": "bulk {i}",
                          "first_id": e["first_id"]!, "first_wire": b64(outs.first!.wire),
                          "last_id": e["last_id"]!, "last_wire": b64(outs.last!.wire)]) { $1 }
            case "recv":
                let w = r.wires[e["id"] as! String]!
                XCTAssertEqual(String(decoding: try r.decrypt(e["to"] as! String, w.wire, w.type), as: UTF8.self), w.text)
                ev.merge(["to": e["to"]!, "id": e["id"]!, "type": w.type, "plaintext": w.text]) { $1 }
            case "recv_fail":
                let w = r.wires[e["id"] as! String]!
                let reason = e["reason"] as! String
                let wire = reason == "tamper_tag" ? tamper(w.wire) : w.wire
                XCTAssertThrowsError(try r.decrypt(e["to"] as! String, wire, w.type))
                ev.merge(["to": e["to"]!, "id": e["id"]!, "type": w.type, "reason": reason]) { $1 }
                if reason == "tamper_tag" { ev["wire"] = b64(wire) }
            default:
                XCTFail("unknown op \(op)")
            }
            ev["state"] = r.state()
            events.append(ev)
        }
        let ak = keys["alice"] as! J, bk = keys["bob"] as! J
        let ek = ub(ak["ek_priv"]), spk = ub(bk["spk_priv"])
        var dh = try PM1.dh(ub(ak["ik_dh_priv"]), PM1.publicKey(spk))
        dh += try PM1.dh(ek, PM1.publicKey(ub(bk["ik_dh_priv"])))
        dh += try PM1.dh(ek, PM1.publicKey(spk))
        if bk["opk_priv"] != nil { dh += try PM1.dh(ek, PM1.publicKey(ub(bk["opk_priv"]))) }
        let sk = PM1.hkdf(Data(repeating: 0xFF, count: 32) + dh, salt: PM1.zeros32, info: PM1.infoX3DH, count: 32)
        return ["name": template["name"]!, "keys": keys, "keysource": r.generated.map { b64($0) },
                "x3dh_sk": b64(sk), "ad": b64(r.a.ad), "events": events]
    }
}
