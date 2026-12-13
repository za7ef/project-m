// Copyright © 2026 za7ef
import Foundation
import Observation
import UIKit

@Observable
@MainActor
final class AppModel {
    var secrets: Secrets?
    var chats: [String: Conversation] = LocalStore.loadChats()
    var connected = false
    var lastError: String?
    var update: UpdateInfo?

    private var api: APIClient?
    private var socket: URLSessionWebSocketTask?
    private var reconnectDelay: Double = 1
    private var stopped = false

    static let preKeyBatch: UInt32 = 100
    static let preKeyLowWater = 20
    static let defaultServer = "https://"

    var isRegistered: Bool { secrets != nil }
    var sortedChats: [Conversation] { chats.values.sorted { $0.lastDate > $1.lastDate } }

    init() {
        secrets = LocalStore.loadSecrets()
        if let s = secrets, let url = URL(string: s.serverURL) { api = APIClient(base: url, token: s.token) }
    }

    // MARK: persistence

    private func persist() {
        if let secrets { LocalStore.saveSecrets(secrets) }
        LocalStore.saveChats(chats)
    }

    // MARK: registration

    private static func randomToken() -> String {
        var b = [UInt8](repeating: 0, count: 32)
        _ = SecRandomCopyBytes(kSecRandomDefault, b.count, &b)
        return Data(b).base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    private func makePreKeys(_ s: inout Secrets, count: UInt32) throws -> [[String: Any]] {
        var out: [[String: Any]] = []
        for _ in 0..<count {
            let id = s.nextPreKeyId
            s.nextPreKeyId += 1
            let priv = PM1.newPrivateKey()
            s.oneTimePreKeys[id] = priv
            out.append(["id": id, "pub": try PM1.publicKey(priv).base64EncodedString()])
        }
        return out
    }

    private func spkJSON(_ s: Secrets) throws -> [String: Any] {
        let priv = s.signedPreKeys[s.currentSPK]!
        let pub = try PM1.publicKey(priv)
        return ["id": s.currentSPK, "pub": pub.base64EncodedString(), "sig": try s.identity.signPreKey(pub).base64EncodedString()]
    }

    func register(server: String, username: String) async {
        lastError = nil
        let trimmed = server.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: trimmed), url.scheme == "https" || url.scheme == "http", url.host != nil else {
            lastError = "عنوان الخادم غير صالح."; return
        }
        let client = APIClient(base: url, token: nil)
        guard await client.health() else { lastError = "تعذّر الوصول إلى الخادم. تحقّق من العنوان."; return }
        do {
            let identity = PM1Identity.generate()
            var s = Secrets(serverURL: trimmed, username: username.lowercased(), token: Self.randomToken(), identity: identity)
            s.signedPreKeys[1] = PM1.newPrivateKey()
            let pks = try makePreKeys(&s, count: Self.preKeyBatch)
            _ = try await client.request("POST", "v1/register", body: [
                "username": s.username, "token": s.token, "registrationId": 0,
                "identityKey": try identity.blob().base64EncodedString(),
                "signedPreKey": try spkJSON(s), "preKeys": pks,
            ], auth: false)
            client.token = s.token
            secrets = s
            api = client
            persist()
            connect()
        } catch {
            lastError = error.localizedDescription
        }
    }

    // MARK: connection

    func connect() {
        guard let api, socket == nil else { return }
        stopped = false
        let ws = api.webSocket()
        socket = ws
        ws.resume()
        receive(ws)
        Task { await maintainKeys() }
    }

    func disconnect() {
        stopped = true
        socket?.cancel(with: .goingAway, reason: nil)
        socket = nil
        connected = false
    }

    private func receive(_ ws: URLSessionWebSocketTask) {
        ws.receive { [weak self] result in
            Task { @MainActor in
                guard let self, ws === self.socket else { return }
                switch result {
                case .success(.string(let text)):
                    self.connected = true
                    self.reconnectDelay = 1
                    await self.handleFrame(text)
                    self.receive(ws)
                case .success:
                    self.receive(ws)
                case .failure:
                    self.socket = nil
                    self.connected = false
                    guard !self.stopped else { return }
                    let delay = self.reconnectDelay
                    self.reconnectDelay = min(self.reconnectDelay * 2, 30)
                    try? await Task.sleep(for: .seconds(delay))
                    if !self.stopped { self.connect() }
                }
            }
        }
    }

    private func sendFrame(_ obj: [String: Any]) async throws {
        guard let socket else { throw APIError(code: "disconnected", status: 0) }
        let d = try JSONSerialization.data(withJSONObject: obj)
        try await socket.send(.string(String(decoding: d, as: UTF8.self)))
    }

    private func maintainKeys() async {
        guard let api, var s = secrets else { return }
        do {
            if try await api.preKeyCount() < Self.preKeyLowWater {
                let pks = try makePreKeys(&s, count: Self.preKeyBatch)
                _ = try await api.request("PUT", "v1/keys", body: ["preKeys": pks])
            }
            // rotate the signed prekey weekly; keep the previous one for late PreKey messages
            if s.spkCreated.timeIntervalSinceNow < -7 * 24 * 3600 {
                let newId = s.currentSPK &+ 1
                s.signedPreKeys[newId] = PM1.newPrivateKey()
                s.currentSPK = newId
                s.spkCreated = Date()
                s.signedPreKeys = s.signedPreKeys.filter { $0.key >= newId &- 1 }
                _ = try await api.request("PUT", "v1/keys", body: ["signedPreKey": try spkJSON(s)])
            }
            secrets = s
            persist()
        } catch {}
    }

    // MARK: incoming

    private func handleFrame(_ text: String) async {
        guard let obj = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
              let t = obj["t"] as? String else { return }
        if t == "msg" { handleMessage(obj) }
    }

    private func handleMessage(_ m: [String: Any]) {
        guard var s = secrets, let id = m["id"] as? String, let sender = m["sender"] as? String,
              let type = m["type"] as? Int, let b64 = m["body"] as? String, let body = Data(base64Encoded: b64) else { return }
        let ts = Date(timeIntervalSince1970: Double(m["ts"] as? Int ?? 0) / 1000)
        do {
            var wire = body
            var session = s.sessions[sender]
            if type == 3 {
                let (info, rest) = try PM1Session.parsePreKey(body)
                wire = rest
                if session?.initEK != info.ek {
                    // new session from the peer (first contact or a reinstall)
                    if let known = s.trusted[sender], known != info.identity {
                        chats[sender, default: Conversation(peer: sender)].keyChanged = true
                    }
                    guard let spk = s.signedPreKeys[info.spkId] else { throw PM1Error.badKey }
                    let opk = info.opkId.flatMap { s.oneTimePreKeys[$0] }
                    if info.opkId != nil && opk == nil { throw PM1Error.badKey }
                    session = try PM1Session.respond(identity: s.identity, spkPriv: spk, opkPriv: opk, info: info)
                    if let o = info.opkId { s.oneTimePreKeys.removeValue(forKey: o) }
                    if s.trusted[sender] == nil { s.trusted[sender] = info.identity }
                }
            }
            guard var sess = session else { throw PM1Error.badMessage }
            let plain = try sess.decrypt(wire)
            s.sessions[sender] = sess
            secrets = s
            apply(payload: plain, from: sender, date: ts)
        } catch {
            appendSystem(to: sender, "تعذّر فك تشفير رسالة.", date: ts)
        }
        persist()
        Task { try? await sendFrame(["t": "ack", "ids": [id]]) }
    }

    private func apply(payload: Data, from peer: String, date: Date) {
        guard let p = try? JSONSerialization.jsonObject(with: payload) as? [String: Any], let kind = p["kind"] as? String else { return }
        var c = chats[peer] ?? Conversation(peer: peer)
        switch kind {
        case "text":
            let cid = p["cid"] as? String ?? UUID().uuidString
            guard !c.messages.contains(where: { $0.id == cid }) else { return }
            c.messages.append(ChatMessage(id: cid, text: String((p["text"] as? String ?? "").prefix(10000)), outgoing: false, date: date, status: .received))
            if activePeer != peer { c.unread += 1 } else { Task { await sendRead(peer: peer, ids: [cid]) } }
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        case "reaction":
            if let target = p["target"] as? String, let i = c.messages.firstIndex(where: { $0.id == target }) {
                let e = p["emoji"] as? String
                c.messages[i].reaction = (e?.isEmpty ?? true) ? nil : String(e!.prefix(4))
            }
        case "read":
            for target in p["ids"] as? [String] ?? [] {
                if let i = c.messages.firstIndex(where: { $0.id == target && $0.outgoing }) { c.messages[i].status = .read }
            }
        default: break
        }
        chats[peer] = c
    }

    private func appendSystem(to peer: String, _ text: String, date: Date) {
        chats[peer, default: Conversation(peer: peer)].messages.append(
            ChatMessage(id: UUID().uuidString, text: "⚠︎ " + text, outgoing: false, date: date, status: .received))
    }

    // MARK: outgoing

    var activePeer: String?

    private func encryptAndSend(peer: String, payload: [String: Any]) async throws {
        guard var s = secrets, let api else { return }
        var sess: PM1Session
        if let existing = s.sessions[peer] {
            sess = existing
        } else {
            let b = try await api.bundle(for: peer)
            s = secrets ?? s // state may have changed while waiting
            guard let ib = Data(base64Encoded: b.identityKey), let spk = Data(base64Encoded: b.signedPreKey.pub),
                  let sig = Data(base64Encoded: b.signedPreKey.sig) else { throw PM1Error.badKey }
            if let known = s.trusted[peer], known != ib { chats[peer]?.keyChanged = true; throw PM1Error.badKey }
            sess = try PM1Session.initiate(identity: s.identity, bundleIdentity: ib, spkId: b.signedPreKey.id, spkPub: spk, spkSig: sig,
                                           opkId: b.preKey?.id, opkPub: b.preKey.flatMap { Data(base64Encoded: $0.pub) })
            s.trusted[peer] = ib
        }
        let (type, wire) = try sess.encrypt(try JSONSerialization.data(withJSONObject: payload))
        s.sessions[peer] = sess
        secrets = s
        persist()
        try await sendFrame(["t": "send", "ref": UUID().uuidString, "to": peer, "type": type, "body": wire.base64EncodedString()])
    }

    func userExists(_ peer: String) async -> Bool {
        guard let api else { return false }
        if secrets?.sessions[peer] != nil { return true }
        do { _ = try await api.request("GET", "v1/users/\(peer)"); return true } catch { return false }
    }

    func send(_ text: String, to peer: String) async {
        let cid = UUID().uuidString
        let msg = ChatMessage(id: cid, text: text, outgoing: true, date: Date(), status: .sending)
        chats[peer, default: Conversation(peer: peer)].messages.append(msg)
        persist()
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        await deliver(cid: cid, to: peer)
    }

    func retry(cid: String, to peer: String) async { await deliver(cid: cid, to: peer) }

    private func deliver(cid: String, to peer: String) async {
        guard let text = chats[peer]?.messages.first(where: { $0.id == cid })?.text else { return }
        var status = ChatStatus.sent
        do { try await encryptAndSend(peer: peer, payload: ["kind": "text", "text": text, "cid": cid, "v": 1]) } catch { status = .failed }
        if let i = chats[peer]?.messages.firstIndex(where: { $0.id == cid }) { chats[peer]?.messages[i].status = status }
        persist()
    }

    func react(_ emoji: String?, to cid: String, peer: String) async {
        if let i = chats[peer]?.messages.firstIndex(where: { $0.id == cid }) { chats[peer]?.messages[i].reaction = emoji }
        UISelectionFeedbackGenerator().selectionChanged()
        persist()
        try? await encryptAndSend(peer: peer, payload: ["kind": "reaction", "target": cid, "emoji": emoji ?? ""])
    }

    func open(peer: String) {
        activePeer = peer
        let unreadIds = chats[peer]?.messages.filter { !$0.outgoing && $0.status == .received }.map(\.id) ?? []
        chats[peer]?.unread = 0
        if !unreadIds.isEmpty {
            for id in unreadIds { if let i = chats[peer]?.messages.firstIndex(where: { $0.id == id }) { chats[peer]?.messages[i].status = .read } }
            Task { await sendRead(peer: peer, ids: unreadIds) }
        }
        persist()
    }

    private func sendRead(peer: String, ids: [String]) async {
        try? await encryptAndSend(peer: peer, payload: ["kind": "read", "ids": ids])
    }

    func deleteChat(_ peer: String) { chats.removeValue(forKey: peer); persist() }

    // MARK: safety

    func safetyNumber(for peer: String) -> String? {
        guard let s = secrets, let their = s.trusted[peer], let mine = try? s.identity.blob() else { return nil }
        return PM1Safety.number(myBlob: mine, myUser: s.username, theirBlob: their, theirUser: peer)
    }

    /// Accept a peer's new key after a confirmed reinstall.
    func acceptNewKey(for peer: String) {
        secrets?.trusted.removeValue(forKey: peer)
        secrets?.sessions.removeValue(forKey: peer)
        chats[peer]?.keyChanged = false
        persist()
    }

    func deleteAccount() async {
        _ = try? await api?.request("DELETE", "v1/account")
        disconnect()
        LocalStore.wipe()
        secrets = nil
        chats = [:]
        api = nil
    }

    // MARK: updates

    func checkForUpdate() async { update = await UpdateChecker.check() }
}
