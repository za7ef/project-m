// Copyright © 2026 za7ef
// REST client on java.net.HttpURLConnection (platform only). JSON with kotlinx.serialization.
package io.github.za7ef.projectm.net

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
            "device_banned" -> "لا يمكن إنشاء حساب جديد من هذا الجهاز لأن حسابًا سابقًا عليه محظور."
            "registration_closed" -> "التسجيل مغلق حاليًا."
            "invite_required" -> "التسجيل حاليًا برمز دعوة فقط. أدخل رمز الدعوة."
            "bad_invite" -> "رمز الدعوة غير صحيح أو مستخدم."
            "too_large" -> "الحجم أكبر من المسموح."
            "reports_unavailable" -> io.github.za7ef.projectm.core.SupportText.notEnrolled
            "username_taken" -> "هذا المعرّف محجوز أو مستخدم. اختر معرّفًا آخر."
            "login_taken" -> "اسم الدخول مستخدم. اختر اسم دخول آخر."
            "bad_username" -> "المعرّف من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _."
            "not_found" -> "المستخدم غير موجود."
            "rate_limited" -> "محاولات كثيرة، حاول بعد قليل."
            "unauthorized" -> "انتهت صلاحية الجلسة. سجّل الدخول من جديد."
            "bad_credentials" -> "اسم الدخول أو كلمة المرور غير صحيحة."
            "not_contact" -> "يمكن المراسلة بعد قبول طلب الإضافة فقط."
            "no_request" -> "لم يعد الطلب موجودًا."
            "self" -> "لا يمكن إضافة الحساب نفسه."
            "blocked_by_you" -> "هذا المستخدم محظور. ألغِ الحظر أولًا."
            "too_many_requests" -> "طلبات معلّقة كثيرة. ألغِ بعضها أولًا."
            "too_soon" -> "يمكن تغيير المعرّف مرة كل 14 يومًا."
            "offline" -> "تعذّر الوصول إلى الخادم. تحقّق من الاتصال بالإنترنت."
            else -> "تعذّر الاتصال بالخادم ($code)."
        }
}

class Api(val base: String, @Volatile var token: String?) {
    companion object { @Volatile var deviceHash: String? = null }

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

    private fun readAll(c: HttpURLConnection, progress: ((Double) -> Unit)? = null, alive: () -> Boolean = { true }): Pair<Int, ByteArray> {
        val status = c.responseCode
        val stream = if (status >= 400) c.errorStream else c.inputStream
        val out = ByteArrayOutputStream()
        // 1.7.2: chunked read so a download reports real progress and can be stopped
        val total = c.contentLengthLong
        stream?.use { s ->
            val buf = ByteArray(64 * 1024); var n: Int; var got = 0L
            while (s.read(buf).also { n = it } >= 0) {
                if (!alive()) throw java.io.InterruptedIOException("cancelled")
                out.write(buf, 0, n); got += n
                if (progress != null && total > 0 && status < 400) progress(got.toDouble() / total)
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
                var off = 0
                while (off < data.size) {
                    ctx.ensureActive()
                    val n = minOf(64 * 1024, data.size - off)
                    o.write(data, off, n); off += n
                    progress?.invoke(off.toDouble() / data.size)
                }
            }
            val (status, d) = readAll(c)
            if (status >= 400) fail(status, d)
            if (d.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(String(d)).jsonObject
        } catch (e: java.io.IOException) {
            throw ApiException("offline", 0)
        } finally { c.disconnect() }
    }

    suspend fun getRaw(path: String, timeoutMs: Int = 600_000, progress: ((Double) -> Unit)? = null): ByteArray = withContext(Dispatchers.IO) {
        val ctx = coroutineContext
        val c = open(path, "GET", timeoutMs)
        try {
            val (status, d) = readAll(c, progress) { ctx.isActive }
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

    suspend fun downloadBlob(id: String, progress: ((Double) -> Unit)? = null): ByteArray = getRaw("v1/blobs/$id", progress = progress)

    fun webSocketUrl(): URL = URL(base.trimEnd('/') + "/v1/ws")
}
