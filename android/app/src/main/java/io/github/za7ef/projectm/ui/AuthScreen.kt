// Copyright © 2026 za7ef
// 1.7.6: exact copy of iOS OnboardingView: «إنشاء حساب» first, two steps (login name + password + policies → @handle + nickname),
// the same hints and wording, and «تسجيل الدخول» with restore from a backup file (named, cancellable).
package io.github.za7ef.projectm.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.data.BackupCodec
import kotlinx.coroutines.delay

private val ORANGE = Color(0xFFFF9F0A)

@Composable
fun AuthScreen(core: Core) {
    var signUp by rememberSaveable { mutableStateOf(true) }      // iOS: .signUp is the default
    var step by rememberSaveable { mutableStateOf(1) }
    var login by rememberSaveable { mutableStateOf("") }
    var handle by rememberSaveable { mutableStateOf("") }
    var nickname by rememberSaveable { mutableStateOf("") }
    var invite by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var accepted by rememberSaveable { mutableStateOf(false) }
    var handleFree by remember { mutableStateOf<Boolean?>(null) }
    var restoreFile by remember { mutableStateOf<ByteArray?>(null) }
    var restoreName by remember { mutableStateOf<String?>(null) }
    var policy by remember { mutableStateOf<PolicyKind?>(null) }
    val busy by core.busy.collectAsStateWithLifecycle()
    val error by core.lastError.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val d = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
        if (d != null && BackupCodec.unwrapFile(d) != null) {
            restoreFile = d; core.lastError.value = null
            restoreName = runCatching { ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null } }.getOrNull() ?: "الملف المختار"
        } else core.lastError.value = "الملف ليس نسخة احتياطية من Project M."
    }

    val handleOk = Core.HANDLE_RE.matches(handle)
    LaunchedEffect(handle, signUp, step) {
        handleFree = null
        if (!signUp || step != 2 || !handleOk) return@LaunchedEffect
        delay(450)
        core.handleAvailable(handle) { handleFree = it }
    }

    policy?.let { PolicyScreen(it) { policy = null }; return }

    val nameOk = Core.LOGIN_RE.matches(login)
    val nameHint: String? = when {
        login.isEmpty() -> null
        !Regex("^[a-z0-9_.]*$").matches(login) -> "المسموح: حروف إنجليزية صغيرة وأرقام والنقطة والشرطة السفلية (_) فقط."
        login.length < 3 -> "اسم الدخول 3 أحرف على الأقل."
        login.length > 32 -> "اسم الدخول 32 حرفًا كحد أقصى."
        else -> null
    }
    val handleHint: Pair<String, Boolean> = when {
        handle.isEmpty() -> "من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _" to false
        !handleOk -> "المعرّف من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _ فقط." to true
        handleFree == false -> "هذا المعرّف محجوز أو مستخدم." to true
        handle == login -> "يُفضَّل أن يختلف المعرّف عن اسم الدخول، حتى لا يعرف أحد نصف بيانات دخولك." to false
        handleFree == true -> "المعرّف متاح ✓" to false
        else -> "" to false
    }
    val passwordHint: String? = if (!signUp) null else when {
        password.isNotEmpty() && password.length < Core.MIN_PASSWORD -> "كلمة المرور ${Core.MIN_PASSWORD} أحرف على الأقل."
        confirm.isNotEmpty() && confirm != password -> "كلمتا المرور غير متطابقتين."
        else -> null
    }
    val valid = if (signUp) {
        if (step == 1) nameOk && password.length >= Core.MIN_PASSWORD && confirm == password && accepted else handleOk && handleFree != false
    } else nameOk && password.isNotEmpty()

    Column(Modifier.fillMaxSize().background(PM.bg).systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(22.dp)) {
        // lock.shield.fill in a glass circle
        Box(Modifier.padding(top = 30.dp).size(120.dp).glass(CircleShape), contentAlignment = Alignment.Center) {
            Glyph(PMIcon.lock, PM.accent, Modifier.size(60.dp))
        }
        Text("Project M", fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text("رسائل مشفّرة من طرف لطرف على خادم خاص. لا يستطيع الخادم قراءة أي رسالة.", color = PM.secondary, textAlign = TextAlign.Center)

        // segmented: إنشاء حساب | تسجيل الدخول
        Row(Modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = 0.10f)).padding(2.dp)) {
            listOf(true to "إنشاء حساب", false to "تسجيل الدخول").forEach { (m, t) ->
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(7.dp)).background(if (signUp == m) Color.White.copy(alpha = 0.22f) else Color.Transparent)
                    .clickable { if (signUp != m) { signUp = m; core.lastError.value = null; confirm = ""; step = 1 } }, contentAlignment = Alignment.Center) {
                    Text(t, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (signUp && step == 2) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Field("المعرّف العام", handle, "@اسم_المستخدم") { v -> handle = v.lowercase().replace(" ", "").replace("@", "") }
                Hint(handleHint.first, handleHint.second)
                Text("المعرّف هو ما يبحث به الآخرون لإضافتك، ويظهر بصيغة @${handle.ifEmpty { "المعرّف" }}. يمكن تغييره لاحقًا مرة كل 14 يومًا. اسم الدخول لا يظهر لأحد.",
                    fontSize = 12.sp, color = PM.secondary, modifier = Modifier.fillMaxWidth())
                Field("اللقب (اختياري)", nickname, "مثل: محمد 🌙", ascii = false) { nickname = it.take(32) }
                // 1.8: only needed when the developer limits sign-ups to invite codes
                Field(io.github.za7ef.projectm.core.SupportText.invite + " (إن وُجد)", invite, "XXXXXXXX") { v -> invite = v.uppercase().filter { it.isLetterOrDigit() }.take(8) }
                Text("يظهر لجهات اتصالك فقط. الصورة والحالة من الإعدادات بعد إنشاء الحساب.", fontSize = 12.sp, color = PM.secondary, modifier = Modifier.fillMaxWidth())
                Text("رجوع", fontSize = 14.sp, color = PM.accent, modifier = Modifier.align(Alignment.CenterHorizontally).clickable { step = 1; core.lastError.value = null }.padding(6.dp))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Field("اسم الدخول", login, "a-z 0-9 _ .") { v -> login = v.lowercase().replace(" ", "") }
                if (signUp) Hint(nameHint ?: "اسم خاص للدخول فقط، لا يراه أحد غيرك. من 3 إلى 32 حرفًا.", nameHint != null)
                Field("كلمة المرور", password, "••••••••", secret = true) { password = it }
                if (signUp) {
                    Field("تأكيد كلمة المرور", confirm, "••••••••", secret = true) { confirm = it }
                    passwordHint?.let { Hint(it, true) }
                }
            }
            if (signUp) {
                Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(14.dp), verticalAlignment = Alignment.Top) {
                    Text("⚠︎", color = ORANGE, fontSize = 16.sp, modifier = Modifier.padding(end = 8.dp))
                    Text("لا يمكن استعادة كلمة المرور إذا نُسيت. هي وحدها تفتح مفاتيح التشفير والنسخة الاحتياطية، ولا يملك الخادم أي نسخة منها. نسيانها يعني فقدان الحساب والمحادثات نهائيًا.",
                        fontSize = 13.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("سياسة الاستخدام", color = PM.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable { policy = PolicyKind.terms })
                    Text("سياسة الخصوصية", color = PM.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable { policy = PolicyKind.privacy })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("الموافقة على سياسة الاستخدام وسياسة الخصوصية", fontSize = 14.sp, modifier = Modifier.weight(1f))
                    IOSSwitch(accepted) { accepted = it }
                }
            } else {
                Row(Modifier.glass(RoundedCornerShape(50)).clickable { picker.launch(arrayOf("*/*")) }.padding(horizontal = 18.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Glyph(PMIcon.doc, PM.accent, Modifier.size(18.dp))
                    Text(restoreName?.let { "سيُستعاد من: $it" } ?: "استعادة من ملف", color = PM.accent, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp))
                }
                if (restoreName != null) Text("إلغاء الملف واستخدام نسخة الخادم", color = PM.accent, fontSize = 13.sp,
                    modifier = Modifier.clickable { restoreFile = null; restoreName = null })
                Text("الحسابات المنشأة قبل الإصدار 2.3: اسم الدخول هو اسم المستخدم الأصلي.", fontSize = 12.sp, color = PM.secondary, textAlign = TextAlign.Center)
            }
        }

        error?.let { Text(it, color = PM.danger, fontSize = 14.sp, textAlign = TextAlign.Center) }

        val enabled = valid && !busy
        Box(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(50))
            .background(if (enabled) Brush.linearGradient(listOf(PM.accent, PM.accent.copy(alpha = 0.85f))) else SolidColor(Color.White.copy(alpha = 0.12f)))
            .clickable(enabled = enabled) {
                when {
                    signUp && step == 1 -> { core.lastError.value = null; step = 2 }
                    signUp -> core.signUp(login, handle, password, nickname, invite)
                    else -> core.login(login, password, restoreFile)
                }
            }, contentAlignment = Alignment.Center) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Color.White)
            else Text(if (!signUp) "تسجيل الدخول" else if (step == 1) "التالي" else "إنشاء الحساب", fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                color = if (enabled) Color.White else PM.tertiary)
        }
        Text(if (signUp) "تُنشأ مفاتيح التشفير على هذا الجهاز، وتُحفظ على الخادم نسخة مشفّرة منها بكلمة المرور."
             else "يستعيد تسجيل الدخول جهات الاتصال ومفاتيح التشفير، والمحادثات إذا كان النسخ الاحتياطي مفعّلًا.",
            fontSize = 12.sp, color = PM.secondary, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Field(title: String, value: String, placeholder: String, secret: Boolean = false, ascii: Boolean = true, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = PM.secondary)
        // iOS: .leftToRight inside the field
        CompositionLocalProvider(LocalLayoutDirection provides if (ascii) LayoutDirection.Ltr else LocalLayoutDirection.current) {
            Box(Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(14.dp)) {
                if (value.isEmpty()) Text(placeholder, color = PM.tertiary, fontSize = 17.sp)
                BasicTextField(value, onChange, singleLine = true, textStyle = TextStyle(color = PM.text, fontSize = 17.sp),
                    cursorBrush = SolidColor(PM.accent),
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else if (ascii) KeyboardType.Ascii else KeyboardType.Text,
                        autoCorrectEnabled = !ascii && !secret),
                    modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Hint(t: String, error: Boolean) {
    if (t.isNotEmpty()) Text(t, color = if (error) PM.danger else PM.secondary, fontSize = 12.sp, modifier = Modifier.fillMaxWidth())
}
