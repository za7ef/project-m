// Copyright © 2026 za7ef
// Reads and writes JSON exactly the way the iOS client's Foundation JSONEncoder does, so the encrypted backup
// (chats + ratchet sessions + prekeys) moves between iPhone and Android:
//  • Data  -> base64 string
//  • Date  -> Double seconds since 2001-01-01 (Foundation's reference date)
//  • [UInt32: X] -> an ARRAY alternating key, value (only String/Int keys become JSON objects in Swift)
//  • nil optionals -> key left out
// Unknown keys are kept (`extra`) and written back, so fields from newer iOS versions survive a trip through Android.
package io.github.za7ef.projectm.data

import io.github.za7ef.projectm.crypto.PM1Session
import io.github.za7ef.projectm.crypto.Prim
import kotlinx.serialization.json.*

object SwiftJson {
    private const val REF_EPOCH_MS = 978_307_200_000L

    fun date(e: JsonElement?): Long = e?.jsonPrimitive?.doubleOrNull?.let { (it * 1000).toLong() + REF_EPOCH_MS } ?: 0L
    fun date(ms: Long): JsonPrimitive = JsonPrimitive((ms - REF_EPOCH_MS) / 1000.0)

    fun data(e: JsonElement?): ByteArray? = (e as? JsonPrimitive)?.contentOrNull?.let { runCatching { Prim.unb64(it) }.getOrNull() }
    fun data(b: ByteArray): JsonPrimitive = JsonPrimitive(Prim.b64(b))

    /** [UInt32: Data] in either form (alternating array from Swift, or an object). */
    fun u32DataMap(e: JsonElement?): MutableMap<Long, ByteArray> {
        val out = mutableMapOf<Long, ByteArray>()
        when (e) {
            is JsonArray -> {
                var i = 0
                while (i + 1 < e.size) {
                    val k = e[i].jsonPrimitive.longOrNull; val v = data(e[i + 1])
                    if (k != null && v != null) out[k] = v
                    i += 2
                }
            }
            is JsonObject -> e.forEach { (k, v) -> val d = data(v); val kk = k.toLongOrNull(); if (d != null && kk != null) out[kk] = d }
            else -> {}
        }
        return out
    }

    fun u32DataMap(m: Map<Long, ByteArray>): JsonArray = buildJsonArray {
        for ((k, v) in m.toSortedMap()) { add(JsonPrimitive(k)); add(data(v)) }
    }

    fun stringDataMap(e: JsonElement?): MutableMap<String, ByteArray> {
        val out = mutableMapOf<String, ByteArray>()
        (e as? JsonObject)?.forEach { (k, v) -> data(v)?.let { out[k] = it } }
        return out
    }

    fun stringDataMap(m: Map<String, ByteArray>): JsonObject = buildJsonObject { m.forEach { (k, v) -> put(k, data(v)) } }

    // MARK: PM1Session (iOS Codable keys)

    fun session(e: JsonElement?): PM1Session? {
        val o = e as? JsonObject ?: return null
        return runCatching {
            PM1Session(
                dhsPriv = data(o["dhsPriv"])!!,
                dhr = data(o["dhr"]),
                rk = data(o["rk"])!!,
                cks = data(o["cks"]),
                ckr = data(o["ckr"]),
                ns = o["ns"]?.jsonPrimitive?.long ?: 0,
                nr = o["nr"]?.jsonPrimitive?.long ?: 0,
                pn = o["pn"]?.jsonPrimitive?.long ?: 0,
                skipped = stringDataMap(o["skipped"]),
                ad = data(o["ad"])!!,
                pendingPreKey = data(o["pendingPreKey"]),
                remoteIdentity = data(o["remoteIdentity"])!!,
                initEK = data(o["initEK"]),
            )
        }.getOrNull()
    }

    fun session(s: PM1Session): JsonObject = buildJsonObject {
        put("dhsPriv", data(s.dhsPriv))
        s.dhr?.let { put("dhr", data(it)) }
        put("rk", data(s.rk))
        s.cks?.let { put("cks", data(it)) }
        s.ckr?.let { put("ckr", data(it)) }
        put("ns", s.ns); put("nr", s.nr); put("pn", s.pn)
        put("skipped", stringDataMap(s.skipped))
        put("ad", data(s.ad))
        s.pendingPreKey?.let { put("pendingPreKey", data(it)) }
        put("remoteIdentity", data(s.remoteIdentity))
        s.initEK?.let { put("initEK", data(it)) }
    }

    fun sessions(e: JsonElement?): MutableMap<String, PM1Session> {
        val out = mutableMapOf<String, PM1Session>()
        (e as? JsonObject)?.forEach { (k, v) -> session(v)?.let { out[k] = it } }
        return out
    }

    fun sessions(m: Map<String, PM1Session>): JsonObject = buildJsonObject { m.forEach { (k, v) -> put(k, session(v)) } }

    /** Keys of `o` that are not in `known`. */
    fun extra(o: JsonObject, known: Set<String>): JsonObject = JsonObject(o.filterKeys { it !in known })

    fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
    fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
}
