// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.data.Conversation
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class Tab(val title: String) { chats("الرسائل"), contacts("جهات الاتصال"), calls("المكالمات"), updates("التحديثات"), settings("الإعدادات") }

@Composable
fun MainScreen(core: Core, pendingChat: MutableState<String?>) {
    var tab by rememberSaveable { mutableStateOf(Tab.chats) }
    var openChat by rememberSaveable { mutableStateOf<String?>(null) }
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    LaunchedEffect(Unit) { update = UpdateChecker.check() }
    LaunchedEffect(pendingChat.value) { pendingChat.value?.let { openChat = it; pendingChat.value = null } }

    openChat?.let { peer ->
        BackHandler { openChat = null }
        ChatScreen(core, peer) { openChat = null }
        return
    }

    Scaffold(
        containerColor = PM.bg,
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            NavigationBar(containerColor = PM.surface) {
                val chats by core.chats.collectAsStateWithLifecycle()
                val contacts by core.contacts.collectAsStateWithLifecycle()
                val unread = chats.values.sumOf { it.unread }
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { tab = t },
                        label = { Text(t.title, fontSize = 11.sp, maxLines = 1) },
                        icon = {
                            val badge = when (t) { Tab.chats -> unread; Tab.contacts -> contacts.incoming.size; else -> 0 }
                            BadgedBox(badge = { if (badge > 0) Badge { Text(if (badge > 99) "99+" else "$badge") } }) {
                                Icon(when (t) {
                                    Tab.chats -> Icons.Filled.Email; Tab.contacts -> Icons.Filled.Person; Tab.calls -> Icons.Filled.Call
                                    Tab.updates -> Icons.Filled.Refresh; Tab.settings -> Icons.Filled.Settings
                                }, null)
                            }
                        },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = PM.accentSoft),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                Tab.chats -> ChatListScreen(core, update) { openChat = it }
                Tab.contacts -> ContactsScreen(core) { openChat = it }
                Tab.calls -> ComingSoon(Tab.calls.title, "المكالمات الصوتية المشفّرة قادمة في إصدار أندرويد قريب.")
                Tab.updates -> ComingSoon(Tab.updates.title, "التحديثات (الحالات) قادمة في إصدار أندرويد قريب.")
                Tab.settings -> SettingsScreen(core, update)
            }
        }
    }
}

@Composable
private fun ComingSoon(title: String, text: String) {
    Column(Modifier.fillMaxSize()) {
        SoftTopBar(title)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(text, color = PM.secondary, modifier = Modifier.padding(32.dp))
        }
    }
}

@Composable
fun ChatListScreen(core: Core, update: UpdateInfo?, open: (String) -> Unit) {
    val chats by core.chats.collectAsStateWithLifecycle()
    val profiles by core.profiles.collectAsStateWithLifecycle()
    val connected by core.connected.collectAsStateWithLifecycle()
    // groups and broadcast lists restored from an iPhone backup are kept but shown from phase A4
    val list = remember(chats) { chats.values.filter { !it.isGroup && !it.isList && it.messages.isNotEmpty() }.sortedByDescending { it.lastDate } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 96.dp, bottom = 12.dp)) {
            if (update != null) item { UpdateBanner(update) }
            if (list.isEmpty()) item {
                Text("لا توجد محادثات بعد. أضف جهة اتصال بمعرّفها من «جهات الاتصال».", color = PM.secondary,
                    modifier = Modifier.padding(32.dp))
            }
            items(list, key = { it.peer }) { c -> ChatRow(core, c, profiles.hashCode()) { open(c.peer) } }
        }
        SoftTopBar(if (connected) "الرسائل" else "جارٍ الاتصال…")
    }
}

@Composable
private fun ChatRow(core: Core, c: Conversation, @Suppress("UNUSED_PARAMETER") profilesKey: Int, onClick: () -> Unit) {
    val last = c.messages.last()
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Avatar(core, c.peer, 52.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(core.displayName(c.peer), fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(shortTime(last.date), color = PM.secondary, fontSize = 12.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                Text(preview(last), color = PM.secondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                if (c.unread > 0) Box(Modifier.clip(CircleShape).background(PM.accent).padding(horizontal = 7.dp, vertical = 2.dp)) {
                    Text("${c.unread}", fontSize = 12.sp, color = androidx.compose.ui.graphics.Color.White)
                }
            }
        }
    }
}

fun preview(m: io.github.za7ef.projectm.data.ChatMessage): String = when {
    m.deleted == true -> "تم حذف هذه الرسالة"
    m.hasGame -> "🎮 لعبة"
    m.hasAttachment || m.extra["attachmentPayload"] != null -> "📎 مرفق" + if (m.text.isNotEmpty()) " · ${m.text}" else ""
    else -> (if (m.outgoing) "أنت: " else "") + m.text
}

fun shortTime(ms: Long): String {
    val now = Calendar.getInstance(); val c = Calendar.getInstance().apply { timeInMillis = ms }
    val ar = Locale("ar")
    return if (now.get(Calendar.YEAR) == c.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == c.get(Calendar.DAY_OF_YEAR))
        SimpleDateFormat("h:mm a", ar).format(Date(ms)) else SimpleDateFormat("d/M/yyyy", ar).format(Date(ms))
}

@Composable
fun Avatar(core: Core, peer: String, size: Dp) {
    val profiles by core.profiles.collectAsStateWithLifecycle()
    val photo = remember(profiles[peer]?.photo) {
        core.profile(peer)?.photo?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
    }
    Box(Modifier.size(size).clip(CircleShape).background(PM.accentSoft), contentAlignment = Alignment.Center) {
        if (photo != null) Image(photo, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Text(core.displayName(peer).take(1).uppercase(), fontSize = (size.value * 0.4f).sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun UpdateBanner(u: UpdateInfo) {
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    Card(colors = CardDefaults.cardColors(containerColor = PM.accentSoft),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable { uri.openUri(u.url) }) {
        Column(Modifier.padding(14.dp)) {
            Text("يتوفر تحديث جديد: ${u.version} (${u.build})", fontWeight = FontWeight.SemiBold)
            Text("اضغط لفتح صفحة التنزيل.", color = PM.secondary, fontSize = 13.sp)
        }
    }
}
