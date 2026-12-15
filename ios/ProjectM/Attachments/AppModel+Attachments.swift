// Copyright © 2026 za7ef
import Foundation
import UIKit

extension AppModel {
    static let maxAttachmentBytes = 100 * 1024 * 1024 - 64
    static let autoDownloadBytes = 25 * 1024 * 1024

    // MARK: sending

    /// Adds the message right away (from the local copy), then encrypts, uploads and sends the key inside PM1.
    func sendAttachment(_ plain: Data, _ meta: Attachment, caption: String = "", liveVideo: Data? = nil, to peer: String,
                        reply: ReplyRef? = nil, forwarded: Bool = false) async {
        guard plain.count <= Self.maxAttachmentBytes else { lastError = String(localized: "الملف أكبر من 100 ميجابايت."); return }
        let cid = UUID().uuidString
        var a = meta
        a.size = plain.count
        a.localFile = try? MediaStore.save(plain, id: cid, ext: MediaPrep.ext(for: a.mime, name: a.name))
        // 2.10.6: Live Photo: the paired video is kept and uploaded as a second blob
        if a.kind == .image, let liveVideo, liveVideo.count <= 30_000_000, let f = try? MediaStore.save(liveVideo, id: cid + "-live", ext: "mov") {
            var p = LivePart(); p.localFile = f; p.size = liveVideo.count; a.live = p
        }
        var msg = ChatMessage(id: cid, text: caption, outgoing: true, date: Date(), status: .sending)
        msg.attachment = a
        msg.reply = reply; msg.forwarded = forwarded ? true : nil
        chats[peer, default: Conversation(peer: peer)].messages.append(msg)
        persist()
        sendFeedback()
        await deliverAttachment(cid: cid, to: peer, plain: plain)
    }

    func sendLocation(lat: Double, lon: Double, place: String?, to peer: String) async {
        var a = Attachment(kind: .location)
        a.lat = lat; a.lon = lon; a.place = place; a.mime = "application/x-location"
        let cid = UUID().uuidString
        var msg = ChatMessage(id: cid, text: "", outgoing: true, date: Date(), status: .sending)
        msg.attachment = a
        chats[peer, default: Conversation(peer: peer)].messages.append(msg)
        persist()
        sendFeedback()
        await deliverAttachment(cid: cid, to: peer, plain: nil)
    }

    func deliverAttachment(cid: String, to peer: String, plain: Data?) async {
        guard let api, var m = chats[peer]?.messages.first(where: { $0.id == cid }), var a = m.attachment else { return }
        guard connected else { setStatus(cid, peer, .queued); return }   // sent automatically on reconnect
        setStatus(cid, peer, .sending)
        do {
            if a.kind != .location && a.blobId == nil {
                // 2.8.6: progress ring: encryption is the first 5 %, the upload the rest; the ring's stop button cancels the task
                transfer[cid] = 0
                defer { transfer[cid] = nil; transferCancel[cid] = nil }
                let localName = a.localFile ?? ""
                let to = recipients(of: peer), gid = ChatID.gid(peer)
                let job = Task { @MainActor [weak self] () throws -> (String, Data, String) in
                    let data = try plain ?? Data(contentsOf: MediaStore.url(localName), options: .mappedIfSafe)
                    let s = try await Task.detached { try AttachmentCrypto.seal(data) }.value
                    try Task.checkCancellation()
                    self?.transfer[cid] = 0.05
                    let id = try await api.uploadBlob(s.0, to: to, gid: gid) { f in
                        Task { @MainActor in if self?.transfer[cid] != nil { self?.transfer[cid] = 0.05 + 0.95 * f } }
                    }
                    return (id, s.1, s.2)
                }
                transferCancel[cid] = { job.cancel() }
                let (bid, key, sha) = try await job.value
                a.blobId = bid; a.key = key; a.sha256 = sha
                m.attachment = a
                updateMessage(cid, peer) { $0.attachment = a }
            }
            // 2.10.6: Live Photo motion: its own blob; if it fails the still is still sent (without «LIVE»)
            if var lp = a.live, lp.blobId == nil {
                if let f = lp.localFile, let data = try? Data(contentsOf: MediaStore.url(f), options: .mappedIfSafe),
                   let s = try? await Task.detached(operation: { try AttachmentCrypto.seal(data) }).value,
                   let id = try? await api.uploadBlob(s.0, to: recipients(of: peer), gid: ChatID.gid(peer), progress: nil) {
                    lp.blobId = id; lp.key = s.1; lp.sha256 = s.2; a.live = lp
                } else { a.live = nil }
                m.attachment = a
                updateMessage(cid, peer) { $0.attachment = a }
            }
            var payload: [String: Any] = ["kind": "attachment", "cid": cid, "text": m.text, "att": a.wire, "v": 1]
            if let r = m.reply { payload["reply"] = r.payload }; if m.forwarded == true { payload["fwd"] = true }   // 2.10.17
            try await transmit(chat: peer, payload: payload, cid: cid)
            setStatus(cid, peer, .sent)
        } catch {
            if error is CancellationError || (error as? URLError)?.code == .cancelled { setStatus(cid, peer, .failed); return }   // 2.8.6: stopped by the user
            if !connected { setStatus(cid, peer, .queued); return }
            setStatus(cid, peer, .failed)
            if let e = error as? APIError { lastError = e.errorDescription }
        }
    }

    // MARK: receiving

    func receiveAttachment(_ p: [String: Any], from peer: String, chat: String, date: Date) {
        guard let w = p["att"] as? [String: Any], let a = Attachment(wire: w) else { return }
        let cid = p["cid"] as? String ?? UUID().uuidString
        guard chats[chat]?.messages.contains(where: { $0.id == cid }) != true else { return }
        var msg = ChatMessage(id: cid, text: String((p["text"] as? String ?? "").prefix(4000)), outgoing: false, date: date, status: .received)
        msg.attachment = a
        msg.reply = ReplyRef(payload: p["reply"]); if p["fwd"] as? Bool == true { msg.forwarded = true }   // 2.10.17
        if ChatID.gid(chat) != nil { msg.sender = peer }
        chats[chat, default: Conversation(peer: chat)].messages.append(msg)
        if activePeer != chat { chats[chat]?.unread += 1 } else { Task { await sendRead(chat: chat, ids: [(cid, peer)]) } }
        if a.kind != .location, a.size <= Self.autoDownloadBytes, shouldAutoDownload(a.kind) {
            Task { await downloadAttachment(cid: cid, peer: chat) }
        }
    }

    /// Settings → المحادثات → auto-download, per media type and network.
    func shouldAutoDownload(_ k: AttachmentKind) -> Bool {
        let rule: AutoDownload
        switch k {
        case .image: rule = settings.autoPhoto
        case .voice: rule = settings.autoVoice
        case .video: rule = settings.autoVideo
        case .file: rule = settings.autoFile
        case .location: return false
        case .sticker: return true                 // a few KB, shown without tapping (like WhatsApp)
        case .gif: rule = settings.autoPhoto
        }
        switch rule {
        case .always: return true
        case .wifi: return !onCellular
        case .never: return false
        }
    }

    /// Everyone a message in this chat goes to.
    func recipients(of chat: String) -> [String] {
        if let gid = ChatID.gid(chat) { return (groups[gid]?.members ?? []).map(\.username).filter { $0 != secrets?.username } }
        if let lid = ChatID.listId(chat) { return (lists[lid]?.members ?? []).filter { isContact($0) } }
        return [chat]
    }

    func downloadAttachment(cid: String, peer: String) async {
        if OutgoingMedia.sources[cid] != nil { return }   // 2.10.16: our own bubble, still being prepared/sent
        guard let api, let a = chats[peer]?.messages.first(where: { $0.id == cid })?.attachment,
              a.localFile == nil || !FileManager.default.fileExists(atPath: MediaStore.url(a.localFile!).path) else { return }
        // 2.10.6: nothing to fetch (our own copy is gone, or no key) = unavailable, not an endless spinner
        guard let id = a.blobId, let key = a.key, let sha = a.sha256 else {
            if a.failed != true { updateMessage(cid, peer) { $0.attachment?.failed = true } }
            return
        }
        guard !downloading.contains(cid) else { return }
        downloading.insert(cid)
        transfer[cid] = 0
        defer { downloading.remove(cid); transfer[cid] = nil; transferCancel[cid] = nil }
        let stall = StallFlag()
        do {
            // 2.8.6: real download progress; the ring's stop button cancels it
            let job = Task { @MainActor [weak self] () throws -> URL in
                try await api.downloadBlobFile(id, expected: a.size) { f in Task { @MainActor in if self?.transfer[cid] != nil { self?.transfer[cid] = 0.95 * f } } }
            }
            transferCancel[cid] = { job.cancel() }
            // 2.10.6: a small download (stickers, voice, photos under 2 MB) that hangs gives up after 60 s → retry state
            let small = a.kind == .sticker || a.size < 2_000_000
            let timeout = Task { @MainActor in
                guard small else { return }
                try await Task.sleep(for: .seconds(60)); stall.hit = true; job.cancel()
            }
            defer { timeout.cancel() }
            // 2.10.24: the sealed file is opened piece by piece off the main thread, straight into the media file
            let sealed = try await job.value
            defer { try? FileManager.default.removeItem(at: sealed) }
            let ext = MediaPrep.ext(for: a.mime, name: a.name)
            let name = try await Task.detached(priority: .userInitiated) { () throws -> String in
                let out = FileManager.default.temporaryDirectory.appendingPathComponent("op-" + UUID().uuidString)
                defer { try? FileManager.default.removeItem(at: out) }
                try AttachmentCrypto.openFile(sealed, key: key, sha256: sha, to: out)
                return try MediaStore.saveFile(out, id: cid, ext: ext)
            }.value
            updateMessage(cid, peer) { $0.attachment?.localFile = name; $0.attachment?.failed = nil }
            autoSaveIfNeeded(cid: cid, chat: peer)   // 2.8 «حفظ في الصور»
            persistNow()
            _ = try? await api.request("POST", "v1/blobs/\(id)/done")   // lets the server delete it
            if a.live != nil { await downloadLive(cid: cid, peer: peer) }
        } catch {
            if !stall.hit, error is CancellationError || (error as? URLError)?.code == .cancelled { return }   // stopped: tap to download again
            updateMessage(cid, peer) { $0.attachment?.failed = true }
        }
    }

    /// 2.10.6: fetches the Live Photo motion right after the still (the server deletes blobs after delivery).
    func downloadLive(cid: String, peer: String) async {
        guard let api, let lp = chats[peer]?.messages.first(where: { $0.id == cid })?.attachment?.live,
              lp.localFile == nil, let id = lp.blobId, let key = lp.key, let sha = lp.sha256 else { return }
        guard let sealed = try? await api.downloadBlobFile(id, expected: lp.size, progress: nil) else { return }
        defer { try? FileManager.default.removeItem(at: sealed) }
        guard let name = try? await Task.detached(operation: { () throws -> String in
            let out = FileManager.default.temporaryDirectory.appendingPathComponent("op-" + UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: out) }
            try AttachmentCrypto.openFile(sealed, key: key, sha256: sha, to: out)
            return try MediaStore.saveFile(out, id: cid + "-live", ext: "mov")
        }).value else { return }
        updateMessage(cid, peer) { $0.attachment?.live?.localFile = name }
        persistNow()
        _ = try? await api.request("POST", "v1/blobs/\(id)/done")
    }

    func liveURL(_ a: Attachment?) -> URL? {
        guard let n = a?.live?.localFile else { return nil }
        let u = MediaStore.url(n)
        return FileManager.default.fileExists(atPath: u.path) ? u : nil
    }

    func localURL(_ a: Attachment?) -> URL? {
        guard let n = a?.localFile else { return nil }
        let u = MediaStore.url(n)
        return FileManager.default.fileExists(atPath: u.path) ? u : nil
    }

    // MARK: helpers

    func updateMessage(_ cid: String, _ peer: String, _ f: (inout ChatMessage) -> Void) {
        // copy → mutate → assign: never hold an inout access on `chats` while running caller code
        guard var c = chats[peer], let i = c.messages.firstIndex(where: { $0.id == cid }) else { return }
        f(&c.messages[i])
        chats[peer] = c
        persist()
    }

    func setStatus(_ cid: String, _ peer: String, _ s: ChatStatus) {
        updateMessage(cid, peer) { if $0.status != .read { $0.status = s } }
    }
}

extension AppModel {
    /// 2.8.6: the stop button in the progress ring.
    func cancelTransfer(_ cid: String) {
        transferCancel[cid]?()
        transferCancel[cid] = nil
        transfer[cid] = nil
    }
}

/// 2.10.6: set when a download is cancelled by the 60 s stall timer (not by the user's stop button).
@MainActor final class StallFlag { var hit = false }
