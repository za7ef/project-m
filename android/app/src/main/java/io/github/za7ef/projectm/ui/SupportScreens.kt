// Copyright © 2026 za7ef
// Android 1.8: «الإبلاغ عن مشكلة» / «الإبلاغ عن مستخدم», the review screen that shows exactly what is sent,
// «رسائل Project M» (announcements + encrypted replies), and the account-state dialogs. Strings: core/SupportText.
package io.github.za7ef.projectm.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.Notice
import io.github.za7ef.projectm.core.ReportDraft
import io.github.za7ef.projectm.core.ReportStatus
import io.github.za7ef.projectm.core.SentReport
import io.github.za7ef.projectm.core.SupportText as T
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Shrinks a picked image to 1280 px and JPEG q55, so four of them fit the 2 MB sealed report. */
private fun shrink(ctx: android.content.Context, uri: Uri): ByteArray? = runCatching {
    val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, _, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val scale = minOf(1f, 1280f / maxOf(src.width, src.height))
    val bmp = if (scale < 1f) Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true) else src
    ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 55, it) }.toByteArray()
}.getOrNull()

@Composable
private fun MultiLineField(value: String, hint: String, minHeight: Int = 120, onChange: (String) -> Unit) {
    BasicTextField(value, onChange, textStyle = TextStyle(color = PM.text, fontSize = 17.sp),
        cursorBrush = SolidColor(PM.accent), modifier = Modifier.fillMaxWidth().heightIn(min = minHeight.dp).padding(horizontal = 20.dp, vertical = 14.dp),
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, color = PM.tertiary, fontSize = 17.sp); inner() } })
}

/** kind = "problem" | "user"; target = reported handle for "user". */
@Composable
fun ReportFormPage(core: Core, kind: String, target: String?, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<String?>(null) }
    var includeLog by remember { mutableStateOf(true) }
    var images by remember { mutableStateOf<List<ByteArray>>(emptyList()) }
    var draft by remember { mutableStateOf<ReportDraft?>(null) }
    val user = kind == "user"
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { uris ->
        if (uris.isNotEmpty()) scope.launch { images = withContext(Dispatchers.IO) { uris.take(4).mapNotNull { shrink(ctx, it) } } }
    }
    draft?.let { d ->
        BackHandler { draft = null }
        ReportPreviewPage(core, d, back = { draft = null }, done = back)
        return
    }
    val ready = text.trim().length >= 3 && (!user || category != null)
    ListPage(if (user) T.reportUser else T.reportProblem, back) {
        if (user) item {
            IOSHeader(T.category)
            IOSCard(top = 0) {
                T.categories.forEach { c ->
                    IOSRow(c, value = if (category == c) "✓" else null, color = if (category == c) PM.accent else PM.text) { category = c }
                }
            }
        }
        item {
            IOSHeader(if (user) T.userHeader else T.problemHeader)
            IOSCard(top = 0) { MultiLineField(text, if (user) T.userHint else T.problemHint) { text = it.take(4000) } }
            if (user) IOSFooter(T.userFooter)
        }
        item {
            IOSCard(top = 24) {
                IOSRow(if (images.isEmpty()) T.attach else "${T.images} (${images.size})", PMIcon.photo, chevron = true) {
                    pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                if (images.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        images.forEach { b -> BitmapFactory.decodeByteArray(b, 0, b.size)?.let {
                            Image(it.asImageBitmap(), null, Modifier.height(110.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Fit) } }
                    }
                    IOSRow(T.removeImages, color = PM.danger) { images = emptyList() }
                }
                if (!user) IOSRow(T.includeLog, toggle = includeLog, onToggle = { includeLog = it }) { includeLog = !includeLog }
            }
            if (!user) IOSFooter(T.logFooter)
        }
        item {
            IOSCard(top = 24) {
                IOSRow(T.review, color = if (ready) PM.accent else PM.tertiary, onClick = if (ready) ({
                    draft = core.support.draft(kind, text.trim(), target, category, !user && includeLog, images)
                }) else null)
            }
        }
    }
}

@Composable
private fun ReportPreviewPage(core: Core, d: ReportDraft, back: () -> Unit, done: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    ListPage(T.reviewTitle, back) {
        item {
            IOSHeader(if (d.kind == "user") T.userHeader else T.problemHeader)
            IOSCard(top = 0) { Text(d.text, fontSize = 17.sp, modifier = Modifier.padding(20.dp)) }
        }
        item {
            IOSHeader(T.autoFields)
            IOSCard(top = 0) {
                d.fields.forEach { (k, v) -> IOSRow(k, value = v) }
                IOSRow(T.replyKey, value = T.replyKeyValue)
            }
        }
        if (d.images.isNotEmpty()) item {
            IOSHeader("${T.images} (${d.images.size})")
            IOSCard(top = 0) {
                d.images.forEach { b -> BitmapFactory.decodeByteArray(b, 0, b.size)?.let {
                    Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 260.dp).padding(8.dp), contentScale = ContentScale.Fit) } }
            }
        }
        if (d.kind == "problem") item {
            IOSHeader(if (d.log.isEmpty()) T.noLog else "${T.log} (${d.log.size})")
            if (d.log.isNotEmpty()) IOSCard(top = 0) {
                Text(d.log.joinToString("\n"), fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                    style = TextStyle(textDirection = TextDirection.Ltr), modifier = Modifier.padding(14.dp))
            }
            if (d.crashes.isNotEmpty()) {
                IOSHeader("${T.crashes} (${d.crashes.size})")
                IOSCard(top = 0) { d.crashes.forEach { Text(it.take(1500), fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                    style = TextStyle(textDirection = TextDirection.Ltr), modifier = Modifier.padding(12.dp)) } }
            }
        }
        item {
            IOSFooter(T.encryptedNote)
            err?.let { Text(it, color = PM.danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 36.dp, vertical = 6.dp)) }
            IOSCard(top = 16) {
                IOSRow(if (busy) "…" else T.send, color = if (busy) PM.tertiary else PM.accent, onClick = if (busy) null else ({
                    busy = true; err = null
                    scope.launch {
                        val e = core.support.send(d); busy = false
                        if (e == null) { Toast.makeText(ctx, T.sent, Toast.LENGTH_LONG).show(); done() } else err = e
                    }
                }))
            }
        }
    }
}

@Composable
fun NoticesPage(core: Core, back: () -> Unit) {
    val notices by core.support.notices.collectAsStateWithLifecycle()
    val sent by core.support.sent.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { core.support.fetchNotices(); core.support.fetchStatuses(); core.support.markSeen() }
    LaunchedEffect(notices.size) { core.support.markSeen() }
    ListPage(T.notices, back) {
        if (notices.isEmpty() && sent.isEmpty()) item { IOSFooter(T.noNotices) }
        // newest first: announcements, replies, status lines and your own reports in one timeline
        val rows: List<Pair<Long, Any>> = notices.map { it.ts to it } + sent.map { it.ts to it }
        rows.sortedByDescending { it.first }.forEach { (_, row) ->
            item {
                when {
                    row is Notice && row.kind == "status" -> Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
                        // 1.8.1: a small system line
                        Text("ⓘ " + row.text, color = PM.secondary, fontSize = 12.sp,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(PM.secondary.copy(alpha = 0.12f)).padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                    row is Notice -> IOSCard(top = 14) {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                            Text(if (row.kind == "reply") T.replyTo else T.announcement, color = PM.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            // 1.8.1: which report this reply answers
                            if (row.kind == "reply") sent.firstOrNull { it.id == row.reportId }?.let { r ->
                                Row(Modifier.padding(top = 6.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(PM.accent.copy(alpha = 0.12f))) {
                                    Box(Modifier.width(3.dp).height(40.dp).background(PM.accent))
                                    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                                        Text(T.yourReport + (r.target?.let { t -> " · @$t" } ?: ""), color = PM.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        Text(r.text.lineSequence().firstOrNull() ?: "", color = PM.secondary, fontSize = 12.sp, maxLines = 2)
                                    }
                                }
                            }
                            Text(row.text, fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
                            Text(T.date(row.ts), color = PM.secondary, fontSize = 12.sp)
                        }
                    }
                    row is SentReport -> IOSCard(top = 14) {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp)) {
                            Text(T.yourReport + (row.target?.let { t -> " · @$t" } ?: "") + (row.category?.let { c -> " · $c" } ?: ""),
                                color = PM.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(row.text, fontSize = 16.sp, modifier = Modifier.padding(vertical = 4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(T.date(row.ts), color = PM.secondary, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                // 1.8.1: the report's current status, like delivery ticks
                                val c = androidx.compose.ui.graphics.Color(ReportStatus.color(row.status))
                                Text(ReportStatus.icon(row.status) + " " + ReportStatus.name(row.status), color = c, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.15f)).padding(horizontal = 8.dp, vertical = 3.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Mounted once over the whole app: blocked account, new restrictions, and the forced (non-dismissible) handle change. */
@Composable
fun AccountStateOverlay(core: Core) {
    val blocked by core.support.blocked.collectAsStateWithLifecycle()
    val banned by core.support.blockedBanned.collectAsStateWithLifecycle()
    val note by core.support.restrictions.collectAsStateWithLifecycle()
    val alert by core.support.restrictionsAlert.collectAsStateWithLifecycle()
    val rename by core.support.mustRename.collectAsStateWithLifecycle()
    if (rename && blocked == null) {
        Dialog({}, DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(PM.bg)) {
                Column {
                    Text(T.renameTitle, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 60.dp))
                    Text(T.renameBody, color = PM.secondary, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                    Box(Modifier.weight(1f)) { HandleChangePage(core) {} }
                }
            }
        }
    }
    blocked?.let { msg ->
        GlassAlertDialog(onDismissRequest = { core.support.blocked.value = null },
            title = { Text(if (banned) T.bannedTitle else T.blockedTitle) }, text = { Text(msg) },
            confirmButton = { TextButton({ core.support.blocked.value = null }) { Text(T.ok) } })
    }
    if (alert && note != null) {
        GlassAlertDialog(onDismissRequest = { core.support.restrictionsAlert.value = false },
            title = { Text(T.restrictionsTitle) }, text = { Text(note ?: "") },
            confirmButton = { TextButton({ core.support.restrictionsAlert.value = false }) { Text(T.ok) } })
    }
}
