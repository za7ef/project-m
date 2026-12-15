// Copyright © 2026 za7ef
// Local storage (1.9.22): one SQLite database in the app's no-backup folder. Every row is AES-256-GCM encrypted with a key
// that lives in the Android Keystore (hardware-backed where available, never exportable). Chats are one row each, so a
// change rewrites only that chat. Excluded from Android cloud backup (see manifest).
package io.github.za7ef.projectm.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Store(context: Context) {
    private val alias = "projectm.store.v1"

    private class Db(ctx: Context) : SQLiteOpenHelper(ctx, File(ctx.noBackupFilesDir, "pm.db").path, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS kv (name TEXT PRIMARY KEY, data BLOB NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS chats (id TEXT PRIMARY KEY, data BLOB NOT NULL)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { onCreate(db) }
    }

    /** true when files from the old storage were found and removed on this start (fresh sign-in needed). */
    val legacyRemoved: Boolean
    private val db: SQLiteDatabase

    init {
        // 1.9.22: clean switch from the old per-file storage; its data is not carried over
        val old = File(context.noBackupFilesDir, "pm")
        legacyRemoved = old.exists() && (old.listFiles()?.isNotEmpty() == true)
        if (old.exists()) runCatching { old.deleteRecursively() }
        db = Db(context).writableDatabase
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return g.generateKey()
    }

    private fun seal(text: String, label: String): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(label.toByteArray())   // a row can't be moved under another name
        return c.iv + c.doFinal(text.toByteArray())   // iv is 12 bytes for GCM
    }

    private fun open(b: ByteArray, label: String): JsonElement? = runCatching {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b.copyOfRange(0, 12)))
        c.updateAAD(label.toByteArray())
        Json.parseToJsonElement(String(c.doFinal(b.copyOfRange(12, b.size))))
    }.getOrNull()

    private fun put(table: String, col: String, name: String, text: String) {
        val v = ContentValues().apply { put(col, name); put("data", seal(text, "$table|$name")) }
        db.insertWithOnConflict(table, null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // content hash of the last write per name, so unchanged values are skipped
    private val written = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun hash(text: String) = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Writes only when the content differs from the last write of this name. */
    @Synchronized
    fun writeIfChanged(name: String, json: JsonElement) {
        val text = json.toString()
        val h = hash(text)
        if (written[name] == h) return
        put("kv", "name", name, text)
        written[name] = h
    }

    @Synchronized
    fun write(name: String, json: JsonElement) { put("kv", "name", name, json.toString()); written.remove(name) }

    @Synchronized
    fun read(name: String): JsonElement? =
        db.rawQuery("SELECT data FROM kv WHERE name = ?", arrayOf(name)).use { c -> if (c.moveToFirst()) open(c.getBlob(0), "kv|$name") else null }

    fun readObject(name: String): JsonObject? = runCatching { read(name)?.jsonObject }.getOrNull()

    // MARK: chats, one row each

    /** Saves the given chats and removes [removed] in one transaction. */
    @Synchronized
    fun writeChats(changed: Map<String, JsonElement>, removed: Collection<String>) {
        if (changed.isEmpty() && removed.isEmpty()) return
        db.beginTransaction()
        try {
            for ((id, j) in changed) put("chats", "id", id, j.toString())
            for (id in removed) db.delete("chats", "id = ?", arrayOf(id))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Every chat row; a row that can't be opened is skipped. */
    @Synchronized
    fun readChats(): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        db.rawQuery("SELECT id, data FROM chats", null).use { c ->
            while (c.moveToNext()) { val id = c.getString(0); open(c.getBlob(1), "chats|$id")?.let { out[id] = it } }
        }
        return JsonObject(out)
    }

    @Synchronized
    fun wipe() {
        written.clear()
        db.beginTransaction()
        try { db.delete("kv", null, null); db.delete("chats", null, null); db.setTransactionSuccessful() } finally { db.endTransaction() }
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias) }
    }
}
