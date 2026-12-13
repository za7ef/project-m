// Copyright © 2026 za7ef
// Checks the latest GitHub release at launch. Release titles look like "Project M 1.1 (Build 2)".
import Foundation

struct UpdateInfo: Equatable {
    let version: String
    let build: Int
    let notes: String
    let url: URL
}

enum AppInfo {
    static let repo = "za7ef/project-m"
    static var version: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0" }
    static var build: Int { Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "1") ?? 1 }
    static let developerURL = URL(string: "https://github.com/za7ef")!
}

enum UpdateChecker {
    static func parse(title: String) -> (String, Int)? {
        guard let r = title.range(of: #"([0-9]+(\.[0-9]+)*) \(Build ([0-9]+)\)"#, options: .regularExpression) else { return nil }
        let part = String(title[r])
        let version = String(part.prefix { $0 != " " })
        let digits = part.split(separator: "(").last?.filter(\.isNumber) ?? ""
        guard let build = Int(digits) else { return nil }
        return (version, build)
    }

    static func check() async -> UpdateInfo? {
        var req = URLRequest(url: URL(string: "https://api.github.com/repos/\(AppInfo.repo)/releases/latest")!)
        req.setValue("application/vnd.github+json", forHTTPHeaderField: "accept")
        req.timeoutInterval = 15
        guard let result = try? await URLSession.shared.data(for: req),
              (result.1 as? HTTPURLResponse)?.statusCode == 200,
              let j = try? JSONSerialization.jsonObject(with: result.0) as? [String: Any],
              let title = j["name"] as? String, let parsed = parse(title: title),
              parsed.1 > AppInfo.build,
              let html = (j["html_url"] as? String).flatMap(URL.init(string:)) else { return nil }
        return UpdateInfo(version: parsed.0, build: parsed.1, notes: j["body"] as? String ?? "", url: html)
    }
}
