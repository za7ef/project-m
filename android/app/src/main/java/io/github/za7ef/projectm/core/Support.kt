// Copyright © 2026 za7ef
// Android 1.8 (server 2.9): problem and user reports sealed to the developer's key (HPKE), official notices and
// encrypted replies, account state (suspended / banned / restricted / forced rename), the local error log and
// crash records, and the device fingerprint used against sign-ups from banned devices. Platform APIs only.
package io.github.za7ef.projectm.core

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import io.github.za7ef.projectm.BuildConfig
import io.github.za7ef.projectm.crypto.Hpke
import io.github.za7ef.projectm.crypto.Prim
import io.github.za7ef.projectm.crypto.X25519
import io.github.za7ef.projectm.data.Store
import io.github.za7ef.projectm.net.Api
import io.github.za7ef.projectm.net.ApiException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** User-facing strings for this feature, in one place for translation. */
object SupportText {
    const val reportProblem = "الإبلاغ عن مشكلة"
    const val reportUser = "الإبلاغ عن مستخدم"
    const val notices = "رسائل Project M"
    const val help = "المساعدة"
    const val reviewTitle = "مراجعة البلاغ"
    const val review = "مراجعة ما سيُرسل"
    const val send = "إرسال البلاغ"
    const val sent = "تم إرسال البلاغ. يصلك الرد في «رسائل Project M»."
    const val category = "نوع البلاغ"
    const val choose = "اختر…"
    const val problemHint = "اشرح المشكلة: ماذا فعلت، وماذا حدث، وماذا توقعت"
    const val userHint = "اشرح ما حدث مع هذا الحساب"
    const val problemHeader = "وصف المشكلة"
    const val userHeader = "سبب البلاغ"
    const val userFooter = "لا تُرسل رسائلكما. يستطيع المطوّر إيقاف الحساب أو حظره أو تقييده أو إلزامه بتغيير معرّفه."
    const val attach = "إرفاق صور شاشة (اختياري، حتى 4)"
    const val removeImages = "إزالة الصور"
    const val includeLog = "إرفاق سجل الأخطاء وتقارير الأعطال"
    const val logFooter = "السجل فيه رموز أخطاء الاتصال فقط، بلا رسائل ولا أسماء جهات اتصال. وتقارير الأعطال من النظام."
    const val autoFields = "معلومات تُرفق تلقائيًا"
    const val replyKey = "مفتاح الرد"
    const val replyKeyValue = "مفتاح لمرة واحدة ليصلك رد المطوّر مشفّرًا"
    const val images = "الصور المرفقة"
    const val log = "سجل الأخطاء"
    const val crashes = "تقارير الأعطال"
    const val noLog = "لن يُرفق سجل الأخطاء."
    const val encryptedNote = "يُشفَّر البلاغ على جوالك بمفتاح المطوّر العام، فلا يستطيع الخادم قراءته. يرى الخادم فقط نوع البلاغ ومعرّفك والحساب المُبلَّغ عنه ووقته."
    const val noNotices = "لا رسائل بعد. تظهر هنا الإعلانات الرسمية وردود المطوّر على بلاغاتك."
    const val announcement = "إعلان"
    const val replyTo = "رد على بلاغك"
    const val yourReport = "بلاغك"
    const val notEnrolled = "الإبلاغ غير متاح حاليًا: لم يُفعَّل مفتاح المطوّر على الخادم بعد."
    const val tooLarge = "البلاغ كبير جدًا. أزل بعض الصور."
    const val restrictionsTitle = "قيود على الحساب"
    const val blockedTitle = "الحساب موقوف"
    const val bannedTitle = "الحساب محظور"
    const val renameTitle = "يجب تغيير معرّفك"
    const val renameBody = "طلب المطوّر تغيير معرّفك العام لمخالفته سياسة الاستخدام. اختر معرّفًا جديدًا للمتابعة؛ لا تنطبق مهلة 14 يومًا هذه المرة."
    const val invite = "رمز الدعوة"
    const val ok = "حسنًا"
    const val cancel = "إلغاء"
    val categories = listOf("إزعاج / سبام", "تحرّش", "محتوى مسيء", "احتيال", "انتحال شخصية", "أخرى")
    val restrictionNames = mapOf(
        "dm_strangers" to "مراسلة من ليسوا في جهات اتصالك", "add_contacts" to "إضافة جهات اتصال جديدة",
        "create_groups" to "إنشاء مجموعات", "post_status" to "نشر التحديثات", "calls" to "المكالمات",
        "media" to "إرسال الصور والوسائط والملفات")

    private fun fmt(ms: Long) = SimpleDateFormat("d/M/yyyy h:mm a", Locale("ar")).format(Date(ms))
    private fun left(ms: Long): String {
        val m = ((ms - System.currentTimeMillis()) / 60_000).coerceAtLeast(1)
        return when { m < 60 -> "$m دقيقة"; m < 48 * 60 -> "${m / 60} ساعة"; else -> "${m / 1440} يوم" }
    }
    fun blocked(code: String, until: Long?, reason: String?): String? {
        val why = reason?.let { "\nالسبب: $it" } ?: ""
        val end = until?.let { "\nيتبقّى ${left(it)} (حتى ${fmt(it)})." } ?: ""
        return when (code) {
            "suspended" -> "حسابك موقوف مؤقتًا.$end$why"
            "banned" -> if (until == null) "تم حظر هذا الحساب نهائيًا لمخالفة سياسة الاستخدام.$why" else "تم حظر هذا الحساب مؤقتًا.$end$why"
            else -> null
        }
    }
    fun restricted(action: String, until: Long?) =
        "هذه الميزة مقيّدة لحسابك: ${restrictionNames[action] ?: action}" + (until?.let { "، حتى ${fmt(it)}" } ?: "") + "."
    fun restrictions(flags: List<String>, until: Long?) =
        "قيّد المطوّر بعض ميزات حسابك" + (until?.let { " حتى ${fmt(it)}" } ?: "") + ":\n" + flags.joinToString("\n") { "• " + (restrictionNames[it] ?: it) }
    fun date(ms: Long) = fmt(ms)
}

/** Last 200 error lines (codes only, no message content), kept on this device. */
object DiagLog {
    private var file: File? = null
    fun init(ctx: Context) { file = File(ctx.filesDir, "diag.log") }
    @Synchronized fun add(line: String) {
        val f = file ?: return
        val lines = (runCatching { f.readLines() }.getOrDefault(emptyList()) + (SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()) + " " + line.take(300))).takeLast(200)
        runCatching { f.writeText(lines.joinToString("\n")) }
    }
    @Synchronized fun recent(): List<String> = runCatching { file?.readLines() }.getOrNull()?.filter { it.isNotBlank() } ?: emptyList()
    fun wipe() { runCatching { file?.delete() } }
}

/** Crash records: our own uncaught exceptions plus the system's recent exit reasons (crash, ANR, native). */
object CrashLog {
    private var dir: File? = null
    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "crashes").apply { mkdirs() }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val files = dir!!.listFiles()?.sortedBy { it.name } ?: emptyList()
                files.dropLast(2).forEach { it.delete() }
                File(dir, "${System.currentTimeMillis()}.txt").writeText(("thread=${t.name}\n" + e.stackTraceToString()).take(60_000))
            }
            prev?.uncaughtException(t, e)
        }
    }
    fun recent(ctx: Context): List<String> {
        val own = dir?.listFiles()?.sortedByDescending { it.name }?.take(3)?.mapNotNull { runCatching { it.readText() }.getOrNull() } ?: emptyList()
        val sys = if (Build.VERSION.SDK_INT >= 30) runCatching {
            ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
                .filter { it.reason in listOf(4, 5, 6) }   // REASON_CRASH, REASON_CRASH_NATIVE, REASON_ANR
                .map { "exit reason=${it.reason} at=${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(it.timestamp))} ${it.description ?: ""}" }
        }.getOrDefault(emptyList()) else emptyList()
        return own + sys
    }
}

/** SHA-256 of ANDROID_ID (per app signing key and device; survives reinstall, resets on factory reset). */
object DeviceId {
    @SuppressLint("HardwareIds")
    fun hash(ctx: Context): String {
        val id = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        return Prim.sha256("ProjectM device v1|".toByteArray(), id.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

data class Notice(val id: Long, val kind: String, val text: String, val reportId: String?, val ts: Long)
data class SentReport(val id: String, val kind: String, val text: String, val target: String?, val category: String?, val ts: Long, val replyKey: ByteArray,
                      val status: String? = null)   // 1.8.1: new | progress | solved | rejected | closed (null = "new")

/** 1.8.1: how a report's status reads to the user. */
object ReportStatus {
    val known = setOf("new", "progress", "solved", "rejected", "closed")
    fun name(s: String?) = when (s) { "progress" -> "قيد العمل"; "solved" -> "تم الحل"; "rejected" -> "مرفوض"; "closed" -> "مغلق"; else -> "جديد" }
    fun icon(s: String?) = when (s) { "progress" -> "◔"; "solved" -> "✓"; "rejected" -> "✕"; "closed" -> "■"; else -> "•" }
    fun color(s: String?) = when (s) { "progress" -> 0xFFFF9500; "solved" -> 0xFF34C759; "rejected" -> 0xFFFF3B30; "closed" -> 0xFF8E8E93; else -> 0xFF0A84FF }
    fun line(s: String) = "تم تحديث حالة بلاغك: " + name(s)
}

/** Exactly what a report contains, shown field by field before sending. */
class ReportDraft(val kind: String, val text: String, val target: String?, val category: String?,
                  val fields: List<Pair<String, String>>, val log: List<String>, val crashes: List<String>, val images: List<ByteArray>) {
    val replyKey: ByteArray = X25519.newPrivateKey()
}

class Support(private val ctx: Context, private val store: Store, private val api: () -> Api?, private val me: () -> String?,
              private val online: () -> Boolean, private val cellular: () -> Boolean) {
    val notices = MutableStateFlow<List<Notice>>(emptyList())
    val sent = MutableStateFlow<List<SentReport>>(emptyList())
    val seen = MutableStateFlow(0L)
    val blocked = MutableStateFlow<String?>(null)
    val blockedBanned = MutableStateFlow(false)
    val restrictions = MutableStateFlow<String?>(null)
    val restrictionsAlert = MutableStateFlow(false)
    val mustRename = MutableStateFlow(false)
    val unread get() = notices.value.count { it.id > seen.value }

    init { load() }

    private fun load() {
        store.readObject("support")?.let { o ->
            seen.value = o["seen"]?.jsonPrimitive?.longOrNull ?: 0
            notices.value = o["notices"]?.jsonArray?.mapNotNull { runCatching { val n = it.jsonObject
                Notice(n["id"]!!.jsonPrimitive.long, n["kind"]!!.jsonPrimitive.content, n["text"]!!.jsonPrimitive.content,
                    n["reportId"]?.jsonPrimitive?.contentOrNull, n["ts"]!!.jsonPrimitive.long) }.getOrNull() } ?: emptyList()
            sent.value = o["sent"]?.jsonArray?.mapNotNull { runCatching { val r = it.jsonObject
                SentReport(r["id"]!!.jsonPrimitive.content, r["kind"]!!.jsonPrimitive.content, r["text"]!!.jsonPrimitive.content,
                    r["target"]?.jsonPrimitive?.contentOrNull, r["category"]?.jsonPrimitive?.contentOrNull, r["ts"]!!.jsonPrimitive.long,
                    Prim.unb64(r["key"]!!.jsonPrimitive.content), r["status"]?.jsonPrimitive?.contentOrNull) }.getOrNull() } ?: emptyList()
        }
    }
    private fun save() {
        store.write("support", buildJsonObject {
            put("seen", seen.value)
            put("notices", buildJsonArray { notices.value.forEach { n -> add(buildJsonObject {
                put("id", n.id); put("kind", n.kind); put("text", n.text); n.reportId?.let { put("reportId", it) }; put("ts", n.ts) }) } })
            put("sent", buildJsonArray { sent.value.forEach { r -> add(buildJsonObject {
                put("id", r.id); put("kind", r.kind); put("text", r.text); r.target?.let { put("target", it) }
                r.category?.let { put("category", it) }; put("ts", r.ts); put("key", Prim.b64(r.replyKey)); r.status?.let { put("status", it) } }) } })
        })
    }
    fun reset() {
        notices.value = emptyList(); sent.value = emptyList(); seen.value = 0
        blocked.value = null; restrictions.value = null; mustRename.value = false
        DiagLog.wipe()
    }
    fun markSeen() { seen.value = notices.value.maxOfOrNull { it.id } ?: seen.value; save() }

    fun draft(kind: String, text: String, target: String?, category: String?, includeLog: Boolean, images: List<ByteArray>): ReportDraft {
        val f = mutableListOf(
            "المُبلِّغ" to "@" + (me() ?: ""),
            "الجهاز" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "النظام" to "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            "نسخة التطبيق" to "${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
            "الاتصال" to if (!online()) "غير متصل" else if (cellular()) "بيانات الجوال" else "Wi-Fi",
            "اللغة والمنطقة" to Locale.getDefault().toLanguageTag() + " · " + java.util.TimeZone.getDefault().id)
        if (target != null) f.add(1, "الحساب المُبلَّغ عنه" to "@$target")
        if (category != null) f.add(0, SupportText.category to category)
        return ReportDraft(kind, text, target, category, f, if (includeLog) DiagLog.recent() else emptyList(),
            if (includeLog) CrashLog.recent(ctx) else emptyList(), images)
    }

    /** Seals on this phone to the developer's public key; the server stores ciphertext only. Returns an error text or null. */
    suspend fun send(d: ReportDraft): String? {
        val a = api() ?: return "غير متصل."
        return try {
            val info = a.request("GET", "v1/admin/info")
            val box = info["boxPub"]?.jsonPrimitive?.contentOrNull ?: return SupportText.notEnrolled
            val payload = buildJsonObject {
                put("v", 1); put("kind", d.kind); put("text", d.text)
                d.category?.let { put("category", it) }; d.target?.let { put("target", it) }
                put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                put("system", "Android ${Build.VERSION.RELEASE}"); put("sentAt", System.currentTimeMillis() / 1000.0)
                put("fields", buildJsonArray { d.fields.forEach { (k, v) -> add(buildJsonObject { put("k", k); put("v", v) }) } })
                put("log", buildJsonArray { d.log.forEach { add(it) } })
                put("crashes", buildJsonArray { d.crashes.forEach { add(it) } })
                d.images.firstOrNull()?.let { put("screenshot", Prim.b64(it)) }
                if (d.images.isNotEmpty()) put("screenshots", buildJsonArray { d.images.forEach { add(Prim.b64(it)) } })
                put("replyPub", Prim.b64(X25519.publicKey(d.replyKey)))
            }
            val sealed = Hpke.seal(payload.toString().toByteArray(), Prim.unb64(box), Hpke.REPORT_INFO)
            if (sealed.size * 4 / 3 > 2 * 1024 * 1024) return SupportText.tooLarge
            val r = a.request("POST", "v1/reports", buildJsonObject {
                put("kind", d.kind); put("sealed", Prim.b64(sealed)); d.target?.let { put("target", it) }
            })
            val id = r["id"]?.jsonPrimitive?.contentOrNull ?: return "تعذّر الإرسال."
            sent.value = listOf(SentReport(id, d.kind, d.text, d.target, d.category, System.currentTimeMillis(), d.replyKey)) + sent.value
            save(); null
        } catch (e: ApiException) { e.arabic } catch (e: Exception) { "تعذّر إرسال البلاغ." }
    }

    suspend fun fetchNotices() {
        val a = api() ?: return
        val since = notices.value.maxOfOrNull { it.id } ?: 0
        val list = runCatching { a.request("GET", "v1/notices?since=$since")["notices"]?.jsonArray }.getOrNull() ?: return
        var changed = false
        for (e in list) {
            val n = e.jsonObject
            val id = n["id"]?.jsonPrimitive?.longOrNull ?: continue
            if (notices.value.any { it.id == id }) continue
            val kind = n["kind"]?.jsonPrimitive?.contentOrNull ?: continue
            val reportId = n["reportId"]?.jsonPrimitive?.contentOrNull
            if (kind == "status") {
                // 1.8.1: only reports sent from this install; the line is kept as a notice so the timeline shows it
                val st = n["status"]?.jsonPrimitive?.contentOrNull ?: continue
                if (st !in ReportStatus.known || sent.value.none { it.id == reportId }) continue
                sent.value = sent.value.map { if (it.id == reportId) it.copy(status = st) else it }
                notices.value = notices.value + Notice(id, kind, ReportStatus.line(st), reportId, n["ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis())
                changed = true; continue
            }
            val text = if (kind == "reply") {
                val key = sent.value.firstOrNull { it.id == reportId }?.replyKey ?: continue
                runCatching { String(Hpke.open(Prim.unb64(n["sealed"]!!.jsonPrimitive.content), key, Hpke.REPLY_INFO)) }.getOrNull() ?: continue
            } else n["text"]?.jsonPrimitive?.contentOrNull ?: continue
            notices.value = notices.value + Notice(id, kind, text, reportId, n["ts"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis())
            changed = true
        }
        if (changed) save()
    }

    /** 1.8.1: current status of this phone's own reports (the server only returns the caller's). */
    suspend fun fetchStatuses() {
        val a = api() ?: return
        if (sent.value.isEmpty()) return
        val list = runCatching { a.request("GET", "v1/reports/mine")["reports"]?.jsonArray }.getOrNull() ?: return
        val m = list.mapNotNull { e -> val o = e.jsonObject
            val id = o["id"]?.jsonPrimitive?.contentOrNull; val st = o["status"]?.jsonPrimitive?.contentOrNull
            if (id != null && st != null && st in ReportStatus.known) id to st else null }.toMap()
        val next = sent.value.map { r -> m[r.id]?.takeIf { it != r.status }?.let { r.copy(status = it) } ?: r }
        if (next != sent.value) { sent.value = next; save() }
    }

    /** /v1/account: forced rename and restrictions. A 403 here means suspended or banned. */
    suspend fun checkAccount() {
        val a = api() ?: return
        try {
            val j = a.request("GET", "v1/account")
            blocked.value = null
            mustRename.value = j["mustRename"]?.jsonPrimitive?.booleanOrNull ?: false
            setRestrictions(j["restrictions"] as? JsonObject)
        } catch (e: ApiException) { setBlocked(e) }
    }
    fun setBlocked(e: ApiException) {
        val msg = SupportText.blocked(e.code, e.until, e.reason) ?: return
        blockedBanned.value = e.code == "banned"
        blocked.value = msg
    }
    fun setRestrictions(r: JsonObject?) {
        val flags = (r?.get("flags") as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
        val until = r?.get("until")?.jsonPrimitive?.longOrNull
        val text = if (flags.isEmpty()) null else SupportText.restrictions(flags, until)
        if (text != restrictions.value) { restrictions.value = text; restrictionsAlert.value = text != null }
    }
}
