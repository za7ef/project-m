// Copyright © 2026 za7ef
// 2.9 problem reports: a small local error log, MetricKit crash reports, and the device facts a report carries.
// Nothing here leaves the device unless the user sends a report after seeing exactly what it contains.
import CryptoKit
import Foundation
import MetricKit
import UIKit

/// Last 200 error lines, kept in a local file (never in backups, never sent on its own).
enum DiagLog {
    private static let queue = DispatchQueue(label: "pm.diaglog")
    private static let max = 200
    static var url: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("diag.log")
    }

    static func add(_ line: String) {
        let stamp = Date().formatted(.iso8601)
        // never log message content or keys: callers pass error codes and places only
        let clean = line.replacingOccurrences(of: "\n", with: " ").prefix(300)
        queue.async {
            var lines = (try? String(contentsOf: url, encoding: .utf8))?.split(separator: "\n").map(String.init) ?? []
            lines.append("\(stamp) \(clean)")
            if lines.count > max { lines.removeFirst(lines.count - max) }
            try? lines.joined(separator: "\n").write(to: url, atomically: true, encoding: .utf8)
            var u = url; var rv = URLResourceValues(); rv.isExcludedFromBackup = true; try? u.setResourceValues(rv)
        }
    }

    static func recent(_ n: Int = 50) -> [String] {
        queue.sync {
            let lines = (try? String(contentsOf: url, encoding: .utf8))?.split(separator: "\n").map(String.init) ?? []
            return Array(lines.suffix(n))
        }
    }

    static func wipe() { queue.sync { try? FileManager.default.removeItem(at: url) } }
}

/// Apple's MetricKit hands over crash and hang reports on the next launch; the last 3 are kept locally.
final class CrashCollector: NSObject, MXMetricManagerSubscriber {
    static let shared = CrashCollector()
    static var dir: URL {
        let d = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("crashes")
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    func start() { MXMetricManager.shared.add(self) }

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        for p in payloads where (p.crashDiagnostics?.isEmpty == false) || (p.hangDiagnostics?.isEmpty == false) {
            let name = "\(Int(p.timeStampEnd.timeIntervalSince1970)).json"
            try? p.jsonRepresentation().write(to: Self.dir.appendingPathComponent(name), options: .atomic)
        }
        let files = Self.files()
        for f in files.dropFirst(3) { try? FileManager.default.removeItem(at: f) }
    }

    /// Newest first.
    static func files() -> [URL] {
        ((try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? [])
            .filter { $0.pathExtension == "json" }.sorted { $0.lastPathComponent > $1.lastPathComponent }
    }

    /// Each report trimmed to 60 KB so a sealed report stays small.
    static func recent() -> [String] {
        files().prefix(3).compactMap { (try? String(contentsOf: $0, encoding: .utf8)).map { String($0.prefix(60_000)) } }
    }

    static func wipe() { try? FileManager.default.removeItem(at: dir) }
}

enum DeviceInfo {
    /// Hardware id such as "iPhone17,1"; the admin app shows the marketing name.
    static var model: String {
        var u = utsname(); uname(&u)
        return withUnsafeBytes(of: &u.machine) { b in String(decoding: b.prefix { $0 != 0 }, as: UTF8.self) }
    }
    static var system: String { "iOS " + UIDevice.current.systemVersion }
}

/// HPKE (RFC 9180, X25519 + SHA-256 + ChaCha20-Poly1305) from CryptoKit. Output: 32-byte encapsulated key ‖ ciphertext.
enum ReportSeal {
    static let suite = HPKE.Ciphersuite.Curve25519_SHA256_ChachaPoly
    static let reportInfo = Data("ProjectM report v1".utf8)
    static let replyInfo = Data("ProjectM reply v1".utf8)

    static func seal(_ plain: Data, to pub: Curve25519.KeyAgreement.PublicKey, info: Data) throws -> Data {
        var sender = try HPKE.Sender(recipientKey: pub, ciphersuite: suite, info: info)
        let ct = try sender.seal(plain)
        return sender.encapsulatedKey + ct
    }

    static func open(_ sealed: Data, with key: Curve25519.KeyAgreement.PrivateKey, info: Data) throws -> Data {
        guard sealed.count > 32 else { throw CryptoKitError.incorrectParameterSize }
        var r = try HPKE.Recipient(privateKey: key, ciphersuite: suite, info: info, encapsulatedKey: sealed.prefix(32))
        return try r.open(sealed.dropFirst(32))
    }
}
