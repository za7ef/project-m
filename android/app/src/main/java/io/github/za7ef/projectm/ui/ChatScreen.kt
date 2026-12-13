// Copyright © 2026 za7ef
// 1:1 chat. Scrolling follows the iOS rules: short chats fill from the top, long chats open at the newest
// message with no animation (reversed list anchored at the newest item, arranged from the top), the newest
// message stays visible when the keyboard opens, and new messages are followed only when the reader is at the bottom.
@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.data.ChatMessage
import io.github.za7ef.projectm.data.ChatStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

@Composable
fun ChatScreen(core: Core, peer: String, back: () -> Unit) {
    val chats by core.chats.collectAsStateWithLifecycle()
    val connected by core.connected.collectAsStateWithLifecycle()
    val conv = chats[peer]
    val messages = conv?.messages ?: emptyList()
    val reversed = remember(messages) { messages.asReversed() }
    val listState = rememberLazyListState()
    var draft by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<ChatMessage?>(null) }
    var showSafety by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    DisposableEffect(peer) { core.open(peer); onDispose { core.close(peer) } }
    // follow a new message only when the reader is at the bottom, or it is our own
    LaunchedEffect(messages.size) {
        val last = messages.lastOrNull() ?: return@LaunchedEffect
        if (listState.firstVisibleItemIndex <= 1 || last.outgoing) listState.scrollToItem(0)
        if (!last.outgoing) core.open(peer)
    }

    Column(Modifier.fillMaxSize().background(PM.bg).imePadding()) {
        SoftTopBar(core.displayName(peer),
            navigation = { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "رجوع") } },
            actions = {
                IconButton({ showSafety = true }) { Icon(Icons.Filled.Lock, "رقم الأمان") }
                Box(Modifier.padding(end = 4.dp)) { Avatar(core, peer, 36.dp) }
            })
        if (conv?.keyChanged == true) KeyChangedBanner { core.acceptNewKey(peer) }
        if (!connected) Text("غير متصل، ستُرسل الرسائل عند عودة الاتصال.", color = PM.secondary, fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().padding(4.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Row(Modifier.padding(top = 16.dp).clip(RoundedCornerShape(50)).background(PM.surface).padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Lock, null, Modifier.size(14.dp), tint = PM.secondary)
                        Text(" الرسائل مشفّرة من طرف لطرف", color = PM.secondary, fontSize = 13.sp)
                    }
                }
            } else {
                LazyColumn(
                    state = listState, reverseLayout = true,
                    verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.Top),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(reversed, key = { it.id }) { m ->
                        Bubble(core, peer, m, onEdit = { editing = m; draft = m.text }, onCopy = {
                            val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("text", m.text))
                        })
                    }
                }
            }
        }

        editing?.let { e ->
            Row(Modifier.fillMaxWidth().background(PM.surface).padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("تعديل الرسالة", color = PM.accent, fontSize = 13.sp, modifier = Modifier.weight(1f))
                IconButton({ editing = null; draft = "" }, Modifier.size(28.dp)) { Icon(Icons.Filled.Close, "إلغاء", Modifier.size(18.dp)) }
            }
            if (!core.canEdit(e)) LaunchedEffect(e.id) { editing = null }
        }
        Composer(draft, { draft = it },
            onPlus = { Toast.makeText(ctx, "المرفقات قادمة في إصدار أندرويد قريب.", Toast.LENGTH_SHORT).show() },
            onSend = {
                val e = editing
                if (e != null) { if (core.canEdit(e)) core.edit(e.id, peer, draft) else Toast.makeText(ctx, "انتهت مدة التعديل (30 ثانية).", Toast.LENGTH_SHORT).show(); editing = null }
                else core.send(draft, peer)
                draft = ""
            })
    }

    if (showSafety) {
        val n = core.safetyNumber(peer)
        AlertDialog(onDismissRequest = { showSafety = false }, confirmButton = { TextButton({ showSafety = false }) { Text("تم") } },
            title = { Text("رقم الأمان") },
            text = {
                Column {
                    Text(n?.chunked(5)?.chunked(4)?.joinToString("\n") { it.joinToString("  ") } ?: "يظهر بعد أول رسالة متبادلة.",
                        fontSize = 18.sp, style = TextStyle(textDirection = TextDirection.Ltr), modifier = Modifier.fillMaxWidth())
                    Text("قارن هذا الرقم مع جهاز @$peer وجهًا لوجه. إذا تطابق فالمحادثة آمنة من أي وسيط.", color = PM.secondary,
                        fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
                }
            })
    }
}

@Composable
private fun KeyChangedBanner(accept: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF3A2414)), modifier = Modifier.fillMaxWidth().padding(10.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("⚠︎ تغيّر مفتاح الأمان لهذه الجهة. قد يكون ذلك بسبب جهاز جديد. تحقّق من رقم الأمان قبل المتابعة.", fontSize = 13.sp)
            TextButton(accept) { Text("قبول المفتاح الجديد") }
        }
    }
}

@Composable
private fun Bubble(core: Core, peer: String, m: ChatMessage, onEdit: () -> Unit, onCopy: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (m.system == true) {
        Text(m.text, color = PM.secondary, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(6.dp))
        return
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start) {
        Box {
            Column(
                Modifier.widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (m.outgoing) PM.outBubble else PM.inBubble)
                    .combinedClickable(onClick = {}, onLongClick = { if (m.deleted != true) menu = true })
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                val body = when {
                    m.deleted == true -> "🚫 تم حذف هذه الرسالة"
                    m.hasGame -> "🎮 لعبة (تُفتح في إصدار قادم)"
                    m.hasAttachment || m.extra["attachmentPayload"] != null ->
                        "📎 مرفق (يُعرض في إصدار أندرويد قادم)" + if (m.text.isNotEmpty()) "\n${m.text}" else ""
                    else -> m.text
                }
                Text(body, fontSize = 16.sp, color = if (m.deleted == true) PM.secondary else PM.text,
                    style = TextStyle(textDirection = TextDirection.Content))
                Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    if (m.edited == true) Text("معدّلة · ", fontSize = 11.sp, color = PM.secondary)
                    Text(SimpleDateFormat("h:mm a", Locale("ar")).format(Date(m.date)), fontSize = 11.sp, color = PM.text.copy(alpha = 0.6f))
                    if (m.outgoing) Text(" " + statusMark(m.status), fontSize = 11.sp,
                        color = if (m.status == ChatStatus.read) Color(0xFF7FD7FF) else if (m.status == ChatStatus.failed) PM.danger else PM.text.copy(alpha = 0.6f))
                }
            }
            DropdownMenu(menu, { menu = false }) {
                Row(Modifier.padding(horizontal = 8.dp)) {
                    REACTIONS.forEach { e ->
                        Text(e, fontSize = 24.sp, modifier = Modifier.clip(CircleShape)
                            .combinedClickable(onClick = { core.react(if (m.reaction == e) null else e, m.id, peer); menu = false }).padding(6.dp))
                    }
                }
                if (m.text.isNotEmpty()) DropdownMenuItem({ Text("نسخ") }, { onCopy(); menu = false })
                if (core.canEdit(m)) DropdownMenuItem({ Text("تعديل") }, { onEdit(); menu = false })
                if (m.outgoing && m.status == ChatStatus.failed) DropdownMenuItem({ Text("إعادة الإرسال") }, { core.retry(m.id, peer); menu = false })
                DropdownMenuItem({ Text("حذف", color = PM.danger) }, { confirmDelete = true; menu = false })
            }
        }
        m.reaction?.let {
            Text(it, fontSize = 15.sp, modifier = Modifier.offset(y = (-6).dp).padding(horizontal = 10.dp)
                .clip(RoundedCornerShape(50)).background(PM.surface2).padding(horizontal = 6.dp, vertical = 1.dp))
        }
    }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text("حذف الرسالة") },
            confirmButton = {
                Column {
                    if (core.canDeleteForEveryone(m)) TextButton({ core.deleteForEveryone(m.id, peer); confirmDelete = false }) { Text("حذف لدى الجميع", color = PM.danger) }
                    TextButton({ core.deleteForMe(m.id, peer); confirmDelete = false }) { Text("حذف لدي فقط", color = PM.danger) }
                    TextButton({ confirmDelete = false }) { Text("إلغاء") }
                }
            })
    }
}

private fun statusMark(s: ChatStatus) = when (s) {
    ChatStatus.sending, ChatStatus.queued -> "🕓"
    ChatStatus.sent -> "✓"
    ChatStatus.read -> "✓✓"
    ChatStatus.failed -> "!"
    ChatStatus.received -> ""
}

/** Physical left-to-right like iOS: «+» on the left, the field, send on the right. */
@Composable
private fun Composer(text: String, onText: (String) -> Unit, onPlus: () -> Unit, onSend: () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Bottom) {
            IconButton(onPlus) { Icon(Icons.Filled.Add, "المزيد") }
            Box(Modifier.weight(1f)) { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                TextField(
                    value = text, onValueChange = onText, placeholder = { Text("رسالة") },
                    maxLines = 6, shape = RoundedCornerShape(22.dp),
                    textStyle = TextStyle(fontSize = 16.sp, textDirection = TextDirection.Content),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = PM.surface, unfocusedContainerColor = PM.surface,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth(),
                )
            } }
            val can = text.isNotBlank()
            IconButton(onSend, enabled = can, modifier = Modifier.padding(start = 4.dp).clip(CircleShape).background(if (can) PM.accent else PM.surface)) {
                Icon(Icons.Filled.Send, "إرسال", tint = Color.White)
            }
        }
    }
}
