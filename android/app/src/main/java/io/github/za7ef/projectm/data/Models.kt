// Copyright © 2026 za7ef
// Chat data, the account secrets and the encrypted backup. JSON shapes match the iOS client (see SwiftJson.kt).
package io.github.za7ef.projectm.data

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import io.github.za7ef.projectm.crypto.PM1Identity
import io.github.za7ef.projectm.crypto.PM1Session
import io.github.za7ef.projectm.data.SwiftJson.bool
import io.github.za7ef.projectm.data.SwiftJson.int
import io.github.za7ef.projectm.data.SwiftJson.str
import kotlinx.serialization.json.*

enum class ChatStatus { sending, sent, failed, received, read, queued }

data class ChatMessage(
    val id: String,                     // cid, shared by both sides
    val text: String,
    val outgoing: Boolean,
    val date: Long,                     // epoch ms
    val status: ChatStatus,
    val reaction: String? = null,
    val edited: Boolean? = null,
    val deleted: Boolean? = null,
    val system: Boolean? = null,
    val sender: String? = null,
    val statusRef: String? = null,
    /** attachment, game, readBy, serverIds… kept as-is until the later Android phases read them */
    val extra: JsonObject = JsonObject(emptyMap()),
) {
    val hasAttachment get() = extra["attachment"] != null
    val hasGame get() = extra["game"] != null

    fun toJson(): JsonObject = buildJsonObject {
        extra.forEach { (k, v) -> put(k, v) }
        put("id", id); put("text", text); put("outgoing", outgoing)
        put("date", SwiftJson.date(date)); put("status", status.name)
        reaction?.let { put("reaction", it) }
        edited?.let { put("edited", it) }
        deleted?.let { put("deleted", it) }
        system?.let { put("system", it) }
        sender?.let { put("sender", it) }
        statusRef?.let { put("statusRef", it) }
    }

    companion object {
        private val KNOWN = setOf("id", "text", "outgoing", "date", "status", "reaction", "edited", "deleted", "system", "sender", "statusRef")
        fun from(o: JsonObject): ChatMessage? {
            val id = o.str("id") ?: return null
            return ChatMessage(
                id = id, text = o.str("text") ?: "", outgoing = o.bool("outgoing") ?: false,
                date = SwiftJson.date(o["date"]),
                status = runCatching { ChatStatus.valueOf(o.str("status") ?: "") }.getOrDefault(ChatStatus.received),
                reaction = o.str("reaction"), edited = o.bool("edited"), deleted = o.bool("deleted"), system = o.bool("system"),
                sender = o.str("sender"), statusRef = o.str("statusRef"), extra = SwiftJson.extra(o, KNOWN),
            )
        }
    }
}

data class Conversation(
    val peer: String,
    val messages: List<ChatMessage> = emptyList(),
    val unread: Int = 0,
    val keyChanged: Boolean = false,
    val extra: JsonObject = JsonObject(emptyMap()),   // wallpaper…
) {
    val lastDate get() = messages.lastOrNull()?.date ?: 0L
    val isGroup get() = peer.startsWith("g:")
    val isList get() = peer.startsWith("b:")

    fun toJson(): JsonObject = buildJsonObject {
        extra.forEach { (k, v) -> put(k, v) }
        put("peer", peer)
        put("messages", JsonArray(messages.map { it.toJson() }))
        put("unread", unread); put("keyChanged", keyChanged)
    }

    companion object {
        private val KNOWN = setOf("peer", "messages", "unread", "keyChanged")
        fun from(o: JsonObject): Conversation? {
            val peer = o.str("peer") ?: return null
            return Conversation(peer, (o["messages"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(ChatMessage::from) } ?: emptyList(),
                o.int("unread") ?: 0, o.bool("keyChanged") ?: false, SwiftJson.extra(o, KNOWN))
        }

        fun mapFrom(e: JsonElement?): MutableMap<String, Conversation> {
            val out = mutableMapOf<String, Conversation>()
            (e as? JsonObject)?.forEach { (k, v) -> (v as? JsonObject)?.let(::from)?.let { out[k] = it } }
            return out
        }

        fun mapTo(m: Map<String, Conversation>): JsonObject = buildJsonObject { m.forEach { (k, v) -> put(k, v.toJson()) } }
    }
}

data class ContactsState(
    val contacts: List<String> = emptyList(),
    val incoming: List<String> = emptyList(),
    val outgoing: List<String> = emptyList(),
    val blocked: List<String> = emptyList(),
)

/** Profile (2.2): shown name, status line, photo (JPEG base64 inside the sealed JSON). */
data class Profile(val name: String = "", val status: String = "", val photo: ByteArray? = null) {
    // ByteArray uses identity in data-class equality; compare contents so unchanged profiles don't redraw
    override fun equals(other: Any?) = other is Profile && name == other.name && status == other.status &&
        (photo?.contentEquals(other.photo) ?: (other.photo == null))
    override fun hashCode() = name.hashCode() * 31 + status.hashCode() + (photo?.contentHashCode() ?: 0)

    fun toJson(): JsonObject = buildJsonObject {
        put("name", name); put("status", status)
        photo?.let { put("photo", SwiftJson.data(it)) }
        put("v", 1)
    }
    companion object {
        const val MAX_NAME = 32
        const val MAX_STATUS = 140
        val PRESETS: List<String> get() = listOf(L.s(R.string.s0904), L.s(R.string.s0947), L.s(R.string.s0785), L.s(R.string.s0828), L.s(R.string.s0784), L.s(R.string.s1007))
        fun from(o: JsonObject?) = o?.let { Profile(it.str("name") ?: "", it.str("status") ?: "", SwiftJson.data(it["photo"])) }
    }
}

/** Everything the account needs on this phone. Stored encrypted with an Android Keystore key (data/Store.kt). */
class Secrets(
    var serverURL: String,
    var username: String,                       // public @handle
    var token: String,
    var identity: PM1Identity,
    var signedPreKeys: MutableMap<Long, ByteArray> = mutableMapOf(),
    var currentSPK: Long = 1,
    var spkCreated: Long = System.currentTimeMillis(),
    var oneTimePreKeys: MutableMap<Long, ByteArray> = mutableMapOf(),
    var nextPreKeyId: Long = 1,
    var sessions: MutableMap<String, PM1Session> = mutableMapOf(),
    var trusted: MutableMap<String, ByteArray> = mutableMapOf(),
    var vaultKey: ByteArray? = null,
    var loginName: String? = null,
    var uid: String? = null,
    var peerUids: MutableMap<String, String> = mutableMapOf(),
    var profileKey: ByteArray? = null,
    var peerProfileKeys: MutableMap<String, ByteArray> = mutableMapOf(),
    var profileKeySentTo: MutableSet<String> = mutableSetOf(),
    var backupOff: Boolean = false,
    /** 2.4 groups: sender keys and group keys (iOS Secrets.groupKeys) */
    var groupKeys: MutableMap<String, GroupSecrets> = mutableMapOf(),
    /** backup fields this client does not use yet (groups, lists, calls, settings…), written back unchanged */
    var backupExtra: JsonObject = JsonObject(emptyMap()),
) {
    init { makeConcurrent() }

    /** 1.9.21: the key/session maps are thread-safe (crypto for different chats can now run at the same time). */
    fun makeConcurrent() {
        if (sessions !is java.util.concurrent.ConcurrentHashMap) sessions = java.util.concurrent.ConcurrentHashMap(sessions)
        if (trusted !is java.util.concurrent.ConcurrentHashMap) trusted = java.util.concurrent.ConcurrentHashMap(trusted)
        if (signedPreKeys !is java.util.concurrent.ConcurrentHashMap) signedPreKeys = java.util.concurrent.ConcurrentHashMap(signedPreKeys)
        if (oneTimePreKeys !is java.util.concurrent.ConcurrentHashMap) oneTimePreKeys = java.util.concurrent.ConcurrentHashMap(oneTimePreKeys)
        if (groupKeys !is java.util.concurrent.ConcurrentHashMap) groupKeys = java.util.concurrent.ConcurrentHashMap(groupKeys)
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("serverURL", serverURL); put("username", username); put("token", token)
        put("identity", buildJsonObject { put("dhPriv", SwiftJson.data(identity.dhPriv)); put("sigPriv", SwiftJson.data(identity.sigPriv)) })
        put("signedPreKeys", SwiftJson.u32DataMap(signedPreKeys)); put("currentSPK", currentSPK)
        put("spkCreated", SwiftJson.date(spkCreated))
        put("oneTimePreKeys", SwiftJson.u32DataMap(oneTimePreKeys)); put("nextPreKeyId", nextPreKeyId)
        put("sessions", SwiftJson.sessions(sessions)); put("trusted", SwiftJson.stringDataMap(trusted))
        vaultKey?.let { put("vaultKey", SwiftJson.data(it)) }
        loginName?.let { put("loginName", it) }
        uid?.let { put("uid", it) }
        put("peerUids", JsonObject(peerUids.mapValues { JsonPrimitive(it.value) }))
        profileKey?.let { put("profileKey", SwiftJson.data(it)) }
        put("peerProfileKeys", SwiftJson.stringDataMap(peerProfileKeys))
        put("profileKeySentTo", JsonArray(profileKeySentTo.map { JsonPrimitive(it) }))
        put("backupOff", backupOff)
        put("groupKeys", GroupSecrets.mapTo(groupKeys))
        put("backupExtra", backupExtra)
    }

    companion object {
        fun from(o: JsonObject): Secrets? = runCatching {
            val id = o["identity"]!!.jsonObject
            Secrets(
                serverURL = o.str("serverURL")!!, username = o.str("username")!!, token = o.str("token")!!,
                identity = PM1Identity(SwiftJson.data(id["dhPriv"])!!, SwiftJson.data(id["sigPriv"])!!),
                signedPreKeys = SwiftJson.u32DataMap(o["signedPreKeys"]),
                currentSPK = o["currentSPK"]?.jsonPrimitive?.long ?: 1,
                spkCreated = SwiftJson.date(o["spkCreated"]),
                oneTimePreKeys = SwiftJson.u32DataMap(o["oneTimePreKeys"]),
                nextPreKeyId = o["nextPreKeyId"]?.jsonPrimitive?.long ?: 1,
                sessions = SwiftJson.sessions(o["sessions"]),
                trusted = SwiftJson.stringDataMap(o["trusted"]),
                vaultKey = SwiftJson.data(o["vaultKey"]),
                loginName = o.str("loginName"), uid = o.str("uid"),
                peerUids = (o["peerUids"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content }?.toMutableMap() ?: mutableMapOf(),
                profileKey = SwiftJson.data(o["profileKey"]),
                peerProfileKeys = SwiftJson.stringDataMap(o["peerProfileKeys"]),
                profileKeySentTo = (o["profileKeySentTo"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toMutableSet() ?: mutableSetOf(),
                backupOff = o.bool("backupOff") ?: false,
                groupKeys = GroupSecrets.mapFrom(o["groupKeys"]),
                backupExtra = (o["backupExtra"] as? JsonObject) ?: JsonObject(emptyMap()),
            )
        }.getOrNull()
    }
}

/**
 * The iOS `BackupPayload`. Sealed with the vault key (kind "Backup"), raw-deflate compressed (RFC 1951).
 * Fields this phase does not model yet stay in `extra` and are written back.
 */
class BackupPayload(
    val chats: Map<String, Conversation>,
    val sessions: Map<String, PM1Session>,
    val trusted: Map<String, ByteArray>,
    val signedPreKeys: Map<Long, ByteArray>,
    val oneTimePreKeys: Map<Long, ByteArray>,
    val profileKey: ByteArray?,
    val peerProfileKeys: Map<String, ByteArray>,
    val myProfile: Profile?,
    val extra: JsonObject,
) {
    fun toJson(): JsonObject = buildJsonObject {
        extra.forEach { (k, v) -> put(k, v) }
        put("v", 1)
        put("chats", Conversation.mapTo(chats))
        put("sessions", SwiftJson.sessions(sessions))
        put("trusted", SwiftJson.stringDataMap(trusted))
        put("signedPreKeys", SwiftJson.u32DataMap(signedPreKeys))
        put("oneTimePreKeys", SwiftJson.u32DataMap(oneTimePreKeys))
        profileKey?.let { put("profileKey", SwiftJson.data(it)) }
        if (peerProfileKeys.isNotEmpty()) put("peerProfileKeys", SwiftJson.stringDataMap(peerProfileKeys))
        myProfile?.let { put("myProfile", it.toJson()) }
    }

    companion object {
        private val KNOWN = setOf("v", "chats", "sessions", "trusted", "signedPreKeys", "oneTimePreKeys", "profileKey", "peerProfileKeys", "myProfile")
        fun from(o: JsonObject) = BackupPayload(
            chats = Conversation.mapFrom(o["chats"]),
            sessions = SwiftJson.sessions(o["sessions"]),
            trusted = SwiftJson.stringDataMap(o["trusted"]),
            signedPreKeys = SwiftJson.u32DataMap(o["signedPreKeys"]),
            oneTimePreKeys = SwiftJson.u32DataMap(o["oneTimePreKeys"]),
            profileKey = SwiftJson.data(o["profileKey"]),
            peerProfileKeys = SwiftJson.stringDataMap(o["peerProfileKeys"]),
            myProfile = Profile.from(o["myProfile"] as? JsonObject),
            extra = SwiftJson.extra(o, KNOWN),
        )
    }
}

/** Seal/open of the backup, byte-compatible with iOS (NSData .zlib = raw deflate). */
object BackupCodec {
    fun seal(p: BackupPayload, vaultKey: ByteArray, username: String): ByteArray {
        val json = p.toJson().toString().toByteArray()
        val def = java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, true)
        def.setInput(json); def.finish()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!def.finished()) out.write(buf, 0, def.deflate(buf))
        def.end()
        return io.github.za7ef.projectm.crypto.PM1Vault.seal(out.toByteArray(), vaultKey, "Backup", username)
    }

    fun open(sealed: ByteArray, vaultKey: ByteArray, username: String): BackupPayload {
        val z = io.github.za7ef.projectm.crypto.PM1Vault.open(sealed, vaultKey, "Backup", username)
        val inf = java.util.zip.Inflater(true)
        inf.setInput(z)
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
            out.write(buf, 0, n)
        }
        inf.end()
        return BackupPayload.from(Json.parseToJsonElement(out.toString(Charsets.UTF_8.name())).jsonObject)
    }

    /** Local file: "PMB1" | u8 len | username | sealed */
    fun wrapFile(sealed: ByteArray, username: String): ByteArray {
        val u = username.toByteArray()
        return "PMB1".toByteArray() + byteArrayOf(u.size.toByte()) + u + sealed
    }

    fun unwrapFile(f: ByteArray): Pair<String, ByteArray>? {
        if (f.size <= 6 || !f.copyOfRange(0, 4).contentEquals("PMB1".toByteArray())) return null
        val n = f[4].toInt() and 0xFF
        if (f.size <= 5 + n + 28) return null
        return String(f.copyOfRange(5, 5 + n)) to f.copyOfRange(5 + n, f.size)
    }
}
