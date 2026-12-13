// طبقة التخزين: SQLite عبر bun:sqlite.
// الخادم لا يخزّن أي نص مقروء للرسائل؛ يخزّن فقط مفاتيح عامة ورسائل مشفّرة بانتظار التسليم.
import { Database } from "bun:sqlite";

export type PreKey = { id: number; pub: string };
export type SignedPreKey = { id: number; pub: string; sig: string };

export class Store {
  db: Database;

  constructor(path: string) {
    this.db = new Database(path, { create: true });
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
    `);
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

  addPreKeys(username: string, preKeys: PreKey[]) {
    this.db.transaction(() => this.insertPreKeys(username, preKeys))();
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

  userByTokenHash(tokenHash: string): string | null {
    const r = this.db.query("SELECT username FROM users WHERE token_hash = ?").get(tokenHash) as
      | { username: string }
      | null;
    return r ? r.username : null;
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

  pendingFor(recipient: string, limit = 500) {
    return this.db
      .query("SELECT id, sender, type, body, ts FROM messages WHERE recipient = ? ORDER BY ts LIMIT ?")
      .all(recipient, limit) as { id: string; sender: string; type: number; body: string; ts: number }[];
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

  deleteUser(username: string) {
    this.db.query("DELETE FROM users WHERE username = ?").run(username);
  }

  purgeOlderThan(ms: number) {
    this.db.query("DELETE FROM messages WHERE ts < ?").run(Date.now() - ms);
  }

  close() {
    this.db.close();
  }
}
