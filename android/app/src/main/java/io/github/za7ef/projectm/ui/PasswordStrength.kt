// Copyright © 2026 za7ef
// 1.10: live password strength meter + requirement checklist (same layout as iOS PasswordStrengthView).
package io.github.za7ef.projectm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L
import io.github.za7ef.projectm.core.PasswordPolicy

internal val strengthColors = listOf(Color(0xFFFF3B30), Color(0xFFFF9500), Color(0xFF34C759), Color(0xFF30B0C7))

@Composable
internal fun PasswordStrength(password: String, modifier: Modifier = Modifier) {
    val c = PasswordPolicy.checks(password)
    val level = PasswordPolicy.level(password)
    val color = strengthColors[level]
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (password.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (i in 0..3) Box(Modifier.weight(1f).height(4.dp).background(if (i <= level) color else PM.tertiary, RoundedCornerShape(2.dp)))
                }
                Text(L.s(listOf(R.string.pw_s0, R.string.pw_s1, R.string.pw_s2, R.string.pw_s3)[level]),
                    color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Req(c.length, L.s(R.string.pw_len))
        Req(c.upper, L.s(R.string.pw_upper))
        Req(c.digit, L.s(R.string.pw_digit))
        Req(c.symbol, L.s(R.string.pw_symbol))
        if (password.isNotEmpty() && !c.notCommon) Req(false, L.s(R.string.pw_common))
    }
}

@Composable
private fun Req(ok: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // iOS checkmark.circle.fill / circle
        Box(Modifier.size(14.dp).then(if (ok) Modifier.background(strengthColors[2], CircleShape) else Modifier.border(1.dp, PM.secondary, CircleShape)),
            contentAlignment = Alignment.Center) {
            if (ok) Text("✓", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        Text(text, fontSize = 12.sp, color = if (ok) PM.text else PM.secondary)
    }
}
