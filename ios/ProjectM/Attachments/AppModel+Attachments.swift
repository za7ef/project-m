// Copyright © 2026 za7ef
import Foundation
import UIKit

extension AppModel {
    static let maxAttachmentBytes = 100 * 1024 * 1024 - 64
    static let autoDownloadBytes = 25 * 1024 * 1024

    // MARK: sending

    /// Adds the message right away (from the local copy), then encrypts, uploads and sends the key inside PM1.
    func sendAttachment(_ plain: Data, _ meta: Attachment, caption: String = "", to peer: String) async {
        guard plain.count <= Self.maxAttachmentBytes else { lastError = "الملف أكبر من 100 ميجابايت."; return }
        let cid = UUID().uuidString
        var a = meta
        a.size = plain.count
        a.localFile = try? MediaStore.save(plain, id: cid, ext: MediaPrep.ext(for: a.mime, name: a.name))
        var msg = ChatMessage(id: cid, text: caption, outgoing: true, date: Date(), status: .sending)
        msg.attachment = a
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
                let data = try plain ?? Data(contentsOf: MediaStore.url(a.localFile ?? ""), options: .mappedIfSafe)
                let (blob, key, sha) = try AttachmentCrypto.seal(data)
                // one upload for every recipient (a group or a broadcast list)
                a.blobId = try await api.uploadBlob(blob, to: recipients(of: peer), gid: ChatID.gid(peer))
                a.key = key; a.sha256 = sha
                m.attachment = a
                updateMessage(cid, peer) { $0.attachment = a }
            }
            try await transmit(chat: peer, payload: ["kind": "attachment", "cid": cid, "text": m.text, "att": a.wire, "v": 1], cid: cid)
            setStatus(cid, peer, .sent)
        } catch {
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
        guard let api, let a = chats[peer]?.messages.first(where: { $0.id == cid })?.attachment,
              a.localFile == nil || !FileManager.default.fileExists(atPath: MediaStore.url(a.localFile!).path),
              let id = a.blobId, let key = a.key, let sha = a.sha256 else { return }
        guard !downloading.contains(cid) else { return }
        downloading.insert(cid)
        defer { downloading.remove(cid) }
        do {
            let blob = try await api.downloadBlob(id)
            let plain = try AttachmentCrypto.open(blob, key: key, sha256: sha)
            let name = try MediaStore.save(plain, id: cid, ext: MediaPrep.ext(for: a.mime, name: a.name))
            updateMessage(cid, peer) { $0.attachment?.localFile = name; $0.attachment?.failed = nil }
            autoSaveIfNeeded(cid: cid, chat: peer)   // 2.8 «حفظ في الصور»
            _ = try? await api.request("POST", "v1/blobs/\(id)/done")   // lets the server delete it
        } catch {
            updateMessage(cid, peer) { $0.attachment?.failed = true }
        }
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
