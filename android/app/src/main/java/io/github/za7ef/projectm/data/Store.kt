// Copyright © 2026 za7ef
// Local storage: every file is AES-256-GCM encrypted with a key that lives in the Android Keystore
// (hardware-backed where available, never exportable). Excluded from Android cloud backup (see manifest).
package io.github.za7ef.projectm.data

import android.content.Context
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
    private val dir = File(context.noBackupFilesDir, "pm").apply { mkdirs() }
    private val alias = "projectm.store.v1"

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

    // 1.9.20: content hash of the last write per file, so unchanged files are skipped
    private val written = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Writes only when the content differs from the last write of this file. */
    @Synchronized
    fun writeIfChanged(name: String, json: JsonElement) {
        val text = json.toString()
        val h = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        if (written[name] == h && File(dir, name).exists()) return
        writeText(name, text)
        written[name] = h
    }

    @Synchronized
    fun write(name: String, json: JsonElement) { writeText(name, json.toString()); written.remove(name) }

    private fun writeText(name: String, text: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(text.toByteArray())
        val tmp = File(dir, "$name.tmp")
        tmp.writeBytes(c.iv + ct)          // iv is 12 bytes for GCM
        tmp.renameTo(File(dir, name))
    }

    @Synchronized
    fun read(name: String): JsonElement? {
        val f = File(dir, name)
        if (!f.exists()) return null
        return runCatching {
            val b = f.readBytes()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b.copyOfRange(0, 12)))
            Json.parseToJsonElement(String(c.doFinal(b.copyOfRange(12, b.size))))
        }.getOrNull()
    }

    fun readObject(name: String): JsonObject? = runCatching { read(name)?.jsonObject }.getOrNull()

    @Synchronized
    fun wipe() {
        written.clear()
        dir.listFiles()?.forEach { it.delete() }
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias) }
    }
}
