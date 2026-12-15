// Copyright © 2026 za7ef
// Groups and broadcast lists (iOS GroupModels.swift). Chats are keyed by a string: "<handle>" for 1:1,
// "g:<gid hex>" for a group, "b:<uuid>" for a broadcast list. JSON shapes are the Swift Codable ones, so the
// encrypted backup moves between iPhone and Android unchanged (every non-optional key is always written).
package io.github.za7ef.projectm.data

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import io.github.za7ef.projectm.crypto.SenderKey
import io.github.za7ef.projectm.data.SwiftJson.bool
import io.github.za7ef.projectm.data.SwiftJson.str
import kotlinx.serialization.json.*

object ChatID {
    fun group(gid: String) = "g:$gid"
    fun list(id: String) = "b:$id"
    fun gid(chat: String): String? = if (chat.startsWith("g:")) chat.substring(2) else null
    fun listId(chat: String): String? = if (chat.startsWith("b:")) chat.substring(2) else null
    fun isDirect(chat: String) = gid(chat) == null && listId(chat) == null
}

data class GroupMember(val username: String, val admin: Boolean) {
    fun toJson() = buildJsonObject { put("username", username); put("admin", admin) }
    companion object { fun from(o: JsonObject) = o.str("username")?.let { GroupMember(it, o.bool("admin") ?: false) } }
}

/** What the phone knows about a group. Name, photo and description come from the sealed group state. */
data class GroupInfo(
    val gid: String,
    val name: String = L.s(R.string.s0911),
    val photo: ByteArray? = null,
    val about: String? = null,
    val members: List<GroupMember> = emptyList(),
    val adminsOnly: Boolean = false,
    val stateUpdated: Long = 0,
    val left: Boolean = false,          // we left or were removed: the chat stays, read-only
    val voiceOff: Boolean = false,      // 1.9.23: an admin turned the group voice chat off
) {
    fun isAdmin(u: String) = members.any { it.username == u && it.admin }
    fun isMember(u: String) = members.any { it.username == u }

    override fun equals(other: Any?) = other is GroupInfo && gid == other.gid && name == other.name && about == other.about &&
        members == other.members && adminsOnly == other.adminsOnly && stateUpdated == other.stateUpdated && left == other.left && voiceOff == other.voiceOff &&
        (photo?.contentEquals(other.photo) ?: (other.photo == null))
    override fun hashCode() = gid.hashCode() * 31 + name.hashCode() + members.hashCode() + (photo?.contentHashCode() ?: 0)

    fun toJson() = buildJsonObject {
        put("gid", gid); put("name", name)
        photo?.let { put("photo", SwiftJson.data(it)) }
        about?.let { put("about", it) }
        put("members", JsonArray(members.map { it.toJson() }))
        put("adminsOnly", adminsOnly); put("stateUpdated", stateUpdated); put("left", left); put("voiceOff", voiceOff)
    }

    companion object {
        const val MAX_MEMBERS = 256
        const val MAX_NAME = 40
        fun from(o: JsonObject): GroupInfo? {
            val gid = o.str("gid") ?: return null
            return GroupInfo(gid, o.str("name") ?: L.s(R.string.s0911), SwiftJson.data(o["photo"]), o.str("about"),
                (o["members"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(GroupMember::from) } ?: emptyList(),
                o.bool("adminsOnly") ?: false, (o["stateUpdated"] as? JsonPrimitive)?.longOrNull ?: 0, o.bool("left") ?: false, o.bool("voiceOff") ?: false)
        }
        fun mapFrom(e: JsonElement?): Map<String, GroupInfo> =
            (e as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonObject)?.let(::from)?.let { k to it } }?.toMap() ?: emptyMap()
        fun mapTo(m: Map<String, GroupInfo>) = JsonObject(m.mapValues { it.value.toJson() })
    }
}

class PendingGroupWire(val sender: String, val wire: ByteArray, val date: Long)

/** Keys for one group. Kept with the other secrets (encrypted on the phone) and in the encrypted backup. */
class GroupSecrets(
    var groupKey: ByteArray? = null,                       // seals the group state
    var mine: SenderKey? = null,                           // our sender key
    var peers: MutableMap<String, SenderKey> = mutableMapOf(),
    var sentTo: MutableList<String> = mutableListOf(),     // members holding our current sender key
    var pending: MutableList<PendingGroupWire> = mutableListOf(),   // arrived before the sender's key (max 200)
) {
    fun toJson() = buildJsonObject {
        groupKey?.let { put("groupKey", SwiftJson.data(it)) }
        mine?.let { put("mine", senderKey(it)) }
        put("peers", JsonObject(peers.mapValues { senderKey(it.value) }))
        put("sentTo", JsonArray(sentTo.map { JsonPrimitive(it) }))
        put("pending", JsonArray(pending.map { p ->
            buildJsonObject { put("sender", p.sender); put("wire", SwiftJson.data(p.wire)); put("date", SwiftJson.date(p.date)) }
        }))
    }

    companion object {
        fun senderKey(k: SenderKey) = buildJsonObject {
            put("keyId", k.keyId); put("chainKey", SwiftJson.data(k.chainKey)); put("iteration", k.iteration)
            put("sigPub", SwiftJson.data(k.sigPub))
            k.sigPriv?.let { put("sigPriv", SwiftJson.data(it)) }
            k.skipped?.let { put("skipped", SwiftJson.u32DataMap(it)) }
        }

        fun senderKey(o: JsonObject?): SenderKey? {
            o ?: return null
            val id = (o["keyId"] as? JsonPrimitive)?.longOrNull ?: return null
            val ck = SwiftJson.data(o["chainKey"]) ?: return null
            val iter = (o["iteration"] as? JsonPrimitive)?.longOrNull ?: return null
            val sp = SwiftJson.data(o["sigPub"]) ?: return null
            return SenderKey(id, ck, iter, sp, SwiftJson.data(o["sigPriv"]), o["skipped"]?.let { e -> SwiftJson.u32DataMap(e) })
        }

        fun from(o: JsonObject) = GroupSecrets(
            SwiftJson.data(o["groupKey"]), senderKey(o["mine"] as? JsonObject),
            (o["peers"] as? JsonObject)?.mapNotNull { (k, v) -> senderKey(v as? JsonObject)?.let { k to it } }?.toMap()?.toMutableMap() ?: mutableMapOf(),
            (o["sentTo"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toMutableList() ?: mutableListOf(),
            (o["pending"] as? JsonArray)?.mapNotNull { e ->
                val p = e as? JsonObject ?: return@mapNotNull null
                val s = p.str("sender") ?: return@mapNotNull null
                val w = SwiftJson.data(p["wire"]) ?: return@mapNotNull null
                PendingGroupWire(s, w, SwiftJson.date(p["date"]))
            }?.toMutableList() ?: mutableListOf(),
        )

        fun mapFrom(e: JsonElement?): MutableMap<String, GroupSecrets> =
            (e as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonObject)?.let { k to from(it) } }?.toMap()?.toMutableMap() ?: mutableMapOf()
        fun mapTo(m: Map<String, GroupSecrets>) = JsonObject(m.mapValues { it.value.toJson() })
    }
}

/** Broadcast list: each message goes as a normal 1:1 message to every recipient. Local only. */
data class BroadcastList(val id: String, val name: String, val members: List<String>) {
    fun toJson() = buildJsonObject { put("id", id); put("name", name); put("members", JsonArray(members.map { JsonPrimitive(it) })) }
    companion object {
        const val MAX_MEMBERS = 256
        fun from(o: JsonObject): BroadcastList? {
            val id = o.str("id") ?: return null
            return BroadcastList(id, o.str("name") ?: "", (o["members"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList())
        }
        fun mapFrom(e: JsonElement?): Map<String, BroadcastList> =
            (e as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonObject)?.let(::from)?.let { k to it } }?.toMap() ?: emptyMap()
        fun mapTo(m: Map<String, BroadcastList>) = JsonObject(m.mapValues { it.value.toJson() })
    }
}

/** readBy (groups and lists: who read our message) and sentTo (lists: how many recipients it reached). */
val ChatMessage.readBy: List<String> get() = (extra["readBy"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
val ChatMessage.sentTo: Int? get() = (extra["sentTo"] as? JsonPrimitive)?.intOrNull
fun ChatMessage.withExtra(k: String, v: JsonElement?): ChatMessage =
    copy(extra = JsonObject(if (v == null) extra - k else extra + (k to v)))

/** 1.9.2: an edit that removes the previewed URL removes the preview too (both sides decide the same way). */
fun ChatMessage.dropStaleLink(): ChatMessage {
    val u = ((extra["link"] as? JsonObject)?.get("url") as? JsonPrimitive)?.content ?: return this
    return if (text.contains(u)) this else withExtra("link", null)
}

