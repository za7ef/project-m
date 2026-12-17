// Copyright © 2026 za7ef
// REST client on java.net.HttpURLConnection (platform only). JSON with kotlinx.serialization.
package io.github.za7ef.projectm.net

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class ApiException(val code: String, val status: Int, val info: JsonObject? = null) : Exception(code) {
    /** 1.8: end time and reason of a suspension/ban/restriction, from the server's 403 body */
    val until: Long? get() = info?.get("until")?.jsonPrimitive?.longOrNull
    val reason: String? get() = info?.get("reason")?.jsonPrimitive?.contentOrNull
    /** Arabic text for the user (same wording as iOS). */
    val arabic: String
        get() = io.github.za7ef.projectm.core.SupportText.blocked(code, until, reason) ?: when (code) {
            "restricted" -> io.github.za7ef.projectm.core.SupportText.restricted(info?.get("action")?.jsonPrimitive?.contentOrNull ?: "", until)
            "device_banned" -> L.s(R.string.s0853)
            "registration_closed" -> L.s(R.string.s0287)
            "invite_required" -> L.s(R.string.s0286)
            "bad_invite" -> L.s(R.string.s0722)
            "too_large" -> L.s(R.string.s0307)
            "reports_unavailable" -> io.github.za7ef.projectm.core.SupportText.notEnrolled
            "username_taken" -> L.s(R.string.s1023)
            "login_taken" -> L.s(R.string.s0201)
            "bad_username" -> L.s(R.string.s0393)
            "weak_password" -> L.s(R.string.pw_weak)
            "name_not_allowed" -> L.s(R.string.name_bad)
            "name_reserved" -> L.s(R.string.name_reserved)
            "not_found" -> L.s(R.string.s0380)
            "rate_limited" -> L.s(R.string.s0915)
            "unauthorized" -> L.s(R.string.s0447)
            "bad_credentials" -> L.s(R.string.s0200)
            "not_contact" -> L.s(R.string.s1074)
            "no_request" -> L.s(R.string.s0874)
            "self" -> L.s(R.string.s0852)
            "blocked_by_you" -> L.s(R.string.s1021)
            "too_many_requests" -> L.s(R.string.s0753)
            "too_soon" -> L.s(R.string.s1076)
            "offline" -> L.s(R.string.s0528)
            else -> L.s(R.string.s0517, code)
        }
}

class Api(val base: String, @Volatile var token: String?) {
    companion object {
        /** 1.9.19: largest body read into memory (server blob limit plus slack) */
        const val MAX_READ: Long = 110L * 1024 * 1024
        @Volatile var deviceHash: String? = null }

    private fun open(path: String, method: String, timeoutMs: Int = 20_000): HttpURLConnection {
        val c = URL(base.trimEnd('/') + "/" + path.trimStart('/')).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.useCaches = false
        token?.let { c.setRequestProperty("authorization", "Bearer $it") }
        // 1.8: device fingerprint on sign-up and login only (see DeviceId)
        if (path.startsWith("v1/register") || path == "v1/login") deviceHash?.let { c.setRequestProperty("x-device", it) }
        return c
    }

    private fun readAll(c: HttpURLConnection, progress: ((Double) -> Unit)? = null, maxBytes: Long = MAX_READ, alive: () -> Boolean = { true }): Pair<Int, ByteArray> {
        val status = c.responseCode
        val stream = if (status >= 400) c.errorStream else c.inputStream
        // 1.7.2: chunked read so a download reports real progress and can be stopped
        val total = c.contentLengthLong
        // 1.9.19: a body larger than expected is refused before and while reading; the buffer is sized once
        if (total > maxBytes) throw java.io.IOException("too large")
        val out = ByteArrayOutputStream(if (total in 1..maxBytes) total.toInt() else 64 * 1024)
        stream?.use { s ->
            val buf = ByteArray(64 * 1024); var n: Int; var got = 0L; var lastTick = 0L
            while (s.read(buf).also { n = it } >= 0) {
                if (!alive()) throw java.io.InterruptedIOException("cancelled")
                if (got + n > maxBytes) throw java.io.IOException("too large")
                out.write(buf, 0, n); got += n
                // 1.9.20: at most ~5 progress updates a second (and the final one)
                if (progress != null && total > 0 && status < 400) {
                    val now = System.nanoTime()
                    if (got >= total || now - lastTick >= 200_000_000L) { lastTick = now; progress(got.toDouble() / total) }
                }
            }
        }
        return status to out.toByteArray()
    }

    private fun fail(status: Int, body: ByteArray): Nothing {
        val j = runCatching { Json.parseToJsonElement(String(body)).jsonObject }.getOrNull()
        val code = j?.get("error")?.jsonPrimitive?.contentOrNull
        io.github.za7ef.projectm.core.DiagLog.add("HTTP $status ${code ?: ""}")
        throw ApiException(code ?: "http_$status", status, j)
    }

    suspend fun request(method: String, path: String, body: JsonObject? = null): JsonObject = withContext(Dispatchers.IO) {
        val c = open(path, method)
        try {
            c.setRequestProperty("content-type", "application/json")
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val (status, d) = try { readAll(c) } catch (e: java.io.IOException) { throw ApiException("offline", 0) }
            if (status >= 400) fail(status, d)
            if (d.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(String(d)).jsonObject
        } catch (e: java.io.IOException) {
            throw ApiException("offline", 0)
        } finally { c.disconnect() }
    }

    suspend fun putRaw(path: String, data: ByteArray, timeoutMs: Int = 600_000, progress: ((Double) -> Unit)? = null): JsonObject = withContext(Dispatchers.IO) {
        val ctx = coroutineContext
        val c = open(path, "PUT", timeoutMs)
        try {
            c.doOutput = true
            c.setRequestProperty("content-type", "application/octet-stream")
            c.setFixedLengthStreamingMode(data.size)
            // 1.7.2: write in 64 KB chunks: real upload progress, and the stop button cancels between chunks
            c.outputStream.use { o ->
                var off = 0; var lastTick = 0L
                while (off < data.size) {
                    ctx.ensureActive()
                    val n = minOf(64 * 1024, data.size - off)
                    o.write(data, off, n); off += n
                    val now = System.nanoTime()
                    if (off >= data.size || now - lastTick >= 200_000_000L) { lastTick = now; progress?.invoke(off.toDouble() / data.size) }
                }
            }
            val (status, d) = readAll(c)
            if (status >= 400) fail(status, d)
            if (d.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(String(d)).jsonObject
        } catch (e: java.io.IOException) {
            throw ApiException("offline", 0)
        } finally { c.disconnect() }
    }

    suspend fun getRaw(path: String, timeoutMs: Int = 600_000, progress: ((Double) -> Unit)? = null, maxBytes: Long = MAX_READ): ByteArray = withContext(Dispatchers.IO) {
        val ctx = coroutineContext
        val c = open(path, "GET", timeoutMs)
        try {
            val (status, d) = readAll(c, progress, maxBytes) { ctx.isActive }
            if (status >= 400) throw ApiException(if (status == 404) "blob_gone" else "http_$status", status)
            d
        } catch (e: java.io.IOException) {
            throw ApiException("offline", 0)
        } finally { c.disconnect() }
    }

    suspend fun health(): Boolean = runCatching { request("GET", "v1/health")["ok"]?.jsonPrimitive?.boolean == true }.getOrDefault(false)

    suspend fun bundle(user: String) = request("GET", "v1/keys/" + URLEncoder.encode(user, "UTF-8"))

    suspend fun preKeyCount(): Int = request("GET", "v1/keys/count")["preKeyCount"]?.jsonPrimitive?.intOrNull ?: 0

    /** One upload for every recipient (a chat, a group or a broadcast list); returns the blob id. */
    suspend fun uploadBlob(data: ByteArray, to: List<String>, gid: String? = null, progress: ((Double) -> Unit)? = null): String {
        val q = "v1/blobs?to=" + URLEncoder.encode(to.joinToString(","), "UTF-8") +
            (gid?.let { "&gid=" + URLEncoder.encode(it, "UTF-8") } ?: "")
        return putRaw(q, data, progress = progress)["id"]?.jsonPrimitive?.contentOrNull ?: throw ApiException("bad_response", 200)
    }

    private fun blobLimit(expected: Long) =
        if (expected > 0) minOf(MAX_READ, io.github.za7ef.projectm.crypto.AttachmentSeal.sealedSize(expected) + 4096) else MAX_READ

    /** `expected`: plaintext size from the message; the sealed blob is at most that plus the per-piece overhead. */
    suspend fun downloadBlob(id: String, expected: Long = 0, progress: ((Double) -> Unit)? = null): ByteArray =
        getRaw("v1/blobs/$id", progress = progress, maxBytes = blobLimit(expected))

    /** 1.9.22: streams the sealed blob straight to [dest] (never held in memory); the size limit is enforced while reading. */
    suspend fun downloadBlobTo(id: String, expected: Long, dest: java.io.File, progress: ((Double) -> Unit)? = null) = withContext(Dispatchers.IO) {
        val ctx = coroutineContext
        val maxBytes = blobLimit(expected)
        val c = open("v1/blobs/$id", "GET", 600_000)
        try {
            val status = c.responseCode
            if (status >= 400) throw ApiException(if (status == 404) "blob_gone" else "http_$status", status)
            val total = c.contentLengthLong
            if (total > maxBytes) throw ApiException("too_large", 0)
            var ok = false
            try {
                c.inputStream.use { s -> dest.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var got = 0L; var lastTick = 0L
                    while (true) {
                        val n = s.read(buf); if (n < 0) break
                        if (!ctx.isActive) throw java.io.InterruptedIOException("cancelled")
                        if (got + n > maxBytes) throw ApiException("too_large", 0)
                        o.write(buf, 0, n); got += n
                        if (progress != null && total > 0) {
                            val now = System.nanoTime()
                            if (got >= total || now - lastTick >= 200_000_000L) { lastTick = now; progress(got.toDouble() / total) }
                        }
                    }
                } }
                ok = true
            } finally { if (!ok) dest.delete() }
        } catch (e: java.io.IOException) {
            throw ApiException("offline", 0)
        } finally { c.disconnect() }
        Unit
    }

    fun webSocketUrl(): URL = URL(base.trimEnd('/') + "/v1/ws")
}
