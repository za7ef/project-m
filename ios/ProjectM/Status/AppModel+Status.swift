// Copyright © 2026 za7ef
// 2.5 «التحديثات». See PROTOCOL.md §Statuses.
import AVFoundation
import Foundation
import UIKit

extension AppModel {
    // MARK: lists for the UI

    var myStatuses: [StatusItem] { statuses.filter { $0.owner == me && !$0.expired }.sorted { $0.created < $1.created } }

    /// Contacts with live statuses, newest first. `muted` picks the «مكتومة» section.
    func statusOwners(muted: Bool) -> [String] {
        let live = statuses.filter { $0.owner != me && !$0.expired && isContact($0.owner) }
        let owners = Set(live.map(\.owner)).filter { settings.statusMuted.contains($0) == muted }
        return owners.sorted { latest($0) > latest($1) }
    }

    func statusesOf(_ owner: String) -> [StatusItem] {
        statuses.filter { $0.owner == owner && !$0.expired }.sorted { $0.created < $1.created }
    }

    func latest(_ owner: String) -> Date { statusesOf(owner).last?.created ?? .distantPast }
    func hasUnseen(_ owner: String) -> Bool { statusesOf(owner).contains { $0.seen != true } }
    var unseenStatusOwners: Int { statusOwners(muted: false).filter(hasUnseen).count }

    // MARK: posting

    /// Text status. Returns an Arabic error or nil.
    func postTextStatus(_ text: String, bg: RGBA) async -> String? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return nil }
        return await postStatus(kind: .text, text: t, bg: bg, duration: nil, media: nil, ext: nil)
    }

    func postImageStatus(_ data: Data, caption: String) async -> String? {
        guard case let (jpeg, _)? = try? MediaPrep.image(data, original: false) else { return String(localized: "تعذّر تجهيز الصورة.") }
        return await postStatus(kind: .image, text: caption, bg: nil, duration: nil, media: jpeg, ext: "jpg")
    }

    /// Videos are cut to the first 30 s and exported at 720p.
    func postVideoStatus(_ url: URL, caption: String) async -> String? {
        do {
            let (out, dur) = try await Self.statusVideo(url)
            defer { try? FileManager.default.removeItem(at: out) }
            let data = try Data(contentsOf: out, options: .mappedIfSafe)
            return await postStatus(kind: .video, text: caption, bg: nil, duration: dur, media: data, ext: "mp4")
        } catch {
            return String(localized: "تعذّر تجهيز المقطع.")
        }
    }

    static func statusVideo(_ url: URL) async throws -> (URL, Double) {
        let asset = AVURLAsset(url: url)
        let dur = min(try await asset.load(.duration).seconds, StatusItem.maxVideoSeconds)
        let out = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".mp4")
        guard let ex = AVAssetExportSession(asset: asset, presetName: AVAssetExportPreset1280x720) else { throw PM1Error.badMessage }
        ex.shouldOptimizeForNetworkUse = true
        ex.metadataItemFilter = .forSharing()
        ex.timeRange = CMTimeRange(start: .zero, duration: CMTime(seconds: dur, preferredTimescale: 600))
        try await ex.export(to: out, as: .mp4)
        return (out, dur)
    }

    private func postStatus(kind: StatusItem.Kind, text: String, bg: RGBA?, duration: Double?, media: Data?, ext: String?) async -> String? {
        guard let api, connected else { return String(localized: "غير متصل.") }
        let audience = contacts.contacts.filter { !settings.statusExcept.contains($0) }
        do {
            let plain = try StatusCodec.pack(kind: kind, text: text, bg: bg, duration: duration, media: media)
            let (blob, key, sha) = try AttachmentCrypto.seal(plain)
            let d = try await api.putStatus(blob, to: audience)
            guard let j = try JSONSerialization.jsonObject(with: d) as? [String: Any], let id = j["id"] as? String,
                  let created = j["created"] as? Double, let expires = j["expires"] as? Double else { throw APIError(code: "bad_response", status: 0) }
            var item = StatusItem(id: id, owner: me, created: Date(timeIntervalSince1970: created / 1000),
                                  expires: Date(timeIntervalSince1970: expires / 1000), key: key, sha256: sha)
            item.kind = kind; item.text = text.isEmpty ? nil : text; item.bg = bg; item.duration = duration
            if let media, let ext { item.mediaFile = try? MediaStore.save(media, id: "status-" + id, ext: ext) }
            item.audience = audience; item.viewers = [:]; item.seen = true
            statuses.append(item)
            persist()
            let p: [String: Any] = ["kind": "status", "id": id, "key": key.base64EncodedString(), "sha256": sha,
                                    "created": created, "expires": expires, "v": 1]
            for u in audience { try? await encryptAndSend(peer: u, payload: p) }
            return nil
        } catch {
            if let e = error as? APIError, e.code == "too_large" { return String(localized: "التحديث أكبر من 16 ميجابايت.") }
            return (error as? APIError)?.errorDescription ?? String(localized: "تعذّر نشر التحديث.")
        }
    }

    func deleteStatus(_ id: String) async {
        guard let i = statuses.firstIndex(where: { $0.id == id && $0.owner == me }) else { return }
        let item = statuses.remove(at: i)
        MediaStore.delete(item.mediaFile)
        persist()
        _ = try? await api?.request("DELETE", "v1/statuses/\(id)")
        for u in item.audience ?? [] { try? await encryptAndSend(peer: u, payload: ["kind": "statusDelete", "id": id, "v": 1]) }
    }

    // MARK: receiving

    func handleStatusPayload(_ kind: String, _ p: [String: Any], from peer: String, date: Date) {
        guard let id = p["id"] as? String, id.count == 32, id.allSatisfy(\.isHexDigit) else { return }
        switch kind {
        case "status":
            guard isContact(peer), !statuses.contains(where: { $0.id == id }),
                  let key = (p["key"] as? String).flatMap({ Data(base64Encoded: $0) }), key.count == 32,
                  let sha = p["sha256"] as? String, sha.count == 64 else { return }
            let now = Date()
            // trust the server's clock but never more than 24 h ahead of now
            let created = (p["created"] as? Double).map { Date(timeIntervalSince1970: $0 / 1000) } ?? date
            let expires = min((p["expires"] as? Double).map { Date(timeIntervalSince1970: $0 / 1000) } ?? created.addingTimeInterval(86400),
                              now.addingTimeInterval(86400))
            guard expires > now else { return }
            statuses.append(StatusItem(id: id, owner: peer, created: min(created, now), expires: expires, key: key, sha256: sha))
            persist()
            Task { await downloadStatus(id) }
        case "statusSeen":
            guard let i = statuses.firstIndex(where: { $0.id == id && $0.owner == me }),
                  statuses[i].audience?.contains(peer) ?? false, statuses[i].viewers?[peer] == nil else { return }
            if statuses[i].viewers == nil { statuses[i].viewers = [:] }
            statuses[i].viewers?[peer] = date
            persist()
        case "statusDelete":
            guard let i = statuses.firstIndex(where: { $0.id == id && $0.owner == peer }) else { return }
            MediaStore.delete(statuses[i].mediaFile)
            statuses.remove(at: i)
            persist()
        default: break
        }
    }

    /// Downloads and opens a contact's status. Text and photos come in at once; video follows the video auto-download setting.
    func downloadStatus(_ id: String, force: Bool = false) async {
        guard let api, let s = statuses.first(where: { $0.id == id }), !s.ready, !downloading.contains(id) else { return }
        downloading.insert(id)
        defer { downloading.remove(id) }
        do {
            // follows the photo auto-download rule; opening the status always downloads it
            if !force && !shouldAutoDownload(.image) { return }
            let blob = try await api.getRaw("v1/statuses/\(id)")
            let plain = try AttachmentCrypto.open(blob, key: s.key, sha256: s.sha256)
            guard let u = StatusCodec.unpack(plain), let i = statuses.firstIndex(where: { $0.id == id }) else { throw PM1Error.badMessage }
            if let media = u.media {
                guard u.kind == .video || UIImage(data: media) != nil else { throw PM1Error.badMessage }
                statuses[i].mediaFile = try MediaStore.save(media, id: "status-" + id, ext: u.kind == .video ? "mp4" : "jpg")
            }
            statuses[i].kind = u.kind; statuses[i].text = u.text; statuses[i].bg = u.bg; statuses[i].duration = u.duration
            statuses[i].failed = nil
            persist()
        } catch let e as APIError where e.status == 404 {
            // deleted, expired or no longer allowed
            if let i = statuses.firstIndex(where: { $0.id == id }) { statuses.remove(at: i); persist() }
        } catch {
            if let i = statuses.firstIndex(where: { $0.id == id }) { statuses[i].failed = true; persist() }
        }
    }

    /// Marks a status as seen and, if read receipts are on, tells its owner.
    func markStatusSeen(_ id: String) {
        guard let i = statuses.firstIndex(where: { $0.id == id }), statuses[i].owner != me, statuses[i].seen != true else { return }
        statuses[i].seen = true
        persist()
        let owner = statuses[i].owner
        if settings.readReceipts { Task { try? await encryptAndSend(peer: owner, payload: ["kind": "statusSeen", "id": id, "v": 1]) } }
    }

    /// A reply goes to the owner's 1:1 chat with a short label of the status.
    func replyToStatus(_ item: StatusItem, text: String) async {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        let label = Self.statusLabel(item)
        let cid = UUID().uuidString
        var msg = ChatMessage(id: cid, text: t, outgoing: true, date: Date(), status: .sending)
        msg.statusRef = label
        chats[item.owner, default: Conversation(peer: item.owner)].messages.append(msg)
        persist()
        var status = ChatStatus.sent
        do { try await encryptAndSend(peer: item.owner, payload: ["kind": "text", "text": t, "cid": cid, "sref": label, "v": 1], track: (item.owner, cid)) }
        catch { status = connected ? .failed : .queued }
        updateMessage(cid, item.owner) { if $0.status != .read { $0.status = status } }
        persist()
    }

    static func statusLabel(_ s: StatusItem) -> String {
        switch s.kind {
        case .image: return "📷 " + (s.text.map { String($0.prefix(60)) } ?? String(localized: "صورة"))
        case .video: return "🎥 " + (s.text.map { String($0.prefix(60)) } ?? String(localized: "فيديو"))
        default: return String((s.text ?? "").prefix(80))
        }
    }

    // MARK: housekeeping

    /// Drops expired statuses and their media. Called on launch, on hello and when the tab opens.
    func purgeStatuses() {
        let gone = statuses.filter { $0.expired || ($0.owner != me && contactsLoaded && !isContact($0.owner)) }
        guard !gone.isEmpty else { return }
        for s in gone { MediaStore.delete(s.mediaFile) }
        let ids = Set(gone.map(\.id))
        statuses.removeAll { ids.contains($0.id) }
        persist()
    }

    /// Retries statuses that haven't downloaded yet.
    func fetchPendingStatuses() async {
        for s in statuses where !s.ready && !s.expired && s.owner != me { await downloadStatus(s.id) }
    }

    func toggleStatusMute(_ owner: String) {
        if let i = settings.statusMuted.firstIndex(of: owner) { settings.statusMuted.remove(at: i) } else { settings.statusMuted.append(owner) }
    }
}

extension APIClient {
    func putStatus(_ data: Data, to audience: [String]) async throws -> Data {
        var comps = URLComponents(url: base.appendingPathComponent("v1/statuses"), resolvingAgainstBaseURL: false)!
        comps.queryItems = [URLQueryItem(name: "to", value: audience.joined(separator: ","))]
        var req = URLRequest(url: comps.url!, timeoutInterval: 600)
        req.httpMethod = "PUT"
        req.setValue("application/octet-stream", forHTTPHeaderField: "content-type")
        if let token { req.setValue("Bearer \(token)", forHTTPHeaderField: "authorization") }
        let (d, resp) = try await URLSession.shared.upload(for: req, from: data)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if status >= 400 {
            let code = (try? JSONSerialization.jsonObject(with: d) as? [String: Any])?["error"] as? String ?? "http_\(status)"
            throw APIError(code: code, status: status)
        }
        return d
    }
}
