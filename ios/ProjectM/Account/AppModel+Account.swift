// Copyright © 2026 za7ef
// 2.3: private login name + public @handle that can change. Contacts are followed by immutable id.
import Foundation

extension AppModel {
    static let handleRegex = "^[a-z0-9_]{3,24}$"
    static let loginRegex = "^[a-z0-9_.]{3,32}$"

    /// The login name is private: only shown to the owner, in Settings.
    var loginName: String? { secrets.map { $0.loginName ?? $0.username } }

    /// Accounts from before 2.3 (or made with the same name for both) are nudged once to pick a separate public handle.
    var suggestSeparateHandle: Bool {
        guard let s = secrets, s.handlePromptDismissed != true else { return false }
        return (s.loginName ?? s.username) == s.username
    }

    func dismissHandlePrompt() { secrets?.handlePromptDismissed = true; persist() }

    /// nil = unknown (offline or rate-limited)
    func handleAvailable(_ handle: String) async -> Bool? {
        let h = handle.lowercased()
        guard h.range(of: Self.handleRegex, options: .regularExpression) != nil else { return false }
        let client = api ?? APIClient(base: URL(string: Self.defaultServer)!, token: nil)
        guard let d = try? await client.request("GET", "v1/handle/\(h)", auth: api != nil),
              let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else { return nil }
        return j["available"] as? Bool
    }

    /// Next allowed change, from the server (nil = allowed now).
    func nextHandleChange() async -> Date? {
        guard let api, let d = try? await api.request("GET", "v1/account"),
              let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else { return nil }
        if let uid = j["uid"] as? String, secrets?.uid != uid { secrets?.uid = uid; persist() }
        guard let ms = j["nextHandleChangeAt"] as? Double else { return nil }
        let d2 = Date(timeIntervalSince1970: ms / 1000)
        return d2 > Date() ? d2 : nil
    }

    /// Returns an Arabic error, or nil on success.
    func changeHandle(_ newHandle: String) async -> String? {
        guard var s = secrets, let api else { return String(localized: "غير متصل.") }
        let h = newHandle.lowercased()
        guard h.range(of: Self.handleRegex, options: .regularExpression) != nil else { return String(localized: "المعرّف من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _.") }
        guard h != s.username else { return nil }
        guard let vault = s.vaultKey else { return String(localized: "عيّن كلمة مرور أولًا.") }
        do {
            // the identity backup on the server is bound to the handle, so it is re-sealed for the new one
            let kb = try PM1Vault.sealIdentity(s.identity, key: vault, username: h).base64EncodedString()
            _ = try await api.request("PUT", "v1/account/handle", body: ["handle": h, "keyBlob": kb])
            let old = s.username
            if s.loginName == nil { s.loginName = old }   // the original username stays the login name
            s.username = h
            s.handlePromptDismissed = true
            secrets = s
            if let mine = profiles.removeValue(forKey: old) { profiles[h] = mine }
            profileImageCache.drop(old)
            LocalStore.saveProfiles(profiles)
            persist()
            mustRename = false   // 2.9: a developer-required change is done
            // profile and backup are sealed with the handle: upload fresh copies, then tell contacts to re-fetch
            if s.profileKey != nil, myProfile != Profile() { _ = await saveProfile(myProfile) }
            await uploadBackupNow()
            return nil
        } catch let e as APIError {
            switch e.code {
            case "too_soon": return String(localized: "يمكن تغيير المعرّف مرة كل 14 يومًا.")
            case "username_taken": return String(localized: "هذا المعرّف محجوز أو مستخدم.")
            default: return e.localizedDescription
            }
        } catch {
            return error.localizedDescription
        }
    }

    /// A contact changed their @handle: move everything stored under the old one.
    func migratePeer(from old: String, to new: String) {
        guard old != new, var s = secrets else { return }
        func move<V>(_ d: inout [String: V]) { if let v = d.removeValue(forKey: old) { d[new] = v } }
        if var c = chats.removeValue(forKey: old) {
            c.peer = new
            if let existing = chats[new] { c.messages = (existing.messages + c.messages).sorted { $0.date < $1.date } }
            chats[new] = c
        }
        move(&s.sessions)
        move(&s.trusted)
        if var k = s.peerProfileKeys { move(&k); s.peerProfileKeys = k }
        if var u = s.peerUids { move(&u); s.peerUids = u }
        s.profileKeySentTo = s.profileKeySentTo?.map { $0 == old ? new : $0 }
        secrets = s
        move(&profiles); profileImageCache.drop(old); LocalStore.saveProfiles(profiles)
        var changedCalls = false
        for i in callLog.indices where callLog[i].peer == old { callLog[i].peer = new; changedCalls = true }
        if changedCalls { LocalStore.saveCalls(callLog) }
        if activePeer == old { activePeer = new }
        persist()
        Task { await fetchProfile(new) }
    }
}
