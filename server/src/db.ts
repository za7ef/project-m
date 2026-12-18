// طبقة التخزين: SQLite عبر bun:sqlite.
// الخادم لا يخزّن أي نص مقروء للرسائل؛ يخزّن فقط مفاتيح عامة ورسائل مشفّرة بانتظار التسليم.
import { Database } from "bun:sqlite";
export const SESSION_IDLE_MS = 90 * 24 * 3600 * 1000;   // 2.14: sign out a device unused for 90 days

export type PreKey = { id: number; pub: string };
export type SignedPreKey = { id: number; pub: string; sig: string };

export class Store {
  db: Database;

  constructor(path: string) {
    this.db = new Database(path, { create: true });
    // 2.12: deleted rows are overwritten with zeros, and free pages are returned to the OS (see compact())
    this.db.exec("PRAGMA secure_delete = ON;");
    if ((this.db.query("PRAGMA auto_vacuum").get() as { auto_vacuum: number }).auto_vacuum !== 2) {
      // one-time switch to incremental auto-vacuum (needs a full VACUUM, before WAL; fast on a small database)
      this.db.exec("PRAGMA auto_vacuum = INCREMENTAL;");
      this.db.exec("VACUUM;");
    }
    this.db.exec("PRAGMA journal_mode = WAL;");
    this.db.exec("PRAGMA foreign_keys = ON;");
    this.db.exec(`
      CREATE TABLE IF NOT EXISTS users (
        username TEXT PRIMARY KEY,
        token_hash TEXT NOT NULL,
        registration_id INTEGER NOT NULL,
        identity_key TEXT NOT NULL,
        spk_id INTEGER NOT NULL,
        spk_pub TEXT NOT NULL,
        spk_sig TEXT NOT NULL,
        created_at INTEGER NOT NULL
      );
      CREATE TABLE IF NOT EXISTS prekeys (
        username TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE,
        id INTEGER NOT NULL,
        pub TEXT NOT NULL,
        PRIMARY KEY (username, id)
      );
      CREATE TABLE IF NOT EXISTS messages (
        id TEXT PRIMARY KEY,
        recipient TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE,
        sender TEXT NOT NULL,
        type INTEGER NOT NULL,
        body TEXT NOT NULL,
        ts INTEGER NOT NULL
      );
      CREATE INDEX IF NOT EXISTS messages_recipient ON messages(recipient, ts);
      -- جهات الاتصال: صفّان متناظران لكل علاقة مقبولة
      CREATE TABLE IF NOT EXISTS contacts (
        owner TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE,
        peer TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE,
        since INTEGER NOT NULL,
        PRIMARY KEY (owner, peer)
      );
      -- طلبات الإضافة؛ ignored=1 يعني رفضًا صامتًا: يختفي عند المستلم ويبقى «معلّقًا» عند المرسل
      CREATE TABLE IF NOT EXISTS requests (
        sender TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE,
        recipient TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE,
        ts INTEGER NOT NULL,
        ignored INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (sender, recipient)
      );
      CREATE INDEX IF NOT EXISTS requests_recipient ON requests(recipient);
      CREATE TABLE IF NOT EXISTS sessions (
        token_hash TEXT PRIMARY KEY,
        username TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE,
        created_at INTEGER NOT NULL
      );
      CREATE INDEX IF NOT EXISTS sessions_user ON sessions(username);
      -- نسخة احتياطية مشفّرة على الجهاز بمفتاح مشتق من كلمة المرور؛ الخادم لا يستطيع فكّها
      CREATE TABLE IF NOT EXISTS backups (
        username TEXT PRIMARY KEY REFERENCES users(username) ON DELETE CASCADE,
        blob TEXT NOT NULL,
        updated_at INTEGER NOT NULL
      );
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS blocks (
        owner TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE,
        peer TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE,
        PRIMARY KEY (owner, peer)
      );
    `);
    this.migrate();
  }

  // ترقية قواعد بيانات الإصدارات السابقة
  private migrate() {
    const cols = (this.db.query("PRAGMA table_info(users)").all() as { name: string }[]).map((c) => c.name);
    for (const [c, t] of [["auth_hash", "TEXT"], ["kdf_salt", "TEXT"], ["kdf_iter", "INTEGER"], ["key_blob", "TEXT"], ["last_seen", "INTEGER"], ["presence_hidden", "INTEGER"]])
      if (!cols.includes(c)) this.db.exec(`ALTER TABLE users ADD COLUMN ${c} ${t}`);
    // 2.14: sliding session expiry. Existing sessions start their clock now, so nobody is signed out by the update.
    const scols = (this.db.query("PRAGMA table_info(sessions)").all() as { name: string }[]).map((c) => c.name);
    if (!scols.includes("last_used")) {
      this.db.exec("ALTER TABLE sessions ADD COLUMN last_used INTEGER");
      this.db.query("UPDATE sessions SET last_used = ? WHERE last_used IS NULL").run(Date.now());
    }
    // جلسات الإصدار 1.0/1.1 (رمز واحد لكل حساب) تُنقل إلى جدول الجلسات
    // once only
    if (!this.db.query("SELECT 1 FROM meta WHERE k = 'legacy_sessions_moved'").get()) {
      this.db.transaction(() => {
        this.db.exec(`INSERT OR IGNORE INTO sessions (token_hash, username, created_at)
                      SELECT token_hash, username, created_at FROM users WHERE token_hash != ''`);
        this.db.exec("UPDATE users SET token_hash = '' WHERE token_hash != ''");
        this.db.query("INSERT OR REPLACE INTO meta (k, v) VALUES ('legacy_sessions_moved', '1')").run();
      })();
    }
  }

  // 2.8 presence: last time the last socket closed, and the reciprocal «لا أحد» switch
  lastSeen(username: string): number | null {
    const r = this.db.query("SELECT last_seen FROM users WHERE username = ?").get(username) as { last_seen: number | null } | null;
    return r?.last_seen ?? null;
  }
  setLastSeen(username: string, ts: number) {
    this.db.query("UPDATE users SET last_seen = ? WHERE username = ?").run(ts, username);
  }
  presenceHidden(username: string): boolean {
    const r = this.db.query("SELECT presence_hidden FROM users WHERE username = ?").get(username) as { presence_hidden: number | null } | null;
    return (r?.presence_hidden ?? 0) === 1;
  }
  setPresenceHidden(username: string, hidden: boolean) {
    this.db.query("UPDATE users SET presence_hidden = ? WHERE username = ?").run(hidden ? 1 : 0, username);
  }

  secret(): string {
    const r = this.db.query("SELECT v FROM meta WHERE k = 'pepper'").get() as { v: string } | null;
    if (r) return r.v;
    const v = Buffer.from(crypto.getRandomValues(new Uint8Array(32))).toString("hex");
    this.db.query("INSERT INTO meta (k, v) VALUES ('pepper', ?)").run(v);
    return v;
  }

  setAuth(username: string, authHash: string, salt: string, iter: number, keyBlob: string) {
    this.db.query("UPDATE users SET auth_hash = ?, kdf_salt = ?, kdf_iter = ?, key_blob = ? WHERE username = ?")
      .run(authHash, salt, iter, keyBlob, username);
  }

  authOf(username: string) {
    return this.db.query("SELECT auth_hash, kdf_salt, kdf_iter, key_blob FROM users WHERE username = ?").get(username) as
      | { auth_hash: string | null; kdf_salt: string | null; kdf_iter: number | null; key_blob: string | null }
      | null;
  }

  addSession(tokenHash: string, username: string) {
    this.db.query("INSERT INTO sessions (token_hash, username, created_at, last_used) VALUES (?, ?, ?, ?)").run(tokenHash, username, Date.now(), Date.now());
  }

  deleteSession(tokenHash: string) {
    this.db.query("DELETE FROM sessions WHERE token_hash = ?").run(tokenHash);
  }

  deleteOtherSessions(username: string, keep: string) {
    this.db.query("DELETE FROM sessions WHERE username = ? AND token_hash != ?").run(username, keep);
  }

  replacePreKeys(username: string, preKeys: PreKey[]) {
    this.db.transaction(() => {
      this.db.query("DELETE FROM prekeys WHERE username = ?").run(username);
      this.insertPreKeys(username, preKeys);
    })();
  }

  putBackup(username: string, blob: string) {
    this.db.query("INSERT OR REPLACE INTO backups (username, blob, updated_at) VALUES (?, ?, ?)").run(username, blob, Date.now());
  }

  getBackup(username: string) {
    return this.db.query("SELECT blob, updated_at FROM backups WHERE username = ?").get(username) as
      | { blob: string; updated_at: number }
      | null;
  }

  deleteBackup(username: string) {
    this.db.query("DELETE FROM backups WHERE username = ?").run(username);
  }

  userExists(username: string): boolean {
    return !!this.db.query("SELECT 1 FROM users WHERE username = ?").get(username);
  }

  createUser(
    username: string,
    tokenHash: string,
    registrationId: number,
    identityKey: string,
    spk: SignedPreKey,
    preKeys: PreKey[],
  ) {
    const tx = this.db.transaction(() => {
      this.db
        .query(
          `INSERT INTO users (username, token_hash, registration_id, identity_key, spk_id, spk_pub, spk_sig, created_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
        )
        .run(username, tokenHash, registrationId, identityKey, spk.id, spk.pub, spk.sig, Date.now());
      this.insertPreKeys(username, preKeys);
    });
    tx();
  }

  insertPreKeys(username: string, preKeys: PreKey[]) {
    const q = this.db.query("INSERT OR REPLACE INTO prekeys (username, id, pub) VALUES (?, ?, ?)");
    for (const p of preKeys) q.run(username, p.id, p.pub);
  }

  addPreKeys(username: string, preKeys: PreKey[], max = Infinity) {
    this.db.transaction(() => { this.insertPreKeys(username, preKeys); this.capPreKeys(username, max); })();
  }

  /** 2.14: keep at most `max` one-time prekeys per account. The highest ids beyond the cap are dropped: they are
   *  simply never handed out, which X3DH treats like any used prekey. */
  private capPreKeys(username: string, max: number) {
    if (!Number.isFinite(max)) return;
    this.db.query(`DELETE FROM prekeys WHERE username = ? AND id IN
      (SELECT id FROM prekeys WHERE username = ? ORDER BY id LIMIT -1 OFFSET ?)`).run(username, username, max);
  }

  preKeyCount(username: string): number {
    const r = this.db.query("SELECT COUNT(*) AS c FROM prekeys WHERE username = ?").get(username) as { c: number };
    return r.c;
  }

  setSignedPreKey(username: string, spk: SignedPreKey) {
    this.db
      .query("UPDATE users SET spk_id = ?, spk_pub = ?, spk_sig = ? WHERE username = ?")
      .run(spk.id, spk.pub, spk.sig, username);
  }

  /** 2.14: a session unused for SESSION_IDLE_MS ends (sliding: every use renews it, written at most hourly) */
  userByTokenHash(tokenHash: string, now = Date.now()): string | null {
    const r = this.db.query("SELECT username, created_at, last_used FROM sessions WHERE token_hash = ?").get(tokenHash) as
      | { username: string; created_at: number; last_used: number | null }
      | null;
    if (!r) return null;
    const last = r.last_used ?? now;
    if (now - last > SESSION_IDLE_MS) { this.deleteSession(tokenHash); return null; }
    if (r.last_used === null || now - last > 3600_000) this.db.query("UPDATE sessions SET last_used = ? WHERE token_hash = ?").run(now, tokenHash);
    return r.username;
  }

  purgeIdleSessions(now = Date.now()) {
    this.db.query("DELETE FROM sessions WHERE last_used IS NOT NULL AND last_used < ?").run(now - SESSION_IDLE_MS);
  }

  // يرجع حزمة المفاتيح ويستهلك مفتاحاً مسبقاً واحداً (استخدام لمرة واحدة حسب X3DH).
  takeBundle(username: string) {
    return this.db.transaction(() => {
      const u = this.db
        .query("SELECT registration_id, identity_key, spk_id, spk_pub, spk_sig FROM users WHERE username = ?")
        .get(username) as any;
      if (!u) return null;
      const pk = this.db
        .query("SELECT id, pub FROM prekeys WHERE username = ? ORDER BY id LIMIT 1")
        .get(username) as PreKey | null;
      if (pk) this.db.query("DELETE FROM prekeys WHERE username = ? AND id = ?").run(username, pk.id);
      return {
        username,
        registrationId: u.registration_id as number,
        deviceId: 1,
        identityKey: u.identity_key as string,
        signedPreKey: { id: u.spk_id, pub: u.spk_pub, sig: u.spk_sig } as SignedPreKey,
        preKey: pk ? { id: pk.id, pub: pk.pub } : null,
      };
    })();
  }

  queueMessage(id: string, recipient: string, sender: string, type: number, body: string, ts: number) {
    this.db
      .query("INSERT INTO messages (id, recipient, sender, type, body, ts) VALUES (?, ?, ?, ?, ?, ?)")
      .run(id, recipient, sender, type, body, ts);
  }

  /** Several queued copies in one transaction (group fan-out). */
  queueMany(rows: { id: string; recipient: string }[], sender: string, type: number, body: string, ts: number) {
    const q = this.db.query("INSERT INTO messages (id, recipient, sender, type, body, ts) VALUES (?, ?, ?, ?, ?, ?)");
    this.db.transaction(() => { for (const r of rows) q.run(r.id, r.recipient, sender, type, body, ts); })();
  }

  pendingFor(recipient: string, limit = 500) {
    return this.db
      .query("SELECT id, sender, type, body, ts FROM messages WHERE recipient = ? ORDER BY ts LIMIT ?")
      .all(recipient, limit) as { id: string; sender: string; type: number; body: string; ts: number }[];
  }

  /** 2.14: undelivered messages and ciphertext bytes waiting per recipient (queue caps) */
  queueStats(recipients: string[]): Map<string, { n: number; bytes: number }> {
    const out = new Map<string, { n: number; bytes: number }>();
    const q = this.db.query("SELECT COUNT(*) AS n, COALESCE(SUM(length(body)),0) AS bytes FROM messages WHERE recipient = ?");
    for (const r of recipients) out.set(r, q.get(r) as { n: number; bytes: number });
    return out;
  }

  pendingCount(recipient: string): number {
    const r = this.db.query("SELECT COUNT(*) AS c FROM messages WHERE recipient = ?").get(recipient) as { c: number };
    return r.c;
  }

  ack(recipient: string, ids: string[]) {
    const q = this.db.query("DELETE FROM messages WHERE recipient = ? AND id = ?");
    this.db.transaction(() => {
      for (const id of ids) q.run(recipient, id);
    })();
  }

  // ---- جهات الاتصال ----

  /** 2.4: deletes the sender's own queued copies that were not delivered yet. */
  unsend(sender: string, ids: string[]) {
    const q = this.db.query("DELETE FROM messages WHERE id = ? AND sender = ?");
    for (const id of ids) q.run(id, sender);
  }

  areContacts(a: string, b: string): boolean {
    return !!this.db.query("SELECT 1 FROM contacts WHERE owner = ? AND peer = ?").get(a, b);
  }

  isBlocked(owner: string, peer: string): boolean {
    return !!this.db.query("SELECT 1 FROM blocks WHERE owner = ? AND peer = ?").get(owner, peer);
  }

  hasRequest(sender: string, recipient: string): boolean {
    return !!this.db.query("SELECT 1 FROM requests WHERE sender = ? AND recipient = ?").get(sender, recipient);
  }

  outgoingCount(sender: string): number {
    return (this.db.query("SELECT COUNT(*) AS c FROM requests WHERE sender = ?").get(sender) as { c: number }).c;
  }

  addRequest(sender: string, recipient: string, ignored: boolean) {
    this.db
      .query("INSERT OR IGNORE INTO requests (sender, recipient, ts, ignored) VALUES (?, ?, ?, ?)")
      .run(sender, recipient, Date.now(), ignored ? 1 : 0);
  }

  ignoreRequest(sender: string, recipient: string): boolean {
    return this.db.query("UPDATE requests SET ignored = 1 WHERE sender = ? AND recipient = ? AND ignored = 0").run(sender, recipient)
      .changes > 0;
  }

  deleteRequest(sender: string, recipient: string): boolean {
    return this.db.query("DELETE FROM requests WHERE sender = ? AND recipient = ?").run(sender, recipient).changes > 0;
  }

  makeContacts(a: string, b: string) {
    this.db.transaction(() => {
      const now = Date.now();
      this.db.query("DELETE FROM requests WHERE (sender = ? AND recipient = ?) OR (sender = ? AND recipient = ?)").run(a, b, b, a);
      this.db.query("INSERT OR IGNORE INTO contacts (owner, peer, since) VALUES (?, ?, ?)").run(a, b, now);
      this.db.query("INSERT OR IGNORE INTO contacts (owner, peer, since) VALUES (?, ?, ?)").run(b, a, now);
    })();
  }

  // يقطع كل علاقة بين الطرفين: جهة الاتصال والطلبات والرسائل المعلّقة بينهما
  severe(a: string, b: string) {
    this.db.transaction(() => {
      this.db.query("DELETE FROM contacts WHERE (owner = ? AND peer = ?) OR (owner = ? AND peer = ?)").run(a, b, b, a);
      this.db.query("DELETE FROM requests WHERE (sender = ? AND recipient = ?) OR (sender = ? AND recipient = ?)").run(a, b, b, a);
      this.db.query("DELETE FROM messages WHERE (sender = ? AND recipient = ?) OR (sender = ? AND recipient = ?)").run(a, b, b, a);
    })();
  }

  block(owner: string, peer: string) {
    this.db.transaction(() => {
      this.severe(owner, peer);
      this.db.query("INSERT OR IGNORE INTO blocks (owner, peer) VALUES (?, ?)").run(owner, peer);
    })();
  }

  unblock(owner: string, peer: string) {
    this.db.query("DELETE FROM blocks WHERE owner = ? AND peer = ?").run(owner, peer);
  }

  contactsOf(me: string) {
    const q = (sql: string) => this.db.query(sql).all(me) as any[];
    return {
      // uid (2.3) is the immutable id: clients use it to follow handle changes
      contacts: q("SELECT c.peer AS username, c.since, u.uid FROM contacts c JOIN users u ON u.username = c.peer WHERE c.owner = ? ORDER BY c.peer"),
      incoming: q("SELECT sender AS username, ts FROM requests WHERE recipient = ? AND ignored = 0 ORDER BY ts DESC"),
      outgoing: q("SELECT r.recipient AS username, r.ts, u.uid FROM requests r JOIN users u ON u.username = r.recipient WHERE r.sender = ? ORDER BY r.ts DESC"),
      blocked: q("SELECT b.peer AS username, u.uid FROM blocks b JOIN users u ON u.username = b.peer WHERE b.owner = ? ORDER BY b.peer"),
    };
  }

  deleteUser(username: string) {
    this.db.query("DELETE FROM users WHERE username = ?").run(username);
  }

  purgeOlderThan(ms: number) {
    this.db.query("DELETE FROM messages WHERE ts < ?").run(Date.now() - ms);
  }

  /** 2.12: after the hourly purge, free a bounded number of pages and empty the WAL file (non-blocking:
   *  a busy checkpoint just retries next hour). */
  compact() {
    try {
      this.db.exec("PRAGMA incremental_vacuum(2000);");
      this.db.query("PRAGMA wal_checkpoint(TRUNCATE)").get();
    } catch {}
  }

  close() {
    this.db.close();
  }
}
