// Copyright © 2026 za7ef
// 1.7.4: iOS inset-grouped list pieces, copied from the SwiftUI List look: 26 dp cards on surface, 17 sp rows with an
// accent SF-style icon on the right (RTL start), value + chevron on the left, hairlines inset under the title, purple toggles.
package io.github.za7ef.projectm.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** iOS UISwitch: 51×31, app-accent track when on, white knob with a soft shadow. */
@Composable
fun IOSSwitch(on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val track by animateColorAsState(if (on) PM.accent else Color(0xFF39393D), label = "sw")
    val x by animateDpAsState(if (on) 22.dp else 2.dp, spring(dampingRatio = 0.8f, stiffness = 500f), label = "swx")
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    // iOS mirrors UISwitch in Arabic: OFF thumb at the start (right in RTL), ON at the end. requiredSize stops a long
    // row title from squeezing the track (that clipped the ON thumb).
    Box(Modifier.requiredSize(51.dp, 31.dp).clip(RoundedCornerShape(50)).background(track)
        .clickable(remember { MutableInteractionSource() }, indication = null, enabled = enabled) {
            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove); onChange(!on)
        }) {
        Box(Modifier.offset(x = x, y = 2.dp).requiredSize(27.dp).shadow(3.dp, CircleShape, clip = false).clip(CircleShape).background(Color.White))
    }
}

/** Section header above a card (13 sp secondary). */
@Composable
fun IOSHeader(t: String) = Text(t, color = PM.secondary, fontSize = 15.sp, modifier = Modifier.padding(start = 36.dp, end = 36.dp, top = 22.dp, bottom = 6.dp))

/** Footer under a card. */
@Composable
fun IOSFooter(t: String) = Text(t, color = PM.secondary, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(start = 36.dp, end = 36.dp, top = 8.dp, bottom = 4.dp))

/** The card. Rows draw their own top hairline; the first one is hidden. */
@Composable
fun IOSCard(top: Int = 20, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = top.dp).clip(RoundedCornerShape(26.dp)).background(PM.surface)) {
        Column(Modifier.offset(y = (-1).dp), content = content)
    }
}

/** One row: icon, title, optional value, chevron when it navigates, or a toggle. */
@Composable
fun IOSRow(title: String, icon: PMIcon? = null, value: String? = null, color: Color = PM.text, iconColor: Color = PM.accent,
           chevron: Boolean = false, toggle: Boolean? = null, onToggle: (Boolean) -> Unit = {}, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        Box(Modifier.padding(start = if (icon != null) 62.dp else 20.dp).fillMaxWidth().height(0.5.dp).background(PM.separator))
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) { Glyph(it, iconColor, Modifier.size(24.dp)) }; Spacer(Modifier.width(12.dp)) }
            Text(title, color = color, fontSize = 17.sp, modifier = Modifier.weight(1f))
            value?.let { Text(it, color = PM.secondary, fontSize = 17.sp, maxLines = 1, modifier = Modifier.padding(start = 8.dp)) }
            if (toggle != null) IOSSwitch(toggle) { onToggle(it) }
            else if (chevron) Glyph(PMIcon.chevronSmall, PM.tertiary, Modifier.padding(start = 8.dp).size(14.dp))
        }
    }
}

/** A toggle row that keeps its own state (for prefs read once). */
@Composable
fun IOSToggleRow(title: String, initial: Boolean, icon: PMIcon? = null, onChange: (Boolean) -> Unit) {
    var on by remember { mutableStateOf(initial) }
    IOSRow(title, icon, toggle = on, onToggle = { on = it; onChange(it) }) { on = !on; onChange(on) }
}
