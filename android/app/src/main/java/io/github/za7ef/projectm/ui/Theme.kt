// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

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
    val bg = Color(0xFF000000)                 // iOS dark systemBackground
    val surface = Color(0xFF1C1C1E)            // secondarySystemBackground / grouped cards
    val surface2 = Color(0xFF2C2C2E)           // tertiary
    val separator = Color(0xFF38383A)
    val accent = Color(0xFF8C59F2)             // purple preset (0.55, 0.35, 0.95), as on his iPhone
    val accentSoft = Color(0xFF2E2150)
    val text = Color(0xFFFFFFFF)
    val secondary = Color(0x99EBEBF5)          // iOS secondaryLabel (dark)
    val tertiary = Color(0x4DEBEBF5)
    val danger = Color(0xFFFF453A)
    val green = Color(0xFF30D158)
    val outBubble = Color(0xFF8C59F2)          // the purple preset (0.55, 0.35, 0.95)
    val inBubble = Color(0xFF333338)           // RGBA.darkGray (0.20, 0.20, 0.22)
    /** chat wallpaper: the navy-purple gradient of the iPhone app */
    val chatTop = Color(0xFF2C2E4C)
    val chatBottom = Color(0xFF1B1C30)
    val avatarGradients = listOf(
        listOf(Color(0xFFFF9E6B), Color(0xFFFF5E61)),
        listOf(Color(0xFF7AD6A8), Color(0xFF2EB57D)),
        listOf(Color(0xFF9EA8FF), Color(0xFF5C6BFF)),
        listOf(Color(0xFFFFD46B), Color(0xFFFFB000)),
        listOf(Color(0xFFD999FF), Color(0xFF9E52F2)),
    )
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
                GlassCircleButton(PMIcon.chevronBack, "رجوع", onClick = back)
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
    PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 60.dp, bottom = 120.dp)

/** iOS insetGrouped List section: a #1C1C1E card, radius 26, rows separated by inset hairlines. */
@Composable
fun ListCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(26.dp))
        .background(Color(0xFF1C1C1E)), content = content)
}

/** Hairline between rows of a [ListCard], inset past the avatar like iOS. */
@Composable
fun RowHairline(inset: Dp = 76.dp) {
    Box(Modifier.fillMaxWidth().padding(start = inset).height(0.5.dp).background(Color.White.copy(alpha = 0.12f)))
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
