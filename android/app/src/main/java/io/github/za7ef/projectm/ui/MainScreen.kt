// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import io.github.za7ef.projectm.data.attachment
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.launch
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

enum class Tab(private val titleId: Int) { chats(R.string.s0321), contacts(R.string.s0646), calls(R.string.s0402), updates(R.string.s0282), settings(R.string.s0261);
    // 1.11: read on every use (not once at class load), so a language change shows up everywhere
    val title: String get() = L.s(titleId) }

@Composable
fun MainScreen(core: Core, pendingChat: MutableState<String?>) {
    var tab by rememberSaveable { mutableStateOf(Tab.chats) }
    var openChat by rememberSaveable { mutableStateOf<String?>(null) }
    val update by UpdateChecker.available
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var autoSheet by remember { mutableStateOf<UpdateInfo?>(null) }
    // launch check (at most every 6 h); the sheet opens by itself once per new build until «لاحقًا»
    LaunchedEffect(Unit) {
        UpdateChecker.checkOnLaunch(ctx)?.let { if (!UpdateChecker.dismissed(ctx, it.build)) autoSheet = it }
    }
    autoSheet?.let { u -> UpdateSheet(u) { autoSheet = null } }
    AccountStateOverlay(core)
    LaunchedEffect(pendingChat.value) { pendingChat.value?.let { openChat = it; pendingChat.value = null } }

    // iOS-style push: the chat slides in from the leading edge over the tabs
    AnimatedContent(openChat, label = "push", transitionSpec = {
        if (targetState != null) (slideInHorizontally { -it } togetherWith slideOutHorizontally { it / 4 } + fadeOut())
        else (slideInHorizontally { it / 4 } + fadeIn() togetherWith slideOutHorizontally { -it })
    }) { chat ->
        if (chat != null) {
            BackHandler { openChat = null }
            ChatScreen(core, chat) { openChat = null }
        } else {
            Tabs(core, tab, { tab = it }, update) { openChat = it }
        }
    }
}

@Composable
private fun Tabs(core: Core, tab: Tab, select: (Tab) -> Unit, update: UpdateInfo?, open: (String) -> Unit) {
    val chats by core.chats.collectAsStateWithLifecycle()
    val contacts by core.contacts.collectAsStateWithLifecycle()
    GlassScaffold(Modifier.fillMaxSize().background(PM.bg), content = {
        Crossfade(tab, label = "tab") { t ->
            when (t) {
                Tab.chats -> ChatListScreen(core, update, compose = { select(Tab.contacts) }, open = open)
                Tab.contacts -> ContactsScreen(core, open)
                Tab.calls -> CallsScreen(core)
                Tab.updates -> UpdatesScreen(core)
                Tab.settings -> SettingsScreen(core, update)
            }
        }
    }, overlay = {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            val statuses by core.statuses.collectAsStateWithLifecycle()
            val callLog by core.calls.log.collectAsStateWithLifecycle()
            val unseen = remember(statuses, contacts) { core.statusOwners(false).count { core.hasUnseenStatus(it) } }
            val badges = mapOf(Tab.chats to chats.values.count { it.unread > 0 }, Tab.contacts to contacts.incoming.size, Tab.updates to unseen, Tab.calls to callLog.let { core.calls.unseenMissed })
            GlassTabBar(tab, badges, select, dot = if (update != null) Tab.settings else null)
        }
    })
}

private fun Tab.icon() = when (this) {
    Tab.chats -> PMIcon.chats; Tab.contacts -> PMIcon.contacts; Tab.calls -> PMIcon.calls
    Tab.updates -> PMIcon.updates; Tab.settings -> PMIcon.settings
}

/** Floating glass capsule like the iOS 26 tab bar; the selected tab sits in an inner pill that slides. */
@Composable
private fun GlassTabBar(selected: Tab, badges: Map<Tab, Int>, select: (Tab) -> Unit, dot: Tab? = null) {
    val shape = RoundedCornerShape(50)
    BoxWithConstraints(Modifier.navigationBarsPadding().padding(start = 22.dp, end = 22.dp, bottom = 8.dp).fillMaxWidth().height(64.dp)
        .shadow(18.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
        .glass(shape, tint = PM.surface.copy(alpha = 0.55f), blur = 22.dp)) {
        val n = Tab.entries.size
        val itemW = (maxWidth - 8.dp) / n
        val x by animateDpAsState(itemW * selected.ordinal, spring(dampingRatio = 0.78f, stiffness = 420f), label = "pill")
        // inner pill (RTL: the offset runs from the right edge, so tab 0 «الدردشات» is rightmost like iOS)
        Box(Modifier.padding(4.dp).offset(x = x).width(itemW).fillMaxHeight().clip(shape).background(Color.Black.copy(alpha = 0.62f)))   // iOS: dark selected pill
        Row(Modifier.fillMaxSize().padding(4.dp)) {
            Tab.entries.forEach { t ->
                val on = t == selected
                val color by animateColorAsState(if (on) PM.accent else PM.text, label = "tabc")
                Column(Modifier.weight(1f).fillMaxHeight().clip(shape)
                    .clickable(remember { MutableInteractionSource() }, indication = null) { select(t) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    // 1.7.3: a wider box so the badge sits on the icon's top corner (end side, RTL-aware) without covering it
                    Box(Modifier.width(48.dp).height(28.dp)) {
                        Glyph(t.icon(), color, Modifier.size(25.dp).align(Alignment.Center))
                        val b = badges[t] ?: 0
                        if (b > 0) Box(Modifier.align(Alignment.TopEnd).defaultMinSize(minWidth = 16.dp, minHeight = 16.dp).clip(RoundedCornerShape(50))
                            .background(PM.accent).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
                            Text(if (b > 99) "99+" else "$b", color = Color.White, fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        // update available: a plain dot on «الإعدادات»
                        else if (t == dot) Box(Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-2).dp).size(10.dp)
                            .clip(RoundedCornerShape(50)).background(PM.danger))
                    }
                    // 1.7.3: «جهات الاتصال» in full: no wrap, smaller size for long titles, overflow visible
                    Text(t.title, color = color, fontSize = if (t.title.length > 9) 9.sp else 10.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                        softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Visible,
                        modifier = Modifier.padding(top = 1.dp).wrapContentWidth(unbounded = true))
                }
            }
        }
    }
}

@Composable
private fun ComingSoon(title: String, text: String) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(tabListPadding())) {
            LargeTitle(title)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text, color = PM.secondary, fontSize = 15.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.padding(32.dp))
            }
        }
        SoftTopBar("")
    }
}

@Composable
fun ChatListScreen(core: Core, update: UpdateInfo?, compose: () -> Unit, open: (String) -> Unit) {
    val chats by core.chats.collectAsStateWithLifecycle()
    val profiles by core.profiles.collectAsStateWithLifecycle()
    val connected by core.connected.collectAsStateWithLifecycle()
    val groups by core.groups.collectAsStateWithLifecycle()
    val lists by core.lists.collectAsStateWithLifecycle()
    // groups and broadcast lists show even before the first message
    val list = remember(chats, groups, lists) {
        chats.values.filter { c ->
            when {
                c.isGroup -> groups.containsKey(c.peer.removePrefix("g:")) || c.messages.isNotEmpty()
                c.isList -> lists.containsKey(c.peer.removePrefix("b:"))
                else -> c.messages.isNotEmpty()
            } && !core.isLocked(c.peer)   // 1.8 (iOS 2.8): locked chats live behind «الدردشات المقفلة», never in the list or its search
        }.sortedByDescending { if (it.messages.isEmpty()) Long.MAX_VALUE else it.lastDate }
    }
    var menu by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var lockedOpen by remember { mutableStateOf(false) }
    val lockedChats = remember(chats) { chats.values.filter { core.isLocked(it.peer) }.sortedByDescending { it.lastDate } }
    LaunchedEffect(Unit) { core.startPurgeLoop() }
    val q = search.trim().lowercase().let { if (it.startsWith("@")) it.drop(1) else it }
    val shown = if (q.isEmpty()) list else list.filter { it.peer.contains(q) || core.chatTitle(it.peer).contains(q, ignoreCase = true) }
    var newGroup by remember { mutableStateOf(false) }
    var newList by remember { mutableStateOf(false) }
    var deleteAsk by remember { mutableStateOf<String?>(null) }   // 1.7: long-press › delete chat
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val state = rememberLazyListState()
    val scrolled by remember { derivedStateOf { state.firstVisibleItemIndex > 0 } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = tabListPadding()) {
            item { LargeTitle(Tab.chats.title) }
            item { GlassSearchField(search, { search = it }, L.s(R.string.s0459), Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) }
            if (update != null) item { UpdateBanner(update) }
            if (lockedChats.isNotEmpty() && search.isEmpty()) item {
                Row(Modifier.fillMaxWidth().clickable {
                    AppLock.authenticate(ctx, L.s(R.string.s0322)) { ok -> if (ok) lockedOpen = true }
                }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(PMIcon.lock, PM.accent, Modifier.size(20.dp))
                    Text(L.s(R.string.s0322), fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 12.dp))
                }
            }
            // iOS ContentUnavailableView
            if (list.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 120.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Glyph(PMIcon.chats, PM.secondary, Modifier.size(44.dp))
                    Text(L.s(R.string.s0838), fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                    Text(L.s(R.string.s0091), color = PM.secondary, fontSize = 15.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                }
            }
            // 1.7.4: iOS swipe-to-delete (drag the row toward the right: a round accent trash «حذف» appears; a long swipe deletes)
            itemsIndexed(shown, key = { _, c -> c.peer }) { i, c ->
                SwipeToDelete(onDelete = {
                    val gid = io.github.za7ef.projectm.data.ChatID.gid(c.peer)
                    if (gid != null && groups[gid]?.left == false) deleteAsk = c.peer else core.deleteChat(c.peer)
                }) { ChatRow(core, c, profiles.hashCode() + groups.hashCode() + lists.hashCode(), separator = i > 0) { open(c.peer) } }
            }
        }
        // iOS: wifi.exclamationmark on the leading (right) side while offline; compose menu on the trailing (left)
        SoftTopBar(if (scrolled) Tab.chats.title else "", leading = {
            if (!connected) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Glyph(PMIcon.wifiOff, PM.secondary, Modifier.size(22.dp)) }
        }, actions = {
            Box {
                GlassCircleButton(PMIcon.compose, L.s(R.string.s0914), tint = PM.accent) { menu = true }
                GlassMenu(menu, { menu = false }, alignLeft = true, preferAbove = false, items = listOf(
                    GlassMenuItem(L.s(R.string.s0914), PMIcon.chats) { compose() },
                    GlassMenuItem(L.s(R.string.s0913), PMIcon.contacts) { newGroup = true },
                    GlassMenuItem(L.s(R.string.s0709), PMIcon.megaphone) { newList = true }))
            }
        })
    }
    if (lockedOpen) FullScreen({ lockedOpen = false }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp, bottom = listBottomPadding())) {
            itemsIndexed(lockedChats, key = { _, c -> c.peer }) { i, c ->
                ChatRow(core, c, profiles.hashCode(), separator = i > 0) { lockedOpen = false; open(c.peer) }
            }
            if (lockedChats.isEmpty()) item {
                Text(L.s(R.string.s0834), color = PM.secondary, fontSize = 17.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 120.dp))
            }
        }
        SoftTopBar(L.s(R.string.s0322), back = { lockedOpen = false })
    }
    deleteAsk?.let { p ->
        GlassAlertDialog(onDismissRequest = { deleteAsk = null },
            title = { Text(L.s(R.string.s0962)) },
            confirmButton = { TextButton({ io.github.za7ef.projectm.data.ChatID.gid(p)?.let { core.leaveGroup(it) }; core.deleteChat(p); deleteAsk = null }) { Text(L.s(R.string.s0964), color = PM.danger) } },
            dismissButton = { TextButton({ deleteAsk = null }) { Text(L.s(R.string.s0152)) } })
    }
    if (newGroup) NewGroupFlow(core, onDismiss = { newGroup = false }) { chat -> newGroup = false; open(chat) }
    if (newList) NewListFlow(core, onDismiss = { newList = false }) { chat -> newList = false; open(chat) }
}

/** iOS chat row: unread dot, 50 avatar, bold name + 2-line preview; time + chevron on the far side; hairline between rows only. */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun ChatRow(core: Core, c: Conversation, @Suppress("UNUSED_PARAMETER") profilesKey: Int, separator: Boolean,
                    onLongClick: () -> Unit = {}, onClick: () -> Unit) {
    val last = c.messages.lastOrNull()?.takeIf { Appearance.showPreview }
    val compact = Appearance.density == ListDensity.compact   // 1.8.2: «كثافة القائمة»   // 1.7: «معاينة آخر رسالة»
    val typingMap by core.typing.collectAsStateWithLifecycle()
    val typingLine = remember(typingMap, c.peer) { core.typingText(c.peer, typingMap) }
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.padding(start = 12.dp)) { ChatAvatar(core, c.peer, if (compact) 40.dp else 50.dp) }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            if (separator) Box(Modifier.fillMaxWidth().height(0.5.dp).background(PM.separator))
            Row(Modifier.padding(top = if (compact) 6.dp else 10.dp, end = 16.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(core.chatTitle(c.peer), fontWeight = FontWeight.SemiBold, fontSize = if (compact) 16.sp else 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false))
                        // 1.8 (iOS): bell.slash next to the name of a muted chat
                        if (core.isMuted(c.peer)) BellSlash(PM.secondary, Modifier.padding(start = 6.dp).size(13.dp))
                    }
                    // 1.9.24: a live space in this group: a chip that joins it straight away
                    io.github.za7ef.projectm.data.ChatID.gid(c.peer)?.let { gid -> SpaceLiveChip(core, gid) }
                    // 1.8 (iOS): «يكتب…» replaces the preview while someone is typing
                    if (typingLine.isNotEmpty()) Text(typingLine, color = PM.accent, fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(top = 3.dp))
                    else Text(last?.let { m -> (if (m.sender != null && !m.outgoing && m.system != true && m.deleted != true) core.displayName(m.sender) + ": " else "") + preview(m) }
                        ?: core.chatSubtitle(c.peer), color = PM.secondary, fontSize = 15.sp, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = if (compact) 1.dp else 3.dp))
                }
                Column(Modifier.padding(start = 8.dp), horizontalAlignment = Alignment.End) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // 1.6.2: the time turns accent while there are unread messages (WhatsApp)
                        c.messages.lastOrNull()?.let { lm -> Text(shortTime(lm.date), color = if (c.unread > 0) PM.accent else PM.secondary, fontSize = 14.sp) }
                        Glyph(PMIcon.chevronSmall, PM.tertiary, Modifier.padding(start = 6.dp).size(13.dp))
                    }
                    if (c.unread > 0) {
                        Box(Modifier.padding(top = 6.dp).defaultMinSize(22.dp, 22.dp).clip(CircleShape).background(PM.accent).padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center) {
                            Text(if (c.unread > 999) "999+" else c.unread.toString(), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            Spacer(Modifier.height(if (compact) 7.dp else 12.dp))
        }
    }
}

@Composable
fun BellSlash(color: Color, modifier: Modifier) {
    Box(modifier) {
        Glyph(PMIcon.bell, color, Modifier.fillMaxSize())
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            drawLine(color, androidx.compose.ui.geometry.Offset(size.width * 0.1f, size.height * 0.1f),
                androidx.compose.ui.geometry.Offset(size.width * 0.9f, size.height * 0.9f), size.width * 0.11f, androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

fun preview(m: io.github.za7ef.projectm.data.ChatMessage): String = when {
    m.deleted == true -> L.s(R.string.s0599)
    m.hasGame -> m.text.ifEmpty { L.s(R.string.s1103) }
    m.attachment != null -> (if (m.outgoing) L.s(R.string.s0100) else "") + when (m.attachment!!.kind) {
        io.github.za7ef.projectm.data.AttachmentKind.image -> L.s(R.string.s1107)
        io.github.za7ef.projectm.data.AttachmentKind.video -> L.s(R.string.s1102)
        io.github.za7ef.projectm.data.AttachmentKind.file -> "📄 " + (m.attachment!!.name ?: L.s(R.string.s0994))
        io.github.za7ef.projectm.data.AttachmentKind.voice -> L.s(R.string.s1101)
        io.github.za7ef.projectm.data.AttachmentKind.location -> L.s(R.string.s1106)
        io.github.za7ef.projectm.data.AttachmentKind.sticker -> L.s(R.string.s0989)
        io.github.za7ef.projectm.data.AttachmentKind.gif -> "GIF"
    } + if (m.text.isNotEmpty()) ": ${m.text}" else ""
    else -> (if (m.outgoing) L.s(R.string.s0100) else "") + m.text
}

/** iOS style: today → time, yesterday → «أمس», this week → weekday, older → date. */
fun shortTime(ms: Long): String {
    val ar = io.github.za7ef.projectm.core.L.arLocale()
    fun day(t: Long): Long { val c = Calendar.getInstance().apply { timeInMillis = t; set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }; return c.timeInMillis / 86_400_000L }
    val days = day(System.currentTimeMillis()) - day(ms)
    return when {
        days <= 0L -> SimpleDateFormat("h:mm a", ar).format(Date(ms))
        days == 1L -> L.s(R.string.s0097)
        days < 7L -> SimpleDateFormat("EEEE", ar).format(Date(ms))
        else -> SimpleDateFormat("dd/MM/yyyy", ar).format(Date(ms))
    }
}

@Composable
fun Avatar(core: Core, peer: String, size: Dp) {
    val profiles by core.profiles.collectAsStateWithLifecycle()
    val photo = remember(profiles[peer]?.photo) {
        core.profile(peer)?.photo?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
    }
    val name = core.displayName(peer)
    val g = PM.avatarGradients[Math.floorMod(name.sumOf { it.code }, PM.avatarGradients.size)]
    Box(Modifier.size(size).clip(CircleShape).background(Brush.verticalGradient(g)), contentAlignment = Alignment.Center) {
        if (photo != null) Image(photo, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Text(name.take(1).uppercase(), fontSize = (size.value * 0.4f).sp, fontWeight = FontWeight.SemiBold, color = Color.White)
    }
}

@Composable
fun UpdateBanner(u: UpdateInfo) {
    var sheet by remember { mutableStateOf(false) }
    if (sheet) UpdateSheet(u) { sheet = false }
    Card(colors = CardDefaults.cardColors(containerColor = PM.surface), shape = RoundedCornerShape(26.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clickable { sheet = true }) {
        Column(Modifier.padding(14.dp)) {
            Text(L.s(R.string.s1048, u.version, u.build), fontWeight = FontWeight.SemiBold)
            Text(L.s(R.string.s0225), color = PM.secondary, fontSize = 13.sp)
        }
    }
}

/** 1.7.4: copy of the iOS List swipe action in RTL: the row slides right, revealing a 56 dp accent circle with a trash glyph
 *  and «حذف» under it on the left; the moved row gets a rounded dark card like iOS. Tap the circle or swipe far to delete. */
@Composable
fun SwipeToDelete(onDelete: () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val open = with(density) { 84.dp.toPx() }
    val x = remember { androidx.compose.animation.core.Animatable(0f) }
    var width by remember { mutableStateOf(1f) }
    fun settle(to: Float) = scope.launch { x.animateTo(to, spring(dampingRatio = 0.85f, stiffness = 500f)) }
    Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width.toFloat() }) {
        if (x.value > 1f) Column(Modifier.align(androidx.compose.ui.AbsoluteAlignment.CenterLeft).padding(start = 12.dp)
            .graphicsLayer { val p = (x.value / open).coerceIn(0f, 1f); alpha = p; scaleX = 0.6f + 0.4f * p; scaleY = scaleX },
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(58.dp).clip(CircleShape).background(PM.accent).clickable { settle(0f); onDelete() }, contentAlignment = Alignment.Center) {
                Glyph(PMIcon.trash, Color.White, Modifier.size(24.dp))
            }
            Text(L.s(R.string.s0653), color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Box(Modifier.absoluteOffset { androidx.compose.ui.unit.IntOffset(x.value.toInt(), 0) }
            .then(if (x.value > 1f) Modifier.clip(RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 26.dp, bottomEnd = 26.dp)).background(PM.surface2) else Modifier)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragEnd = {
                    when { x.value > width * 0.55f -> scope.launch { x.animateTo(width); onDelete(); x.snapTo(0f) }
                           x.value > open / 2 -> settle(open); else -> settle(0f) }
                }, onDragCancel = { settle(0f) }) { ch, d ->
                    ch.consume(); scope.launch { x.snapTo((x.value + d).coerceIn(0f, width)) }
                }
            }) { content() }
    }
}
