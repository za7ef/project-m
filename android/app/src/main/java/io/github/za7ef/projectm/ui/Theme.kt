// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp

/** Colors taken from the iOS app (AppSettings defaults and the iOS dark system colors). */
object PM {
    // 1.8.2: light and dark palettes (iOS system colours); the accent and bubbles follow «المظهر»
    private val d get() = Appearance.dark
    val bg get() = if (d) Color(0xFF000000) else Color(0xFFF2F2F7)           // systemGroupedBackground
    val surface get() = if (d) Color(0xFF1C1C1E) else Color(0xFFFFFFFF)      // grouped cards
    val surface2 get() = if (d) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)
    val separator get() = if (d) Color(0xFF38383A) else Color(0xFFC6C6C8)
    val accent get() = Appearance.accent
    val accentSoft get() = Appearance.accent.copy(alpha = if (d) 0.28f else 0.18f)
    val text get() = if (d) Color(0xFFFFFFFF) else Color(0xFF000000)
    val secondary get() = if (d) Color(0x99EBEBF5) else Color(0x993C3C43)  // secondaryLabel
    val tertiary get() = if (d) Color(0x4DEBEBF5) else Color(0x4D3C3C43)
    val danger get() = if (d) Color(0xFFFF453A) else Color(0xFFFF3B30)
    val green get() = if (d) Color(0xFF30D158) else Color(0xFF34C759)
    val outBubble get() = Appearance.sentColor
    val inBubble get() = Appearance.receivedFill
    /** glass fill that reads on both palettes */
    val glassTint get() = if (d) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.6f)
    val switchOff get() = if (d) Color(0xFF39393D) else Color(0xFFE9E9EB)
    /** chat wallpaper: the navy-purple gradient of the iPhone app (a soft light version in light mode) */
    val chatTop get() = if (d) Color(0xFF2C2E4C) else Color(0xFFE9EAF6)
    val chatBottom get() = if (d) Color(0xFF1B1C30) else Color(0xFFF6F6FB)
    val avatarGradients = listOf(
        listOf(Color(0xFFFF9E6B), Color(0xFFFF5E61)),
        listOf(Color(0xFF7AD6A8), Color(0xFF2EB57D)),
        listOf(Color(0xFF9EA8FF), Color(0xFF5C6BFF)),
        listOf(Color(0xFFFFD46B), Color(0xFFFFB000)),
        listOf(Color(0xFFD999FF), Color(0xFF9E52F2)),
    )
}

@Composable
private fun pmScheme(dark: Boolean): ColorScheme = if (dark) darkColorScheme(
    primary = PM.accent, onPrimary = Color.White,
    secondary = PM.accent, background = PM.bg, onBackground = PM.text,
    surface = PM.surface, onSurface = PM.text, surfaceVariant = PM.surface2, onSurfaceVariant = PM.secondary,
    surfaceContainer = PM.surface, surfaceContainerHigh = PM.surface2, surfaceContainerLow = PM.surface,
    error = PM.danger, outline = PM.surface2, outlineVariant = PM.surface2,
) else lightColorScheme(
    primary = PM.accent, onPrimary = Color.White,
    secondary = PM.accent, background = PM.bg, onBackground = PM.text,
    surface = PM.surface, onSurface = PM.text, surfaceVariant = PM.surface2, onSurfaceVariant = PM.secondary,
    surfaceContainer = PM.surface, surfaceContainerHigh = PM.surface2, surfaceContainerLow = PM.surface,
    error = PM.danger, outline = PM.surface2, outlineVariant = PM.surface2,
)

/** Arabic, right to left, dark, purple accent; system Arabic font (no bundled fonts). */
@Composable
fun PMTheme(content: @Composable () -> Unit) {
    // 1.8.2: «الوضع» تلقائي / فاتح / داكن, applied to every screen
    val sys = androidx.compose.foundation.isSystemInDarkTheme()
    if (Appearance.systemDark != sys) Appearance.systemDark = sys
    val view = androidx.compose.ui.platform.LocalView.current
    val darkNow = Appearance.dark
    androidx.compose.runtime.SideEffect {
        (view.context as? android.app.Activity)?.window?.let { w ->
            androidx.core.view.WindowCompat.getInsetsController(w, view).apply { isAppearanceLightStatusBars = !darkNow; isAppearanceLightNavigationBars = !darkNow }
        }
    }
    MaterialTheme(colorScheme = pmScheme(Appearance.dark), typography = Typography()) {
        CompositionLocalProvider(LocalLayoutDirection provides io.github.za7ef.projectm.core.L.dir) {
            Surface(color = PM.bg, contentColor = PM.text, modifier = Modifier.fillMaxSize()) { content() }
        }
    }
}

/**
 * Top bar with a soft fade into the content instead of a hard edge or divider (iOS soft scroll edge).
 * Back is a glass circle; the title is centered like iOS inline titles.
 */
@Composable
fun SoftTopBar(title: String, modifier: Modifier = Modifier, fade: Color = PM.bg, back: (() -> Unit)? = null,
               leading: (@Composable () -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Box(modifier.fillMaxWidth().background(Brush.verticalGradient(
        0f to fade, 0.55f to fade.copy(alpha = 0.85f), 1f to fade.copy(alpha = 0f)))) {
        Box(Modifier.statusBarsPadding().fillMaxWidth().height(60.dp).padding(horizontal = 16.dp)) {
            if (back != null) Box(Modifier.align(androidx.compose.ui.Alignment.CenterStart)) {
                GlassCircleButton(PMIcon.chevronBack, L.s(R.string.s0702), onClick = back)
            }
            // iOS topBarLeading: the right edge in Arabic
            if (leading != null && back == null) Box(Modifier.align(androidx.compose.ui.Alignment.CenterStart)) { leading() }
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                modifier = Modifier.align(androidx.compose.ui.Alignment.Center).padding(horizontal = 56.dp))
            Row(Modifier.align(androidx.compose.ui.Alignment.CenterEnd), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp), content = actions)
        }
    }
}

/** iOS large title (34, bold), the first item of a tab's list. */
@Composable
fun LargeTitle(t: String, sub: String? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 10.dp)) {
        Text(t, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        if (sub != null) Text(sub, color = PM.secondary, fontSize = 13.sp)
    }
}

/** iOS grouped section header: small, secondary, inset like the card. */
@Composable
fun SectionTitle(t: String) =
    Text(t, color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(start = 36.dp, end = 36.dp, top = 22.dp, bottom = 7.dp))

/** List padding under the soft top bar and above the floating tab bar. */
@Composable
fun tabListPadding(): PaddingValues =
    PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 60.dp, bottom = listBottomPadding())

/** 1.8.2: room under every scrolling list: the system navigation bar + the floating tab bar (≈ 76 dp) + a margin,
 *  so the last row always scrolls clear of both. */
@Composable
fun listBottomPadding(): Dp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 76.dp + 32.dp

/** iOS insetGrouped List section: a #1C1C1E card, radius 26, rows separated by inset hairlines. */
@Composable
fun ListCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(26.dp))
        .background(PM.surface), content = content)
}

/** Hairline between rows of a [ListCard], inset past the avatar like iOS. */
@Composable
fun RowHairline(inset: Dp = 76.dp) {
    Box(Modifier.fillMaxWidth().padding(start = inset).height(0.5.dp).background(PM.separator))
}

/** iOS .searchable field under the large title: glass capsule with a magnifier and a placeholder. */
@Composable
fun GlassSearchField(value: String, onChange: (String) -> Unit, prompt: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(44.dp).glass(androidx.compose.foundation.shape.RoundedCornerShape(50)).padding(horizontal = 14.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        androidx.compose.foundation.Canvas(Modifier.size(17.dp)) {
            val k = size.minDimension / 24f
            drawCircle(PM.secondary, 7f * k, androidx.compose.ui.geometry.Offset(10f * k, 10f * k), style = androidx.compose.ui.graphics.drawscope.Stroke(2.2f * k))
            drawLine(PM.secondary, androidx.compose.ui.geometry.Offset(15.2f * k, 15.2f * k), androidx.compose.ui.geometry.Offset(21f * k, 21f * k), 2.4f * k,
                androidx.compose.ui.graphics.StrokeCap.Round)
        }
        Box(Modifier.weight(1f).padding(start = 8.dp)) {
            if (value.isEmpty()) Text(prompt, color = PM.secondary, fontSize = 17.sp, maxLines = 1)
            androidx.compose.foundation.text.BasicTextField(value, onChange, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = PM.text, fontSize = 17.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(PM.accent), modifier = Modifier.fillMaxWidth())
        }
        if (value.isNotEmpty()) Box(Modifier.size(20.dp).clip(androidx.compose.foundation.shape.CircleShape).background(PM.secondary.copy(alpha = 0.5f))
            .clickable { onChange("") }, contentAlignment = androidx.compose.ui.Alignment.Center) {
            Glyph(PMIcon.close, PM.bg, Modifier.size(10.dp))
        }
    }
}
