// Copyright © 2026 za7ef
import CryptoKit
import Foundation
import UIKit

extension AppModel {
    var myProfile: Profile { profiles[secrets?.username ?? ""] ?? Profile() }

    /// Nickname if the contact shared one, else the username.
    func displayName(_ peer: String) -> String {
        (isContact(peer) || peer == secrets?.username) ? (profiles[peer]?.trimmedName ?? peer) : peer
    }

    func status(_ peer: String) -> String? { isContact(peer) || peer == secrets?.username ? profiles[peer]?.trimmedStatus : nil }

    func photo(_ peer: String) -> UIImage? {
        guard isContact(peer) || peer == secrets?.username, let d = profiles[peer]?.photo else { return nil }
        return profileImageCache.image(peer, d)
    }

    // MARK: own profile

    /// Saves, encrypts, uploads and tells every contact. Returns an Arabic error or nil.
    func saveProfile(_ p: Profile) async -> String? {
        guard var s = secrets, let api else { return String(localized: "غير متصل.") }
        var clean = p
        clean.name = p.trimmedName; clean.status = p.trimmedStatus
        if NameFilter.textBad(clean.name ?? "") || NameFilter.textBad(clean.status ?? "") { return String(localized: "الاسم أو الحالة تحتوي على كلمة غير مسموحة.") }   // 2.11
        if s.profileKey == nil { s.profileKey = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }; s.profileKeySentTo = []; secrets = s; persist() }
        do {
            let blob = try ProfileCrypto.seal(clean, key: s.profileKey!, username: s.username)
            _ = try await api.putRaw("v1/profile", blob)
        } catch {
            return (error as? APIError)?.errorDescription ?? String(localized: "تعذّر حفظ الملف الشخصي.")
        }
        profiles[s.username] = clean
        profileImageCache.drop(s.username)
        LocalStore.saveProfiles(profiles)
        scheduleBackup()
        for c in contacts.contacts { await sendProfileKey(to: c) }
        return nil
    }

    func sendProfileKey(to peer: String) async {
        guard let k = secrets?.profileKey else { return }
        do {
            try await encryptAndSend(peer: peer, payload: ["kind": "profileKey", "key": k.base64EncodedString(), "v": 1])
            var sent = Set(secrets?.profileKeySentTo ?? []); sent.insert(peer)
            secrets?.profileKeySentTo = Array(sent); persist()
        } catch {}
    }

    /// After removing or blocking someone: new key, re-upload, share with the remaining contacts only.
    func rotateProfileKey(dropping user: String) async {
        guard var s = secrets, let api else { return }
        s.profileKey = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
        s.peerProfileKeys?.removeValue(forKey: user)
        s.profileKeySentTo = []
        secrets = s; persist()
        profiles.removeValue(forKey: user); profileImageCache.drop(user); LocalStore.saveProfiles(profiles)
        if let blob = try? ProfileCrypto.seal(myProfile, key: s.profileKey!, username: s.username) {
            _ = try? await api.putRaw("v1/profile", blob)
        }
        for c in contacts.contacts where c != user { await sendProfileKey(to: c) }
    }

    // MARK: contacts' profiles

    func handleProfileKey(_ p: [String: Any], from peer: String) {
        // stored even if the contacts list hasn't loaded yet; display is gated on isContact
        guard !contacts.blocked.contains(peer), let kb = p["key"] as? String, let k = Data(base64Encoded: kb), k.count == 32 else { return }
        if secrets?.peerProfileKeys == nil { secrets?.peerProfileKeys = [:] }
        secrets?.peerProfileKeys?[peer] = k
        persist()
        Task { await fetchProfile(peer) }
    }

    func fetchProfile(_ peer: String) async {
        guard let api, let key = secrets?.peerProfileKeys?[peer] else { return }
        do {
            let blob = try await api.getRaw("v1/profile/\(peer)")
            let p = try ProfileCrypto.open(blob, key: key, username: peer)
            if profiles[peer] != p { profiles[peer] = p; profileImageCache.drop(peer); LocalStore.saveProfiles(profiles) }
        } catch let e as APIError where e.status == 404 {
            if profiles[peer] != nil { profiles.removeValue(forKey: peer); profileImageCache.drop(peer); LocalStore.saveProfiles(profiles) }
        } catch {}
    }

    /// Called after each contacts refresh.
    func contactsChanged(added: Set<String>, removed: Set<String>, initial: Bool) async {
        for u in removed {
            secrets?.peerProfileKeys?.removeValue(forKey: u)
            secrets?.profileKeySentTo?.removeAll { $0 == u }
            profiles.removeValue(forKey: u); profileImageCache.drop(u)
        }
        if !removed.isEmpty { persist(); LocalStore.saveProfiles(profiles) }
        // every contact that doesn't hold the current key yet gets it (covers requests accepted while offline)
        if secrets?.profileKey != nil {
            let sent = Set(secrets?.profileKeySentTo ?? [])
            for u in contacts.contacts where !sent.contains(u) { await sendProfileKey(to: u) }
        }
        if initial { for u in contacts.contacts where secrets?.peerProfileKeys?[u] != nil { await fetchProfile(u) } }
    }
}

/// Decoded profile photos, so lists don't decode JPEGs on every redraw.
final class ProfileImageCache {
    private var images: [String: (Int, UIImage)] = [:]
    func image(_ user: String, _ data: Data) -> UIImage? {
        if case let (h, img)? = images[user], h == data.hashValue { return img }
        guard let img = UIImage(data: data) else { return nil }
        images[user] = (data.hashValue, img)
        return img
    }
    func drop(_ user: String) { images.removeValue(forKey: user) }
}
