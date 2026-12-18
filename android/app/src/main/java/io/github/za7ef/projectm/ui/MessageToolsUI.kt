// Copyright © 2026 za7ef
// 1.9.14 (iOS 2.10.17): reply quote / bar, «تمت إعادة التوجيه», «تمت الترجمة», voice transcript, forward picker.
package io.github.za7ef.projectm.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.L
import io.github.za7ef.projectm.data.*

@Composable
fun MessageExtras(core: Core, peer: String, m: ChatMessage, ink: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(bottom = 4.dp)) {
        if (m.isForwarded) Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(PMIcon.arrowOut, ink.copy(alpha = 0.6f), Modifier.size(11.dp))
            Text(" " + L.s(R.string.x078), fontSize = 11.sp, color = ink.copy(alpha = 0.6f))
        }
        m.replyRef?.let { r ->
            Row(Modifier.widthIn(max = 260.dp).clip(RoundedCornerShape(10.dp)).background(ink.copy(alpha = 0.08f))
                .height(IntrinsicSize.Min).padding(8.dp)) {
                Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(50)).background(PM.accent))
                Column(Modifier.padding(start = 8.dp)) {
                    Text(if (r.sender == core.me.value) L.s(R.string.x079) else r.sender?.let { core.displayName(it) } ?: "",
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = PM.accent)
                    Text(r.text, fontSize = 12.sp, color = ink.copy(alpha = 0.75f), maxLines = 2)
                }
            }
        }
        // 1.9.16: gray state + a blue action («إظهار الأصل» / «إظهار الترجمة»); light on sent bubbles
        if (m.translation != null && !m.hasAttachment) Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph(PMIcon.textFormat, ink.copy(alpha = 0.6f), Modifier.size(11.dp))
            Text(if (m.showOriginal) " " + L.s(R.string.x080) else " " + L.s(R.string.x081), fontSize = 11.sp, color = ink.copy(alpha = 0.6f))
            Text(if (m.showOriginal) L.s(R.string.x082) else L.s(R.string.x083), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                color = if (m.outgoing) Color.White.copy(alpha = 0.95f) else Color(0xFF0A84FF),
                modifier = Modifier.padding(start = 6.dp).clickable { core.tools.toggleOriginal(peer, m.id) })
        }
    }
}

/** Voice note transcript under the waveform; tap collapses / expands. */
@Composable
fun TranscriptBlock(text: String, ink: Color) {
    var open by remember { mutableStateOf(true) }
    Column(Modifier.width(210.dp).animateContentSize().clickable { open = !open }.padding(horizontal = 8.dp, vertical = 4.dp)) {
        Text(if (open) L.s(R.string.x084) else L.s(R.string.x085), fontSize = 11.sp, color = ink.copy(alpha = 0.6f))
        if (open) Text(text, fontSize = 13.sp, color = ink.copy(alpha = 0.9f), style = TextStyle(textDirection = TextDirection.Content))
    }
}

@Composable
fun ReplyBar(core: Core, r: ReplyRef, cancel: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).glass(RoundedCornerShape(18.dp))
        .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(PMIcon.undo, PM.accent, Modifier.size(18.dp))
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(if (r.sender == core.me.value) L.s(R.string.x086) else L.s(R.string.x087, r.sender?.let { core.displayName(it) } ?: ""),
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            Text(r.text, fontSize = 12.sp, color = PM.secondary, maxLines = 1)
        }
        Box(Modifier.size(28.dp).clip(CircleShape).clickable(onClick = cancel), contentAlignment = Alignment.Center) {
            Glyph(PMIcon.close, PM.secondary, Modifier.size(14.dp))
        }
    }
}

/** «إعادة توجيه»: pick one or more chats. */
@Composable
fun ForwardDialog(core: Core, m: ChatMessage, dismiss: () -> Unit) {
    val chats by core.chats.collectAsState()
    val list = remember(chats) { chats.values.filter { core.canSend(it.peer) }.sortedByDescending { it.lastDate } }
    val picked = remember { mutableStateListOf<String>() }
    GlassAlertDialog(onDismissRequest = dismiss, title = { Text(L.s(R.string.x030)) }, text = {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            items(list, key = { it.peer }) { c ->
                Row(Modifier.fillMaxWidth().clickable { if (c.peer in picked) picked.remove(c.peer) else picked.add(c.peer) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Avatar(core, c.peer, 32.dp)
                    Text(core.chatTitle(c.peer), fontSize = 15.sp, modifier = Modifier.weight(1f).padding(horizontal = 10.dp), maxLines = 1)
                    Box(Modifier.size(22.dp).clip(CircleShape).background(if (c.peer in picked) PM.accent else Color.White.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center) { if (c.peer in picked) Glyph(PMIcon.check, Color.White, Modifier.size(12.dp)) }
                }
            }
        }
    }, confirmButton = {
        TextButton({ core.tools.forward(m, picked.toList()); dismiss() }, enabled = picked.isNotEmpty()) { Text(L.s(R.string.x088)) }
    }, dismissButton = { TextButton(dismiss) { Text(L.s(R.string.s0152)) } })
}
