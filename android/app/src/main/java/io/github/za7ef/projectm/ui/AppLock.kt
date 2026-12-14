// Copyright © 2026 za7ef
// 1.8: app lock with fingerprint/face or the device PIN (platform BiometricPrompt, no extra library). Same as iOS Face ID lock.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object AppLock {
    fun authenticate(ctx: Context, title: String, done: (Boolean) -> Unit) {
        val b = BiometricPrompt.Builder(ctx).setTitle(title).setSubtitle("Project M")
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        else @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
        runCatching {
            b.build().authenticate(CancellationSignal(), ctx.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = done(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = done(false)
            })
        }.onFailure { done(false) }
    }
}

/** Full-screen lock (iOS LockScreen): app icon, «Project M مقفل», unlock button. */
@Composable
fun LockScreen(onUnlock: () -> Unit) {
    val ctx = LocalContext.current
    fun ask() = AppLock.authenticate(ctx, L.s(R.string.s0778)) { if (it) onUnlock() }
    LaunchedEffect(Unit) { ask() }
    Box(Modifier.fillMaxSize().background(PM.bg).clickable(enabled = false) {}, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Glyph(PMIcon.lock, PM.accent, Modifier.size(54.dp))
            Text(L.s(R.string.s0032), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 18.dp))
            Text(L.s(R.string.s0233), color = PM.secondary, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
            Text(L.s(R.string.s0777), color = androidx.compose.ui.graphics.Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 28.dp).clip(RoundedCornerShape(50)).background(PM.accent).clickable { ask() }.padding(horizontal = 44.dp, vertical = 13.dp))
        }
    }
}
