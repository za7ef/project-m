// Copyright © 2026 za7ef
// 2.4 groups, broadcast lists and typing. See PROTOCOL.md §Groups.
import CryptoKit
import Foundation
import UIKit

extension AppModel {
    var me: String { secrets?.username ?? "" }

    // MARK: roster (server) + sealed state

    func refreshGroups() async {
        guard let api, let d = try? await api.request("GET", "v1/groups"),
              let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any],
              let rows = j["groups"] as? [[String: Any]] else { return }
        var seen = Set<String>()
        for row in rows {
            guard let gid = row["gid"] as? String else { continue }
            seen.insert(gid)
            var g = groups[gid] ?? GroupInfo(gid: gid)
            g.members = (row["members"] as? [[String: Any]] ?? []).compactMap { m in
                (m["username"] as? String).map { GroupMember(username: $0, admin: m["admin"] as? Bool ?? false) }
            }
            g.adminsOnly = row["adminsOnly"] as? Bool ?? false
            g.voiceOff = row["voiceOff"] as? Bool ?? false
            g.left = false
            // 2.10.26: a live space shows on the chats list before any push arrives
            if row["voiceLive"] as? Bool == true {
                if voiceChats[gid]?.live != true { var v = VoiceChatState(); v.live = true; v.count = row["voiceCount"] as? Int ?? 0; voiceChats[gid] = v }
            } else if voiceChats[gid]?.live == true, call?.gid != gid { voiceChats[gid] = nil }
            let updated = row["stateUpdated"] as? Int ?? 0
            let stale = updated > g.stateUpdated
            groups[gid] = g
            if chats[ChatID.group(gid)] == nil { chats[ChatID.group(gid)] = Conversation(peer: ChatID.group(gid)) }
            if stale, await fetchGroupState(gid) { groups[gid]?.stateUpdated = updated }
        }
        // groups we are no longer in stay as read-only chats
        for (gid, g) in groups where !seen.contains(gid) && !g.left { groups[gid]?.left = true; secrets?.groupKeys?.removeValue(forKey: gid) }
        persist()
    }

    /// Downloads and opens the sealed name/photo. False if we don't hold the group key yet.
    @discardableResult
    func fetchGroupState(_ gid: String) async -> Bool {
        guard let api, let key = secrets?.groupKeys?[gid]?.groupKey,
              let blob = try? await api.request("GET", "v1/groups/\(gid)/state"),
              let plain = try? GroupCrypto.openState(blob, key: key, gidHex: gid),
              let st = try? JSONDecoder().decode(GroupState.self, from: plain) else { return false }
        groups[gid]?.name = String(st.name.prefix(GroupInfo.maxName))
        groups[gid]?.photo = st.photo.flatMap { $0.count <= 1_100_000 && UIImage(data: $0) != nil ? $0 : nil }
        groups[gid]?.about = st.about.map { String($0.prefix(300)) }
        persist()
        return true
    }

    private func putGroupState(_ gid: String) async throws {
        guard let api, let g = groups[gid], let key = secrets?.groupKeys?[gid]?.groupKey else { return }
        let plain = try JSONEncoder().encode(GroupState(name: g.name, photo: g.photo, about: g.about))
        let blob = try GroupCrypto.sealState(plain, key: key, gidHex: gid)
        _ = try await api.request("PUT", "v1/groups/\(gid)/state", body: ["blob": blob.base64EncodedString()])
    }

    // MARK: admin actions

    /// Creates the group on the server, seals its name/photo, and hands every member the keys. Returns the chat id.
    func createGroup(name: String, photo: Data?, members: [String]) async -> String? {
        guard let api else { return nil }
        do {
            let resp = try await api.request("POST", "v1/groups", body: ["members": members])
            let rj = try JSONSerialization.jsonObject(with: resp) as? [String: Any]
            guard let gid = rj?["gid"] as? String else { throw APIError(code: "bad_response", status: 0) }
            var gs = GroupSecrets()
            gs.groupKey = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
            gs.mine = SenderKey.generate()
            setGroupSecrets(gid, gs)
            var g = GroupInfo(gid: gid, name: String(name.prefix(GroupInfo.maxName)), photo: photo)
            g.members = [GroupMember(username: me, admin: true)] + members.map { GroupMember(username: $0, admin: false) }
            groups[gid] = g
            let chat = ChatID.group(gid)
            chats[chat] = Conversation(peer: chat)
            appendEvent(chat, String(localized: "أنشأت المجموعة «\(String(describing: g.name))»"))
            try await putGroupState(gid)
            await distributeKeys(gid, to: members)
            persist()
            return chat
        } catch {
            lastError = (error as? APIError)?.errorDescription ?? error.localizedDescription
            return nil
        }
    }

    func updateGroup(_ gid: String, name: String, photo: Data?, about: String?) async -> Bool {
        let old = groups[gid]
        groups[gid]?.name = String(name.prefix(GroupInfo.maxName))
        groups[gid]?.photo = photo
        groups[gid]?.about = about
        do { try await putGroupState(gid); persist(); return true }
        catch { groups[gid] = old; lastError = (error as? APIError)?.errorDescription; return false }
    }

    func addMembers(_ gid: String, _ users: [String]) async {
        do {
            _ = try await api?.request("POST", "v1/groups/\(gid)/members", body: ["add": users])
            await refreshGroups()
        } catch { lastError = (error as? APIError)?.errorDescription }
    }

    func removeMember(_ gid: String, _ user: String) async {
        do {
            _ = try await api?.request("POST", "v1/groups/\(gid)/remove", body: ["username": user])
        } catch { lastError = (error as? APIError)?.errorDescription }
    }

    func setAdmin(_ gid: String, _ user: String, _ on: Bool) async {
        do { _ = try await api?.request("POST", "v1/groups/\(gid)/admin", body: ["username": user, "admin": on]) }
        catch { lastError = (error as? APIError)?.errorDescription }
    }

    func setAdminsOnly(_ gid: String, _ on: Bool) async {
        do { _ = try await api?.request("POST", "v1/groups/\(gid)/settings", body: ["adminsOnly": on]); groups[gid]?.adminsOnly = on }
        catch { lastError = (error as? APIError)?.errorDescription }
    }

    /// 2.10.25 admin: the group's voice chat on/off (the server enforces it)
    func setVoiceOff(_ gid: String, _ off: Bool) async {
        do { _ = try await api?.request("POST", "v1/groups/\(gid)/settings", body: ["voiceOff": off]); groups[gid]?.voiceOff = off }
        catch { lastError = (error as? APIError)?.errorDescription }
    }

    func leaveGroup(_ gid: String) async {
        do {
            _ = try await api?.request("POST", "v1/groups/\(gid)/leave")
            groups[gid]?.left = true
            secrets?.groupKeys?.removeValue(forKey: gid)
            appendEvent(ChatID.group(gid), String(localized: "غادرت المجموعة"))
            persist()
        } catch { lastError = (error as? APIError)?.errorDescription }
    }

    func canSend(in chat: String) -> Bool {
        guard let gid = ChatID.gid(chat) else { return true }
        guard let g = groups[gid], !g.left else { return false }
        return !g.adminsOnly || g.isAdmin(me)
    }

    // MARK: server events

    func handleGroupPush(_ obj: [String: Any]) async {
        guard let gid = obj["gid"] as? String, let event = obj["event"] as? String else { return }
        let by = obj["by"] as? String ?? ""
        let users = obj["users"] as? [String] ?? []
        let chat = ChatID.group(gid)
        let who = { (u: String) in u == self.me ? String(localized: "أنت") : self.displayName(u) }
        await refreshGroups()
        switch event {
        case "created":
            if by != me { appendEvent(chat, String(localized: "\(String(describing: who(by))) أضافك إلى المجموعة")) }
        case "added":
            appendEvent(chat, String(localized: "\(String(describing: who(by))) أضاف ") + users.map(who).joined(separator: String(localized: "، ")))
            // new members get our current sender key (and the group key) right away
            if !users.contains(me) { await distributeKeys(gid, to: users) }
        case "removed", "left":
            if users.contains(me) {
                groups[gid]?.left = true
                secrets?.groupKeys?.removeValue(forKey: gid)
                appendEvent(chat, event == "left" ? String(localized: "غادرت المجموعة") : String(localized: "\(String(describing: who(by))) أزالك من المجموعة"))
            } else {
                appendEvent(chat, event == "left" ? String(localized: "\(String(describing: who(users.first ?? ""))) غادر المجموعة") : String(localized: "\(String(describing: who(by))) أزال ") + users.map(who).joined(separator: String(localized: "، ")))
                await rotateAfterRemoval(gid, removed: users)
            }
        case "promoted": appendEvent(chat, String(localized: "\(String(describing: who(users.first ?? ""))) أصبح مشرفًا"))
        case "demoted": appendEvent(chat, String(localized: "\(String(describing: who(users.first ?? ""))) لم يعد مشرفًا"))
        case "settings" where obj["what"] as? String == "voice":
            let off = obj["voiceOff"] as? Bool ?? false
            groups[gid]?.voiceOff = off
            appendEvent(chat, off ? String(localized: "أوقف المشرف المجموعات الصوتية المباشرة") : String(localized: "فعّل المشرف المجموعات الصوتية المباشرة"))
            if off { voiceChats[gid] = VoiceChatState() }
        case "settings":
            appendEvent(chat, (obj["adminsOnly"] as? Bool ?? false) ? String(localized: "الإرسال للمشرفين فقط") : String(localized: "يمكن لجميع الأعضاء الإرسال"))
        case "state":
            await fetchGroupState(gid)
        default: break
        }
        persist()
    }

    /// Someone left or was removed: everyone makes a fresh sender key, and the first admin a fresh group key,
    /// so the removed member cannot read anything new.
    private func rotateAfterRemoval(_ gid: String, removed: [String]) async {
        guard var gs = secrets?.groupKeys?[gid], let g = groups[gid] else { return }
        for u in removed { gs.peers.removeValue(forKey: u) }
        gs.mine = SenderKey.generate()
        gs.sentTo = []
        let firstAdmin = g.members.first(where: { $0.admin })?.username
        if firstAdmin == me { gs.groupKey = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) } }
        setGroupSecrets(gid, gs)
        if firstAdmin == me { try? await putGroupState(gid) }
        await distributeKeys(gid, to: g.members.map(\.username).filter { $0 != me })
    }

    func appendEvent(_ chat: String, _ text: String) {
        var m = ChatMessage(id: UUID().uuidString, text: text, outgoing: false, date: Date(), status: .read)
        m.system = true
        chats[chat, default: Conversation(peer: chat)].messages.append(m)
    }

    // MARK: keys

    func setGroupSecrets(_ gid: String, _ gs: GroupSecrets) {
        var all = secrets?.groupKeys ?? [:]
        all[gid] = gs
        secrets?.groupKeys = all
    }

    /// Sends our sender key (and the group key, if we hold it) to members over 1:1 PM1.
    func distributeKeys(_ gid: String, to users: [String]) async {
        guard var gs = secrets?.groupKeys?[gid] else { return }
        if gs.mine == nil { gs.mine = SenderKey.generate(); gs.sentTo = []; setGroupSecrets(gid, gs) }
        guard let mine = gs.mine else { return }
        var p: [String: Any] = ["kind": "gkeys", "gid": gid, "sender": mine.distribution, "v": 1]
        if let k = gs.groupKey { p["groupKey"] = k.base64EncodedString() }
        for u in users where u != me {
            if (try? await encryptAndSend(peer: u, payload: p)) != nil {
                if var cur = secrets?.groupKeys?[gid], !cur.sentTo.contains(u) { cur.sentTo.append(u); setGroupSecrets(gid, cur) }
            }
        }
        persist()
    }

    func handleGroupKeys(_ p: [String: Any], from peer: String) {
        guard let gid = p["gid"] as? String, gid.count == 32 else { return }
        if let g = groups[gid], !g.isMember(peer) { return }
        var gs = secrets?.groupKeys?[gid] ?? GroupSecrets()
        if let d = p["sender"] as? [String: Any], let k = SenderKey(distribution: d) {
            if gs.peers[peer]?.keyId != k.keyId { gs.peers[peer] = k }
        }
        // the group key is accepted from an admin, or from any member if we don't have one yet
        if let kb = (p["groupKey"] as? String).flatMap({ Data(base64Encoded: $0) }), kb.count == 32,
           gs.groupKey == nil || (groups[gid]?.isAdmin(peer) ?? false) {
            let changed = gs.groupKey != kb
            gs.groupKey = kb
            if changed { Task { await self.fetchGroupState(gid) } }
        }
        setGroupSecrets(gid, gs)
        retryPending(gid, from: peer)
        if groups[gid] == nil { Task { await refreshGroups() } }
    }

    // MARK: messages

    func groupSend(gid: String, payload: [String: Any], cid: String?) async throws {
        guard let g = groups[gid], !g.left else { throw APIError(code: "not_member", status: 0) }
        var gs = secrets?.groupKeys?[gid] ?? GroupSecrets()
        if gs.mine == nil { gs.mine = SenderKey.generate(); gs.sentTo = []; setGroupSecrets(gid, gs) }
        // members who don't hold our current key get it first
        let missing = g.members.map(\.username).filter { $0 != me && !gs.sentTo.contains($0) }
        if !missing.isEmpty { await distributeKeys(gid, to: missing) }
        gs = secrets?.groupKeys?[gid] ?? gs
        guard var mine = gs.mine, let gidData = Data(hex: gid) else { throw PM1Error.badKey }
        let wire = try GroupCrypto.seal(try JSONSerialization.data(withJSONObject: payload), gid: gidData, key: &mine)
        gs.mine = mine
        setGroupSecrets(gid, gs)
        persistNow()
        let ref = cid.map { "m|\(ChatID.group(gid))|\($0)" } ?? UUID().uuidString
        try await sendFrame(["t": "gsend", "ref": ref, "gid": gid, "body": wire.base64EncodedString()])
    }

    func handleGroupWire(_ wire: Data, from sender: String, date: Date) {
        guard let h = GroupCrypto.parse(wire) else { return }
        let gid = h.gid.hex
        guard var gs = secrets?.groupKeys?[gid], var key = gs.peers[sender], key.keyId == h.keyId else {
            // the sender's key hasn't arrived yet: keep it until it does
            var gs = secrets?.groupKeys?[gid] ?? GroupSecrets()
            gs.pending.append(PendingGroupWire(sender: sender, wire: wire, date: date))
            if gs.pending.count > 200 { gs.pending.removeFirst(gs.pending.count - 200) }
            setGroupSecrets(gid, gs)
            return
        }
        do {
            let plain = try GroupCrypto.open(wire, key: &key)
            gs.peers[sender] = key
            setGroupSecrets(gid, gs)
            apply(payload: plain, from: sender, date: date, gid: gid)
        } catch {
            appendEvent(ChatID.group(gid), String(localized: "⚠︎ تعذّر فك تشفير رسالة من \(String(describing: displayName(sender)))."))
        }
    }

    private func retryPending(_ gid: String, from sender: String) {
        guard var gs = secrets?.groupKeys?[gid] else { return }
        let mine = gs.pending.filter { $0.sender == sender }
        guard !mine.isEmpty else { return }
        gs.pending.removeAll { $0.sender == sender }
        setGroupSecrets(gid, gs)
        for p in mine { handleGroupWire(p.wire, from: p.sender, date: p.date) }
    }

    // MARK: broadcast lists

    func createList(name: String, members: [String]) -> String {
        let id = UUID().uuidString.lowercased()
        lists[id] = BroadcastList(id: id, name: String(name.prefix(GroupInfo.maxName)), members: Array(members.prefix(BroadcastList.maxMembers)))
        let chat = ChatID.list(id)
        chats[chat] = Conversation(peer: chat)
        persist()
        return chat
    }

    func updateList(_ id: String, name: String, members: [String]) {
        lists[id]?.name = String(name.prefix(GroupInfo.maxName))
        lists[id]?.members = Array(members.prefix(BroadcastList.maxMembers))
        persist()
    }

    func deleteList(_ id: String) {
        lists.removeValue(forKey: id)
        deleteChat(ChatID.list(id))
    }

    // MARK: names and avatars for any chat

    func chatTitle(_ chat: String) -> String {
        if let gid = ChatID.gid(chat) { return groups[gid]?.name ?? String(localized: "مجموعة") }
        if let lid = ChatID.listId(chat) { return lists[lid]?.name ?? String(localized: "رسالة جماعية") }
        return displayName(chat)
    }

    func chatSubtitle(_ chat: String) -> String {
        if let gid = ChatID.gid(chat), let g = groups[gid] {
            if g.left { return String(localized: "لم تعد عضوًا") }
            let t = typingNames(chat)
            if !t.isEmpty { return t }
            return String(localized: "\(Int(g.members.count)) أعضاء")
        }
        if let lid = ChatID.listId(chat) { return String(localized: "\(Int(lists[lid]?.members.count ?? 0)) مستلمين") }
        // 2.8: presence instead of the @handle (the handle stays on the contact info page)
        return isTyping(chat) ? String(localized: "يكتب…") : presenceText(chat)
    }

    func groupPhoto(_ gid: String) -> UIImage? { groups[gid]?.photo.flatMap { UIImage(data: $0) } }

    // MARK: typing (end-to-end encrypted, never stored)

    /// Called as the user types. At most one signal every 3 s per chat.
    func userTyping(in chat: String) {
        guard settings.typingIndicator, connected, ChatID.listId(chat) == nil else { return }
        if let t = lastTypingSent[chat], t.timeIntervalSinceNow > -3 { return }
        lastTypingSent[chat] = Date()
        Task {
            guard let body = typingSeal(chat: chat) else { return }
            if let gid = ChatID.gid(chat) {
                try? await sendFrame(["t": "grelay", "gid": gid, "kind": "typing", "body": body.base64EncodedString()])
            } else {
                try? await sendFrame(["t": "relay", "to": chat, "kind": "typing", "body": body.base64EncodedString()])
            }
        }
    }

    func handleRelay(_ obj: [String: Any]) {
        guard obj["kind"] as? String == "typing", settings.typingIndicator, let sender = obj["sender"] as? String,
              let body = (obj["body"] as? String).flatMap({ Data(base64Encoded: $0) }) else { return }
        let chat = (obj["gid"] as? String).map(ChatID.group) ?? sender
        guard typingOpen(body, chat: chat, sender: sender) else { return }
        typing[chat, default: [:]][sender] = Date().addingTimeInterval(5)
        Task {
            try? await Task.sleep(for: .seconds(5.2))
            if let until = typing[chat]?[sender], until <= Date() { typing[chat]?.removeValue(forKey: sender) }
        }
    }

    func typingNames(_ chat: String) -> String {
        let now = Date()
        let who = (typing[chat] ?? [:]).filter { $0.value > now }.map(\.key).sorted()
        if who.isEmpty { return "" }
        if ChatID.gid(chat) == nil { return String(localized: "يكتب…") }
        return who.prefix(2).map(displayName).joined(separator: String(localized: "، ")) + (who.count > 2 ? String(localized: " وآخرون") : "") + String(localized: " يكتب…")
    }

    func isTyping(_ chat: String) -> Bool { !typingNames(chat).isEmpty }

    /// 1:1: key from X25519 of the two identity keys (no ratchet step, so lost signals cost nothing).
    /// Groups: the group key. The sender's handle is bound in, so nobody can fake another member's typing.
    private func typingKey(chat: String) -> SymmetricKey? {
        if let gid = ChatID.gid(chat) { return secrets?.groupKeys?[gid]?.groupKey.map { SymmetricKey(data: $0) } }
        guard let s = secrets, let their = s.trusted[chat], their.count >= 32,
              let priv = try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: s.identity.dhPriv),
              let pub = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: their.prefix(32)),
              let shared = try? priv.sharedSecretFromKeyAgreement(with: pub) else { return nil }
        return shared.hkdfDerivedSymmetricKey(using: SHA256.self, salt: Data(), sharedInfo: Data("ProjectM_Typing_v1".utf8), outputByteCount: 32)
    }

    private func typingSeal(chat: String) -> Data? {
        guard let k = typingKey(chat: chat) else { return nil }
        let aad = Data("typing|\(me)|\(Int(Date().timeIntervalSince1970) / 30)".utf8)
        guard let box = try? AES.GCM.seal(Data("1".utf8), using: k, authenticating: aad) else { return nil }
        return box.combined
    }

    private func typingOpen(_ body: Data, chat: String, sender: String) -> Bool {
        guard let k = typingKey(chat: chat), let box = try? AES.GCM.SealedBox(combined: body) else { return false }
        let slot = Int(Date().timeIntervalSince1970) / 30
        // accept the current or previous 30 s slot (replays older than a minute are ignored)
        return [slot, slot - 1].contains { (try? AES.GCM.open(box, using: k, authenticating: Data("typing|\(sender)|\($0)".utf8))) != nil }
    }
}
