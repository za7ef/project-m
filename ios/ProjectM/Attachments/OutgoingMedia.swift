// Copyright © 2026 za7ef
// 2.10.16: WhatsApp-style optimistic media send. The bubble appears the moment «إرسال» is tapped (from the staged
// thumbnail), with the progress ring; the heavy work (re-encode, encrypt, upload) runs after, in order.
import Foundation
import UIKit

@MainActor enum OutgoingMedia {
    /// What a placeholder still needs to finish (kept in memory so a cancelled/failed prepare can be retried).
    struct Source { let media: CapturedMedia; let original: Bool; let live: URL? }
    static var sources: [String: Source] = [:]
    static var prepTasks: [String: Task<Void, Never>] = [:]
}

extension AppModel {
    /// Adds the outgoing bubble now: thumbnail, aspect, caption, album; status «sending», ring at 0.
    func placeOutgoing(_ s: StagedMedia, caption: String, album: String?, original: Bool, to peer: String) -> String {
        let cid = UUID().uuidString
        var a = Attachment(kind: s.isVideo ? .video : .image)
        if let t = s.thumb {
            a.width = Int(t.size.width * t.scale); a.height = Int(t.size.height * t.scale)
            a.thumb = t.jpegData(compressionQuality: 0.6)
        }
        a.album = album
        var msg = ChatMessage(id: cid, text: caption, outgoing: true, date: Date(), status: .sending)
        msg.attachment = a
        chats[peer, default: Conversation(peer: peer)].messages.append(msg)
        transfer[cid] = 0
        OutgoingMedia.sources[cid] = .init(media: s.media, original: original, live: s.liveVideo)
        pmCallLog.info("send media: placed \(cid.prefix(6)) (\(s.isVideo ? "video" : "photo"))")
        persist()
        sendFeedback()
        return cid
    }

    /// Prepares (off the main thread) and uploads a placed bubble. Tapping the ring cancels → «failed» + retry.
    func finishOutgoing(cid: String, to peer: String, retrying: Bool = false) async {
        guard let src = OutgoingMedia.sources[cid] else { await deliverAttachment(cid: cid, to: peer, plain: nil); return }
        // stopped while still waiting its turn (the album ring stops all)
        if !retrying && transfer[cid] == nil { setStatus(cid, peer, .failed); return }
        transfer[cid] = 0
        setStatus(cid, peer, .sending)
        let prep = Task<(Data, Attachment)?, Never> {
            pmCallLog.info("send media: encode start \(cid.prefix(6))")
            switch src.media {
            case .video(let u):
                guard let (url, meta) = try? await MediaPrep.video(u, original: src.original),
                      let d = try? Data(contentsOf: url, options: .mappedIfSafe) else { return nil }
                if url != u { try? FileManager.default.removeItem(at: url) }
                return (d, meta)
            case .photo(let d):
                return try? await Task.detached { try MediaPrep.image(d, original: src.original) }.value
            }
        }
        transferCancel[cid] = { prep.cancel() }
        let res = await prep.value
        guard !prep.isCancelled, let (data, meta) = res, data.count <= Self.maxAttachmentBytes else {
            pmCallLog.error("send media: prepare failed/cancelled \(cid.prefix(6))")
            transfer[cid] = nil; transferCancel[cid] = nil
            setStatus(cid, peer, .failed)
            return
        }
        pmCallLog.info("send media: encode end \(cid.prefix(6)) (\(data.count / 1024) KB), upload start")
        var a = meta
        let old = chats[peer]?.messages.first(where: { $0.id == cid })?.attachment
        a.album = old?.album
        if a.thumb == nil { a.thumb = old?.thumb }
        a.size = data.count
        a.localFile = try? MediaStore.save(data, id: cid, ext: MediaPrep.ext(for: a.mime, name: a.name))
        if a.kind == .image, let lu = src.live, let lv = try? Data(contentsOf: lu), lv.count <= 30_000_000,
           let f = try? MediaStore.save(lv, id: cid + "-live", ext: "mov") {
            var p = LivePart(); p.localFile = f; p.size = lv.count; a.live = p
        }
        updateMessage(cid, peer) { $0.attachment = a }
        persist()
        await deliverAttachment(cid: cid, to: peer, plain: data)
        if chats[peer]?.messages.first(where: { $0.id == cid })?.status != .failed {
            OutgoingMedia.sources[cid] = nil
            if case .video(let u) = src.media { try? FileManager.default.removeItem(at: u) }
            if let lu = src.live { try? FileManager.default.removeItem(at: lu) }
        }
        pmCallLog.info("send media: upload end \(cid.prefix(6)) → \(String(describing: chats[peer]?.messages.first(where: { $0.id == cid })?.status))")
    }
}
