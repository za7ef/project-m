// Copyright © 2026 za7ef
// 1.8.2: «المظهر», a 1:1 port of iOS AppearanceSettingsView: live preview, الوضع, sent / received / app colours,
// text size, chat list, wallpaper and «استعادة الافتراضي», in the same order.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.github.za7ef.projectm.core.Core

@Composable
fun AppearancePage(core: Core, back: () -> Unit) {
    var wall by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    if (wall) { BackHandler { wall = false }; WallpaperPage(core, null) { wall = false }; return }
    val tick by core.wallpaperTick.collectAsState()
    ListPage(L.s(R.string.s0386), back) {
        item { key(tick) { BubblePreview(core) } }
        item {
            IOSHeader(L.s(R.string.s0440))
            IOSCard(top = 0) {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    SegmentedPicker(ThemeMode.entries.map { it.title }, Appearance.theme.ordinal) { Appearance.updateTheme(ThemeMode.entries[it]) }
                }
            }
        }
        item {
            IOSHeader(L.s(R.string.s0887))
            IOSCard(top = 0) { ColorDots(Appearance.sentColor) { Appearance.updateSent(it) } }
        }
        item {
            IOSHeader(L.s(R.string.s0888))
            IOSCard(top = 0) {
                IOSRow(L.s(R.string.s0718), toggle = Appearance.receivedColor == null,
                    onToggle = { Appearance.updateReceived(if (it) null else Appearance.lightGray) })
                Appearance.receivedColor?.let { rc ->
                    Box(Modifier.fillMaxWidth().height(0.5.dp).padding(start = 20.dp).background(PM.separator))
                    ColorDots(rc, extra = listOf(Appearance.lightGray, Appearance.darkGray)) { Appearance.updateReceived(it) }
                }
            }
            IOSFooter(L.s(R.string.s1047))
        }
        item {
            IOSHeader(L.s(R.string.s0886))
            IOSCard(top = 0) { ColorDots(Appearance.accent) { Appearance.updateAccent(it) } }
        }
        item {
            IOSHeader(L.s(R.string.s0649))
            IOSCard(top = 0) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.s(R.string.s0077), fontSize = 13.sp)
                    Slider(Appearance.textSize, { Appearance.updateTextSize(Math.round(it).toFloat()) }, valueRange = 14f..24f, steps = 9,
                        colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = PM.accent, inactiveTrackColor = PM.surface2,
                            activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                    Text(L.s(R.string.s0077), fontSize = 22.sp)
                }
            }
        }
        item {
            IOSHeader(L.s(R.string.s0788))
            IOSCard(top = 0) {
                var menu by remember { mutableStateOf(false) }
                Box {
                    IOSRow(L.s(R.string.s0814), value = Appearance.density.title, chevron = true) { menu = true }
                    GlassMenu(menu, { menu = false }, alignLeft = true, preferAbove = false, width = 200.dp, items = ListDensity.entries.map { d ->
                        GlassMenuItem(d.title, checked = Appearance.density == d) { Appearance.updateDensity(d) }
                    })
                }
                IOSRow(L.s(R.string.s0951), toggle = Appearance.showPreview, onToggle = { core.setShowPreview(it) }) { core.setShowPreview(!Appearance.showPreview) }
            }
        }
        item {
            IOSCard { IOSRow(L.s(R.string.s0688), PMIcon.photo, color = PM.accent) { wall = true } }
            IOSFooter(L.s(R.string.s1073))
        }
        item {
            IOSCard { IOSRow(L.s(R.string.s0192), color = PM.danger) { confirmReset = true } }
        }
    }
    if (confirmReset) {
        // iOS resets at once (role: .destructive); one tap here too
        LaunchedEffect(Unit) { Appearance.resetDefaults(); core.setShowPreview(true); core.setWallpaper(null, null); confirmReset = false }
    }
}

/** iOS BubblePreview: two bubbles on the default wallpaper, following colours, text size and theme live. */
@Composable
private fun BubblePreview(core: Core) {
    val ts = Appearance.textSize
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).clip(RoundedCornerShape(22.dp))) {
        WallpaperView(core.defaultWallpaper(), Modifier.matchParentSize())
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // RTL: Start = right (theirs), End = left (mine), as in the chat
            PreviewBubble(L.s(R.string.s0927), Appearance.receivedFill, null, ts, Alignment.Start)
            val s = Appearance.sentColor
            PreviewBubble(L.s(R.string.s0608), s, Brush.verticalGradient(listOf(lighten(s), s)), ts, Alignment.End)
        }
    }
}

@Composable
private fun ColumnScope.PreviewBubble(t: String, fill: Color, brush: Brush?, ts: Float, align: Alignment.Horizontal) {
    Text(t, color = Appearance.textOn(fill), fontSize = ts.sp, lineHeight = (ts * 1.3f).sp,
        style = TextStyle(textDirection = TextDirection.Content),
        modifier = Modifier.align(align).padding(horizontal = 0.dp).widthIn(max = 280.dp).clip(RoundedCornerShape(18.dp))
            .then(if (brush != null) Modifier.background(brush) else Modifier.background(fill)).padding(horizontal = 14.dp, vertical = 9.dp))
}

/** SwiftUI Color.gradient: a slightly lighter top */
private fun lighten(c: Color) = Color(c.red + (1 - c.red) * 0.12f, c.green + (1 - c.green) * 0.12f, c.blue + (1 - c.blue) * 0.12f, c.alpha)

/** iOS segmented Picker (grouped list style). */
@Composable
fun SegmentedPicker(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val dark = Appearance.dark
    Row(Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(50)).background(if (dark) Color(0xFF2C2C2E) else Color(0xFFEEEEF0)).padding(3.dp)) {
        labels.forEachIndexed { i, l ->
            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50))
                .background(if (i == selected) (if (dark) Color(0xFF636366) else Color.White) else Color.Transparent).clickable { onSelect(i) },
                contentAlignment = Alignment.Center) {
                Text(l, color = PM.text, fontSize = 14.sp, fontWeight = if (i == selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

/** iOS ColorRow: preset swatches (+ extras) and the custom colour picker with its rainbow ring. */
@Composable
private fun ColorDots(selection: Color, extra: List<Color> = emptyList(), pick: (Color) -> Unit) {
    var custom by remember { mutableStateOf(false) }
    val all = Appearance.presets.map { it.second } + extra
    val isCustom = all.none { Appearance.close(it, selection) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        all.forEach { c ->
            Box(Modifier.size(34.dp).clip(CircleShape).background(c).border(1.dp, PM.text.copy(alpha = 0.12f), CircleShape).clickable { pick(c) },
                contentAlignment = Alignment.Center) {
                if (Appearance.close(c, selection)) Glyph(PMIcon.check, Appearance.textOn(c), Modifier.size(16.dp))
            }
        }
        // system ColorPicker well: rainbow ring around the current colour
        Box(Modifier.size(28.dp).clip(CircleShape)
            .background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
            .clickable { custom = true }.padding(3.dp).clip(CircleShape).background(PM.surface).padding(2.dp).clip(CircleShape).background(selection),
            contentAlignment = Alignment.Center) {
            if (isCustom) Glyph(PMIcon.check, Appearance.textOn(selection), Modifier.size(11.dp))
        }
    }
    if (custom) ColorPickerDialog(selection, { custom = false }) { pick(it); custom = false }
}

/** «لون مخصص»: hue ring-free HSV picker (saturation/brightness square + hue bar), Compose only. */
@Composable
private fun ColorPickerDialog(start: Color, dismiss: () -> Unit, done: (Color) -> Unit) {
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(android.graphics.Color.argb(255, (start.red * 255).toInt(), (start.green * 255).toInt(), (start.blue * 255).toInt()), it) } }
    var h by remember { mutableFloatStateOf(hsv[0]) }
    var s by remember { mutableFloatStateOf(hsv[1]) }
    var v by remember { mutableFloatStateOf(hsv[2]) }
    val cur = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)))
    Dialog(dismiss) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(PM.surface).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L.s(R.string.s0891), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = PM.text, modifier = Modifier.weight(1f))
                Box(Modifier.size(34.dp).clip(CircleShape).background(cur).border(1.dp, PM.text.copy(alpha = 0.12f), CircleShape))
            }
            val hueColor = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, 1f, 1f)))
            Box(Modifier.fillMaxWidth().aspectRatio(1.4f).clip(RoundedCornerShape(14.dp))
                .pointerInput(Unit) {
                    fun set(o: Offset) { s = (o.x / size.width).coerceIn(0f, 1f); v = 1f - (o.y / size.height).coerceIn(0f, 1f) }
                    awaitPointerEventScope { while (true) { val e = awaitPointerEvent(); e.changes.firstOrNull()?.let { if (it.pressed) { set(it.position); it.consume() } } } }
                }) {
                Canvas(Modifier.matchParentSize()) {
                    drawRect(Brush.horizontalGradient(listOf(Color.White, hueColor)))
                    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                    drawCircle(Color.White, 9.dp.toPx(), Offset(s * size.width, (1 - v) * size.height), style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
                }
            }
            Box(Modifier.fillMaxWidth().height(28.dp).clip(RoundedCornerShape(50))
                .pointerInput(Unit) {
                    awaitPointerEventScope { while (true) { val e = awaitPointerEvent(); e.changes.firstOrNull()?.let { if (it.pressed) { h = (it.position.x / size.width).coerceIn(0f, 1f) * 360f; it.consume() } } } }
                }) {
                Canvas(Modifier.matchParentSize()) {
                    drawRect(Brush.horizontalGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
                    drawCircle(Color.White, size.height / 2 - 2.dp.toPx(), Offset(h / 360f * size.width, size.height / 2), style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(L.s(R.string.s0152), color = PM.accent, fontSize = 17.sp, modifier = Modifier.weight(1f).clip(RoundedCornerShape(50)).background(PM.surface2)
                    .clickable(onClick = dismiss).padding(vertical = 11.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Text(L.s(R.string.s0584), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).clip(RoundedCornerShape(50))
                    .background(PM.accent).clickable { done(cur) }.padding(vertical = 11.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}
