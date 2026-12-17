// Copyright © 2026 za7ef
// 1.7.6: exact copy of iOS OnboardingView: «إنشاء حساب» first, two steps (login name + password + policies → @handle + nickname),
// the same hints and wording, and «تسجيل الدخول» with restore from a backup file (named, cancellable).
package io.github.za7ef.projectm.ui


import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L
import io.github.za7ef.projectm.core.NameFilter
import io.github.za7ef.projectm.core.PasswordPolicy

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
                if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null } }.getOrNull() ?: L.s(R.string.s0415)
        } else core.lastError.value = L.s(R.string.s0417)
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
        !Regex("^[a-z0-9_.]*$").matches(login) -> L.s(R.string.s0383)
        login.length < 3 -> L.s(R.string.s0198)
        login.length > 32 -> L.s(R.string.s0199)
        else -> null
    }
    val handleHint: Pair<String, Boolean> = when {
        handle.isEmpty() -> L.s(R.string.s1000) to false
        !handleOk -> L.s(R.string.s0392) to true
        // 2.11 / 1.10: offensive or reserved handles (the server enforces the same list)
        NameFilter.checkHandle(handle) == NameFilter.Problem.RESERVED -> L.s(R.string.name_reserved) to true
        NameFilter.checkHandle(handle) == NameFilter.Problem.OFFENSIVE -> L.s(R.string.name_bad) to true
        handleFree == false -> L.s(R.string.s1022) to true
        handle == login -> L.s(R.string.s1090) to false
        handleFree == true -> L.s(R.string.s0391) to false
        else -> "" to false
    }
    val passwordHint: String? = if (!signUp) null else when {
        confirm.isNotEmpty() && confirm != password -> L.s(R.string.s0825)
        else -> null
    }
    val valid = if (signUp) {
        if (step == 1) nameOk && PasswordPolicy.acceptable(password) && confirm == password && accepted
        else handleOk && handleFree != false && NameFilter.checkHandle(handle) == null && !NameFilter.textBad(nickname)
    } else nameOk && password.isNotEmpty()

    // 2.11: ban message (live ban, reconnect or sign-in attempt), as the iOS alert
    val bannedNotice by core.bannedNotice.collectAsStateWithLifecycle()
    bannedNotice?.let { msg ->
        GlassAlertDialog(onDismissRequest = { core.bannedNotice.value = null },
            title = { Text(L.s(R.string.ban_title)) },
            text = { Text(msg, color = PM.secondary) },
            confirmButton = { androidx.compose.material3.TextButton({ core.bannedNotice.value = null }) { Text(L.s(R.string.s0672)) } })
    }

    Column(Modifier.fillMaxSize().background(PM.bg).systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(22.dp)) {
        // lock.shield.fill in a glass circle
        Box(Modifier.padding(top = 30.dp).size(120.dp).glass(CircleShape), contentAlignment = Alignment.Center) {
            Glyph(PMIcon.lock, PM.accent, Modifier.size(60.dp))
        }
        Text("Wasm Chat", fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text(L.s(R.string.s0708), color = PM.secondary, textAlign = TextAlign.Center)

        // segmented: إنشاء حساب | تسجيل الدخول
        Row(Modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = 0.10f)).padding(2.dp)) {
            listOf(true to L.s(R.string.s0166), false to L.s(R.string.s0493)).forEach { (m, t) ->
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(7.dp)).background(if (signUp == m) Color.White.copy(alpha = 0.22f) else Color.Transparent)
                    .clickable { if (signUp != m) { signUp = m; core.lastError.value = null; confirm = ""; step = 1 } }, contentAlignment = Alignment.Center) {
                    Text(t, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        if (signUp && step == 2) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(L.s(R.string.s0388), handle, L.s(R.string.s0025)) { v -> handle = v.lowercase().replace(" ", "").replace("@", "") }
                Hint(handleHint.first, handleHint.second)
                Text(L.s(R.string.s0394, handle.ifEmpty { L.s(R.string.a0060) }),
                    fontSize = 12.sp, color = PM.secondary, modifier = Modifier.fillMaxWidth())
                Field(L.s(R.string.s0367), nickname, L.s(R.string.s0910), ascii = false) { nickname = it.take(32) }
                if (NameFilter.textBad(nickname)) Hint(L.s(R.string.text_bad), true)
                // 1.8: only needed when the developer limits sign-ups to invite codes
                Field(io.github.za7ef.projectm.core.SupportText.invite + L.s(R.string.s0003), invite, "XXXXXXXX") { v -> invite = v.uppercase().filter { it.isLetterOrDigit() }.take(8) }
                Text(L.s(R.string.s1064), fontSize = 12.sp, color = PM.secondary, modifier = Modifier.fillMaxWidth())
                Text(L.s(R.string.s0702), fontSize = 14.sp, color = PM.accent, modifier = Modifier.align(Alignment.CenterHorizontally).clickable { step = 1; core.lastError.value = null }.padding(6.dp))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Field(L.s(R.string.s0197), login, "a-z 0-9 _ .") { v -> login = v.lowercase().replace(" ", "") }
                if (signUp) Hint(nameHint ?: L.s(R.string.s0209), nameHint != null)
                Field(L.s(R.string.s0820), password, "••••••••", secret = true) { password = it }
                if (signUp) {
                    PasswordStrength(password)
                    Field(L.s(R.string.s0475), confirm, "••••••••", secret = true) { confirm = it }
                    passwordHint?.let { Hint(it, true) }
                }
            }
            if (signUp) {
                Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(14.dp), verticalAlignment = Alignment.Top) {
                    Text("⚠︎", color = ORANGE, fontSize = 16.sp, modifier = Modifier.padding(end = 8.dp))
                    Text(L.s(R.string.s0854),
                        fontSize = 13.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(L.s(R.string.s0732), color = PM.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable { policy = PolicyKind.terms })
                    Text(L.s(R.string.s0733), color = PM.accent, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable { policy = PolicyKind.privacy })
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.s(R.string.s0422), fontSize = 14.sp, modifier = Modifier.weight(1f))
                    IOSSwitch(accepted) { accepted = it }
                }
            } else {
                Row(Modifier.glass(RoundedCornerShape(50)).clickable { picker.launch(arrayOf("*/*")) }.padding(horizontal = 18.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Glyph(PMIcon.doc, PM.accent, Modifier.size(18.dp))
                    Text(restoreName?.let { L.s(R.string.s0734, it) } ?: L.s(R.string.s0193), color = PM.accent, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp))
                }
                if (restoreName != null) Text(L.s(R.string.s0160), color = PM.accent, fontSize = 13.sp,
                    modifier = Modifier.clickable { restoreFile = null; restoreName = null })
                Text(L.s(R.string.s0316), fontSize = 12.sp, color = PM.secondary, textAlign = TextAlign.Center)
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
            else Text(if (!signUp) L.s(R.string.s0493) else if (step == 1) L.s(R.string.s0279) else L.s(R.string.s0165), fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                color = if (enabled) Color.White else PM.tertiary)
        }
        Text(if (signUp) L.s(R.string.s0630)
             else L.s(R.string.s1060),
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
