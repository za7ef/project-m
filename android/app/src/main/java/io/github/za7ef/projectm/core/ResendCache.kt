package io.github.za7ef.projectm.core

import io.github.za7ef.projectm.data.Store
import kotlinx.serialization.json.*

/**
 * 1.9.17 automatic session repair (Signal/WhatsApp-style retry).
 * Plaintext payloads of recent outgoing 1:1 messages, kept ONLY on this device (encrypted at rest by [Store]:
 * AES-GCM under an Android Keystore key) so a message the peer could not decrypt can be re-encrypted here over a
 * fresh session and sent again. Nothing here is ever uploaded. 7 days, at most 400 entries, max 3 resends each.
 * Used from Core's serial scope only.
 */
class ResendCache(private val store: Store) {
    private val skip = setOf("sync", "retry", "read", "call", "game", "profileKey", "gkeys", "status", "statusSeen", "statusDelete")
    private val entries: MutableMap<String, JsonObject> by lazy {
        (store.read("resend.json") as? JsonObject)?.mapValues { it.value.jsonObject }?.toMutableMap() ?: mutableMapOf()
    }
    private fun save() = store.write("resend.json", JsonObject(entries))
    private val week = 7L * 24 * 3600 * 1000

    fun put(ref: String, peer: String, payload: JsonObject) {
        val kind = payload["kind"]?.jsonPrimitive?.contentOrNull ?: return
        if (kind in skip) return
        val now = System.currentTimeMillis()
        entries.entries.removeAll { now - (it.value["at"]?.jsonPrimitive?.longOrNull ?: 0L) > week }
        while (entries.size >= 400) entries.minByOrNull { it.value["at"]?.jsonPrimitive?.longOrNull ?: 0L }?.let { entries.remove(it.key) } ?: break
        entries[ref] = buildJsonObject {
            put("peer", peer); put("payload", payload); put("at", now)
            put("tries", payload["rtn"]?.jsonPrimitive?.intOrNull ?: 0)
        }
        save()
    }

    fun bind(ref: String, sid: String) {
        val e = entries[ref] ?: return
        entries[ref] = JsonObject(e + ("sid" to JsonPrimitive(sid)))
        save()
    }

    /** The payload asked for again (with "rt" = the original server id), or null. */
    fun take(sid: String, peer: String): JsonObject? {
        val hit = entries.entries.firstOrNull { it.value["sid"]?.jsonPrimitive?.contentOrNull == sid } ?: return null
        val e = hit.value
        if (e["peer"]?.jsonPrimitive?.contentOrNull != peer) return null
        val tries = e["tries"]?.jsonPrimitive?.intOrNull ?: 0
        val at = e["at"]?.jsonPrimitive?.longOrNull ?: 0L
        if (tries >= 3 || System.currentTimeMillis() - at > week) return null
        val p = e["payload"] as? JsonObject ?: return null
        entries.remove(hit.key); save()
        return JsonObject(p + mapOf("rt" to JsonPrimitive(sid), "rtn" to JsonPrimitive(tries + 1)))
    }
}
