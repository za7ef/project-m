// Copyright © 2026 za7ef
// Local storage: secrets (keys, sessions, token) in the Keychain, this device only, no iCloud sync.
// Conversations in a file protected by iOS Data Protection and excluded from backups.
import Foundation
import Security

struct Secrets: Codable {
    var serverURL: String
    var username: String
    var token: String
    var identity: PM1Identity
    var signedPreKeys: [UInt32: Data] = [:]   // id -> private
    var currentSPK: UInt32 = 1
    var spkCreated: Date = Date()
    var oneTimePreKeys: [UInt32: Data] = [:]  // id -> private
    var nextPreKeyId: UInt32 = 1
    var sessions: [String: PM1Session] = [:]
    var trusted: [String: Data] = [:]         // peer -> identity blob (TOFU)
    // 1.2: password accounts. Optional so 1.0/1.1 Keychain data still decodes.
    var vaultKey: Data?                       // derived from the password; never sent to the server
    var backupOff: Bool?                      // nil/false = encrypted chat backup on (default)
    // 1.3: local backup file in Files
    var localFolderBookmark: Data?            // security-scoped bookmark of the folder for daily auto backups
    var localAutoDaily: Bool?
    var lastLocalBackup: Date?
    // 2.2: profile (Signal-style profile key)
    var profileKey: Data?
    var peerProfileKeys: [String: Data]?
    var profileKeySentTo: [String]?     // contacts holding the current key
    // 2.3: private login name (shown only to the owner) vs. public @handle (= username), immutable ids
    var loginName: String?              // nil on accounts made before 2.3: their login name is the original username
    var uid: String?
    var peerUids: [String: String]?     // handle -> uid, to follow contacts' handle changes
    var handlePromptDismissed: Bool?
    // 2.4: group keys (Sender Keys + group state key), gid hex -> keys
    var groupKeys: [String: GroupSecrets]?
    // 2.10.20: server ids of 1:1 messages already handled (a redelivered duplicate is acked and skipped instead of
    // failing to decrypt and tearing the session down). Saved together with the ratchet state.
    var seenIds: [String]?
}

/// Local backup file: "PMB1" | u8 username length | username | sealed backup (same format as the server copy).
enum BackupFile {
    static let magic = Data("PMB1".utf8)
    static let fileExtension = "pmbackup"

    static func wrap(_ sealed: Data, username: String) -> Data {
        let u = Data(username.utf8)
        return magic + Data([UInt8(u.count)]) + u + sealed
    }

    /// Returns (username, sealed) or nil if the file is not a Project M backup.
    static func unwrap(_ file: Data) -> (String, Data)? {
        let f = Data(file)
        guard f.count > 6, f.prefix(4) == magic else { return nil }
        let n = Int(f[4])
        guard f.count > 5 + n + 28, let u = String(data: f.subdata(in: 5..<(5 + n)), encoding: .utf8) else { return nil }
        return (u, f.subdata(in: (5 + n)..<f.count))
    }
}

/// What the encrypted backup holds (zlib-compressed JSON sealed with the vault key).
struct BackupPayload: Codable {
    var v = 1
    var chats: [String: Conversation]
    var sessions: [String: PM1Session]
    var trusted: [String: Data]
    var signedPreKeys: [UInt32: Data]
    var oneTimePreKeys: [UInt32: Data]
    var calls: [CallRecord]? = nil     // 2.0+: call history (optional so older backups decode)
    var profileKey: Data? = nil        // 2.2+
    var peerProfileKeys: [String: Data]? = nil
    var myProfile: Profile? = nil
    // 2.4+
    var groups: [String: GroupInfo]? = nil
    var groupKeys: [String: GroupSecrets]? = nil
    var lists: [String: BroadcastList]? = nil
    var settings: AppSettings? = nil
    // 2.8: «ملصقاتي» and «GIFs المحفوظة» (the files themselves, capped, see StickerLibrary.backupFiles)
    var stickers: StickerLibrary? = nil
    var stickerFiles: [String: Data]? = nil
}

struct ContactsState: Equatable, Codable {
    var contacts: [String] = []
    var incoming: [String] = []
    var outgoing: [String] = []
    var blocked: [String] = []
}

enum ChatStatus: String, Codable { case sending, sent, failed, received, read, queued }   // queued: waiting for the connection

struct ChatMessage: Codable, Identifiable, Equatable {
    var id: String                 // cid: shared between both sides
    var text: String
    var outgoing: Bool
    var date: Date
    var status: ChatStatus
    var reaction: String?
    var attachment: Attachment?    // 2.1+: optional so older chats and backups decode
    // 2.4
    var sender: String?            // group messages: who wrote it (nil = 1:1 or our own)
    var readBy: [String]?          // groups and broadcast lists: who read our message
    var sentTo: Int?               // broadcast lists: how many recipients it reached
    var edited: Bool?
    var deleted: Bool?             // «تم حذف هذه الرسالة»
    var serverIds: [String]?       // ids of our queued copies, so «حذف لدى الجميع» can drop undelivered ones
    var system: Bool?              // group events («فلان أضاف فلان»)
    var keyNote: Bool?             // 2.8.4: «تغيّر رمز الأمان» line, opens the safety number
    // 2.5
    var statusRef: String?         // a reply to a status: short label of what was replied to
    // 2.7
    var game: GameSession?         // a game card: the message id is the game id
    // 2.8
    var starred: Bool?             // «مميزة بنجمة» (this device only)
    var ttl: Int?                  // disappearing messages: seconds after `date`, then deleted on both sides
    // 2.10.4
    var link: LinkPreview?         // the sender's link preview, sent inside the encrypted message
    // 2.10.6
    var call: CallRecord?          // a call log bubble (local on each device, never sent)
    // 2.10.17
    var reply: ReplyRef?           // «رد»: the quoted message (sent inside the encrypted message)
    var forwarded: Bool?           // «تمت إعادة التوجيه»
    var translation: String?       // on-device translation (this device only)
    var showOriginal: Bool?        // tap on «تمت الترجمة» toggles
    var transcript: String?        // on-device voice note transcript (this device only)
}

/// 2.10.17: a quoted message: its id, a short text and who wrote it ("" = me / the sender's own message).
struct ReplyRef: Codable, Equatable {
    var id: String
    var text: String
    var sender: String?
    var kind: String?              // attachment kind of the quoted message, for «📷 صورة» etc.

    var payload: [String: Any] {
        var d: [String: Any] = ["id": id, "t": String(text.prefix(200))]
        if let sender { d["s"] = sender }; if let kind { d["k"] = kind }
        return d
    }
    init(id: String, text: String, sender: String?, kind: String?) { self.id = id; self.text = text; self.sender = sender; self.kind = kind }
    init?(payload: Any?) {
        guard let d = payload as? [String: Any], let id = d["id"] as? String else { return nil }
        self.id = String(id.prefix(64)); text = String((d["t"] as? String ?? "").prefix(200))
        sender = (d["s"] as? String).map { String($0.prefix(64)) }; kind = (d["k"] as? String).map { String($0.prefix(16)) }
    }
}

struct Conversation: Codable, Identifiable, Equatable {
    var id: String { peer }
    var peer: String
    var messages: [ChatMessage] = []
    var unread: Int = 0
    var keyChanged: Bool = false
    var wallpaper: Wallpaper?      // 2.4: per-chat override of the default wallpaper
    // 2.8 contact info (all optional so older chats and backups decode)
    var mutedUntil: Date?          // Date.distantFuture = always
    var saveMedia: SaveMedia?      // nil = the app default
    var disappear: Int?            // seconds; nil/0 = off. Synced to both sides (chatctl)
    var disappearSince: Date?      // messages from this moment on get `ttl`
    var locked: Bool?              // hidden from the list, behind Face ID (this device only)
    var restricted: Bool?          // «دردشة مقيّدة», synced to both sides (chatctl)
    var autoTranslate: Bool?       // 2.10.17 «ترجمة تلقائية» (this device only)
    var verified: Bool?            // safety number compared in person
    var sentColor: RGBA?           // «سمة الدردشة»: per-chat bubble colors
    var receivedColor: RGBA?
    var isMuted: Bool { (mutedUntil ?? .distantPast) > Date() }
    var lastDate: Date { messages.last?.date ?? .distantPast }
}

/// 2.8 «حفظ في الصور» per chat.
enum SaveMedia: String, Codable, CaseIterable {
    case always, never
    var title: String { self == .always ? String(localized: "دائمًا") : String(localized: "أبدًا") }
}

enum Keychain {
    static let service = "io.github.za7ef.projectm"

    static func save(_ data: Data, account: String) {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: service, kSecAttrAccount as String: account]
        // 2.10.20: update in place. The old delete-then-add left a window where a crash (or a failed add) lost the
        // whole item, sessions included, which desynced every chat.
        let upd = SecItemUpdate(q as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if upd == errSecSuccess { return }
        var add = q
        add[kSecValueData as String] = data
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let st = SecItemAdd(add as CFDictionary, nil)
        if st != errSecSuccess { DiagLog.add("keychain save \(account) failed: update \(upd) add \(st)") }
    }

    static func load(account: String) -> Data? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: account, kSecReturnData as String: true,
                                kSecMatchLimit as String: kSecMatchLimitOne]
        var out: CFTypeRef?
        return SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess ? out as? Data : nil
    }

    static func delete(account: String) {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword,
                                kSecAttrService as String: service, kSecAttrAccount as String: account]
        SecItemDelete(q as CFDictionary)
    }
}

enum LocalStore {
    static var chatsURL: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("chats.json")
    }

    static func loadSecrets() -> Secrets? {
        guard let d = Keychain.load(account: "secrets") else { return nil }
        return try? JSONDecoder().decode(Secrets.self, from: d)
    }

    static func saveSecrets(_ s: Secrets) {
        if let d = try? JSONEncoder().encode(s) { Keychain.save(d, account: "secrets") }
    }

    /// 2.10.24: chats live in a database, one row per chat. The old single file is not carried over (clean switch).
    static func loadChats() -> [String: Conversation] {
        if FileManager.default.fileExists(atPath: chatsURL.path) { try? FileManager.default.removeItem(at: chatsURL) }
        let c = ChatDB.shared.loadAll()
        savedChats = c
        return c
    }

    /// Writes only the chats that changed since the last save (and removes deleted ones), in one transaction.
    private static var savedChats: [String: Conversation] = [:]
    static func saveChats(_ c: [String: Conversation]) {
        let changed = c.filter { savedChats[$0.key] != $0.value }
        let removed = savedChats.keys.filter { c[$0] == nil }
        guard !changed.isEmpty || !removed.isEmpty else { return }
        let enc = JSONEncoder()
        let rows = changed.compactMapValues { try? enc.encode($0) }
        if ChatDB.shared.write(rows, removed: removed) {
            for (k, v) in changed where rows[k] != nil { savedChats[k] = v }
            for k in removed { savedChats[k] = nil }
        }
    }

    static var callsURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("calls.json") }

    static func loadCalls() -> [CallRecord] {
        guard let d = try? Data(contentsOf: callsURL) else { return [] }
        return (try? JSONDecoder().decode([CallRecord].self, from: d)) ?? []
    }

    static func saveCalls(_ c: [CallRecord]) {
        guard let d = try? JSONEncoder().encode(Array(c.prefix(500))) else { return }
        var url = callsURL
        try? d.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        var rv = URLResourceValues()
        rv.isExcludedFromBackup = true
        try? url.setResourceValues(rv)
    }

    static var profilesURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("profiles.json") }

    static func loadProfiles() -> [String: Profile] {
        guard let d = try? Data(contentsOf: profilesURL) else { return [:] }
        return (try? JSONDecoder().decode([String: Profile].self, from: d)) ?? [:]
    }

    static func saveProfiles(_ p: [String: Profile]) {
        guard let d = try? JSONEncoder().encode(p) else { return }
        var url = profilesURL
        try? d.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        var rv = URLResourceValues(); rv.isExcludedFromBackup = true; try? url.setResourceValues(rv)
    }

    // cached contacts list, so an offline launch still knows who is a contact
    static var contactsURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("contacts.json") }

    static func loadContacts() -> ContactsState? {
        guard let d = try? Data(contentsOf: contactsURL) else { return nil }
        return try? JSONDecoder().decode(ContactsState.self, from: d)
    }

    static func saveContacts(_ c: ContactsState) {
        guard let d = try? JSONEncoder().encode(c) else { return }
        var url = contactsURL
        try? d.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        var rv = URLResourceValues(); rv.isExcludedFromBackup = true; try? url.setResourceValues(rv)
    }

    static func wipe() {
        try? FileManager.default.removeItem(at: contactsURL)
        try? FileManager.default.removeItem(at: profilesURL)
        Keychain.delete(account: "secrets")
        ResendCache.wipe()
        try? FileManager.default.removeItem(at: chatsURL)
        ChatDB.shared.wipe(); savedChats = [:]
        try? FileManager.default.removeItem(at: callsURL)
        MediaStore.wipe()
        wipeExtras()
    }
}
