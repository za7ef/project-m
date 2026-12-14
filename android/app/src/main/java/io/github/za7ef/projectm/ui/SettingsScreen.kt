// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.BuildConfig
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.data.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private enum class Page { main, profile, backup, about, terms, privacy, licenses }

@Composable
fun SettingsScreen(core: Core, update: UpdateInfo?) {
    var page by rememberSaveable { mutableStateOf(Page.main) }
    if (page != Page.main) BackHandler { page = if (page == Page.terms || page == Page.privacy || page == Page.licenses) Page.about else Page.main }
    when (page) {
        Page.main -> SettingsMain(core, update) { page = it }
        Page.profile -> ProfilePage(core) { page = Page.main }
        Page.backup -> BackupPage(core) { page = Page.main }
        Page.about -> AboutPage(update, { page = Page.main }) { page = it }
        Page.terms -> PolicyScreen(PolicyKind.terms) { page = Page.about }
        Page.privacy -> PolicyScreen(PolicyKind.privacy) { page = Page.about }
        Page.licenses -> LicensesPage { page = Page.about }
    }
}

@Composable
private fun SettingsMain(core: Core, update: UpdateInfo?, go: (Page) -> Unit) {
    val me by core.me.collectAsStateWithLifecycle()
    val profiles by core.profiles.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var confirm by remember { mutableStateOf<String?>(null) }
    val user = me ?: return
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = tabListPadding()) {
            item { LargeTitle(Tab.settings.title) }
            // iOS SettingsView order: profile card, الهوية, الحساب, (Android) الاتصال, المحادثات, الأمان, about + policies, logout, delete
            item {
                val connected by core.connected.collectAsStateWithLifecycle()
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(26.dp)).background(PM.surface)
                    .clickable { go(Page.profile) }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(core, user, 60.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(profiles[user]?.name?.takeIf { it.isNotBlank() } ?: user, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Text("@$user", color = PM.secondary, fontSize = 14.sp)
                        profiles[user]?.status?.takeIf { it.isNotBlank() }?.let { Text(it, color = PM.secondary, fontSize = 13.sp, maxLines = 1) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Glyph(if (connected) PMIcon.check else PMIcon.close, if (connected) Color(0xFF30D158) else PM.secondary, Modifier.size(13.dp))
                            Text(if (connected) " متصل" else " غير متصل", color = if (connected) Color(0xFF30D158) else PM.secondary, fontSize = 13.sp)
                        }
                    }
                    Glyph(PMIcon.chevronSmall, PM.tertiary, Modifier.size(15.dp))
                }
                Footer("اضغط لتعديل الصورة واللقب والحالة.")
            }
            if (update != null) item { UpdateBanner(update) }
            item { SectionTitle("الهوية") }
            item {
                Group { SRow("المعرّف العام", value = "@$user", icon = PMIcon.contacts) {} }
                Footer("المعرّف يبحث به الآخرون لإضافتك.")
            }
            item { SectionTitle("الحساب") }
            item { Group { SRow("النسخ الاحتياطي", icon = PMIcon.save) { go(Page.backup) } } }
            item { SectionTitle("الاتصال") }
            item {
                Group {
                    SRow("الإشعارات", icon = PMIcon.chats) {
                        ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                    }
                    val pm = ctx.getSystemService(PowerManager::class.java)
                    val exempt = pm.isIgnoringBatteryOptimizations(ctx.packageName)
                    SRow(if (exempt) "استلام الرسائل بالخلفية: مفعّل" else "السماح بالعمل في الخلفية", icon = PMIcon.download) {
                        if (!exempt) runCatching {
                            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                        }
                    }
                }
                Footer("يُبقي التطبيق اتصالًا مشفّرًا بالخادم لاستلام الرسائل بدون خدمات Google. استثناؤه من توفير البطارية يمنع النظام من قطع الاتصال.")
            }
            item { SectionTitle("المحادثات") }
            item {
                Group {
                    var sounds by remember { mutableStateOf(io.github.za7ef.projectm.core.Sounds.enabled(ctx)) }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(PMIcon.mic, PM.accent, Modifier.size(20.dp))
                        Text("أصوات الإرسال والاستلام", fontSize = 17.sp, modifier = Modifier.weight(1f).padding(start = 12.dp))
                        Switch(sounds, { sounds = it; io.github.za7ef.projectm.core.Sounds.setEnabled(ctx, it) },
                            colors = SwitchDefaults.colors(checkedTrackColor = Color(0xFF30D158), checkedThumbColor = Color.White))
                    }
                }
            }
            // 1.7: iOS Settings › الخصوصية and المحادثات toggles
            item { SectionTitle("الخصوصية") }
            item {
                Group {
                    SToggle(PMIcon.check, "إشعارات القراءة", core.readReceipts()) { core.setReadReceipts(it) }
                    SToggle(PMIcon.lock, "إخفاء المحتوى في مبدّل التطبيقات", core.hideInSwitcher()) { core.setHideInSwitcher(it) }
                }
                Footer("عند إيقاف إشعارات القراءة لا يعرف الآخرون أنك قرأت رسائلهم. إخفاء المحتوى يمنع أيضًا لقطات الشاشة داخل التطبيق.")
            }
            item {
                Group {
                    SToggle(PMIcon.chats, "معاينة آخر رسالة", core.showPreview()) { core.setShowPreview(it) }
                    SToggle(PMIcon.compose, "الإرسال بزر الإدخال", core.sendOnEnter()) { core.setSendOnEnter(it) }
                    SRow("مسح كل المحادثات", PM.danger) { confirm = "clearAll" }
                }
            }
            item { SectionTitle("الأمان") }
            item {
                Group {
                    SInfo(PMIcon.lock, "تشفير من طرف لطرف: X3DH + Double Ratchet")
                    SInfo(PMIcon.lock, "المفاتيح الخاصة محفوظة في مخزن المفاتيح على هذا الجهاز فقط")
                }
            }
            item {
                Spacer(Modifier.height(20.dp))
                Group {
                    SRow("حول التطبيق", icon = PMIcon.doc) { go(Page.about) }
                    SRow("سياسة الاستخدام", icon = PMIcon.doc) { go(Page.terms) }
                    SRow("سياسة الخصوصية", icon = PMIcon.lock) { go(Page.privacy) }
                }
            }
            item { Spacer(Modifier.height(20.dp)); Group { SRow("تسجيل الخروج", PM.accent) { confirm = "logout" } } }
            item {
                Spacer(Modifier.height(20.dp)); Group { SRow("حذف الحساب", PM.danger) { confirm = "delete" } }
                Footer("يحذف الحساب من الخادم وكل المحادثات والمفاتيح من هذا الجهاز نهائيًا.")
            }
        }
        SoftTopBar("")
    }
    confirm?.let { c ->
        GlassAlertDialog(onDismissRequest = { confirm = null },
            title = { Text(when (c) { "logout" -> "تسجيل الخروج؟"; "clearAll" -> "مسح كل المحادثات؟"; else -> "حذف الحساب نهائيًا؟" }) },
            text = {
                Text(when (c) {
                    "logout" -> "تُرفع نسخة احتياطية مشفّرة ثم تُمسح البيانات من هذا الجهاز. يبقى الحساب على الخادم ويمكن الدخول من جديد بكلمة المرور."
                    "clearAll" -> "تُمسح الرسائل والوسائط من كل المحادثات على هذا الجهاز. تبقى جهات الاتصال والمجموعات."
                    else -> "يُحذف الحساب ومفاتيحه وجهات اتصاله ونسخته الاحتياطية من الخادم، وتُمسح كل البيانات من الجهاز. لا يمكن التراجع."
                }, color = PM.secondary)
            },
            confirmButton = {
                TextButton({
                    when (c) { "logout" -> core.logout(); "clearAll" -> core.clearAllChats(); else -> core.deleteAccount() }
                    confirm = null
                }) { Text(when (c) { "logout" -> "تسجيل الخروج"; "clearAll" -> "مسح"; else -> "حذف" }, color = PM.danger) }
            },
            dismissButton = { TextButton({ confirm = null }) { Text("إلغاء") } })
    }
}

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    // iOS inset grouped card; each row draws a hairline above it, the first one is hidden under the top edge
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(26.dp)).background(PM.surface)) {
        Column(Modifier.offset(y = (-1).dp), content = content)
    }
}

@Composable
private fun SRow(title: String, color: Color = PM.text, icon: PMIcon? = null, value: String? = null, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Box(Modifier.padding(start = if (icon != null) 50.dp else 18.dp).fillMaxWidth().height(0.5.dp).background(PM.separator))
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            // iOS Label: accent icon, then the title
            icon?.let { Glyph(it, PM.accent, Modifier.size(20.dp)); Spacer(Modifier.width(12.dp)) }
            Text(title, color = color, fontSize = 17.sp, modifier = Modifier.weight(1f))
            value?.let { Text(it, color = PM.secondary, fontSize = 17.sp, maxLines = 1) }
            if (color == PM.text && value == null) Glyph(PMIcon.chevronSmall, PM.tertiary, Modifier.size(15.dp))
        }
    }
}

@Composable
private fun SInfo(icon: PMIcon, text: String) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.padding(start = 50.dp).fillMaxWidth().height(0.5.dp).background(PM.separator))
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon, PM.accent, Modifier.size(18.dp)); Spacer(Modifier.width(12.dp))
            Text(text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun Footer(t: String) = Text(t, color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(start = 36.dp, end = 36.dp, top = 6.dp))

// MARK: profile

@Composable
private fun ProfilePage(core: Core, back: () -> Unit) {
    val me = core.me.collectAsStateWithLifecycle().value ?: return
    val current = core.profiles.collectAsStateWithLifecycle().value[me] ?: Profile()
    var name by remember { mutableStateOf(current.name) }
    var status by remember { mutableStateOf(current.status) }
    var photo by remember { mutableStateOf(current.photo) }
    var saving by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { photo = withContext(Dispatchers.Default) { squareJpeg(ctx, uri) } ?: photo }
    }
    val bmp = remember(photo) { photo?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    TextPage("الملف الشخصي", back) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.size(120.dp).clip(CircleShape).background(PM.accentSoft)
                .clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                contentAlignment = Alignment.Center) {
                if (bmp != null) Image(bmp, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Text("إضافة صورة", color = PM.secondary, fontSize = 13.sp)
            }
        }
        if (photo != null) TextButton({ photo = null }, Modifier.align(Alignment.CenterHorizontally)) { Text("إزالة الصورة", color = PM.danger) }
        OutlinedTextField(name, { name = it.take(Profile.MAX_NAME) }, label = { Text("اللقب") }, singleLine = true,
            shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
        OutlinedTextField(status, { status = it.take(Profile.MAX_STATUS) }, label = { Text("الحالة") },
            shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
        FlowRowPresets { status = it }
        Text("المعرّف: @$me", color = PM.secondary, modifier = Modifier.padding(top = 16.dp))
        Text("الصورة واللقب والحالة مشفّرة، ولا تراها إلا جهات الاتصال المقبولة.", color = PM.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        Button({
            saving = true
            core.saveProfile(Profile(name, status, photo)) { err ->
                saving = false
                if (err != null) Toast.makeText(ctx, err, Toast.LENGTH_LONG).show() else back()
            }
        }, enabled = !saving, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(top = 20.dp).height(50.dp)) {
            Text(if (saving) "جارٍ الحفظ…" else "حفظ")
        }
    }
}

@Composable
private fun FlowRowPresets(pick: (String) -> Unit) {
    Column(Modifier.padding(top = 4.dp)) {
        Profile.PRESETS.chunked(3).forEach { row ->
            androidx.compose.foundation.layout.Row {
                row.forEach { p -> AssistChip(onClick = { pick(p) }, label = { Text(p, fontSize = 12.sp) }, modifier = Modifier.padding(end = 6.dp)) }
            }
        }
    }
}

/** Center-cropped 512×512 JPEG. Re-encoding drops EXIF (location, camera data). */
internal fun squareJpeg(ctx: android.content.Context, uri: Uri): ByteArray? = runCatching {
    val src = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, _, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val side = minOf(src.width, src.height)
    val crop = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
    val out = Bitmap.createScaledBitmap(crop, 512, 512, true)
    ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
}.getOrNull()

// MARK: backup

@Composable
private fun BackupPage(core: Core, back: () -> Unit) {
    var on by remember { mutableStateOf(core.backupOn) }
    val status by core.backupStatus.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val me = core.me.collectAsStateWithLifecycle().value ?: "backup"
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            val data = core.localBackupFile()
            val ok = data != null && withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(data) } != null }.getOrDefault(false)
            }
            Toast.makeText(ctx, if (ok) "تم حفظ النسخة." else "تعذّر حفظ النسخة.", Toast.LENGTH_SHORT).show()
        }
    }
    TextPage("النسخة الاحتياطية", back) {
        androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
            Text("النسخ الاحتياطي على الخادم", modifier = Modifier.weight(1f), fontSize = 16.sp)
            Switch(on, { on = it; core.setBackup(it) })
        }
        Text("نسخة مشفّرة بمفتاح من كلمة المرور، لا يستطيع الخادم قراءتها. تُستعاد عند تسجيل الدخول على أي جهاز، أندرويد أو iPhone.",
            color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        status?.let { Text(it, color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp)) }
        if (on) OutlinedButton({ scope.launch { core.uploadBackupNow() } }, modifier = Modifier.padding(top = 14.dp)) { Text("رفع نسخة الآن") }
        OutlinedButton({ saver.launch("ProjectM-$me.pmbackup") }, modifier = Modifier.padding(top = 10.dp)) { Text("حفظ النسخة كملف") }
        Text("الملف مشفّر بنفس المفتاح، ويُستعاد من شاشة تسجيل الدخول.", color = PM.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

// MARK: about

@Composable
private fun AboutPage(update: UpdateInfo?, back: () -> Unit, go: (Page) -> Unit) {
    val uri = LocalUriHandler.current
    TextPage("حول التطبيق", back) {
        Text("Project M", fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Text("الإصدار ${BuildConfig.VERSION_NAME} (البناء ${BuildConfig.VERSION_CODE}) · أندرويد", color = PM.secondary,
            style = TextStyle(textDirection = TextDirection.Content))
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        var checking by remember { mutableStateOf(false) }
        var result by remember { mutableStateOf<String?>(null) }
        var found by remember { mutableStateOf<UpdateInfo?>(null) }
        found?.let { UpdateSheet(it) { found = null } }
        if (update != null) UpdateBanner(update)
        Spacer(Modifier.height(8.dp))
        Group {
            SRow(if (checking) "جارٍ التحقق…" else "التحقق من التحديثات", PM.accent) {
                if (!checking) { checking = true; result = null
                    scope.launch {
                        UpdateChecker.check(ctx)
                            .onSuccess { u -> if (u == null) result = "التطبيق محدّث إلى أحدث إصدار." else found = u }
                            .onFailure { e -> result = e.message ?: "تعذّر التحقق من التحديثات." }
                        checking = false
                    }
                }
            }
        }
        result?.let { Text(it, color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp, start = 20.dp)) }
        Text("مراسلة خاصة مشفّرة من طرف لطرف، بدون رقم جوال أو بريد، وبدون إعلانات أو تتبّع.", modifier = Modifier.padding(top = 16.dp))
        Spacer(Modifier.height(12.dp))
        Group {
            SRow("سياسة الاستخدام") { go(Page.terms) }
            SRow("سياسة الخصوصية") { go(Page.privacy) }
            SRow("الرخص") { go(Page.licenses) }
            SRow("github.com/za7ef", PM.accent) { uri.openUri(UpdateChecker.DEVELOPER_URL) }
        }
        Text("Copyright © 2026 za7ef", color = PM.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp),
            style = TextStyle(textDirection = TextDirection.Ltr))
    }
}

private val LIBRARIES = listOf(
    "AndroidX Core و Activity و Lifecycle" to "Copyright The Android Open Source Project",
    "Jetpack Compose (UI و Foundation و Material 3 و Material Icons)" to "Copyright The Android Open Source Project",
    "Kotlin Standard Library" to "Copyright JetBrains s.r.o. and Kotlin Programming Language contributors",
    "kotlinx.coroutines" to "Copyright JetBrains s.r.o. and contributors",
    "kotlinx.serialization" to "Copyright JetBrains s.r.o. and contributors",
)

@Composable
private fun LicensesPage(back: () -> Unit) {
    val ctx = LocalContext.current
    val text = remember { runCatching { ctx.assets.open("licenses/APACHE-2.0.txt").bufferedReader().readText() }.getOrDefault("") }
    TextPage("الرخص", back) {
        Text("يستخدم التطبيق المكتبات التالية، وجميعها مرخّصة برخصة Apache 2.0:", color = PM.secondary)
        LIBRARIES.forEach { (n, c) ->
            Text(n, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp))
            Text(c, color = PM.secondary, fontSize = 13.sp, style = TextStyle(textDirection = TextDirection.Ltr))
        }
        Text("Apache License 2.0", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 22.dp))
        Text(text, color = PM.secondary, fontSize = 11.sp, style = TextStyle(textDirection = TextDirection.Ltr), modifier = Modifier.padding(top = 8.dp))
    }
}

/** 1.7: a settings switch row (iOS Toggle). */
@Composable
private fun SToggle(icon: PMIcon, title: String, initial: Boolean, onChange: (Boolean) -> Unit) {
    var on by remember { mutableStateOf(initial) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, PM.accent, Modifier.size(20.dp))
        Text(title, fontSize = 17.sp, modifier = Modifier.weight(1f).padding(start = 12.dp))
        Switch(on, { on = it; onChange(it) }, colors = SwitchDefaults.colors(checkedTrackColor = Color(0xFF30D158), checkedThumbColor = Color.White))
    }
}
