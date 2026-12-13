// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object PM {
    val bg = Color(0xFF0B0A10)
    val surface = Color(0xFF17151F)
    val surface2 = Color(0xFF221F2C)
    val accent = Color(0xFF8B5CF6)
    val accentSoft = Color(0xFF3B2A66)
    val text = Color(0xFFF3F1F8)
    val secondary = Color(0xFF9B97A8)
    val danger = Color(0xFFFF5A6A)
    val outBubble = Color(0xFF6D43E0)
    val inBubble = Color(0xFF24212E)
}

private val scheme = darkColorScheme(
    primary = PM.accent, onPrimary = Color.White,
    secondary = PM.accent, background = PM.bg, onBackground = PM.text,
    surface = PM.surface, onSurface = PM.text, surfaceVariant = PM.surface2, onSurfaceVariant = PM.secondary,
    surfaceContainer = PM.surface, surfaceContainerHigh = PM.surface2, surfaceContainerLow = PM.surface,
    error = PM.danger, outline = PM.surface2, outlineVariant = PM.surface2,
)

/** Arabic, right to left, dark, purple accent; system Arabic font (no bundled fonts). */
@Composable
fun PMTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = Typography()) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(color = PM.bg, contentColor = PM.text, modifier = Modifier.fillMaxSize()) { content() }
        }
    }
}

/**
 * Top bar with a soft fade into the content instead of a hard edge or divider
 * (the Android counterpart of the iOS soft scroll-edge effect).
 */
@Composable
fun SoftTopBar(title: String, modifier: Modifier = Modifier, navigation: (@Composable () -> Unit)? = null,
               actions: @Composable RowScope.() -> Unit = {}) {
    Box(modifier.fillMaxWidth().background(Brush.verticalGradient(
        0f to PM.bg, 0.7f to PM.bg.copy(alpha = 0.92f), 1f to PM.bg.copy(alpha = 0f)))) {
        Row(Modifier.statusBarsPadding().fillMaxWidth().height(56.dp).padding(horizontal = 8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            if (navigation != null) navigation()
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp).weight(1f))
            actions()
        }
    }
}

@Composable
fun SectionTitle(t: String) =
    Text(t, color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 6.dp))
