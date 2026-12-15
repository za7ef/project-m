// Copyright © 2026 za7ef
// 2.10.24: local chat storage in SQLite (one row per chat). The file uses iOS Data Protection and is excluded from
// iCloud backup, like the rest of the app's local data.
import Foundation
import SQLite3

final class ChatDB: @unchecked Sendable {
    static let shared = ChatDB()
    private var db: OpaquePointer?
    private let lock = NSLock()
    private static let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    private var url: URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("chats.sqlite")
    }

    private init() { openDB() }

    private func openDB() {
        let u = url
        let flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX | SQLITE_OPEN_FILEPROTECTION_COMPLETEUNTILFIRSTUSERAUTHENTICATION
        guard sqlite3_open_v2(u.path, &db, flags, nil) == SQLITE_OK else { db = nil; return }
        sqlite3_exec(db, "PRAGMA journal_mode=WAL; CREATE TABLE IF NOT EXISTS chats (id TEXT PRIMARY KEY, data BLOB NOT NULL);", nil, nil, nil)
        for name in ["chats.sqlite", "chats.sqlite-wal", "chats.sqlite-shm"] {
            var f = u.deletingLastPathComponent().appendingPathComponent(name)
            var rv = URLResourceValues(); rv.isExcludedFromBackup = true; try? f.setResourceValues(rv)
        }
    }

    func loadAll() -> [String: Conversation] {
        lock.lock(); defer { lock.unlock() }
        guard let db else { return [:] }
        var st: OpaquePointer?
        guard sqlite3_prepare_v2(db, "SELECT id, data FROM chats", -1, &st, nil) == SQLITE_OK else { return [:] }
        defer { sqlite3_finalize(st) }
        var out: [String: Conversation] = [:]
        let dec = JSONDecoder()
        while sqlite3_step(st) == SQLITE_ROW {
            guard let idp = sqlite3_column_text(st, 0), let bp = sqlite3_column_blob(st, 1) else { continue }
            let data = Data(bytes: bp, count: Int(sqlite3_column_bytes(st, 1)))
            if let c = try? dec.decode(Conversation.self, from: data) { out[String(cString: idp)] = c }   // an unreadable row is skipped
        }
        return out
    }

    /// Upserts [rows] and deletes [removed] in one transaction. false = nothing was committed.
    @discardableResult
    func write(_ rows: [String: Data], removed: [String]) -> Bool {
        lock.lock(); defer { lock.unlock() }
        guard let db else { return false }
        guard sqlite3_exec(db, "BEGIN IMMEDIATE", nil, nil, nil) == SQLITE_OK else { return false }
        var ok = true
        var up: OpaquePointer?, del: OpaquePointer?
        sqlite3_prepare_v2(db, "INSERT OR REPLACE INTO chats (id, data) VALUES (?, ?)", -1, &up, nil)
        sqlite3_prepare_v2(db, "DELETE FROM chats WHERE id = ?", -1, &del, nil)
        for (id, d) in rows where ok {
            sqlite3_reset(up); sqlite3_clear_bindings(up)
            sqlite3_bind_text(up, 1, id, -1, Self.transient)
            _ = d.withUnsafeBytes { sqlite3_bind_blob(up, 2, $0.baseAddress, Int32(d.count), Self.transient) }
            ok = sqlite3_step(up) == SQLITE_DONE
        }
        for id in removed where ok {
            sqlite3_reset(del); sqlite3_clear_bindings(del)
            sqlite3_bind_text(del, 1, id, -1, Self.transient)
            ok = sqlite3_step(del) == SQLITE_DONE
        }
        sqlite3_finalize(up); sqlite3_finalize(del)
        if ok { ok = sqlite3_exec(db, "COMMIT", nil, nil, nil) == SQLITE_OK }
        if !ok { sqlite3_exec(db, "ROLLBACK", nil, nil, nil) }
        return ok
    }

    func wipe() {
        lock.lock(); defer { lock.unlock() }
        guard let db else { return }
        sqlite3_exec(db, "DELETE FROM chats", nil, nil, nil)
    }
}
