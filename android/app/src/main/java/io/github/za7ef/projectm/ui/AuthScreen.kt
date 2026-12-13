// Copyright © 2026 za7ef
// Sign up (private login name + password + public @handle, no phone or email) and sign in with restore.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import kotlinx.coroutines.delay

@Composable
fun AuthScreen(core: Core) {
    var signUp by rememberSaveable { mutableStateOf(false) }
    var login by rememberSaveable { mutableStateOf("") }
    var handle by rememberSaveable { mutableStateOf("") }
    var nickname by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var accepted by rememberSaveable { mutableStateOf(false) }
    var handleFree by remember { mutableStateOf<Boolean?>(null) }
    var restoreFile by remember { mutableStateOf<ByteArray?>(null) }
    var policy by remember { mutableStateOf<PolicyKind?>(null) }
    val busy by core.busy.collectAsStateWithLifecycle()
    val error by core.lastError.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) restoreFile = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
    }

    LaunchedEffect(handle, signUp) {
        handleFree = null
        if (!signUp || handle.length < 3) return@LaunchedEffect
        delay(500)
        core.handleAvailable(handle) { handleFree = it }
    }

    policy?.let { PolicyScreen(it) { policy = null }; return }

    val loginOk = Core.LOGIN_RE.matches(login.lowercase())
    val handleOk = Core.HANDLE_RE.matches(handle.lowercase())
    val canSubmit = !busy && loginOk && password.length >= Core.MIN_PASSWORD &&
        (!signUp || (handleOk && password == confirm && accepted && handleFree != false))

    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(32.dp))
        Text("Project M", fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text("مراسلة خاصة ومشفّرة من طرف لطرف", color = PM.secondary, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(28.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(selected = !signUp, onClick = { signUp = false; core.lastError.value = null }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("تسجيل الدخول") }
            SegmentedButton(selected = signUp, onClick = { signUp = true; core.lastError.value = null }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("حساب جديد") }
        }
        Spacer(Modifier.height(20.dp))

        Field(login, { login = it.trim().lowercase() }, "اسم الدخول (خاص، لا يراه أحد)")
        if (signUp && login.isNotEmpty() && !loginOk) Hint("من 3 إلى 32: حروف إنجليزية صغيرة وأرقام و _ و .")
        if (signUp) {
            Field(handle, { handle = it.trim().lowercase().removePrefix("@") }, "المعرّف العام @")
            when {
                handle.isNotEmpty() && !handleOk -> Hint("المعرّف من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _.")
                handleFree == false -> Hint("هذا المعرّف غير متاح.", PM.danger)
                handleFree == true -> Hint("المعرّف متاح.", PM.accent)
            }
            Field(nickname, { nickname = it.take(32) }, "اللقب (اختياري)", ascii = false)
        }
        Field(password, { password = it }, "كلمة المرور", secret = true)
        if (signUp) {
            Field(confirm, { confirm = it }, "تأكيد كلمة المرور", secret = true)
            if (password.isNotEmpty() && password.length < Core.MIN_PASSWORD) Hint("8 أحرف على الأقل.")
            else if (confirm.isNotEmpty() && confirm != password) Hint("كلمتا المرور غير متطابقتين.", PM.danger)
            Card(colors = CardDefaults.cardColors(containerColor = PM.surface), modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text("لا توجد أي طريقة لاستعادة كلمة المرور. نسيانها يعني فقدان الحساب والمحادثات نهائيًا.",
                    color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Checkbox(accepted, { accepted = it })
                Text("أوافق على ", fontSize = 14.sp)
                TextButton({ policy = PolicyKind.terms }, contentPadding = PaddingValues(2.dp)) { Text("سياسة الاستخدام", fontSize = 14.sp) }
                Text(" و", fontSize = 14.sp)
                TextButton({ policy = PolicyKind.privacy }, contentPadding = PaddingValues(2.dp)) { Text("الخصوصية", fontSize = 14.sp) }
            }
        } else {
            TextButton({ picker.launch(arrayOf("*/*")) }, modifier = Modifier.padding(top = 8.dp)) {
                Text(if (restoreFile == null) "الاستعادة من ملف نسخة احتياطية (اختياري)" else "سيُستعاد من الملف المختار ✓")
            }
            Text("بدون ملف تُستعاد المحادثات من النسخة الاحتياطية المشفّرة على الخادم إن وُجدت.",
                color = PM.secondary, fontSize = 12.sp, textAlign = TextAlign.Center)
        }

        error?.let { Text(it, color = PM.danger, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp)) }

        Button(
            onClick = { if (signUp) core.signUp(login, handle, password, nickname) else core.login(login, password, restoreFile) },
            enabled = canSubmit, shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 20.dp).height(52.dp),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            else Text(if (signUp) "إنشاء الحساب" else "دخول", fontSize = 17.sp)
        }
        if (busy) Text("يُشتق مفتاح التشفير من كلمة المرور، قد يستغرق ذلك لحظات…", color = PM.secondary, fontSize = 12.sp,
            modifier = Modifier.padding(top = 8.dp), textAlign = TextAlign.Center)
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, secret: Boolean = false, ascii: Boolean = true) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else if (ascii) KeyboardType.Ascii else KeyboardType.Text, autoCorrectEnabled = !ascii && !secret),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
    )
}

@Composable
private fun Hint(t: String, color: androidx.compose.ui.graphics.Color = PM.secondary) =
    Text(t, color = color, fontSize = 12.sp, modifier = Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp))
