// Copyright © 2026 za7ef
// Liquid-glass menus, alerts and sheet styling (replaces the flat Material DropdownMenu / AlertDialog look).
// Menu: glass card (26 dp, blur + rim) anchored to its button, scale + fade spring from the button's corner,
// 17 sp rows with hairlines, title on the right and the icon on the left like the iOS Arabic menus.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/** One menu row. [checked] non-null makes it a toggle (check mark on the right when on); [divider] draws a thick break above it. */
class GlassMenuItem(val title: String, val icon: PMIcon? = null, val danger: Boolean = false, val checked: Boolean? = null,
                    val divider: Boolean = false, val keepOpen: Boolean = false, val onClick: () -> Unit)

private val MENU_TINT get() = if (Appearance.dark) Color(0xFF1C1B26).copy(alpha = 0.72f) else Color(0xFFF7F7FA).copy(alpha = 0.86f)
private val HAIRLINE get() = if (Appearance.dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.10f)

/** Above the anchor when it fits (else below), its physical left or right edge lined up with the anchor's. */
private class MenuPosition(val alignLeft: Boolean, val gap: Int, val preferAbove: Boolean, val onPlaced: (above: Boolean) -> Unit) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (if (alignLeft) anchorBounds.left else anchorBounds.right - popupContentSize.width)
            .coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width))
        val aboveY = anchorBounds.top - gap - popupContentSize.height
        val belowY = anchorBounds.bottom + gap
        val above = if (preferAbove) aboveY >= 0 || belowY + popupContentSize.height > windowSize.height
                    else belowY + popupContentSize.height > windowSize.height && aboveY >= 0
        onPlaced(above)
        return IntOffset(x, (if (above) aboveY else belowY).coerceIn(0, maxOf(0, windowSize.height - popupContentSize.height)))
    }
}

/**
 * Glass popover. Place it inside a Box together with its anchor (like DropdownMenu).
 * [alignLeft]: line it up with the anchor's physical left edge (the «+» button), otherwise the right edge.
 */
@Composable
fun GlassMenu(expanded: Boolean, onDismiss: () -> Unit, items: List<GlassMenuItem>, alignLeft: Boolean = true,
              preferAbove: Boolean = true, width: Dp = 250.dp, header: (@Composable () -> Unit)? = null,
              focusable: Boolean = true) {
    val vis = remember { MutableTransitionState(false) }
    vis.targetState = expanded
    if (!vis.currentState && !vis.targetState) return
    val density = LocalDensity.current
    var above by remember { mutableStateOf(preferAbove) }
    val provider = remember(alignLeft, preferAbove) { MenuPosition(alignLeft, with(density) { 8.dp.roundToPx() }, preferAbove) { above = it } }
    Popup(popupPositionProvider = provider, onDismissRequest = onDismiss, properties = PopupProperties(focusable = focusable)) {   // non-focusable keeps the text field's focus, so the keyboard stays up
        val origin = TransformOrigin(if (alignLeft) 0.1f else 0.9f, if (above) 1f else 0f)
        AnimatedVisibility(vis,
            enter = scaleIn(spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.3f, transformOrigin = origin) + fadeIn(tween(140)),
            exit = scaleOut(tween(160), targetScale = 0.5f, transformOrigin = origin) + fadeOut(tween(140))) {
            CompositionLocalProvider(LocalLayoutDirection provides io.github.za7ef.projectm.core.L.dir) {
                Column(Modifier.padding(6.dp).width(width).glass(RoundedCornerShape(26.dp), tint = MENU_TINT, blur = 24.dp)) {
                    header?.let { it(); Box(Modifier.fillMaxWidth().height(6.dp).background(Color.Black.copy(alpha = 0.18f))) }
                    items.forEachIndexed { i, it ->
                        if (i > 0) Box(Modifier.fillMaxWidth().height(if (it.divider) 6.dp else 0.5.dp)
                            .background(if (it.divider) Color.Black.copy(alpha = 0.18f) else HAIRLINE))
                        MenuRow(it) { it.onClick(); if (!it.keepOpen) onDismiss() }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuRow(it: GlassMenuItem, click: () -> Unit) {
    val color = if (it.danger) PM.danger else PM.text
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).clickable(onClick = click).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        // RTL: first child sits on the right
        if (it.checked != null) {
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { if (it.checked) Glyph(PMIcon.check, PM.accent, Modifier.size(18.dp)) }
            Spacer(Modifier.width(8.dp))
        }
        Text(it.title, color = color, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        it.icon?.let { ic -> Spacer(Modifier.width(12.dp)); Glyph(ic, color, Modifier.size(22.dp)) }
    }
}

/** Drop-in for the Material AlertDialog calls in this app, drawn as a glass card. */
@Composable
fun GlassAlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, dismissButton: (@Composable () -> Unit)? = null,
                     title: (@Composable () -> Unit)? = null, text: (@Composable () -> Unit)? = null) {
    Dialog(onDismissRequest) {
        CompositionLocalProvider(LocalLayoutDirection provides io.github.za7ef.projectm.core.L.dir) {
            // 1.7.4: iOS UIAlertController copy: 270 dp, centred title (17 semibold) + message (13), full-width buttons split by hairlines
            Column(Modifier.width(270.dp).glass(RoundedCornerShape(14.dp), tint = MENU_TINT, blur = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 19.dp, bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    title?.let {
                        androidx.compose.material3.ProvideTextStyle(androidx.compose.ui.text.TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = PM.text,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)) { it() }
                    }
                    text?.let {
                        Spacer(Modifier.height(4.dp))
                        androidx.compose.material3.ProvideTextStyle(androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = PM.text,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)) { it() }
                    }
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(HAIRLINE))
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    // iOS order in RTL: cancel on the right (start), the action on the left
                    dismissButton?.let { d ->
                        Box(Modifier.weight(1f).heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                            androidx.compose.material3.ProvideTextStyle(androidx.compose.ui.text.TextStyle(fontSize = 17.sp, color = PM.accent)) { d() }
                        }
                        Box(Modifier.width(0.5.dp).fillMaxHeight().background(HAIRLINE))
                    }
                    Box(Modifier.weight(1f).heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                        androidx.compose.material3.ProvideTextStyle(androidx.compose.ui.text.TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = PM.accent)) { confirmButton() }
                    }
                }
            }
        }
    }
}

/** Bottom-sheet look shared by the app's sheets: translucent dark glass with a 26 dp top. */
object GlassSheet {
    val color get() = if (Appearance.dark) Color(0xFF1C1B26).copy(alpha = 0.90f) else Color(0xFFF7F7FA).copy(alpha = 0.95f)
    val shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
}
