// Copyright © 2026 za7ef
// 2.12: every language has every string, placeholders match, the app name is "Wasm Chat",
// and every Arabic text literal in the app code has a catalog entry (so nothing stays Arabic in other languages).
import XCTest

final class LocalizationTests: XCTestCase {
    private let languages = ["en", "ur", "bn", "hi", "id", "fil", "tr", "fr", "zh-Hans"]
    private var appDir: URL { URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("ProjectM") }

    private func catalog(_ name: String) throws -> [String: [String: Any]] {
        let data = try Data(contentsOf: appDir.appendingPathComponent(name))
        let json = try JSONSerialization.jsonObject(with: data) as! [String: Any]
        return json["strings"] as! [String: [String: Any]]
    }
    private func placeholders(_ s: String) -> [String] {
        let re = try! NSRegularExpression(pattern: "%(?:\\d\\$)?(@|lld|d)")
        return re.matches(in: s, range: NSRange(s.startIndex..., in: s)).map { (s as NSString).substring(with: $0.range(at: 1)) }.sorted()
    }

    func testEveryLanguageHasEveryString() throws {
        var problems: [String] = []
        for (key, entry) in try catalog("Localizable.xcstrings") {
            if entry["shouldTranslate"] as? Bool == false { continue }
            let locs = entry["localizations"] as? [String: Any] ?? [:]
            for l in languages {
                guard let u = locs[l] as? [String: Any] else { problems.append("\(l): missing «\(key)»"); continue }
                if let su = u["stringUnit"] as? [String: Any], let v = su["value"] as? String {
                    if placeholders(v) != placeholders(key) { problems.append("\(l): placeholders differ «\(key)»") }
                    if l != "ur", v.unicodeScalars.contains(where: { (0x0600...0x06FF).contains($0.value) }) { problems.append("\(l): Arabic text «\(key)»") }
                }
            }
        }
        for (_, entry) in try catalog("InfoPlist.xcstrings") where true {
            let locs = entry["localizations"] as? [String: Any] ?? [:]
            for l in languages where locs[l] == nil { problems.append("InfoPlist \(l) missing") }
        }
        let name = try catalog("InfoPlist.xcstrings")["CFBundleDisplayName"]?["localizations"] as? [String: [String: [String: String]]] ?? [:]
        for (l, u) in name where u["stringUnit"]?["value"] != "Wasm Chat" { problems.append("app name in \(l)") }
        XCTAssert(problems.isEmpty, problems.prefix(40).joined(separator: "\n"))
    }

    func testArabicLiteralsAreInCatalog() throws {
        let keys = Set(try catalog("Localizable.xcstrings").keys)
        let allow: Set<String> = ["NameFilter.swift", "LinkPreview.swift", "L10n.swift"]
        let lit = try NSRegularExpression(pattern: "\"((?:[^\"\\\\]|\\\\.)*)\"")
        let interp = try NSRegularExpression(pattern: "\\\\\\((?:[^()]|\\((?:[^()]|\\([^()]*\\))*\\))*\\)")
        var missing: [String] = []
        let files = FileManager.default.enumerator(at: appDir, includingPropertiesForKeys: nil)!.compactMap { $0 as? URL }.filter { $0.pathExtension == "swift" && !allow.contains($0.lastPathComponent) }
        for f in files {
            for (i, line) in try String(contentsOf: f, encoding: .utf8).components(separatedBy: "\n").enumerated() {
                let code = line.components(separatedBy: " // ")[0]
                if code.trimmingCharacters(in: .whitespaces).hasPrefix("//") { continue }
                for m in lit.matches(in: code, range: NSRange(code.startIndex..., in: code)) {
                    let v = (code as NSString).substring(with: m.range(at: 1)).replacingOccurrences(of: "\\n", with: "\n").replacingOccurrences(of: "\\\"", with: "\"")
                    guard v.unicodeScalars.contains(where: { (0x0600...0x06FF).contains($0.value) }) else { continue }
                    if v.contains("\\(") && !interp.matches(in: v, range: NSRange(v.startIndex..., in: v)).isEmpty {
                        let at = interp.stringByReplacingMatches(in: v, range: NSRange(v.startIndex..., in: v), withTemplate: "%@")
                        let ll = interp.stringByReplacingMatches(in: v, range: NSRange(v.startIndex..., in: v), withTemplate: "%lld")
                        // mixed String/Int placeholders: accept any catalog key with the same text around the placeholders
                        let pat = "^" + NSRegularExpression.escapedPattern(for: at).replacingOccurrences(of: "%@", with: "%(?:@|lld)") + "$"
                        let r = try NSRegularExpression(pattern: pat)
                        if keys.contains(at) || keys.contains(ll) || keys.contains(where: { r.firstMatch(in: $0, range: NSRange($0.startIndex..., in: $0)) != nil }) { continue }
                    } else if keys.contains(v) { continue }
                    missing.append("\(f.lastPathComponent):\(i + 1) «\(v.prefix(60))»")
                }
            }
        }
        XCTAssert(missing.isEmpty, "Arabic text without translations:\n" + missing.prefix(60).joined(separator: "\n"))
    }
}
