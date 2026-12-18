// Copyright © 2026 za7ef
import CryptoKit
import Foundation
import Network
import Observation
import UIKit

/// Thrown when both sides opened a session at the same time and ours wins.
private struct SessionRace: Error {}

@Observable
@MainActor
final class AppModel {
    var secrets: Secrets?
    var chats: [String: Conversation] = LocalStore.loadChats()
    var connected = false
    var lastError: String?
    /// 2.8.4: set when another device logged into this account; the app stops reconnecting.
    var signedInElsewhere = false
    /// 2.10.21: true when the token was revoked (401) rather than replaced by a newer login (4002)
    var sessionRevoked = false
    var update: UpdateInfo?
    var contacts = LocalStore.loadContacts() ?? ContactsState()
    /// true once a contacts list exists (cached or fetched); before that the composer is never hidden
    var contactsKnown = LocalStore.loadContacts() != nil
    @ObservationIgnored private var pathMonitor: NWPathMonitor?
    var backupStatus: String?
    // 2.9: official notices, sent reports, and account state set by the developer
    var notices: [OfficialNotice] = LocalStore.loadJSON([OfficialNotice].self, LocalStore.noticesURL) ?? []
    var sentReports: [SentReport] = LocalStore.loadJSON([SentReport].self, LocalStore.reportsURL) ?? []
    var noticesSeen = UserDefaults.standard.integer(forKey: "pm.noticesSeen")
    var mustRename = false
    var restrictionsNote: String?
    var restrictionsAlert = false
    var inviteNeeded = false
    var accountBlocked: String?

    var api: APIClient?
    private var socket: URLSessionWebSocketTask?
    private var reconnectDelay: Double = 1
    private var stopped = false
    private var backupTask: Task<Void, Never>?
    private var lastResync: [String: Date] = [:]
    // 2.10.20 automatic repair: server ids we could not decrypt, per peer -> requests sent so far
    private var pendingRetry: [String: [String: Int]] = [:]
    private var decryptFailures: [String: Int] = [:]
    private var lastRetryAsk: [String: Date] = [:]
    private var retryTask: [String: Task<Void, Never>] = [:]

    // calls (Phase 2)
    var call: ActiveCall?
    var callLog: [CallRecord] = LocalStore.loadCalls()
    let callKit = CallKitBridge()
    var callAudio: CallAudio?
    var callRelay: MediaRelay?
    var callTimer: Task<Void, Never>?
    var callAudioActive = false
    let callSink = CallSink()
    var screenSender: ScreenSender?        // 2.6
    var screenReceiver: ScreenReceiver?
    var tileReceivers: [Int: ScreenReceiver] = [:]     // 2.10.25 video of the others in a bigger call
    var voiceChats: [String: VoiceChatState] = [:]     // 2.10.25 gid → its voice chat
    var voiceKeys: [String: Data] = [:]
    var reopenCallOnReturn = false                      // 2.10.34 a minimized call was running when the app went to the background
    var visibleChat: String?                            // 2.10.31 the chat on screen (its live bar docks there)
    var screenViewerHidden = false
    var openGame: GameRef?                 // 2.7: the game shown full screen
    var downloading: Set<String> = []
    /// 2.8.6: live transfer progress per message id (0…1), and the running upload/download to cancel
    var transfer: [String: Double] = [:]
    // 2.10.17 on-device translation / transcription (never leaves the phone)
    var translatePending: [TranslateJob] = []
    var translateSkip: Set<String> = []        // ids already checked (same language, emoji, failed) this session
    var translating: Set<String> = []
    var transcribing: Set<String> = []
    var toast: String?
    var qrAdd: ContactQR.Parsed?                // 2.10.20 opened from a projectm://add link                          // 2.10.19 short notice in the chat
    var transferCancel: [String: () -> Void] = [:]
    var profiles: [String: Profile] = LocalStore.loadProfiles()
    var contactsLoaded = false
    // 2.4
    var groups: [String: GroupInfo] = LocalStore.loadJSON([String: GroupInfo].self, LocalStore.groupsURL) ?? [:]
    var lists: [String: BroadcastList] = LocalStore.loadJSON([String: BroadcastList].self, LocalStore.listsURL) ?? [:]
    var settings: AppSettings = LocalStore.loadJSON(AppSettings.self, LocalStore.settingsURL) ?? AppSettings() {
        didSet { Theme.current = settings; LocalStore.saveJSON(settings, LocalStore.settingsURL); scheduleBackup() }
    }
    var typing: [String: [String: Date]] = [:]     // chat -> who is typing -> until
    var presence: [String: PresenceInfo] = [:]     // 2.8: contact -> online / last seen (memory only)
    var stickerLib: StickerLibrary = LocalStore.loadJSON(StickerLibrary.self, LocalStore.stickersURL) ?? StickerLibrary()
    var lockedUnlocked = false                     // 2.8: «الدردشات المقفلة» opened with Face ID this session
    // 2.5
    var statuses: [StatusItem] = LocalStore.loadJSON([StatusItem].self, LocalStore.statusesURL) ?? []
    var onCellular = false
    var locked = false
    @ObservationIgnored var lastTypingSent: [String: Date] = [:]
    @ObservationIgnored let profileImageCache = ProfileImageCache()
    var unseenMissedCalls: Int { callLog.prefix(while: { $0.seen != true }).filter { $0.outcome == .missed }.count }
    func markCallsSeen() {
        guard callLog.contains(where: { $0.seen != true }) else { return }
        for i in callLog.indices { callLog[i].seen = true }
        LocalStore.saveCalls(callLog)
    }

    static let preKeyBatch: UInt32 = 100
    static let preKeyLowWater = 20
    static let defaultServer = "https://193-122-65-216.sslip.io"

    var isRegistered: Bool { secrets != nil }
    var sortedChats: [Conversation] { chats.values.sorted { $0.lastDate > $1.lastDate } }

    init() {
        secrets = LocalStore.loadSecrets()
        callKit.model = self
        Theme.current = settings
        locked = settings.appLock
        if let s = secrets, let url = URL(string: s.serverURL) { api = APIClient(base: url, token: s.token) }
        startPathMonitor()
        // 2.8: disappearing messages are deleted on time, also while the app sits open
        Task { @MainActor [weak self] in
            while true {
                self?.purgeExpired()
                try? await Task.sleep(for: .seconds(30))
                if self == nil { return }
            }
        }
    }

    /// Reconnect as soon as the network comes back (Wi-Fi/cellular switch, airplane mode off).
    private func startPathMonitor() {
        let m = NWPathMonitor()
        m.pathUpdateHandler = { [weak self] path in
            let cellular = path.usesInterfaceType(.cellular) && !path.usesInterfaceType(.wifi)
            Task { @MainActor in self?.onCellular = cellular }
            guard path.status == .satisfied else { return }
            Task { @MainActor in
                guard let self, self.isRegistered, !self.stopped, self.socket == nil else { return }
                self.reconnectDelay = 1
                self.connect()
            }
        }
        m.start(queue: DispatchQueue(label: "pm.path"))
        pathMonitor = m
    }

    /// Sends everything that waited for the connection, oldest first.
    func flushQueued() async {
        let pending = chats.values.flatMap { c in c.messages.filter { $0.outgoing && ($0.status == .queued || $0.status == .sending) }.map { (c.peer, $0) } }
            .sorted { $0.1.date < $1.1.date }
        for (peer, m) in pending where connected {
            await retry(cid: m.id, to: peer)
        }
    }

    // MARK: persistence

    /// 2.10.23: saves are batched (one write ~0.4 s after the last change). persistNow() runs before anything
    /// leaves the phone (send, ack, key upload, blob done) and when the app goes to the background.
    @ObservationIgnored private var persistTask: Task<Void, Never>?
    func persist() {
        guard persistTask == nil else { return }
        persistTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .milliseconds(400))
            guard let self, !Task.isCancelled else { return }
            self.persistNow()
        }
    }

    func persistNow() {
        persistTask?.cancel(); persistTask = nil
        // 2.10.20: chats first, then the ratchet state: a crash in between replays the message (deduped by cid)
        // instead of marking it seen with no chat row
        LocalStore.saveChats(chats)
        if let secrets { LocalStore.saveSecrets(secrets) }
        LocalStore.saveJSON(groups, LocalStore.groupsURL)
        LocalStore.saveJSON(lists, LocalStore.listsURL)
        LocalStore.saveJSON(statuses, LocalStore.statusesURL)
        scheduleBackup()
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

    static let minPasswordLength = 8

    /// Derivation is deliberately slow; keep it off the main actor.
    private static func deriveKeys(_ password: String, salt: Data, iterations: Int) async throws -> PM1Vault.Keys {
        try await Task.detached(priority: .userInitiated) {
            try PM1Vault.derive(password: password, salt: salt, iterations: iterations)
        }.value
    }

    private func reachableClient() async -> APIClient? {
        let client = APIClient(base: URL(string: Self.defaultServer)!, token: nil)
        guard await client.health() else { lastError = String(localized: "تعذّر الوصول إلى الخادم. تحقّق من الاتصال بالإنترنت."); return nil }
        return client
    }

    func signUp(login: String, username: String, password: String, nickname: String = "", invite: String = "") async {
        lastError = nil
        guard let client = await reachableClient() else { return }
        do {
            let user = username.lowercased()
            let loginName = login.lowercased()
            let salt = PM1Vault.newSalt()
            let keys = try await Self.deriveKeys(password, salt: salt, iterations: PM1Vault.iterations)
            let identity = PM1Identity.generate()
            var s = Secrets(serverURL: Self.defaultServer, username: user, token: "", identity: identity)
            s.vaultKey = keys.vault
            s.loginName = loginName
            s.signedPreKeys[1] = PM1.newPrivateKey()
            let pks = try makePreKeys(&s, count: Self.preKeyBatch)
            var regBody: [String: Any] = [
                "username": user, "login": loginName, "registrationId": 0,
                "identityKey": try identity.blob().base64EncodedString(),
                "signedPreKey": try spkJSON(s), "preKeys": pks,
                "auth": ["key": keys.auth.base64EncodedString(), "salt": salt.base64EncodedString(), "iterations": PM1Vault.iterations],
                "keyBlob": try PM1Vault.sealIdentity(identity, key: keys.vault, username: user).base64EncodedString(),
                "pwPolicy": PasswordPolicy.version,
            ]
            let code = invite.trimmingCharacters(in: .whitespaces).uppercased()
            if !code.isEmpty { regBody["invite"] = code }
            let d = try await client.request("POST", "v1/register", body: regBody, auth: false)
            let rj = try JSONSerialization.jsonObject(with: d) as? [String: Any]
            guard let token = rj?["token"] as? String else { throw APIError(code: "bad_response", status: 0) }
            s.token = token
            s.uid = rj?["uid"] as? String
            client.token = token
            secrets = s
            api = client
            persist()
            connect()
            let nick = nickname.trimmingCharacters(in: .whitespacesAndNewlines)
            if !nick.isEmpty { _ = await saveProfile(Profile(name: nick)) }
        } catch let e as APIError where e.code == "login_taken" {
            lastError = String(localized: "اسم الدخول مستخدم. اختر اسم دخول آخر.")
        } catch let e as APIError where e.code == "username_taken" {
            lastError = String(localized: "هذا المعرّف محجوز أو مستخدم. اختر معرّفًا آخر.")
        } catch let e as APIError where e.code == "invite_required" || e.code == "bad_invite" {
            inviteNeeded = true
            lastError = e.localizedDescription
        } catch {
            lastError = error.localizedDescription
        }
    }

    /// Restores the same identity (no key-change warning for contacts), contacts from the server,
    /// and, when a backup exists, chats and ratchet sessions.
    /// `login` is the private login name (2.3); for older accounts it is their original username.
    func login(login: String, password: String, restoreFile: Data? = nil) async {
        lastError = nil
        guard let client = await reachableClient() else { return }
        let loginName = login.lowercased()
        do {
            let pj = try JSONSerialization.jsonObject(with: await client.request("POST", "v1/login/params", body: ["login": loginName], auth: false)) as? [String: Any]
            guard let saltB64 = pj?["salt"] as? String, let salt = Data(base64Encoded: saltB64), let iter = pj?["iterations"] as? Int,
                  iter >= PM1Vault.iterations, iter <= 10_000_000
            else { throw APIError(code: "bad_response", status: 0) }
            let keys = try await Self.deriveKeys(password, salt: salt, iterations: iter)
            let lj = try JSONSerialization.jsonObject(with: await client.request("POST", "v1/login", body: [
                "login": loginName, "authKey": keys.auth.base64EncodedString()], auth: false)) as? [String: Any]
            guard let token = lj?["token"] as? String, let kb = (lj?["keyBlob"] as? String).flatMap({ Data(base64Encoded: $0) }),
                  let user = lj?["username"] as? String   // the public @handle
            else { throw APIError(code: "bad_response", status: 0) }
            let identity = try PM1Vault.openIdentity(kb, key: keys.vault, username: user)
            client.token = token
            var s = Secrets(serverURL: Self.defaultServer, username: user, token: token, identity: identity)
            s.vaultKey = keys.vault
            s.loginName = loginName
            s.uid = lj?["uid"] as? String
            var restoredChats: [String: Conversation] = [:]
            var backup: BackupPayload?
            // 2.10.21: the copy kept when the session was revoked wins over the older server backup (same account only)
            var usedRescue = false
            if restoreFile == nil, let raw = try? Data(contentsOf: Self.rescueURL), let parsed = BackupFile.unwrap(raw) {
                backup = (try? Self.openBackup(parsed.1, key: keys.vault, username: user)) ?? (try? Self.openBackup(parsed.1, key: keys.vault, username: parsed.0))
                usedRescue = backup != nil   // kept on failure (e.g. a different account signed in)
            }
            if backup != nil {
                DiagLog.add("restore: device copy after revoked session")
            } else if let file = restoreFile {
                // a chosen local file wins over the server copy
                guard let parsed = BackupFile.unwrap(file) else { lastError = String(localized: "الملف ليس نسخة احتياطية من Wasm Chat."); return }
                let (fileUser, sealed) = parsed
                // a file made before a handle change carries the old handle; the vault key still proves it's this account
                guard let b = (try? Self.openBackup(sealed, key: keys.vault, username: user))
                        ?? (try? Self.openBackup(sealed, key: keys.vault, username: fileUser)) else {
                    lastError = String(localized: "تعذّر فك النسخة. ربما هي لحساب آخر أو أُنشئت قبل تغيير كلمة المرور."); return
                }
                backup = b
            } else if lj?["hasBackup"] as? Bool == true {
                backup = try? await fetchBackup(client: client, key: keys.vault, username: user)
            }
            if let b = backup {
                restoredChats = b.chats
                if let calls = b.calls { callLog = calls; LocalStore.saveCalls(calls) }
                s.profileKey = b.profileKey
                s.peerProfileKeys = b.peerProfileKeys
                if let mine = b.myProfile { profiles[user] = mine; LocalStore.saveProfiles(profiles) }
                groups = b.groups ?? [:]
                lists = b.lists ?? [:]
                s.groupKeys = b.groupKeys
                if let st = b.settings { settings = st }
                if let lib = b.stickers { restoreStickers(lib, files: b.stickerFiles ?? [:]) }
                // 2.10.20: ratchet sessions in a backup are always older than the live ones on the peers' phones;
                // restoring them was the main source of «تعذّر فك التشفير». Start every chat fresh instead
                // (identity is the same, so no key-change line; peers' queued messages heal through retry).
                DiagLog.add("restore: dropped \(b.sessions.count) stale sessions")
                s.trusted = b.trusted
                // keep old private prekeys so messages queued while logged out still decrypt
                s.signedPreKeys = b.signedPreKeys
                s.oneTimePreKeys = b.oneTimePreKeys
            }
            // fresh keys with new ids that cannot collide with the old ones
            let base = UInt32(Date().timeIntervalSince1970) & 0x3FFF_FFFF
            s.currentSPK = base
            s.signedPreKeys[base] = PM1.newPrivateKey()
            s.spkCreated = Date()
            s.nextPreKeyId = base
            let pks = try makePreKeys(&s, count: Self.preKeyBatch)
            _ = try await client.request("PUT", "v1/keys", body: ["preKeys": pks, "replace": true, "signedPreKey": try spkJSON(s)])
            secrets = s
            chats = restoredChats
            api = client
            persistNow()
            if usedRescue { try? FileManager.default.removeItem(at: Self.rescueURL) }
            connect()
            await refreshContacts()
            sendPresenceConfig()   // 2.8: also re-watches the open chat
            await refreshGroups()
            // contacts without a restored session get a fresh one, so their next message decrypts
            for peer in contacts.contacts where s.sessions[peer] == nil { await resync(peer) }
        } catch let e as APIError where e.code == "bad_credentials" {
            lastError = String(localized: "اسم الدخول أو كلمة المرور غير صحيحة.")
        } catch let e as APIError where e.code == "banned" {
            accountBlocked = e.localizedDescription   // 2.11: same ban alert as a live ban
        } catch is CryptoKitError {
            lastError = String(localized: "تعذّر فك مفاتيح الحساب.")
        } catch {
            lastError = error.localizedDescription
        }
    }

    func logout() async {
        await uploadBackupNow()
        _ = try? await api?.request("POST", "v1/logout")
        resetLocal()
    }

    /// 2.10.21: encrypted copy (vault key, same as the server backup) kept when a session is revoked, restored at the next sign-in
    static var rescueURL: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("rescue.pmbackup")
    }

    func resetLocal(rescue: Bool = false) {
        if persistTask != nil { persistNow() }   // pending changes first (they go into the device copy)
        if rescue {
            // the local store is only cleared once a verified copy exists
            guard let data = localBackupData(),
                  (try? data.write(to: Self.rescueURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])) != nil,
                  (try? Data(contentsOf: Self.rescueURL)) == data else { stopped = true; disconnect(); return }
            var u = Self.rescueURL; var rv = URLResourceValues(); rv.isExcludedFromBackup = true; try? u.setResourceValues(rv)
        } else {
            try? FileManager.default.removeItem(at: Self.rescueURL)
        }
        backupTask?.cancel()
        disconnect()
        LocalStore.wipe()
        secrets = nil
        chats = [:]
        callLog = []
        profiles = [:]
        groups = [:]
        lists = [:]
        statuses = []
        stickerLib = StickerLibrary()
        notices = []
        sentReports = []
        mustRename = false
        restrictionsNote = nil
        accountBlocked = nil
        for u in [LocalStore.noticesURL, LocalStore.reportsURL] { try? FileManager.default.removeItem(at: u) }
        for k in [Self.lastNoticeKey, "pm.noticesSeen"] { UserDefaults.standard.removeObject(forKey: k) }
        noticesSeen = 0
        DiagLog.wipe()
        CrashCollector.wipe()
        presence = [:]
        typing = [:]
        contactsLoaded = false
        contacts = ContactsState()
        contactsKnown = false
        api = nil
    }

    /// Change the password, or set one for an account created before 1.2.
    func changePassword(old: String?, new: String) async -> String? {
        guard var s = secrets, let api else { return String(localized: "غير متصل.") }
        do {
            var oldAuth: String?
            if let old, s.vaultKey != nil {
                let pj = try JSONSerialization.jsonObject(with: await api.request("POST", "v1/login/params", body: ["login": s.loginName ?? s.username], auth: false)) as? [String: Any]
                guard let salt = (pj?["salt"] as? String).flatMap({ Data(base64Encoded: $0) }), let iter = pj?["iterations"] as? Int, iter >= PM1Vault.iterations, iter <= 10_000_000
                else { return String(localized: "تعذّر الاتصال بالخادم.") }
                oldAuth = try await Self.deriveKeys(old, salt: salt, iterations: iter).auth.base64EncodedString()
            }
            let salt = PM1Vault.newSalt()
            let keys = try await Self.deriveKeys(new, salt: salt, iterations: PM1Vault.iterations)
            var body: [String: Any] = [
                "auth": ["key": keys.auth.base64EncodedString(), "salt": salt.base64EncodedString(), "iterations": PM1Vault.iterations],
                "keyBlob": try PM1Vault.sealIdentity(s.identity, key: keys.vault, username: s.username).base64EncodedString(),
                "pwPolicy": PasswordPolicy.version,
            ]
            if let oldAuth { body["oldAuthKey"] = oldAuth }
            _ = try await api.request("PUT", "v1/account/password", body: body)
            s.vaultKey = keys.vault
            secrets = s
            persistNow()
            await uploadBackupNow()
            return nil
        } catch let e as APIError where e.code == "bad_credentials" {
            return String(localized: "كلمة المرور الحالية غير صحيحة.")
        } catch {
            return error.localizedDescription
        }
    }

    // MARK: encrypted backup

    static let maxBackupBytes = 9 * 1024 * 1024  // sealed size; the server accepts up to 12MB of base64

    var backupEnabled: Bool {
        get { secrets?.backupOff != true }
        set {
            secrets?.backupOff = !newValue
            if let secrets { LocalStore.saveSecrets(secrets) }
            Task { if newValue { await uploadBackupNow() } else { await deleteServerBackup() } }
        }
    }

    func scheduleBackup() {
        guard secrets?.vaultKey != nil, backupEnabled else { return }
        backupTask?.cancel()
        backupTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(15))
            guard !Task.isCancelled else { return }
            await self?.uploadBackupNow()
        }
    }

    /// Sealed backup of the current state; trims the oldest messages from the backup copy if it is too large.
    private func makeSealedBackup() throws -> Data? {
        guard let s = secrets, let key = s.vaultKey else { return nil }
        var payload = BackupPayload(chats: chats, sessions: s.sessions, trusted: s.trusted,
                                    signedPreKeys: s.signedPreKeys, oneTimePreKeys: s.oneTimePreKeys, calls: callLog,
                                    profileKey: s.profileKey, peerProfileKeys: s.peerProfileKeys, myProfile: profiles[s.username],
                                    groups: groups, groupKeys: s.groupKeys, lists: lists, settings: settings,
                                    stickers: stickerLib, stickerFiles: stickerLib.backupFiles())
        var sealed = try Self.sealBackup(payload, key: key, username: s.username)
        while sealed.count > Self.maxBackupBytes, payload.chats.values.contains(where: { $0.messages.count > 50 }) {
            for (k, c) in payload.chats where c.messages.count > 50 {
                payload.chats[k]?.messages = Array(c.messages.suffix(c.messages.count / 2))
            }
            sealed = try Self.sealBackup(payload, key: key, username: s.username)
        }
        return sealed
    }

    func uploadBackupNow() async {
        guard let api, backupEnabled else { return }
        do {
            guard let sealed = try makeSealedBackup() else { return }
            _ = try await api.request("PUT", "v1/backup", body: ["blob": sealed.base64EncodedString()])
            backupStatus = String(localized: "آخر نسخة: ") + Date().formatted(date: .omitted, time: .shortened)
        } catch {
            backupStatus = String(localized: "تعذّر رفع النسخة الاحتياطية.")
        }
    }

    // MARK: local backup file (1.3)

    var localBackupFileName: String { "ProjectM-\(secrets?.username ?? "backup").\(BackupFile.fileExtension)" }

    /// File contents for «إنشاء نسخة الآن» (fileExporter).
    func localBackupData() -> Data? {
        guard let s = secrets, let sealed = try? makeSealedBackup() else { return nil }
        return BackupFile.wrap(sealed, username: s.username)
    }

    func markLocalBackupDone() {
        secrets?.lastLocalBackup = Date()
        if let secrets { LocalStore.saveSecrets(secrets) }
    }

    var localFolderName: String? {
        guard let b = secrets?.localFolderBookmark else { return nil }
        var stale = false
        return (try? URL(resolvingBookmarkData: b, bookmarkDataIsStale: &stale))?.lastPathComponent
    }

    /// Saves the folder picked with fileImporter for daily automatic backups.
    func setLocalFolder(_ url: URL) -> String? {
        guard url.startAccessingSecurityScopedResource() else { return String(localized: "تعذّر الوصول إلى المجلد.") }
        defer { url.stopAccessingSecurityScopedResource() }
        do {
            secrets?.localFolderBookmark = try url.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil)
            secrets?.localAutoDaily = true
            if let secrets { LocalStore.saveSecrets(secrets) }
            return writeLocalBackupToFolder()
        } catch {
            return String(localized: "تعذّر حفظ المجلد.")
        }
    }

    func disableLocalAuto() {
        secrets?.localAutoDaily = false
        secrets?.localFolderBookmark = nil
        if let secrets { LocalStore.saveSecrets(secrets) }
    }

    /// Overwrites ProjectM-<user>.pmbackup in the chosen folder. Returns an Arabic error or nil.
    @discardableResult
    func writeLocalBackupToFolder() -> String? {
        guard let b = secrets?.localFolderBookmark else { return String(localized: "لم يُختر مجلد.") }
        var stale = false
        guard let folder = try? URL(resolvingBookmarkData: b, bookmarkDataIsStale: &stale) else { return String(localized: "المجلد لم يعد متاحًا. اختره من جديد.") }
        guard folder.startAccessingSecurityScopedResource() else { return String(localized: "تعذّر الوصول إلى المجلد. اختره من جديد.") }
        defer { folder.stopAccessingSecurityScopedResource() }
        if stale, let nb = try? folder.bookmarkData(options: .minimalBookmark, includingResourceValuesForKeys: nil, relativeTo: nil) {
            secrets?.localFolderBookmark = nb
        }
        guard let data = localBackupData() else { return String(localized: "تعذّر إنشاء النسخة.") }
        do {
            try data.write(to: folder.appendingPathComponent(localBackupFileName), options: .atomic)
            markLocalBackupDone()
            return nil
        } catch {
            return String(localized: "تعذّر الكتابة في المجلد.")
        }
    }

    /// Called when the app becomes active or goes to the background.
    func autoLocalBackupIfDue() {
        guard secrets?.localAutoDaily == true else { return }
        if let last = secrets?.lastLocalBackup, last.timeIntervalSinceNow > -24 * 3600 { return }
        writeLocalBackupToFolder()
    }

    private func deleteServerBackup() async {
        _ = try? await api?.request("DELETE", "v1/backup")
        backupStatus = nil
    }

    private static func sealBackup(_ p: BackupPayload, key: Data, username: String) throws -> Data {
        let json = try JSONEncoder().encode(p)
        let z = try (json as NSData).compressed(using: .zlib) as Data
        return try PM1Vault.seal(z, key: key, kind: "Backup", username: username)
    }

    private func fetchBackup(client: APIClient, key: Data, username: String) async throws -> BackupPayload {
        let j = try JSONSerialization.jsonObject(with: await client.request("GET", "v1/backup")) as? [String: Any]
        guard let blob = (j?["blob"] as? String).flatMap({ Data(base64Encoded: $0) }) else { throw PM1Error.badMessage }
        return try Self.openBackup(blob, key: key, username: username)
    }

    private static func openBackup(_ sealed: Data, key: Data, username: String) throws -> BackupPayload {
        let z = try PM1Vault.open(sealed, key: key, kind: "Backup", username: username)
        let json = try (z as NSData).decompressed(using: .zlib) as Data
        return try JSONDecoder().decode(BackupPayload.self, from: json)
    }

    // MARK: contacts

    func refreshContacts() async {
        guard let api, let d = try? await api.request("GET", "v1/contacts"),
              let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else { return }
        func names(_ k: String) -> [String] { (j[k] as? [[String: Any]] ?? []).compactMap { $0["username"] as? String } }
        // 2.3: follow handle changes by immutable id (covers renames that happened while offline)
        var uids = secrets?.peerUids ?? [:]
        for k in ["contacts", "outgoing", "blocked"] {
            for row in j[k] as? [[String: Any]] ?? [] {
                guard let u = row["username"] as? String, let id = row["uid"] as? String else { continue }
                if let old = uids.first(where: { $0.value == id && $0.key != u })?.key { migratePeer(from: old, to: u); uids = secrets?.peerUids ?? uids }
                uids[u] = id
            }
        }
        if secrets != nil, secrets?.peerUids != uids { secrets?.peerUids = uids; persist() }
        let before = Set(contacts.contacts)
        contacts = ContactsState(contacts: names("contacts"), incoming: names("incoming"),
                                 outgoing: names("outgoing"), blocked: names("blocked"))
        contactsKnown = true
        LocalStore.saveContacts(contacts)
        await contactsChanged(added: Set(contacts.contacts).subtracting(before), removed: before.subtracting(contacts.contacts),
                              initial: !contactsLoaded)
        contactsLoaded = true
    }

    enum ContactAction: String { case request, accept, reject, cancel, remove, block, unblock }

    /// Returns an Arabic error message, or nil on success.
    @discardableResult
    func contact(_ action: ContactAction, _ username: String) async -> String? {
        guard let api else { return String(localized: "غير متصل.") }
        let user = username.lowercased()
        do {
            _ = try await api.request("POST", "v1/contacts/\(action.rawValue)", body: ["username": user])
            // like Signal: someone removed or blocked must not read future profile changes
            if (action == .remove || action == .block) && secrets?.profileKey != nil { await rotateProfileKey(dropping: user) }
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            await refreshContacts()
            return nil
        } catch let e as APIError {
            switch e.code {
            case "self": return String(localized: "لا يمكن إضافة الحساب نفسه.")
            case "blocked_by_you": return String(localized: "هذا المستخدم محظور. ألغِ الحظر أولًا.")
            case "too_many_requests": return String(localized: "طلبات معلّقة كثيرة. ألغِ بعضها أولًا.")
            default: return e.localizedDescription
            }
        } catch {
            return error.localizedDescription
        }
    }

    func isContact(_ peer: String) -> Bool { contacts.contacts.contains(peer) }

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
                    self.accountBlocked = nil
                    self.reconnectDelay = 1
                    await self.handleFrame(text)
                    self.receive(ws)
                case .success:
                    self.receive(ws)
                case .failure:
                    self.socket = nil
                    self.connected = false
                    // 2.8.4: one device per account. 4002 = a newer login replaced this device; 401 = its token was revoked.
                    if ws.closeCode.rawValue == 4002 || ws.closeCode.rawValue == 4005 || (ws.response as? HTTPURLResponse)?.statusCode == 401 {
                        self.stopped = true
                        self.sessionRevoked = ws.closeCode.rawValue != 4002
                        self.signedInElsewhere = true
                        return
                    }
                    // 2.9: suspended or banned by the developer: stop retrying until the app is opened again
                    if ws.closeCode.rawValue == 4003 || (ws.response as? HTTPURLResponse)?.statusCode == 403 {
                        self.stopped = true
                        let reason = ws.closeReason.map { String(decoding: $0, as: UTF8.self) } ?? "suspended"
                        self.accountBlocked = AppModel.blockedMessage(reason == "banned" ? "banned" : "suspended", until: nil)
                        await self.refreshBlocked()
                        return
                    }
                    DiagLog.add("ws closed code=\(ws.closeCode.rawValue) status=\((ws.response as? HTTPURLResponse)?.statusCode ?? 0)")
                    guard !self.stopped else { return }
                    let delay = self.reconnectDelay
                    self.reconnectDelay = min(self.reconnectDelay * 2, 30)
                    try? await Task.sleep(for: .seconds(delay))
                    if !self.stopped { self.connect() }
                }
            }
        }
    }

    func sendFrame(_ obj: [String: Any]) async throws {
        guard let socket else { throw APIError(code: "disconnected", status: 0) }
        let d = try JSONSerialization.data(withJSONObject: obj)
        try await socket.send(.string(String(decoding: d, as: UTF8.self)))
    }

    private func maintainKeys() async {
        guard let api, var s = secrets else { return }
        do {
            if try await api.preKeyCount() < Self.preKeyLowWater {
                let pks = try makePreKeys(&s, count: Self.preKeyBatch)
                secrets = s; persistNow()   // private halves on disk before the public ones are published
                _ = try await api.request("PUT", "v1/keys", body: ["preKeys": pks])
            }
            // rotate the signed prekey weekly; keep the previous one for late PreKey messages
            if s.spkCreated.timeIntervalSinceNow < -7 * 24 * 3600 {
                let newId = s.currentSPK &+ 1
                s.signedPreKeys[newId] = PM1.newPrivateKey()
                s.currentSPK = newId
                s.spkCreated = Date()
                s.signedPreKeys = s.signedPreKeys.filter { $0.key >= newId &- 1 }
                secrets = s; persistNow()
                _ = try await api.request("PUT", "v1/keys", body: ["signedPreKey": try spkJSON(s)])
            }
            secrets = s
            persist()
        } catch let e as APIError where e.code == "unauthorized" {
            // session ended elsewhere (password changed on another device): back to the login screen, history kept for re-login
            resetLocal(rescue: true)
            lastError = String(localized: "انتهت الجلسة. سجّل الدخول من جديد.")
        } catch {}
    }

    // MARK: incoming

    private func handleFrame(_ text: String) async {
        guard let obj = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any],
              let t = obj["t"] as? String else { return }
        switch t {
        case "msg": handleMessage(obj)
        case "hello":
            await refreshContacts()
            await refreshGroups()
            await flushQueued()
            purgeStatuses()
            await fetchPendingStatuses()
            await fetchNotices()
            await checkAccountFlags()
        case "notice": addNotice(obj)
        case "account":
            if obj["event"] as? String == "must_rename" { mustRename = true }
            if obj["event"] as? String == "restrictions" { setRestrictions(obj["restrictions"] as? [String: Any]) }
        case "sent": noteSent(obj)
        case "group": await handleGroupPush(obj)
        case "relay": handleRelay(obj)
        case "presence": handlePresence(obj)
        case "vchat": applyVoiceState(obj)     // 2.10.25
        case "contact":
            if obj["event"] as? String == "renamed", let old = obj["old"] as? String, let new = obj["username"] as? String {
                migratePeer(from: old, to: new)
            }
            await refreshContacts()
            if obj["event"] as? String == "request" || obj["event"] as? String == "accepted" {
                UINotificationFeedbackGenerator().notificationOccurred(.success)
            }
        default: break
        }
    }

    private func handleMessage(_ m: [String: Any]) {
        guard var s = secrets, let id = m["id"] as? String, let sender = m["sender"] as? String,
              let type = m["type"] as? Int, let b64 = m["body"] as? String, let body = Data(base64Encoded: b64) else { return }
        let ts = Date(timeIntervalSince1970: Double(m["ts"] as? Int ?? 0) / 1000)
        if type == 4 {
            // 2.4 group message (Sender Key)
            handleGroupWire(body, from: sender, date: ts)
            persistNow()
            Task { try? await sendFrame(["t": "ack", "ids": [id]]) }
            return
        }
        if s.seenIds?.contains(id) == true {
            DiagLog.add("pm1: duplicate delivery skipped")
            Task { try? await sendFrame(["t": "ack", "ids": [id]]) }
            return
        }
        do {
            var wire = body
            var session = s.sessions[sender]
            var newInfo: PM1Session.PreKeyInfo?
            if type == 3 {
                let (info, rest) = try PM1Session.parsePreKey(body)
                wire = rest
                // both sides started a session at the same moment: the smaller username's session wins
                if let mine = session, mine.pendingPreKey != nil, mine.initEK != info.ek, s.username < sender {
                    throw SessionRace()
                }
                if session?.initEK != info.ek {
                    // new session from the peer (first contact or a reinstall); recorded after a successful decrypt (2.10.21)
                    guard let spk = s.signedPreKeys[info.spkId] else { throw PM1Error.badKey }
                    let opk = info.opkId.flatMap { s.oneTimePreKeys[$0] }
                    if info.opkId != nil && opk == nil { throw PM1Error.badKey }
                    session = try PM1Session.respond(identity: s.identity, spkPriv: spk, opkPriv: opk, info: info)
                    newInfo = info
                }
            }
            guard var sess = session else { throw PM1Error.badMessage }
            let plain = try sess.decrypt(wire)
            s.sessions[sender] = sess
            decryptFailures[sender] = nil
            if let info = newInfo {
                if let o = info.opkId { s.oneTimePreKeys.removeValue(forKey: o) }
                if let known = s.trusted[sender], known != info.identity {
                    // 2.8.4: WhatsApp-style. A changed key (reinstall / new login) is accepted automatically,
                    // with an info line in the chat instead of blocking the conversation.
                    s.trusted[sender] = info.identity
                    noteKeyChanged(sender)
                }
                if s.trusted[sender] == nil { s.trusted[sender] = info.identity }
                let pinned = info.identity, who = sender
                Task { @MainActor in self.checkQRPin(who, identity: pinned) }   // 2.10.20
            }
            markSeen(&s, id)
            secrets = s
            applyRepaired(plain, from: sender, date: ts)
            if let p = pendingRetry[sender], !p.isEmpty, (lastRetryAsk[sender]?.timeIntervalSinceNow ?? -999) < -20 {
                // the session works again but some asks are still open (e.g. lost in a session race): ask over it
                requestRetry(sender, fresh: false)
            }
        } catch {
            DiagLog.add("pm1: decrypt failed type \(type): \(Swift.type(of: error))")
            if var s2 = secrets { markSeen(&s2, id); secrets = s2 }
            // 2.10.20: no manual reset. Keep a placeholder, tear the session down and ask the sender (over a fresh
            // session built from our side) to re-encrypt this message. Only server ids and public keys travel.
            addWaitingPlaceholder(sender, sid: id, date: ts)
            var open = pendingRetry[sender] ?? [:]
            if open[id] == nil { open[id] = 0 }
            pendingRetry[sender] = open
            if error is SessionRace {
                // both sides started a session; ours wins. The ask goes over it right away, so the peer adopts it.
                requestRetry(sender, fresh: false)
            } else {
                // 2.10.21: one bad message no longer throws away a working session; a second failure in a row does
                let n = (decryptFailures[sender] ?? 0) + 1
                decryptFailures[sender] = n
                if n >= 2 || secrets?.sessions[sender] == nil {
                    secrets?.sessions.removeValue(forKey: sender)
                    decryptFailures[sender] = nil
                    requestRetry(sender, fresh: true)
                } else {
                    requestRetry(sender, fresh: false)
                }
            }
        }
        persistNow()
        Task { try? await sendFrame(["t": "ack", "ids": [id]]) }
    }

    /// Applies a decrypted payload. `gid` is set for group messages (Sender Key); otherwise it came over 1:1 PM1.
    func apply(payload: Data, from peer: String, date: Date, gid: String? = nil) {
        guard let p = try? JSONSerialization.jsonObject(with: payload) as? [String: Any], let kind = p["kind"] as? String else { return }
        // a group member who is not a contact may only send group key material and receipts over 1:1
        if gid == nil, contactsKnown, !isContact(peer), !["gkeys", "sync", "read", "retry"].contains(kind) { return }
        // 2.5 statuses never land in a chat
        if gid == nil, ["status", "statusSeen", "statusDelete"].contains(kind) { handleStatusPayload(kind, p, from: peer, date: date); return }
        let chat = gid.map(ChatID.group) ?? peer
        var c = chats[chat] ?? Conversation(peer: chat)
        switch kind {
        case "text":
            let cid = p["cid"] as? String ?? UUID().uuidString
            guard !c.messages.contains(where: { $0.id == cid }) else { return }
            var m = ChatMessage(id: cid, text: String((p["text"] as? String ?? "").prefix(10000)), outgoing: false, date: date, status: .received)
            if gid != nil { m.sender = peer }
            if gid == nil, let r = p["sref"] as? String { m.statusRef = String(r.prefix(120)) }   // reply to one of our statuses
            // 2.10.4: the sender's link preview (fetched on their phone); none in a restricted chat
            if c.restricted != true { m.link = LinkPreview(payload: p["link"]) }
            m.reply = ReplyRef(payload: p["reply"]); if p["fwd"] as? Bool == true { m.forwarded = true }   // 2.10.17
            c.messages.append(m)
            if activePeer != chat { c.unread += 1 } else { chats[chat] = c; Task { await sendRead(chat: chat, ids: [(cid, peer)]) } }
            notifyIncoming(chat)
        case "profileKey":
            handleProfileKey(p, from: peer)
            return
        case "gkeys":
            handleGroupKeys(p, from: peer)
            return
        case "attachment":
            chats[chat] = c
            receiveAttachment(p, from: peer, chat: chat, date: date)
            notifyIncoming(chat)
            return
        case "chatctl":
            // 2.8: disappearing timer / restricted chat / screenshot notice, 1:1 only
            if gid == nil { handleChatControl(p, from: peer, date: date) }
            return
        case "reaction":
            if let target = p["target"] as? String, let i = c.messages.firstIndex(where: { $0.id == target }) {
                let e = p["emoji"] as? String
                c.messages[i].reaction = (e?.isEmpty ?? true) ? nil : String(e!.prefix(4))
            }
        case "edit":
            // only the original author, within the edit window (+ clock-skew grace)
            if let cid = p["cid"] as? String, let i = c.messages.firstIndex(where: { $0.id == cid }),
               isAuthor(c.messages[i], peer: peer, gid: gid), c.messages[i].deleted != true,
               date.timeIntervalSince(c.messages[i].date) <= Self.editWindow + Self.clockGrace {
                c.messages[i].text = String((p["text"] as? String ?? "").prefix(10000))
                c.messages[i].edited = true
                if let l = c.messages[i].link, !c.messages[i].text.contains(l.url) { c.messages[i].link = nil }   // 2.10.4
            }
        case "delete":
            // the author, or a group admin, within 48 h (+ grace)
            if let cid = p["cid"] as? String, let i = c.messages.firstIndex(where: { $0.id == cid }),
               isAuthor(c.messages[i], peer: peer, gid: gid) || (gid.flatMap { groups[$0] }?.isAdmin(peer) ?? false),
               date.timeIntervalSince(c.messages[i].date) <= Self.deleteWindow + Self.clockGrace {
                MediaStore.delete(c.messages[i].attachment?.localFile)
                c.messages[i].attachment = nil
                c.messages[i].game = nil
                c.messages[i].link = nil
                c.messages[i].text = ""
                c.messages[i].deleted = true
                c.messages[i].edited = nil
                c.messages[i].reaction = nil
            }
        case "sync":
            return  // empty message that only starts a fresh session
        case "retry":
            if gid == nil { handleRetryAsk(p, from: peer) }
            return
        case "call":
            handleCallSignal(p, from: peer)
            return
        case "vchat":
            if let gid { handleVoicePayload(p, from: peer, gid: gid) }
            return
        case "game":
            chats[chat] = c
            handleGamePayload(p, from: peer, chat: chat, gid: gid, date: date)
            return
        case "read":
            let ids = Set(p["ids"] as? [String] ?? [])
            if let g = p["gid"] as? String {
                // group receipt, sent pairwise to the author
                markReadBy(peer, ids: ids, chat: ChatID.group(g))
                return
            }
            // ids are the sender-side message ids ("cid"). A receipt also covers every earlier outgoing message, like iMessage.
            if let last = c.messages.lastIndex(where: { $0.outgoing && ids.contains($0.id) }) {
                for i in 0...last where c.messages[i].outgoing && c.messages[i].status != .failed { c.messages[i].status = .read }
            } else {
                // a broadcast-list message read by this recipient
                for l in lists.keys { markReadBy(peer, ids: ids, chat: ChatID.list(l)) }
            }
        default: break
        }
        chats[chat] = c
    }

    static let editWindow: TimeInterval = 30
    static let deleteWindow: TimeInterval = 48 * 3600
    static let clockGrace: TimeInterval = 60

    func isAuthor(_ m: ChatMessage, peer: String, gid: String?) -> Bool {
        gid == nil ? !m.outgoing : m.sender == peer
    }

    func markReadBy(_ peer: String, ids: Set<String>, chat: String) {
        guard var c = chats[chat] else { return }
        var changed = false
        for i in c.messages.indices where c.messages[i].outgoing && ids.contains(c.messages[i].id) {
            var r = c.messages[i].readBy ?? []
            if !r.contains(peer) { r.append(peer); c.messages[i].readBy = r; changed = true }
        }
        if changed { chats[chat] = c }
    }

    func appendSystem(to peer: String, _ text: String, date: Date) {
        chats[peer, default: Conversation(peer: peer)].messages.append(
            ChatMessage(id: UUID().uuidString, text: "⚠︎ " + text, outgoing: false, date: date, status: .received))
    }

    // MARK: outgoing

    var activePeer: String?

    func encryptAndSend(peer: String, payload: [String: Any], track: (String, String)? = nil) async throws {
        guard var s = secrets, let api else { return }
        var sess: PM1Session
        if let existing = s.sessions[peer] {
            sess = existing
        } else {
            let b = try await api.bundle(for: peer)
            s = secrets ?? s // state may have changed while waiting
            guard let ib = Data(base64Encoded: b.identityKey), let spk = Data(base64Encoded: b.signedPreKey.pub),
                  let sig = Data(base64Encoded: b.signedPreKey.sig) else { throw PM1Error.badKey }
            if let known = s.trusted[peer], known != ib { noteKeyChanged(peer) }   // 2.8.4: auto-accept, never block
            sess = try PM1Session.initiate(identity: s.identity, bundleIdentity: ib, spkId: b.signedPreKey.id, spkPub: spk, spkSig: sig,
                                           opkId: b.preKey?.id, opkPub: b.preKey.flatMap { Data(base64Encoded: $0.pub) })
            s.trusted[peer] = ib
            Task { @MainActor in self.checkQRPin(peer, identity: ib) }   // 2.10.20
        }
        let (type, wire) = try sess.encrypt(try JSONSerialization.data(withJSONObject: payload))
        s.sessions[peer] = sess
        secrets = s
        let ref = track.map { "m|\($0.0)|\($0.1)|\(UUID().uuidString.prefix(8))" } ?? UUID().uuidString
        ResendCache.put(ref: ref, peer: peer, payload: payload)   // 2.10.20: on-device only, for automatic retry
        persistNow()
        try await sendFrame(["t": "send", "ref": ref, "to": peer, "type": type, "body": wire.base64EncodedString()])
    }

    // MARK: 2.10.20 automatic session repair

    private func markSeen(_ s: inout Secrets, _ id: String) {
        var seen = s.seenIds ?? []
        seen.append(id)
        if seen.count > 3000 { seen.removeFirst(seen.count - 3000) }
        s.seenIds = seen
    }

    /// Gray «بانتظار هذه الرسالة…» row standing in for a message that could not be decrypted yet.
    private func addWaitingPlaceholder(_ peer: String, sid: String, date: Date) {
        let pid = "wait|\(sid)"
        guard chats[peer]?.messages.contains(where: { $0.id == pid }) != true else { return }
        var m = ChatMessage(id: pid, text: String(localized: "بانتظار هذه الرسالة…"), outgoing: false, date: date, status: .received)
        m.system = true
        chats[peer, default: Conversation(peer: peer)].messages.append(m)
    }

    /// Applies a payload; a resend («rt» = the original server id) takes the placeholder's place in the chat.
    private func applyRepaired(_ plain: Data, from peer: String, date: Date) {
        guard let p = try? JSONSerialization.jsonObject(with: plain) as? [String: Any], let sid = p["rt"] as? String else {
            apply(payload: plain, from: peer, date: date); return
        }
        pendingRetry[peer]?.removeValue(forKey: sid)
        let pid = "wait|\(sid)"
        guard var c = chats[peer], let i = c.messages.firstIndex(where: { $0.id == pid }) else {
            DiagLog.add("repair: resend arrived (no placeholder)")
            apply(payload: plain, from: peer, date: date); return
        }
        let when = c.messages[i].date
        c.messages.remove(at: i)
        chats[peer] = c
        let before = chats[peer]?.messages.count ?? 0
        apply(payload: plain, from: peer, date: when)
        // move the new row back to where the placeholder was
        if var c2 = chats[peer], c2.messages.count == before + 1, i < c2.messages.count - 1 {
            let m = c2.messages.removeLast()
            c2.messages.insert(m, at: i)
            chats[peer] = c2
        }
        DiagLog.add("repair: message restored in place")
    }

    /// Asks the peer to re-send the messages we could not decrypt. `fresh`: build a new session from the peer's
    /// public bundle first (the ask is then a PreKey message: identity, ephemeral and prekey ids, all public).
    /// Batched for 1.5 s, at most one ask per 10 s per contact, each id asked at most 3 times.
    private func requestRetry(_ peer: String, fresh: Bool) {
        guard retryTask[peer] == nil else { return }
        retryTask[peer] = Task { [weak self] in
            try? await Task.sleep(for: .seconds(1.5))
            guard let self else { return }
            if let t = self.lastRetryAsk[peer], t.timeIntervalSinceNow > -10 {
                try? await Task.sleep(for: .seconds(10 + t.timeIntervalSinceNow))
            }
            defer { self.retryTask[peer] = nil }
            var open = self.pendingRetry[peer] ?? [:]
            for (sid, n) in open where n >= 3 {
                open.removeValue(forKey: sid)
                if var c = self.chats[peer], let i = c.messages.firstIndex(where: { $0.id == "wait|\(sid)" }) {
                    c.messages[i].text = String(localized: "تعذّر استلام هذه الرسالة.")
                    self.chats[peer] = c
                }
                DiagLog.add("repair: gave up on one message after 3 asks")
            }
            self.pendingRetry[peer] = open
            guard !open.isEmpty else { self.persist(); return }
            let ids = Array(open.keys.prefix(100))
            for sid in ids { open[sid] = (open[sid] ?? 0) + 1 }
            self.pendingRetry[peer] = open
            self.lastRetryAsk[peer] = Date()
            // the broken session was already dropped at failure time; a session made since (by our own send) is new and fine
            DiagLog.add("repair: asking for \(ids.count) message(s) again (fresh session: \(fresh))")
            do { try await self.encryptAndSend(peer: peer, payload: ["kind": "retry", "ids": ids, "v": 1]) }
            catch { DiagLog.add("repair: ask failed: \(Swift.type(of: error))") }
            self.persist()
        }
    }

    /// The peer could not decrypt some of our messages. Its ask came in on a session that works (often a brand-new one
    /// it just built), so re-encrypt the same payloads on this phone and send them over it. Max 3 resends per message.
    private func handleRetryAsk(_ p: [String: Any], from peer: String) {
        let ids = (p["ids"] as? [String] ?? []).prefix(100)
        DiagLog.add("repair: peer asked for \(ids.count) message(s)")
        var payloads: [[String: Any]] = []
        for sid in ids {
            if let pl = ResendCache.take(sid: sid, peer: peer) { payloads.append(pl) }
            else { DiagLog.add("repair: one asked message is not resendable (unknown/expired/3 tries)") }
        }
        guard !payloads.isEmpty else { return }
        Task {
            for pl in payloads {
                let track = (pl["cid"] as? String).map { (peer, $0) }
                do { try await encryptAndSend(peer: peer, payload: pl, track: track); DiagLog.add("repair: re-sent one message (try \(pl["rtn"] as? Int ?? 0))") }
                catch { DiagLog.add("repair: resend failed: \(Swift.type(of: error))") }
            }
        }
    }

    /// Starts a fresh session with a contact (at most once a minute per contact).
    func resync(_ peer: String) async {
        if let t = lastResync[peer], t.timeIntervalSinceNow > -60 { return }
        lastResync[peer] = Date()
        secrets?.sessions.removeValue(forKey: peer)
        try? await encryptAndSend(peer: peer, payload: ["kind": "sync", "v": 1])
    }

    /// `cid` lets the chat screen match its send-animation ghost to the new row (2.8).
    func send(_ text: String, to chat: String, cid: String = UUID().uuidString, link: LinkPreview? = nil,
              reply: ReplyRef? = nil, forwarded: Bool = false) async {
        var msg = ChatMessage(id: cid, text: text, outgoing: true, date: Date(), status: .sending)
        msg.reply = reply; msg.forwarded = forwarded ? true : nil
        // 2.10.4: the preview goes only with a text that still contains its URL, never into a restricted chat
        if let link, settings.linkPreviews, chats[chat]?.restricted != true, text.contains(link.url) { msg.link = link }
        chats[chat, default: Conversation(peer: chat)].messages.append(msg)
        lastTypingSent[chat] = nil
        persist()
        sendFeedback()
        await deliver(cid: cid, to: chat)
    }

    func retry(cid: String, to chat: String) async {
        // 2.7: a game card resends its invite, never as a text
        if let g = chats[chat]?.messages.first(where: { $0.id == cid })?.game {
            resendGameInvite(g, chat: chat)
            return
        }
        if OutgoingMedia.sources[cid] != nil { await finishOutgoing(cid: cid, to: chat, retrying: true); return }   // 2.10.16: not prepared yet
        if chats[chat]?.messages.first(where: { $0.id == cid })?.attachment != nil { await deliverAttachment(cid: cid, to: chat, plain: nil) }
        else { await deliver(cid: cid, to: chat) }
    }

    func deliver(cid: String, to chat: String) async {
        guard let m = chats[chat]?.messages.first(where: { $0.id == cid }) else { return }
        let text = m.text
        var payload: [String: Any] = ["kind": "text", "text": text, "cid": cid, "v": 1]
        if let l = m.link { payload["link"] = l.payload }   // 2.10.4: older apps ignore unknown keys
        if let r = m.reply { payload["reply"] = r.payload }  // 2.10.17
        if m.forwarded == true { payload["fwd"] = true }
        var status = ChatStatus.sent
        if !connected {
            status = .queued   // sent automatically on reconnect
        } else {
            do { try await transmit(chat: chat, payload: payload, cid: cid) }
            catch { status = connected ? .failed : .queued }
        }
        // never downgrade: a read receipt can arrive before this await returns
        if let i = chats[chat]?.messages.firstIndex(where: { $0.id == cid }), chats[chat]?.messages[i].status != .read {
            chats[chat]?.messages[i].status = status
        }
        persist()
    }

    /// Sends one payload to a chat: 1:1 over PM1, a group over its Sender Key, a broadcast list as 1:1 to each recipient.
    /// `cid` lets the server ids of our copies be remembered (for «حذف لدى الجميع»).
    func transmit(chat: String, payload: [String: Any], cid: String? = nil) async throws {
        if let gid = ChatID.gid(chat) {
            try await groupSend(gid: gid, payload: payload, cid: cid)
        } else if let lid = ChatID.listId(chat) {
            guard let l = lists[lid] else { throw APIError(code: "not_found", status: 0) }
            var ok = 0
            for u in l.members where isContact(u) {
                if (try? await encryptAndSend(peer: u, payload: payload, track: cid.map { (chat, $0) })) != nil { ok += 1 }
            }
            if let cid, payload["kind"] as? String == "text" || payload["kind"] as? String == "attachment" {
                updateMessage(cid, chat) { $0.sentTo = ok }
            }
            if ok == 0 { throw APIError(code: "not_contact", status: 0) }
        } else {
            try await encryptAndSend(peer: chat, payload: payload, track: cid.map { (chat, $0) })
        }
    }

    func react(_ emoji: String?, to cid: String, peer chat: String) async {
        if let i = chats[chat]?.messages.firstIndex(where: { $0.id == cid }) { chats[chat]?.messages[i].reaction = emoji }
        UISelectionFeedbackGenerator().selectionChanged()
        persist()
        try? await transmit(chat: chat, payload: ["kind": "reaction", "target": cid, "emoji": emoji ?? ""])
    }

    // MARK: edit and delete (2.4)

    func canEdit(_ m: ChatMessage) -> Bool {
        m.outgoing && m.attachment == nil && m.game == nil && m.deleted != true && m.system != true && Date().timeIntervalSince(m.date) <= Self.editWindow
    }

    func canDeleteForEveryone(_ m: ChatMessage, chat: String) -> Bool {
        guard m.deleted != true, m.system != true, Date().timeIntervalSince(m.date) <= Self.deleteWindow else { return false }
        if m.outgoing { return true }
        // group admins may delete anyone's message
        if let gid = ChatID.gid(chat), let g = groups[gid], let me = secrets?.username { return g.isAdmin(me) && !g.left }
        return false
    }

    func edit(cid: String, chat: String, text: String) async {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty, let m = chats[chat]?.messages.first(where: { $0.id == cid }), canEdit(m) else { return }
        updateMessage(cid, chat) { $0.text = t; $0.edited = true; if let l = $0.link, !t.contains(l.url) { $0.link = nil } }
        try? await transmit(chat: chat, payload: ["kind": "edit", "cid": cid, "text": t, "v": 1])
    }

    func deleteForMe(cid: String, chat: String) {
        guard let i = chats[chat]?.messages.firstIndex(where: { $0.id == cid }) else { return }
        MediaStore.delete(chats[chat]?.messages[i].attachment?.localFile)
        chats[chat]?.messages.remove(at: i)
        persist()
    }

    func deleteForEveryone(cid: String, chat: String) async {
        guard let m = chats[chat]?.messages.first(where: { $0.id == cid }), canDeleteForEveryone(m, chat: chat) else { return }
        // drop our copies that were not delivered yet, and the attachment if we uploaded it
        if m.outgoing, let ids = m.serverIds, !ids.isEmpty { try? await sendFrame(["t": "unsend", "ids": ids]) }
        if m.outgoing, let blob = m.attachment?.blobId { _ = try? await api?.request("DELETE", "v1/blobs/\(blob)") }
        try? await transmit(chat: chat, payload: ["kind": "delete", "cid": cid, "v": 1])
        updateMessage(cid, chat) {
            MediaStore.delete($0.attachment?.localFile)
            $0.attachment = nil; $0.game = nil; $0.link = nil; $0.text = ""; $0.deleted = true; $0.edited = nil; $0.reaction = nil
        }
    }

    func open(peer chat: String) {
        activePeer = chat
        watchPresence(chat)
        purgeExpired()
        let unread = chats[chat]?.messages.filter { !$0.outgoing && $0.status == .received && $0.system != true } ?? []
        chats[chat]?.unread = 0
        if !unread.isEmpty {
            for m in unread { if let i = chats[chat]?.messages.firstIndex(where: { $0.id == m.id }) { chats[chat]?.messages[i].status = .read } }
            Task { await sendRead(chat: chat, ids: unread.map { ($0.id, $0.sender ?? chat) }) }
        }
        persist()
    }

    /// Read receipts: 1:1 as before; in groups, pairwise to each author. Off in settings = none sent.
    func sendRead(chat: String, ids: [(String, String)]) async {
        guard settings.readReceipts, ChatID.listId(chat) == nil else { return }
        if let gid = ChatID.gid(chat) {
            let me = secrets?.username
            for (author, list) in Dictionary(grouping: ids, by: { $0.1 }) where author != me {
                try? await encryptAndSend(peer: author, payload: ["kind": "read", "gid": gid, "ids": list.map(\.0)])
            }
        } else {
            try? await encryptAndSend(peer: chat, payload: ["kind": "read", "ids": ids.map(\.0)])
        }
    }

    /// The server's "sent" reply carries the ids of our queued copies; remember them for «حذف لدى الجميع».
    func noteSent(_ obj: [String: Any]) {
        guard let ref = obj["ref"] as? String else { return }
        if let sid = obj["id"] as? String { ResendCache.bind(ref: ref, sid: sid) }   // 2.10.20
        guard ref.hasPrefix("m|") else { return }
        // 2.10.20: 1:1 refs carry a short nonce after the cid ("m|chat|cid|nonce") so a resend gets its own entry
        let parts = ref.split(separator: "|").map(String.init)
        guard parts.count >= 3 else { return }
        let ids = (obj["ids"] as? [String]) ?? ((obj["id"] as? String).map { [$0] } ?? [])
        // copy → mutate → assign. The old one-liner `chats[k]?.messages[i].serverIds = (chats[k]?…) + ids` read `chats`
        // on the right-hand side while the optional-chained write access on the left was already open (the RHS of an
        // optional-chain assignment is evaluated inside the access) → Swift exclusivity trap on every «sent» ack (2.4 crash).
        guard !ids.isEmpty, var c = chats[parts[1]], let i = c.messages.firstIndex(where: { $0.id == parts[2] }) else { return }
        c.messages[i].serverIds = (c.messages[i].serverIds ?? []) + ids
        chats[parts[1]] = c
    }

    func deleteChat(_ peer: String) {
        for m in chats[peer]?.messages ?? [] { MediaStore.delete(m.attachment?.localFile) }
        let wp = chats[peer]?.wallpaper?.photoFile
        chats.removeValue(forKey: peer)
        deleteWallpaperFileIfUnused(wp)
        // a group we already left: forget it completely
        if let gid = ChatID.gid(peer), groups[gid]?.left ?? true { groups.removeValue(forKey: gid); secrets?.groupKeys?.removeValue(forKey: gid) }
        persist()
    }

    // MARK: safety

    func safetyNumber(for peer: String) -> String? {
        guard let s = secrets, let their = s.trusted[peer], let mine = try? s.identity.blob() else { return nil }
        return PM1Safety.number(myBlob: mine, myUser: s.username, theirBlob: their, theirUser: peer)
    }

    /// 2.8.4: info line «رمز الأمان تغيّر» (tappable, opens the safety number); a new key has to be verified again.
    func noteKeyChanged(_ peer: String) {
        var c = chats[peer] ?? Conversation(peer: peer)
        c.keyChanged = false
        c.verified = nil
        chats[peer] = c
        var m = ChatMessage(id: UUID().uuidString, text: String(localized: "تغيّر رمز الأمان مع \(String(describing: displayName(peer))). اضغط للعرض."), outgoing: false, date: Date(), status: .read)
        m.system = true
        m.keyNote = true
        chats[peer]?.messages.append(m)
    }

    /// 2.8.4: «إعادة ضبط التشفير». Drops the pinned key and the session, then starts a fresh one from the server's bundle.
    func resetEncryption(_ peer: String) async {
        secrets?.trusted.removeValue(forKey: peer)
        secrets?.sessions.removeValue(forKey: peer)
        chats[peer]?.keyChanged = false
        chats[peer]?.verified = nil
        lastResync[peer] = nil
        persist()
        await resync(peer)
        addNote(peer, String(localized: "أُعيد ضبط التشفير"), date: Date())
        persist()
    }

    /// Accept a peer's new key after a confirmed reinstall.
    func acceptNewKey(for peer: String) {
        secrets?.trusted.removeValue(forKey: peer)
        secrets?.sessions.removeValue(forKey: peer)
        chats[peer]?.keyChanged = false
        chats[peer]?.verified = nil   // a new key has to be verified again
        persist()
    }

    func deleteAccount() async {
        _ = try? await api?.request("DELETE", "v1/account")
        resetLocal()
    }

    // MARK: updates

    func checkForUpdate() async { update = await UpdateChecker.check() }
}
