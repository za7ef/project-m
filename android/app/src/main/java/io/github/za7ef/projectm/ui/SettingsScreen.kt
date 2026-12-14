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

private enum class Page { main, profile, backup, about, terms, privacy, licenses, handle, appearance, privacySettings, chatsSettings, reportProblem, notices }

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
        Page.handle -> HandleChangePage(core) { page = Page.main }
        Page.appearance -> AppearancePage(core) { page = Page.main }
        Page.privacySettings -> PrivacyPage(core) { page = Page.main }
        Page.chatsSettings -> ChatsPage(core) { page = Page.main }
        Page.reportProblem -> ReportFormPage(core, "problem", null) { page = Page.main }
        Page.notices -> NoticesPage(core) { page = Page.main }
    }
}

/** 1.8: an iOS grouped-list page with a centred inline title and a back circle. */
@Composable
fun ListPage(title: String, back: () -> Unit, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 60.dp, bottom = listBottomPadding()), content = content)
        SoftTopBar(title, back = back)
    }
}

/** 1.8: exact copy of iOS SettingsView: profile card, identity, account, المظهر/الخصوصية/المحادثات sub-pages, الأمان,
 *  about + policies, logout, delete. Android-only background-connection rows live under المحادثات. */
@Composable
private fun SettingsMain(core: Core, update: UpdateInfo?, go: (Page) -> Unit) {
    val me by core.me.collectAsStateWithLifecycle()
    val profiles by core.profiles.collectAsStateWithLifecycle()
    val connected by core.connected.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf<String?>(null) }
    var showPassword by remember { mutableStateOf(false) }
    var handleDismissed by remember { mutableStateOf(false) }
    val user = me ?: return
    val hasPw = core.hasPassword
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = tabListPadding()) {
            item { LargeTitle(Tab.settings.title) }
            item {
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
                    Glyph(PMIcon.chevronSmall, PM.tertiary, Modifier.size(14.dp))
                }
                IOSFooter("اضغط لتعديل الصورة واللقب والحالة.")
            }
            if (update != null) item { UpdateBanner(update) }
            if (core.suggestSeparateHandle && !handleDismissed) item {
                // 1.8.2: iOS prompt to pick a public handle different from the login name
                Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp).clip(RoundedCornerShape(26.dp)).background(PM.surface)
                    .padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(PMIcon.idCard, PM.accent, Modifier.size(20.dp))
                        Text("معرّفك العام هو نفسه اسم الدخول", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 8.dp))
                    }
                    Text("أي شخص يعرف معرّفك يعرف نصف بيانات دخولك. يُفضَّل اختيار معرّف عام مختلف، ويبقى اسم الدخول كما هو.", color = PM.secondary, fontSize = 13.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("اختيار معرّف جديد", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(PM.accent).clickable { go(Page.handle) }.padding(horizontal = 16.dp, vertical = 9.dp))
                        Text("لاحقًا", color = PM.text, fontSize = 15.sp,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(PM.surface2).clickable { core.dismissHandlePrompt(); handleDismissed = true }.padding(horizontal = 16.dp, vertical = 9.dp))
                    }
                }
            }
            item {
                IOSHeader("الهوية")
                IOSCard(top = 0) {
                    IOSRow("المعرّف العام", PMIcon.at, value = "@$user", chevron = true) { go(Page.handle) }
                    IOSRow("اسم الدخول", PMIcon.idCard, value = core.loginName ?: "")
                }
                IOSFooter("المعرّف يبحث به الآخرون لإضافتك. اسم الدخول لا يظهر إلا لك هنا، ويُستخدم مع كلمة المرور لتسجيل الدخول.")
            }
            item {
                IOSHeader("الحساب")
                IOSCard(top = 0) {
                    IOSRow("النسخ الاحتياطي", PMIcon.drive, chevron = true, onClick = if (hasPw) ({ go(Page.backup) }) else null)
                    IOSRow(if (hasPw) "تغيير كلمة المرور" else "تعيين كلمة مرور", PMIcon.key, color = PM.accent) { showPassword = true }
                }
                if (!hasPw) IOSFooter("هذا الحساب أُنشئ دون كلمة مرور. عيّن كلمة مرور لتتمكن من تسجيل الدخول لاحقًا واستعادة جهات الاتصال والمحادثات.")
            }
            item {
                IOSCard(top = 30) {
                    IOSRow("المظهر", PMIcon.palette, chevron = true) { go(Page.appearance) }
                    IOSRow("الخصوصية", PMIcon.hand, chevron = true) { go(Page.privacySettings) }
                    IOSRow("المحادثات", PMIcon.bubbles, chevron = true) { go(Page.chatsSettings) }
                }
            }
            item {
                IOSHeader("الأمان")
                IOSCard(top = 0) {
                    IOSInfoRow(PMIcon.lock, "تشفير من طرف لطرف: X3DH + Double Ratchet")
                    IOSInfoRow(PMIcon.keyFill, "المفاتيح الخاصة محفوظة في مخزن المفاتيح على هذا الجهاز فقط")
                }
            }
            item {
                // 1.8: help: official notices / replies, and problem reports
                val notices by core.support.notices.collectAsStateWithLifecycle()
                val seen by core.support.seen.collectAsStateWithLifecycle()
                val unread = notices.count { it.id > seen }
                IOSHeader(io.github.za7ef.projectm.core.SupportText.help)
                IOSCard(top = 0) {
                    IOSRow(io.github.za7ef.projectm.core.SupportText.notices, PMIcon.megaphone, value = if (unread > 0) "$unread" else null, chevron = true) { go(Page.notices) }
                    IOSRow(io.github.za7ef.projectm.core.SupportText.reportProblem, PMIcon.info, chevron = true) { go(Page.reportProblem) }
                }
            }
            item {
                IOSCard(top = 30) {
                    IOSRow("حول التطبيق", PMIcon.info, chevron = true) { go(Page.about) }
                    IOSRow("سياسة الاستخدام", PMIcon.doc, chevron = true) { go(Page.terms) }
                    IOSRow("سياسة الخصوصية", PMIcon.hand, chevron = true) { go(Page.privacy) }
                }
            }
            item {
                IOSCard(top = 30) { IOSRow("تسجيل الخروج", color = if (hasPw) PM.accent else PM.tertiary, onClick = if (hasPw) ({ confirm = "logout" }) else null) }
                if (!hasPw) IOSFooter("عيّن كلمة مرور أولًا، وإلا لن يمكن الدخول إلى الحساب مرة أخرى.")
            }
            item {
                IOSCard(top = 30) { IOSRow("حذف الحساب", color = PM.danger) { confirm = "delete" } }
                IOSFooter("يحذف الحساب من الخادم وكل المحادثات والمفاتيح من هذا الجهاز نهائيًا.")
            }
        }
        SoftTopBar("")
    }
    if (showPassword) PasswordSheet(core, hasPw) { showPassword = false }
    confirm?.let { c ->
        GlassAlertDialog(onDismissRequest = { confirm = null },
            title = { Text(if (c == "logout") "تسجيل الخروج؟" else "حذف الحساب نهائيًا؟") },
            text = {
                Text(when (c) {
                    "logout" -> if (core.backupOn) "تُرفع نسخة احتياطية مشفّرة أخيرة، ثم تُمسح البيانات من هذا الجهاز. يعيدها تسجيل الدخول بكلمة المرور."
                                else "النسخ الاحتياطي متوقف: ستُحذف المحادثات من هذا الجهاز ولن تعود. جهات الاتصال تعود عند تسجيل الدخول."
                    else -> "يُحذف الحساب ومفاتيحه وجهات اتصاله ونسخته الاحتياطية من الخادم، وتُمسح كل البيانات من الجهاز. لا يمكن التراجع."
                })
            },
            confirmButton = {
                TextButton({ if (c == "logout") core.logout() else core.deleteAccount(); confirm = null }) {
                    Text(if (c == "logout") "تسجيل الخروج" else "حذف", color = PM.danger)
                }
            },
            dismissButton = { TextButton({ confirm = null }) { Text("إلغاء") } })
    }
}

@Composable
fun IOSInfoRow(icon: PMIcon, text: String) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.padding(start = 62.dp).fillMaxWidth().height(0.5.dp).background(PM.separator))
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) { Glyph(icon, PM.accent, Modifier.size(22.dp)) }
            Spacer(Modifier.width(12.dp))
            Text(text, fontSize = 15.sp, modifier = Modifier.weight(1f))
        }
    }
}

// MARK: sub-pages (iOS SettingsViews.swift)

@Composable
private fun PrivacyPage(core: Core, back: () -> Unit) {
    val ctx = LocalContext.current
    var lock by remember { mutableStateOf(core.appLock()) }
    var hidden by remember { mutableStateOf(core.presenceHidden()) }
    var bioError by remember { mutableStateOf<String?>(null) }
    var presMenu by remember { mutableStateOf(false) }
    ListPage("الخصوصية", back) {
        item {
            IOSCard { IOSToggleRow("إشعارات القراءة", core.readReceipts()) { core.setReadReceipts(it) } }
            IOSFooter("عند إيقافها لا تُرسل إشعارات قراءتك، ولا ترى إشعارات قراءة الآخرين. لا تؤثّر على المجموعات للمرسل نفسه.")
        }
        item {
            IOSCard {
                // iOS Picker: جهات الاتصال / لا أحد
                Box {
                    IOSRow("آخر ظهور والاتصال", value = if (hidden) "لا أحد" else "جهات الاتصال", chevron = true) { presMenu = true }
                    GlassMenu(presMenu, { presMenu = false }, alignLeft = true, preferAbove = false, width = 200.dp, items = listOf(false to "جهات الاتصال", true to "لا أحد").map { (v, t) ->
                        GlassMenuItem(t, checked = hidden == v) { hidden = v; core.setPresenceHidden(v) }
                    })
                }
            }
            IOSFooter("إذا اخترت «لا أحد» فلن ترى آخر ظهور واتصال الآخرين أيضًا. «يكتب…» يتبع إعداد مؤشر الكتابة.")
        }
        item {
            IOSCard { IOSToggleRow("مؤشر الكتابة", core.typingIndicator()) { core.setTypingIndicator(it) } }
            IOSFooter("عند إيقافه لا يُرسل «يكتب…» ولا يظهر من الآخرين.")
        }
        item {
            IOSHeader("القفل")
            IOSCard(top = 0) {
                if (lock || io.github.za7ef.projectm.core.DeviceProfile.biometricNow(ctx)) IOSRow("قفل التطبيق بالبصمة", toggle = lock, onToggle = { v ->
                    // iOS: turning the lock on or off asks for the biometric first
                    bioError = null
                    AppLock.authenticate(ctx, if (v) "تفعيل قفل التطبيق" else "إيقاف قفل التطبيق") { ok ->
                        if (ok) { AppLockState.locked.value = false; lock = v; core.setAppLock(v) } else bioError = "لم يتم التحقق."
                    }
                })
                IOSToggleRow("إخفاء المحتوى في مبدّل التطبيقات", core.hideInSwitcher()) { core.setHideInSwitcher(it) }
            }
            bioError?.let { Text(it, color = PM.danger, fontSize = 15.sp, modifier = Modifier.padding(start = 36.dp, end = 36.dp, top = 8.dp)) }
                ?: IOSFooter("يُطلب القفل عند فتح التطبيق. المكالمات الواردة تظهر عادي. إخفاء المحتوى يمنع أيضًا لقطات الشاشة داخل التطبيق.")
        }
    }
}

@Composable
private fun ChatsPage(core: Core, back: () -> Unit) {
    val ctx = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    ListPage("المحادثات", back) {
        item {
            IOSCard { IOSToggleRow("الإرسال بزر الإدخال", core.sendOnEnter()) { core.setSendOnEnter(it) } }
            IOSFooter("زر الإدخال في لوحة المفاتيح يرسل الرسالة بدل سطر جديد.")
        }
        item {
            IOSCard {
                IOSToggleRow("حفظ الوسائط الواردة في الصور", core.saveToPhotos()) { core.setSaveToPhotos(it) }
                IOSToggleRow("أصوات الإرسال والاستلام", io.github.za7ef.projectm.core.Sounds.enabled(ctx)) { io.github.za7ef.projectm.core.Sounds.setEnabled(ctx, it) }
            }
            IOSFooter("الإعداد الافتراضي لكل المحادثات، ويمكن تغييره لكل محادثة من معلومات جهة الاتصال. لا يُحفظ شيء من الدردشات المقيّدة.")
        }
        item {
            // 1.8.2: iOS «التنزيل التلقائي», enforced on arrival by the network type
            IOSHeader("التنزيل التلقائي")
            IOSCard(top = 0) {
                listOf("الصور" to "autoPhoto", "الرسائل الصوتية" to "autoVoice", "الفيديو" to "autoVideo", "الملفات" to "autoFile").forEach { (t, k) -> AutoDownloadRow(core, t, k) }
            }
        }
        item {
            // Android only: background connection (no Google services); kept after the iOS groups
            IOSHeader("الاتصال بالخلفية")
            IOSCard(top = 0) {
                IOSRow("الإشعارات", PMIcon.bell, chevron = true) {
                    ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
                }
                val pm = ctx.getSystemService(PowerManager::class.java)
                val exempt = pm.isIgnoringBatteryOptimizations(ctx.packageName)
                IOSRow(if (exempt) "استلام الرسائل بالخلفية" else "السماح بالعمل في الخلفية", PMIcon.download, value = if (exempt) "مفعّل" else null, chevron = !exempt) {
                    if (!exempt) runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) }
                }
            }
            IOSFooter("يُبقي التطبيق اتصالًا مشفّرًا بالخادم لاستلام الرسائل بدون خدمات Google. استثناؤه من توفير البطارية يمنع النظام من قطع الاتصال.")
        }
        item {
            val bytes by produceState(-1L, confirmClear) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { core.mediaBytes() } }
            IOSCard(top = 30) {
                IOSRow("مساحة الوسائط", value = if (bytes < 0) "…" else android.text.format.Formatter.formatShortFileSize(ctx, bytes))
                IOSRow("مسح كل المحادثات", color = PM.danger) { confirmClear = true }
            }
            IOSFooter("يحذف الرسائل والوسائط من هذا الجهاز فقط. جهات الاتصال والمجموعات تبقى.")
        }
    }
    if (confirmClear) GlassAlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text("مسح كل المحادثات من هذا الجهاز؟") },
        text = { Text("تُمسح الرسائل والوسائط من كل المحادثات على هذا الجهاز. تبقى جهات الاتصال والمجموعات.") },
        confirmButton = { TextButton({ core.clearAllChats(); confirmClear = false }) { Text("مسح", color = PM.danger) } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("إلغاء") } })
}

/** iOS HandleChangeView: new @handle with live availability, 14-day limit. */
@Composable
internal fun HandleChangePage(core: Core, back: () -> Unit) {
    val me = core.me.collectAsStateWithLifecycle().value ?: ""
    var h by remember { mutableStateOf("") }
    var avail by remember { mutableStateOf<Boolean?>(null) }
    var next by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { next = core.nextHandleChange() }
    LaunchedEffect(h) { avail = null; if (h.length >= 3) { kotlinx.coroutines.delay(400); avail = core.handleAvailable(h) } }
    ListPage("المعرّف العام", back) {
        item {
            IOSCard {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.text.BasicTextField(h, { h = it.lowercase().filter { c -> c.isLetterOrDigit() || c == '_' }.take(24) }, singleLine = true,
                        textStyle = TextStyle(color = PM.text, fontSize = 17.sp, textDirection = TextDirection.Ltr),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(PM.accent), modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                        decorationBox = { inner -> Box { if (h.isEmpty()) Text("@$me", color = PM.tertiary, fontSize = 17.sp); inner() } })
                    when (avail) { true -> Glyph(PMIcon.check, Color(0xFF30D158), Modifier.size(18.dp)); false -> Glyph(PMIcon.close, PM.danger, Modifier.size(18.dp)); else -> {} }
                }
            }
            IOSFooter(next?.let { "يمكنك تغيير المعرّف مجددًا بعد " + java.text.SimpleDateFormat("d/M/yyyy", java.util.Locale("ar")).format(java.util.Date(it)) + "." }
                ?: "من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _. يمكن تغييره مرة كل 14 يومًا، وتنتقل محادثاتك وجهات اتصالك معه تلقائيًا.")
            err?.let { Text(it, color = PM.danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 36.dp, vertical = 6.dp)) }
        }
        item {
            IOSCard(top = 24) {
                IOSRow(if (busy) "جارٍ الحفظ…" else "حفظ", color = if (avail == true && next == null && !busy) PM.accent else PM.tertiary,
                    onClick = if (avail == true && next == null && !busy) ({
                        busy = true; err = null
                        scope.launch { val e = core.changeHandle(h); busy = false
                            if (e == null) { Toast.makeText(ctx, "تم تغيير المعرّف.", Toast.LENGTH_SHORT).show(); back() } else err = e }
                    }) else null)
            }
        }
    }
}

/** iOS PasswordSheet. */
@Composable
private fun PasswordSheet(core: Core, hasPassword: Boolean, dismiss: () -> Unit) {
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val valid = (!hasPassword || old.isNotEmpty()) && new.length >= 8 && new == confirm
    ModalBottomSheet(dismiss, containerColor = GlassSheet.color, shape = GlassSheet.shape) {
        Column(Modifier.fillMaxWidth().padding(bottom = 30.dp)) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text("إلغاء", color = PM.accent, fontSize = 17.sp, modifier = Modifier.align(Alignment.CenterStart).clickable(onClick = dismiss))
                Text(if (hasPassword) "تغيير كلمة المرور" else "تعيين كلمة مرور", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.Center))
                Text(if (busy) "…" else "حفظ", color = if (valid && !busy) PM.accent else PM.tertiary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.CenterEnd).clickable(enabled = valid && !busy) {
                        busy = true; err = null
                        scope.launch { val e = core.changePassword(if (hasPassword) old else null, new); busy = false
                            if (e == null) { Toast.makeText(ctx, "تم حفظ كلمة المرور.", Toast.LENGTH_SHORT).show(); dismiss() } else err = e }
                    })
            }
            if (hasPassword) IOSCard { PwField(old, "كلمة المرور الحالية") { old = it } }
            IOSCard {
                PwField(new, "كلمة المرور الجديدة") { new = it }
                Box(Modifier.padding(start = 20.dp).fillMaxWidth().height(0.5.dp).background(PM.separator))
                PwField(confirm, "تأكيد كلمة المرور") { confirm = it }
            }
            IOSFooter("8 أحرف على الأقل. لا يمكن استعادة كلمة المرور إذا نُسيت؛ نسيانها يعني فقدان الحساب والمحادثات نهائيًا. تُسجَّل الأجهزة الأخرى خارج الحساب بعد التغيير.")
            err?.let { Text(it, color = PM.danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 36.dp, vertical = 6.dp)) }
        }
    }
}

@Composable
private fun PwField(v: String, hint: String, set: (String) -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 15.dp)) {
        androidx.compose.foundation.text.BasicTextField(v, set, singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            textStyle = TextStyle(color = PM.text, fontSize = 17.sp), cursorBrush = androidx.compose.ui.graphics.SolidColor(PM.accent),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner -> Box { if (v.isEmpty()) Text(hint, color = PM.tertiary, fontSize = 17.sp); inner() } })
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
            IOSSwitch(on) { on = it; core.setBackup(it) }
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
        Text("الإصدار ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) · أندرويد", color = PM.secondary,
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
        IOSSwitch(on) { on = it; onChange(it) }
    }
}

/** iOS inline Picker row: value in the accent with an up/down chevron, choices in a glass menu. */
@Composable
private fun AutoDownloadRow(core: Core, title: String, key: String) {
    val opts = listOf("always" to "Wi‑Fi والبيانات", "wifi" to "Wi‑Fi فقط", "never" to "أبدًا")
    var v by remember { mutableStateOf(core.autoDownload(key)) }
    var menu by remember { mutableStateOf(false) }
    Box {
        IOSRow(title, value = null, onClick = { menu = true })
        Row(Modifier.align(Alignment.CenterEnd).padding(end = 20.dp, top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(opts.firstOrNull { it.first == v }?.second ?: "", color = PM.accent, fontSize = 17.sp)
            Column(Modifier.padding(start = 6.dp)) {
                Glyph(PMIcon.chevronUp, PM.accent, Modifier.size(9.dp)); Glyph(PMIcon.chevronDown, PM.accent, Modifier.size(9.dp))
            }
        }
        GlassMenu(menu, { menu = false }, alignLeft = true, preferAbove = false, width = 220.dp, items = opts.map { (k, t) ->
            GlassMenuItem(t, checked = v == k) { v = k; core.setAutoDownload(key, k) }
        })
    }
}
