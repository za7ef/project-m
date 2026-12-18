// Copyright © 2026 za7ef
// 2.9: «الإبلاغ عن مشكلة», reporting a user, and official notices (announcements and replies from the developer).
import CryptoKit
import Foundation
import UIKit

struct OfficialNotice: Codable, Identifiable, Equatable {
    let id: Int
    let kind: String          // "announce" | "reply" | "status" (2.9.2)
    let text: String
    let reportId: String?
    let date: Date
}

/// A report this device sent, with the one-time key that opens the developer's replies to it.
struct SentReport: Codable, Identifiable, Equatable {
    let id: String
    let kind: String
    let text: String
    let target: String?
    let date: Date
    let replyKey: Data        // Curve25519 private key, raw (stays on this device)
    var status: String? = nil // 2.9.2: new | progress | solved | rejected | closed (nil = not known yet → "new")
}

/// 2.9.2: how a report's status reads to the user.
enum ReportStatus {
    static func name(_ s: String?) -> String {
        switch s ?? "new" {
        case "progress": return String(localized: "قيد العمل")
        case "solved": return String(localized: "تم الحل")
        case "rejected": return String(localized: "مرفوض")
        case "closed": return String(localized: "مغلق")
        default: return String(localized: "جديد")
        }
    }
    static func icon(_ s: String?) -> String {
        switch s ?? "new" {
        case "progress": return "clock.arrow.circlepath"
        case "solved": return "checkmark.circle.fill"
        case "rejected": return "xmark.circle.fill"
        case "closed": return "lock.fill"
        default: return "circle.dotted"
        }
    }
    static let known: Set<String> = ["new", "progress", "solved", "rejected", "closed"]
}

/// Exactly what a report contains, shown to the user field by field before sending.
struct ReportDraft {
    var kind: String
    var text: String
    var target: String?
    var fields: [(String, String)]
    var log: [String]
    var crashes: [String]
    var screenshots: [Data]
    var category: String?
    let replyKey = Curve25519.KeyAgreement.PrivateKey()
}

extension LocalStore {
    static var noticesURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("notices.json") }
    static var reportsURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("reports.json") }
}

extension AppModel {
    static let lastNoticeKey = "pm.lastNoticeId"

    var unreadNotices: Int { notices.filter { $0.id > noticesSeen }.count }
    func markNoticesSeen() {
        noticesSeen = notices.map(\.id).max() ?? noticesSeen
        UserDefaults.standard.set(noticesSeen, forKey: "pm.noticesSeen")
    }

    func makeReportDraft(kind: String, text: String, target: String? = nil, includeLog: Bool, screenshots: [Data], category: String? = nil) -> ReportDraft {
        let b = Bundle.main
        let version = (b.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?") + " (Build " + (b.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?") + ")"
        var f: [(String, String)] = [
            (String(localized: "المُبلِّغ"), "@" + (secrets?.username ?? "")),
            (String(localized: "الجهاز"), DeviceInfo.model),
            (String(localized: "النظام"), DeviceInfo.system),
            (String(localized: "نسخة التطبيق"), version),
            (String(localized: "الاتصال"), connected ? (onCellular ? String(localized: "بيانات الجوال") : "Wi-Fi") : String(localized: "غير متصل")),
            (String(localized: "اللغة والمنطقة"), Locale.current.identifier + " · " + TimeZone.current.identifier),
        ]
        if let target { f.insert((String(localized: "الحساب المُبلَّغ عنه"), "@" + target), at: 1) }
        if let category { f.insert((String(localized: "نوع البلاغ"), category), at: 0) }
        return ReportDraft(kind: kind, text: text, target: target, fields: f,
                           log: includeLog ? DiagLog.recent() : [], crashes: includeLog ? CrashCollector.recent() : [], screenshots: screenshots, category: category)
    }

    /// Seals the report on this device to the developer's public key; the server stores ciphertext only.
    func sendReport(_ d: ReportDraft) async -> String? {
        guard let api else { return String(localized: "غير متصل.") }
        do {
            let info = try JSONSerialization.jsonObject(with: await api.request("GET", "v1/admin/info", auth: false)) as? [String: Any]
            guard let pubB64 = info?["boxPub"] as? String, let pubRaw = Data(base64Encoded: pubB64),
                  let pub = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: pubRaw)
            else { return String(localized: "استقبال البلاغات غير مفعّل على الخادم بعد.") }
            var body: [String: Any] = [
                "v": 1, "kind": d.kind, "text": d.text, "uid": secrets?.uid ?? "",
                "fields": d.fields.map { ["k": $0.0, "v": $0.1] },
                "device": DeviceInfo.model, "system": DeviceInfo.system,
                "log": d.log, "crashes": d.crashes, "sentAt": Date().timeIntervalSince1970,
                "replyPub": d.replyKey.publicKey.rawRepresentation.base64EncodedString(),
            ]
            if let t = d.target { body["target"] = t }
            if let c = d.category { body["category"] = c }
            if let s = d.screenshots.first { body["screenshot"] = s.base64EncodedString() }
            if !d.screenshots.isEmpty { body["screenshots"] = d.screenshots.map { $0.base64EncodedString() } }
            let plain = try JSONSerialization.data(withJSONObject: body)
            let sealed = try ReportSeal.seal(plain, to: pub, info: ReportSeal.reportInfo)
            var req: [String: Any] = ["kind": d.kind, "sealed": sealed.base64EncodedString()]
            if let t = d.target { req["target"] = t }
            let r = try JSONSerialization.jsonObject(with: await api.request("POST", "v1/reports", body: req)) as? [String: Any]
            guard let id = r?["id"] as? String else { return String(localized: "تعذّر الإرسال.") }
            sentReports.insert(SentReport(id: id, kind: d.kind, text: d.text, target: d.target, date: Date(), replyKey: d.replyKey.rawRepresentation), at: 0)
            LocalStore.saveJSON(sentReports, LocalStore.reportsURL)
            return nil
        } catch let e as APIError where e.code == "rate_limited" {
            return String(localized: "أرسلت بلاغات كثيرة خلال ساعة. حاول لاحقًا.")
        } catch {
            DiagLog.add("report send failed: \(error.localizedDescription)")
            return error.localizedDescription
        }
    }

    func fetchNotices() async {
        guard let api else { return }
        let since = UserDefaults.standard.integer(forKey: Self.lastNoticeKey)
        guard let j = try? JSONSerialization.jsonObject(with: await api.request("GET", "v1/notices?since=\(since)")) as? [String: Any],
              let list = j["notices"] as? [[String: Any]] else { return }
        for n in list { addNotice(n) }
    }

    /// 2.9.2: current status of this device's own reports (the server only returns the caller's reports).
    func fetchReportStatuses() async {
        guard let api, !sentReports.isEmpty,
              let j = try? JSONSerialization.jsonObject(with: await api.request("GET", "v1/reports/mine")) as? [String: Any],
              let list = j["reports"] as? [[String: Any]] else { return }
        var changed = false
        for r in list {
            guard let id = r["id"] as? String, let st = r["status"] as? String, ReportStatus.known.contains(st),
                  let i = sentReports.firstIndex(where: { $0.id == id }), sentReports[i].status != st else { continue }
            sentReports[i].status = st; changed = true
        }
        if changed { LocalStore.saveJSON(sentReports, LocalStore.reportsURL) }
    }

    func addNotice(_ n: [String: Any]) {
        guard let id = n["id"] as? Int, let kind = n["kind"] as? String, !notices.contains(where: { $0.id == id }) else { return }
        let date = Date(timeIntervalSince1970: Double(n["ts"] as? Int ?? 0) / 1000)
        var text = n["text"] as? String
        let reportId = n["reportId"] as? String
        if kind == "reply", let sealed = (n["sealed"] as? String).flatMap({ Data(base64Encoded: $0) }),
           let rep = sentReports.first(where: { $0.id == reportId }),
           let key = try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: rep.replyKey),
           let plain = try? ReportSeal.open(sealed, with: key, info: ReportSeal.replyInfo) {
            text = String(decoding: plain, as: UTF8.self)
        }
        if kind == "status" {
            // 2.9.2: only for reports sent from this install; anything else is skipped (but still counted as fetched)
            UserDefaults.standard.set(max(id, UserDefaults.standard.integer(forKey: Self.lastNoticeKey)), forKey: Self.lastNoticeKey)
            guard let st = n["status"] as? String, ReportStatus.known.contains(st),
                  let i = sentReports.firstIndex(where: { $0.id == reportId }) else { return }
            sentReports[i].status = st
            LocalStore.saveJSON(sentReports, LocalStore.reportsURL)
            text = String(localized: "تم تحديث حالة بلاغك: ") + ReportStatus.name(st)
        }
        guard let text else { return }   // a reply for a report sent from another install cannot be opened here
        notices.append(OfficialNotice(id: id, kind: kind, text: text, reportId: reportId, date: date))
        notices.sort { $0.id < $1.id }
        LocalStore.saveJSON(notices, LocalStore.noticesURL)
        UserDefaults.standard.set(max(id, UserDefaults.standard.integer(forKey: Self.lastNoticeKey)), forKey: Self.lastNoticeKey)
    }

    /// The developer can require a new @handle (e.g. an offensive one); the app asks until it is changed.
    func checkAccountFlags() async {
        guard let api, let j = try? JSONSerialization.jsonObject(with: await api.request("GET", "v1/account")) as? [String: Any] else { return }
        mustRename = j["mustRename"] as? Bool ?? false
        setRestrictions(j["restrictions"] as? [String: Any])
    }

    func setRestrictions(_ r: [String: Any]?) {
        let flags = r?["flags"] as? [String] ?? []
        let until = (r?["until"] as? Double).map { Date(timeIntervalSince1970: $0 / 1000) }
        let text = flags.isEmpty ? nil : String(localized: "قيّد المطوّر بعض ميزات حسابك") + (until.map { String(localized: " حتى \(String(describing: $0.formatted(date: .abbreviated, time: .shortened)))") } ?? "") + ":\n" +
            flags.map { "• " + Self.restrictionNames[$0, default: $0] }.joined(separator: "\n")
        if text != restrictionsNote { restrictionsNote = text; restrictionsAlert = text != nil }
    }

    /// 2.11: the account was banned and its sessions are gone on the server. Sign out here, keeping the encrypted
    /// device copy (as for a revoked session) so a lifted ban + new sign-in brings the chats back.
    func banLogout(_ message: String) async {
        disconnect()
        if secrets != nil { resetLocal(rescue: true) }
        if secrets != nil { resetLocal() }   // no verified copy could be written: the session is dead anyway
        accountBlocked = message + "\n" + String(localized: "تم تسجيل الخروج من هذا الجهاز.")
    }

    /// Asks the server why the socket was closed (reason, end time) after a 4003.
    func refreshBlocked() async {
        guard let api else { return }
        do { _ = try await api.request("GET", "v1/account"); accountBlocked = nil }
        catch let e as APIError where e.code == "banned" {
            await banLogout(Self.blockedMessage(e.code, until: e.until, reason: e.info["reason"] as? String) ?? "")
        }
        catch let e as APIError { accountBlocked = Self.blockedMessage(e.code, until: e.until, reason: e.info["reason"] as? String) ?? accountBlocked }
        catch {}
    }

    nonisolated static let restrictionNames = ["dm_strangers": String(localized: "مراسلة من ليسوا في جهات اتصالك"), "add_contacts": String(localized: "إضافة جهات اتصال جديدة"),
                                   "create_groups": String(localized: "إنشاء مجموعات"), "post_status": String(localized: "نشر التحديثات"), "calls": String(localized: "المكالمات"), "media": String(localized: "إرسال الصور والوسائط والملفات")]

    nonisolated static func restrictionMessage(_ action: String, until: Date?) -> String {
        String(localized: "هذه الميزة مقيّدة لحسابك: ") + restrictionNames[action, default: action] + (until.map { String(localized: "، حتى \(String(describing: $0.formatted(date: .abbreviated, time: .shortened)))") } ?? "") + "."
    }

    nonisolated static func blockedMessage(_ code: String, until: Date?, reason: String? = nil) -> String? {
        let why = reason.map { String(localized: "\nالسبب: \(String(describing: $0))") } ?? ""
        let left = until.map { { (d: Date) -> String in let rel = d.formatted(.relative(presentation: .named)), abs = d.formatted(date: .abbreviated, time: .shortened); return String(localized: "\nينتهي \(rel) (\(abs)).") }($0) } ?? ""
        switch code {
        case "suspended": return String(localized: "حسابك موقوف مؤقتًا.") + left + why
        case "banned": return (until == nil ? String(localized: "تم حظر هذا الحساب نهائيًا لمخالفة سياسة الاستخدام.") + why : String(localized: "تم حظر هذا الحساب مؤقتًا.") + left + why)
            + String(localized: "\nللاعتراض على الحظر: github.com/za7ef")
        default: return nil
        }
    }
}
