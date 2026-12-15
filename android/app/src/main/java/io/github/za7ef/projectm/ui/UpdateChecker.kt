// Copyright © 2026 za7ef
// In-app updater. Looks for the newest Android release on GitHub (tags "android-vX-bN"), downloads its
// ProjectM-*.apk, checks the SHA-256 GitHub publishes for the asset and that the APK is signed with the same
// certificate as the installed app, then installs it with PackageInstaller. Talks only to GitHub and sends
// nothing about the account. Framework APIs only (HttpURLConnection, MessageDigest, PackageInstaller).
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.za7ef.projectm.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(val version: String, val build: Int, val notes: String, val url: String,
                      val apkUrl: String = "", val sha256: String = "", val size: Long = 0) {
    fun toJson() = buildJsonObject {
        put("version", version); put("build", build); put("notes", notes); put("url", url)
        put("apkUrl", apkUrl); put("sha256", sha256); put("size", size)
    }
    companion object {
        fun from(o: JsonObject?): UpdateInfo? = runCatching {
            o ?: return null
            UpdateInfo(o["version"]!!.jsonPrimitive.content, o["build"]!!.jsonPrimitive.int, o["notes"]?.jsonPrimitive?.contentOrNull ?: "",
                o["url"]!!.jsonPrimitive.content, o["apkUrl"]?.jsonPrimitive?.contentOrNull ?: "",
                o["sha256"]?.jsonPrimitive?.contentOrNull ?: "", o["size"]?.jsonPrimitive?.longOrNull ?: 0)
        }.getOrNull()
    }
}

object UpdateChecker {
    const val REPO = "za7ef/project-m"
    const val DEVELOPER_URL = "https://github.com/za7ef"
    // 1.7: was 6 h, so a check made just before a release hid it for hours (1.6.2 never showed)
    private const val INTERVAL_MS = 20 * 60 * 1000L
    private val TAG = Regex("""^android-v([0-9]+(?:\.[0-9]+)*)-b([0-9]+)$""")
    private const val PREFS = "pm.update"

    /** Shared so the tab badge, the chats banner and Settings agree. */
    val available = mutableStateOf<UpdateInfo?>(null)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** On launch: at most one request every 6 hours; otherwise the last answer (still newer than this build). */
    suspend fun checkOnLaunch(ctx: Context): UpdateInfo? {
        if (BuildConfig.STORE) return null // store builds are updated by the store only
        val p = prefs(ctx)
        // a downloaded APK is only needed until it is installed
        withContext(Dispatchers.IO) { File(ctx.cacheDir, "update").deleteRecursively() }
        val cached = p.getString("last", null)?.let { runCatching { UpdateInfo.from(Json.parseToJsonElement(it).jsonObject) }.getOrNull() }
            ?.takeIf { it.build > BuildConfig.VERSION_CODE }
        if (System.currentTimeMillis() - p.getLong("checkedAt", 0) < INTERVAL_MS) { available.value = cached; return cached }
        return check(ctx).getOrNull() ?: cached.also { available.value = it }
    }

    /** Asks GitHub now. Failure → Arabic message. Success with null → already up to date. */
    suspend fun check(ctx: Context): Result<UpdateInfo?> = if (BuildConfig.STORE) Result.success(null) else withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("https://api.github.com/repos/$REPO/releases?per_page=20").openConnection() as HttpURLConnection
            c.setRequestProperty("accept", "application/vnd.github+json")
            c.setRequestProperty("user-agent", "ProjectM-Android")
            c.connectTimeout = 15_000; c.readTimeout = 15_000
            try {
                if (c.responseCode == 403 || c.responseCode == 429) throw UpdateError(L.s(R.string.s0478))
                if (c.responseCode != 200) throw UpdateError(L.s(R.string.s0527, c.responseCode))
                val arr = Json.parseToJsonElement(c.inputStream.readBytes().decodeToString()).jsonArray
                var best: UpdateInfo? = null
                for (e in arr) {
                    val r = e.jsonObject
                    if (r["draft"]?.jsonPrimitive?.booleanOrNull == true) continue
                    val m = TAG.find(r["tag_name"]?.jsonPrimitive?.contentOrNull ?: "") ?: continue
                    val build = m.groupValues[2].toIntOrNull() ?: continue
                    if (build <= BuildConfig.VERSION_CODE || (best != null && build <= best.build)) continue
                    val asset = r["assets"]?.jsonArray?.map { it.jsonObject }?.firstOrNull {
                        val n = it["name"]?.jsonPrimitive?.contentOrNull ?: ""
                        n.startsWith("ProjectM-") && n.endsWith(".apk")
                    } ?: continue
                    val digest = asset["digest"]?.jsonPrimitive?.contentOrNull?.removePrefix("sha256:")?.lowercase() ?: ""
                    best = UpdateInfo(m.groupValues[1], build, r["body"]?.jsonPrimitive?.contentOrNull ?: "",
                        r["html_url"]?.jsonPrimitive?.contentOrNull ?: "https://github.com/$REPO/releases",
                        asset["browser_download_url"]!!.jsonPrimitive.content, digest, asset["size"]?.jsonPrimitive?.longOrNull ?: 0)
                }
                prefs(ctx).edit().putLong("checkedAt", System.currentTimeMillis())
                    .putString("last", best?.toJson()?.toString()).apply()
                available.value = best
                best
            } catch (e: UpdateError) { throw e
            } catch (e: Exception) { throw UpdateError(L.s(R.string.s0521))
            } finally { c.disconnect() }
        }
    }

    /** «لاحقًا»: the sheet doesn't open by itself again for this build (the badge and banner stay). */
    fun dismiss(ctx: Context, build: Int) = prefs(ctx).edit().putInt("dismissed", build).apply()
    fun dismissed(ctx: Context, build: Int) = prefs(ctx).getInt("dismissed", 0) >= build
}

class UpdateError(msg: String) : Exception(msg)

/** Download → SHA-256 → signing certificate → PackageInstaller. */
object Updater {
    const val ACTION = "io.github.za7ef.projectm.UPDATE_STATUS"
    @Volatile var sessionId = -2

    suspend fun download(ctx: Context, u: UpdateInfo, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        if (u.apkUrl.isEmpty()) throw UpdateError(L.s(R.string.s0860))
        if (u.sha256.length != 64) throw UpdateError(L.s(R.string.s0829))
        val dir = File(ctx.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val f = File(dir, "ProjectM-${u.build}.apk")
        try {
            var url = URL(u.apkUrl)
            var c: HttpURLConnection
            var hops = 0
            // GitHub redirects to its download host
            while (true) {
                c = url.openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.setRequestProperty("user-agent", "ProjectM-Android")
                c.connectTimeout = 15_000; c.readTimeout = 30_000
                val code = c.responseCode
                if (code in 300..399 && hops++ < 5) {
                    url = URL(url, c.getHeaderField("location") ?: throw UpdateError(L.s(R.string.s0548)))
                    if (url.protocol != "https") throw UpdateError(L.s(R.string.s0548))
                    c.disconnect(); continue
                }
                if (code != 200) throw UpdateError(L.s(R.string.s0547, code))
                break
            }
            val total = c.contentLengthLong.takeIf { it > 0 } ?: u.size
            val md = MessageDigest.getInstance("SHA-256")
            c.inputStream.use { inp ->
                f.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L; var n: Int
                    while (inp.read(buf).also { n = it } >= 0) {
                        out.write(buf, 0, n); md.update(buf, 0, n); done += n
                        if (total > 0) progress((done.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
            c.disconnect()
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            if (hex != u.sha256) throw UpdateError(L.s(R.string.s0413))
            verifySigner(ctx, f)
            f
        } catch (e: UpdateError) { f.delete(); throw e
        } catch (e: Exception) { f.delete(); throw UpdateError(L.s(R.string.s0452)) }
    }

    @Suppress("DEPRECATION")
    private fun certs(info: android.content.pm.PackageInfo?): Set<String>? {
        val s = info?.signingInfo ?: return null
        val list = if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory
        return list?.map { sig -> MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) } }?.toSet()
    }

    /** The APK must be this app, newer, and signed with the same certificate as the installed copy. */
    private fun verifySigner(ctx: Context, f: File) {
        val pm = ctx.packageManager
        val apk = pm.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: throw UpdateError(L.s(R.string.s0995))
        if (apk.packageName != ctx.packageName) throw UpdateError(L.s(R.string.s0998))
        if (apk.longVersionCode <= BuildConfig.VERSION_CODE) throw UpdateError(L.s(R.string.s0997))
        val mine = certs(pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES))
        val theirs = certs(apk)
        // the newest cert of the installed app must be among the update's (history covers a key rotation)
        if (mine.isNullOrEmpty() || theirs.isNullOrEmpty() || mine.none { it in theirs })
            throw UpdateError(L.s(R.string.s0611))
    }

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    fun openInstallSettings(ctx: Context) {
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Streams the verified APK into a PackageInstaller session; the result arrives as an [ACTION] broadcast. */
    suspend fun install(ctx: Context, f: File) = withContext(Dispatchers.IO) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        sessionId = id
        pi.openSession(id).use { s ->
            s.openWrite("base.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val intent = Intent(ACTION).setPackage(ctx.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
        }
    }

    fun statusMessage(status: Int, msg: String?): String = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> L.s(R.string.s0107)
        PackageInstaller.STATUS_FAILURE_BLOCKED -> L.s(R.string.s1004)
        PackageInstaller.STATUS_FAILURE_CONFLICT -> L.s(R.string.s0505)
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> L.s(R.string.s0281)
        PackageInstaller.STATUS_FAILURE_INVALID -> L.s(R.string.s0996)
        PackageInstaller.STATUS_FAILURE_STORAGE -> L.s(R.string.s0839)
        else -> L.s(R.string.s0533) + (msg?.let { " ($it)" } ?: "")
    }
}

private sealed interface Step {
    data object Idle : Step
    data class Downloading(val p: Float) : Step
    data object Installing : Step
    data class Failed(val msg: String) : Step
    data object NeedsPermission : Step
}

/** Glass sheet «تحديث متوفر»: version, release notes, «تحديث» / «لاحقًا», progress and Arabic errors. */
@Composable
fun UpdateSheet(u: UpdateInfo, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<Step>(Step.Idle) }
    // install result (confirm dialog when the system needs the user, success, or failure)
    DisposableEffect(Unit) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != Updater.sessionId) return
                when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        // 1.9.19: confirm screen of this app's own install session
                        @Suppress("DEPRECATION")
                        val confirm: Intent? = i.getParcelableExtra(Intent.EXTRA_INTENT)
                        if (confirm != null) {
                            confirm.removeFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                            runCatching { ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        }
                    }
                    PackageInstaller.STATUS_SUCCESS -> step = Step.Idle   // the app restarts as the new version
                    else -> step = Step.Failed(Updater.statusMessage(st, i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)))
                }
            }
        }
        val filter = IntentFilter(Updater.ACTION)
        // 1.9.19: same receiver flags on every API level
        androidx.core.content.ContextCompat.registerReceiver(ctx, r, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { runCatching { ctx.unregisterReceiver(r) } }
    }
    // back from «install unknown apps»: continue if it is now allowed
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME && step == Step.NeedsPermission && Updater.canInstall(ctx)) step = Step.Idle
        }
        lifecycle.lifecycle.addObserver(o)
        onDispose { lifecycle.lifecycle.removeObserver(o) }
    }
    fun go() {
        if (!Updater.canInstall(ctx)) { step = Step.NeedsPermission; return }
        step = Step.Downloading(0f)
        scope.launch {
            try {
                val f = Updater.download(ctx, u) { p -> scope.launch(Dispatchers.Main) { if (step is Step.Downloading) step = Step.Downloading(p) } }
                step = Step.Installing
                Updater.install(ctx, f)
            } catch (e: UpdateError) { step = Step.Failed(e.message ?: L.s(R.string.s0519))
            } catch (e: Exception) { step = Step.Failed(L.s(R.string.s0533)) }
        }
    }
    val busy = step is Step.Downloading || step == Step.Installing
    ModalBottomSheet({ if (!busy) onDismiss() }, containerColor = GlassSheet.color, shape = GlassSheet.shape) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(L.s(R.string.s0481), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(L.s(R.string.s0259, u.version, u.build), color = PM.secondary, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
            Text(L.s(R.string.s0368, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), color = PM.tertiary, fontSize = 13.sp)
            if (u.notes.isNotBlank()) Column(Modifier.padding(top = 16.dp).fillMaxWidth().heightIn(max = 280.dp)
                .background26().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Text(u.notes.replace("\r", "").replace(Regex("(?m)^#+\\s*"), "").replace("**", ""), fontSize = 15.sp)
            }
            Spacer(Modifier.height(16.dp))
            when (val s = step) {
                is Step.Downloading -> {
                    LinearProgressIndicator({ s.p }, Modifier.fillMaxWidth().height(6.dp), color = PM.accent, trackColor = Color.White.copy(alpha = 0.15f))
                    Text(L.s(R.string.s0637, (s.p * 100).toInt()), color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                }
                Step.Installing -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp), color = PM.accent, trackColor = Color.White.copy(alpha = 0.15f))
                    Text(L.s(R.string.s0590), color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                }
                Step.NeedsPermission -> {
                    Text(L.s(R.string.s0214), color = PM.secondary, fontSize = 14.sp,
                        textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    SheetButton(L.s(R.string.s0779), primary = true) { Updater.openInstallSettings(ctx) }
                    SheetButton(L.s(R.string.s0864)) { UpdateChecker.dismiss(ctx, u.build); onDismiss() }
                }
                else -> {
                    if (s is Step.Failed) Text(s.msg, color = PM.danger, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = 12.dp))
                    SheetButton(if (s is Step.Failed) L.s(R.string.s0145) else L.s(R.string.s0479), primary = true) { go() }
                    SheetButton(L.s(R.string.s0864)) { UpdateChecker.dismiss(ctx, u.build); onDismiss() }
                }
            }
        }
    }
}

@Composable
private fun SheetButton(title: String, primary: Boolean = false, onClick: () -> Unit) {
    Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(50.dp)
        .then(if (primary) Modifier.background26(PM.accent) else Modifier.glass(RoundedCornerShape(50)))
        .clip(RoundedCornerShape(50)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun Modifier.background26(c: Color = Color.White.copy(alpha = 0.08f)) = this.clip(RoundedCornerShape(26.dp)).background(c)
