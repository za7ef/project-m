// Copyright © 2026 za7ef
// 1:1 chat. Scrolling follows the iOS rules: short chats fill from the top, long chats open at the newest
// message with no animation (reversed list anchored at the newest item, arranged from the top), the newest
// message stays visible when the keyboard opens, and new messages are followed only when the reader is at the bottom.
@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.border
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import java.util.Calendar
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
import io.github.za7ef.projectm.data.*
import io.github.za7ef.projectm.data.ChatMessage
import io.github.za7ef.projectm.data.ChatStatus
import io.github.za7ef.projectm.data.Attachment
import io.github.za7ef.projectm.data.AttachmentKind
import io.github.za7ef.projectm.data.attachment
import io.github.za7ef.projectm.core.MediaPrep
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import io.github.za7ef.projectm.core.VoiceRecorder
import io.github.za7ef.projectm.core.Sounds
import io.github.za7ef.projectm.core.CallRecord
import io.github.za7ef.projectm.core.CallOutcome
import io.github.za7ef.projectm.data.ChatID
import io.github.za7ef.projectm.data.readBy
import io.github.za7ef.projectm.data.sentTo
import androidx.compose.ui.graphics.graphicsLayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.ui.input.nestedscroll.nestedScroll
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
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
    // 1.8: restricted chat (iOS 2.8). iOS can only report screenshots after the fact; Android blocks them here instead.
    val restricted = remember(chats) { core.isRestricted(peer) }
    val act = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    DisposableEffect(restricted) {
        val w = act?.window
        if (restricted) w?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (restricted && !core.hideContent.value) w?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val listState = rememberLazyListState()
    // 1.9.5: animated backgrounds: a soft kick on open, a push when the keyboard shows (up) or hides
    // 1.9.9: the IME inset is read inside snapshotFlow, not in composition: reading it here recomposed the whole
    // ChatScreen on every frame of the keyboard animation
    val imeInsets = WindowInsets.ime
    val density = androidx.compose.ui.platform.LocalDensity.current
    LaunchedEffect(imeInsets, density) {
        var seen: Boolean? = null
        snapshotFlow { imeInsets.getBottom(density) > 0 }.collect { open ->
            if (open != seen) {
                if (seen == null) BgMotion.kick(0.6) else if (open) BgMotion.kick(1.0, 0.10) else BgMotion.kick(0.8, -0.07)
                seen = open
            }
        }
    }
    // 1.9.5: iMessage «jelly» rows: each scroll delta nudges a spring that pulls back to 0; rows far from the
    // middle of the list lag more. Read only inside graphicsLayer, so scrolling never recomposes the rows.
    val jellyLag = remember { androidx.compose.animation.core.Animatable(0f) }
    val jellyScope = rememberCoroutineScope()
    val jellyConn = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset,
                                      source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                val dy = consumed.y
                if (dy != 0f && kotlin.math.abs(dy) < 600f) jellyScope.launch {
                    jellyLag.snapTo((jellyLag.value + dy * 0.22f).coerceIn(-48f, 48f))
                    jellyLag.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.62f, stiffness = 260f))
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    var draft by rememberSaveable { mutableStateOf("") }
    // 1.9.2: link preview for the first https URL in the draft (sender-side fetch, 600 ms after typing stops)
    var linkPreview by remember { mutableStateOf<io.github.za7ef.projectm.core.LinkPreview?>(null) }
    var linkDismissed by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<ChatMessage?>(null) }
    var replying by remember(peer) { mutableStateOf<ReplyRef?>(null) }        // 1.9.14 «رد»
    var forwarding by remember { mutableStateOf<ChatMessage?>(null) }         // 1.9.14 «إعادة توجيه»
    var memberInfo by remember { mutableStateOf<String?>(null) }              // 1.9.15 avatar tap in groups
    var showSafety by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showContact by remember { mutableStateOf(false) }
    // 1.8: «بحث» inside the chat (iOS): newest match first, ˄ ˅ step through, the match gets a yellow ring
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var hit by remember { mutableStateOf(0) }
    val matches = remember(messages, query) {
        if (query.isBlank()) emptyList() else messages.filter { it.deleted != true && it.system != true && it.text.contains(query.trim(), ignoreCase = true) }.map { it.id }.reversed()
    }
    val hitId = matches.getOrNull(hit)
    val confirmResetGlobal = remember { mutableStateOf(false) }
    val startCall = rememberCallStarter(core)
    val groups by core.groups.collectAsStateWithLifecycle()
    val lists by core.lists.collectAsStateWithLifecycle()
    val direct = ChatID.isDirect(peer)
    val canSend = remember(groups, peer) { core.canSend(peer) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val recorder = remember { VoiceRecorder(ctx.applicationContext) }
    var preparing by remember { mutableStateOf(false) }
    var sendOriginal by rememberSaveable { mutableStateOf(false) }
    var showCamera by remember { mutableStateOf(false) }
    var showLocation by remember { mutableStateOf(false) }
    var showGames by remember { mutableStateOf(false) }
    var showStickers by remember { mutableStateOf(false) }
    val openGame by core.openGame.collectAsStateWithLifecycle()
    var viewer by remember { mutableStateOf<Triple<File, Boolean, String>?>(null) }
    var cameraFile by remember { mutableStateOf<File?>(null) }

    /** Takes the typed text as the caption, like iMessage. */
    fun takeCaption(): String { val c = draft.trim(); draft = ""; return c }
    fun prepareAndSend(work: suspend () -> List<Pair<ByteArray, Attachment>>) {
        var caption = takeCaption()
        preparing = true
        scope.launch {
            val items = withContext(Dispatchers.IO) { runCatching { work() }.getOrDefault(emptyList()) }
            preparing = false
            if (items.isEmpty()) { Toast.makeText(ctx, L.s(R.string.s0538), Toast.LENGTH_SHORT).show(); return@launch }
            // 1.9.5: several photos/videos in one send share an album id → shown as one stack (iMessage)
            val visual = items.count { it.second.kind == AttachmentKind.image || it.second.kind == AttachmentKind.video }
            val album = if (visual > 1) java.util.UUID.randomUUID().toString() else null
            for ((data, meta) in items) {
                val m2 = if (album != null && (meta.kind == AttachmentKind.image || meta.kind == AttachmentKind.video)) meta.copy(album = album) else meta
                core.sendAttachment(data, m2, caption, peer); caption = ""   // caption on the first item only
            }
        }
    }
    // 1.9.5 (iMessage): picked photos/videos wait in the composer as thumbnails; tap one to edit, ✕ to remove,
    // the send button sends them all (an album when 2+) with the typed text as the caption
    val staged = remember { mutableStateListOf<StagedMedia>() }
    var editingStaged by remember { mutableStateOf<StagedMedia?>(null) }
    fun sendStaged() {
        val items = staged.toList(); staged.clear()
        val original = sendOriginal
        var caption = takeCaption()
        val album = if (items.size > 1) java.util.UUID.randomUUID().toString() else null
        // 1.9.13 WhatsApp-style: every bubble appears now (in order), no hourglass; prepare + upload run after
        val cids = items.map { it ->
            val bmp = it.thumb?.asAndroidBitmap()
            val tb = bmp?.let { b -> java.io.ByteArrayOutputStream().also { o -> b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 60, o) }.toByteArray() }
            val media = it.media
            val cid = core.placeOutgoing(it.isVideo, bmp?.width, bmp?.height, tb, caption, album, peer) {
                runCatching {
                    when (media) {
                        is CapturedMedia.Photo -> MediaPrep.image(media.data, original)
                        is CapturedMedia.Video -> MediaPrep.video(ctx, contentUri(ctx, media.file))?.let { p -> p.first to p.second.copy(mime = "video/mp4") }
                    }
                }.getOrNull()
            }
            caption = ""
            cid
        }
        scope.launch { for (cid in cids) core.finishOutgoing(cid, peer) }
    }
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            preparing = true
            val gifs = ArrayList<android.net.Uri>()
            for (u in uris) {
                val type = ctx.contentResolver.getType(u) ?: ""
                if (type == "image/gif") { gifs.add(u); continue }
                val item = withContext(Dispatchers.IO) { StagedMedia.load(ctx, u, type.startsWith("video/")) }
                if (item != null) staged.add(item)
            }
            preparing = false
            if (gifs.isNotEmpty()) prepareAndSend { gifs.mapNotNull { u -> MediaPrep.readAll(ctx, u)?.let { MediaPrep.image(it, sendOriginal) } } }
        }
    }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = cameraFile
        if (ok && f != null) {
            val original = sendOriginal
            prepareAndSend { listOfNotNull(MediaPrep.image(f.readBytes(), original)).also { f.delete() } }
        } else f?.delete()
        cameraFile = null
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) prepareAndSend { listOfNotNull(MediaPrep.file(ctx, u)) }
    }

    // 1.9.5: where the unread messages start, captured before opening marks them read («N رسالة غير مقروءة»)
    val unreadAtOpen = remember(peer) {
        val u = messages.filter { !it.outgoing && it.status == ChatStatus.received && it.system != true }
        u.firstOrNull()?.id to u.size
    }
    var unreadScrollPending by remember(peer) { mutableStateOf(unreadAtOpen.first != null) }
    var newWhileUp by remember(peer) { mutableStateOf(0) }
    // 1.9.5: call bubbles (local call log of this chat, like WhatsApp; nothing extra is sent)
    val callLog by core.calls.log.collectAsStateWithLifecycle()
    val chatCalls = remember(callLog, peer) { callLog.filter { it.peer == peer } }
    DisposableEffect(peer) { core.open(peer); onDispose { core.close(peer) } }
    // follow a new message only when the reader is at the bottom, or it is our own
    // ids on screen when the chat opened: only messages that arrive after that animate in / make a sound
    val seen = remember(peer) { messages.map { it.id }.toHashSet() }
    val reduceMotion = remember {
        android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
            io.github.za7ef.projectm.core.DeviceProfile.get(ctx).tier == 0   // 1.8: low-end phones get the light fade
    }
    LaunchedEffect(messages.size) {
        val last = messages.lastOrNull() ?: return@LaunchedEffect
        if (unreadScrollPending) return@LaunchedEffect      // 1.9.5: opening at the unread bar, not the bottom
        if (last.id !in seen && !last.outgoing && last.system != true && listState.firstVisibleItemIndex > 1) newWhileUp++
        if (last.id !in seen && last.system != true) { if (last.outgoing) Sounds.sent(ctx) else { Sounds.received(ctx); seen.add(last.id) } }
        // follow only when the reader is already at the bottom (and not dragging), or it's our own message
        if ((listState.firstVisibleItemIndex <= 1 && !listState.isScrollInProgress) || last.outgoing) listState.scrollToItem(0)
        if (!last.outgoing) core.open(peer)
    }

    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    GlassScaffold(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(PM.chatTop, PM.chatBottom))).imePadding(), content = {
        ChatWallpaper(core, peer, Modifier.fillMaxSize())   // 1.7.6: per-chat / default wallpaper (iOS ChatWallpaper)
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (messages.isEmpty()) {
                    // the encryption capsule shows only in an empty chat (like iOS)
                    Box(Modifier.fillMaxSize().padding(top = topInset + 76.dp), contentAlignment = Alignment.TopCenter) {
                        Row(Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.08f)).padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Glyph(PMIcon.lock, PM.secondary, Modifier.size(12.dp))
                            Text(L.s(R.string.s0008), color = PM.secondary, fontSize = 13.sp)
                        }
                    }
                } else {
                    val rows = remember(messages, chatCalls) { buildRows(messages, ChatID.listId(peer) != null, chatCalls, unreadAtOpen.first, unreadAtOpen.second) }
                    // 1.9.5: open with the unread bar near the top of the screen
                    LaunchedEffect(Unit) {
                        if (!unreadScrollPending || listState.isScrollInProgress) { unreadScrollPending = false; return@LaunchedEffect }
                        val i = rows.indexOfFirst { it is Row_.Unread }
                        if (i >= 0) {
                            listState.scrollToItem(i + 1)
                            val vh = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
                            listState.scrollToItem(i + 1, -(vh * 0.7f).toInt())
                        }
                        unreadScrollPending = false
                    }
                    LaunchedEffect(hitId) {
                        val i = rows.indexOfFirst { it is Row_.Msg && it.m.id == hitId }
                        if (i >= 0) listState.animateScrollToItem(i + 1)   // +1: the typing row sits first
                    }
                    LazyColumn(
                        state = listState, reverseLayout = true,
                        verticalArrangement = Arrangement.Top,
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topInset + 72.dp, bottom = 6.dp),
                        modifier = Modifier.fillMaxSize().then(if (reduceMotion) Modifier else Modifier.nestedScroll(jellyConn)),
                    ) {
                        item(key = "typing") {
                            val typing by core.typing.collectAsStateWithLifecycle()
                            androidx.compose.animation.AnimatedVisibility(core.typingText(peer, typing).isNotEmpty(),
                                enter = androidx.compose.animation.scaleIn(initialScale = 0.6f) + androidx.compose.animation.fadeIn(),
                                exit = androidx.compose.animation.scaleOut(targetScale = 0.6f) + androidx.compose.animation.fadeOut()) { TypingBubble() }
                        }
                        items(rows, key = { it.key }) { r ->
                            Box(Modifier.jellyRow(listState, r.key, jellyLag)) { when (r) {
                                is Row_.Day -> DayCapsule(r.label)
                                is Row_.Unread -> UnreadBar(r.count)
                                is Row_.Album -> PhotoStack(core, peer, r.items, Modifier.animateItem(),
                                    // 1.9.15: group avatar lane (avatar only when the next message is not from the same sender)
                                    avatar = r.items.first().let { f -> if (f.outgoing || f.sender == null || !peer.startsWith("g:")) null else {
                                        val ms = conv?.messages ?: emptyList(); val nx = ms.getOrNull(ms.indexOfFirst { it.id == r.items.last().id } + 1)
                                        nx == null || nx.outgoing || nx.sender != f.sender || nx.system == true } },
                                    onMember = { memberInfo = it }) { f, kind -> viewer = Triple(f, kind == AttachmentKind.video, if (kind == AttachmentKind.video) "video/mp4" else "image/jpeg") }
                                is Row_.Call -> CallBubble(r.c) { startCall(peer, r.c.video) }
                                is Row_.Receipt -> Box(Modifier.fillMaxWidth()) {
                                    var showReaders by remember { mutableStateOf(false) }
                                    Text(r.text, color = if (r.failed) PM.danger else PM.secondary, fontSize = 12.sp,
                                        modifier = Modifier.fillMaxWidth().clickable(enabled = r.readers.isNotEmpty()) { showReaders = true }
                                            .padding(top = 3.dp, start = 8.dp, end = 8.dp, bottom = 2.dp),
                                        textAlign = TextAlign.End)
                                    // iOS ReadersList popover
                                    if (showReaders) GlassAlertDialog(onDismissRequest = { showReaders = false }, title = { Text(L.s(R.string.s0798)) }, text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            r.readers.forEach { u -> Row(verticalAlignment = Alignment.CenterVertically) {
                                                Avatar(core, u, 26.dp); Text(core.displayName(u), fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp)) } }
                                        }
                                    }, confirmButton = { TextButton({ showReaders = false }) { Text(L.s(R.string.s0584)) } })
                                }
                                is Row_.Msg -> FlyIn(r.m.id !in seen && r.m.outgoing, reduceMotion, Modifier.animateItem(), onDone = { seen.add(r.m.id) }) { Bubble(core, peer, r.m, r.tail, r.gapAbove,
                                    onOpen = { f, kind -> viewer = Triple(f, kind == AttachmentKind.video, r.m.attachment?.mime ?: "image/jpeg") },
                                    onReply = { replying = core.tools.replyRef(r.m, peer); editing = null },
                                    onForward = { forwarding = r.m }, onMember = { memberInfo = it },
                                    onEdit = { editing = r.m; replying = null; draft = r.m.text }, onCopy = {
                                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("text", r.m.text))
                                }, highlight = r.m.id == hitId) }
                            } }
                        }
                    }
                }
                // 1.9.5: scroll-to-bottom button with a badge for messages that arrived while scrolled up
                // 1.9.7: hidden by default; shows only while scrolling DOWN (toward the newest) far from the bottom, or when
                // a message arrives up there, and hides 2 s after scrolling stops, or at once at the bottom
                // far = about 1.5 viewports up: more than 12 messages, or the scrolled-past items already exceed 1.5 viewports
                val far by remember { derivedStateOf {
                    val li = listState.layoutInfo
                    val vp = (li.viewportEndOffset - li.viewportStartOffset).coerceAtLeast(1)
                    val avg = li.visibleItemsInfo.takeIf { it.isNotEmpty() }?.let { v -> v.sumOf { it.size } / v.size } ?: 0
                    listState.firstVisibleItemIndex > 12 || listState.firstVisibleItemIndex * avg + listState.firstVisibleItemScrollOffset > vp * 3 / 2
                } }
                var showDown by remember(peer) { mutableStateOf(false) }
                var flash by remember(peer) { mutableIntStateOf(0) }
                LaunchedEffect(far) { if (!far) { showDown = false; newWhileUp = 0 } }
                LaunchedEffect(listState) {
                    var prev = Long.MAX_VALUE
                    snapshotFlow { listState.firstVisibleItemIndex.toLong() * 1_000_000L + listState.firstVisibleItemScrollOffset }
                        .collect { pos ->   // reverseLayout: a smaller position = closer to the newest message
                            if (far && pos < prev - 8) flash++ else if (pos > prev + 8 && newWhileUp == 0) showDown = false
                            prev = pos
                        }
                }
                LaunchedEffect(newWhileUp) { if (newWhileUp > 0 && far) flash++ }
                LaunchedEffect(flash) {
                    if (flash == 0) return@LaunchedEffect
                    showDown = true
                    kotlinx.coroutines.delay(2000)   // restarted by every new flash, so it hides 2 s after the last movement
                    showDown = false
                }
                androidx.compose.animation.AnimatedVisibility(showDown && far && messages.isNotEmpty(),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                    enter = androidx.compose.animation.scaleIn() + androidx.compose.animation.fadeIn(),
                    exit = androidx.compose.animation.scaleOut() + androidx.compose.animation.fadeOut()) {
                    Box {
                        Box(Modifier.size(40.dp).clip(CircleShape).glass(CircleShape)
                            .clickable { newWhileUp = 0; scope.launch { listState.animateScrollToItem(0) } }
                            .semantics { contentDescription = L.s(R.string.x016) },
                            contentAlignment = Alignment.Center) { Glyph(PMIcon.chevronDown, PM.text, Modifier.size(18.dp)) }
                        if (newWhileUp > 0) Text(if (newWhileUp > 99) "99+" else "$newWhileUp", color = Color.White, fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                            modifier = Modifier.align(Alignment.TopCenter).offset(y = (-9).dp).clip(RoundedCornerShape(50))
                                .background(PM.accent).padding(horizontal = 5.dp).defaultMinSize(minWidth = 18.dp))
                    }
                }
            }
            if (conv?.keyChanged == true) KeyChangedBanner { core.acceptNewKey(peer) }
            // 1.9.27: this group's live voice bar sits docked right above the composer (the list is pinned to the
            // newest message, so the last bubble stays above both and slides back down when the room ends)
            val callSt by core.calls.state.collectAsStateWithLifecycle()
            val docked = callSt?.let { it.group != null && ChatID.group(it.group) == peer && it.minimized } == true
            androidx.compose.animation.AnimatedVisibility(docked,
                enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut()) {
                callSt?.let { s -> s.group?.let { g -> SpaceMiniBar(core, s, g, docked = true) } }
            }

            editing?.let { e ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.s(R.string.s0507), color = PM.outBubble, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(L.s(R.string.s0152), color = PM.secondary, fontSize = 13.sp, modifier = Modifier.clickable { editing = null; draft = "" })
                }
                if (!core.canEdit(e)) LaunchedEffect(e.id) { editing = null }
            }
            if (!canSend) {
                val g = ChatID.gid(peer)?.let { groups[it] }
                Text(if (g == null || g.left) L.s(R.string.s0871) else L.s(R.string.s0253),
                    color = PM.secondary, fontSize = 14.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp))
            } else Column {
              val previewUrl = if (editing == null && core.linkPreviews() && !restricted) io.github.za7ef.projectm.core.LinkPreview.firstUrl(draft) else null
              LaunchedEffect(previewUrl, linkDismissed) {
                  if (previewUrl == null || previewUrl == linkDismissed) { linkPreview = null; return@LaunchedEffect }
                  if (linkPreview?.url == previewUrl) return@LaunchedEffect
                  linkPreview = null
                  kotlinx.coroutines.delay(600)
                  linkPreview = io.github.za7ef.projectm.core.LinkPreview.fetch(previewUrl)
              }
              linkPreview?.takeIf { it.url == previewUrl }?.let { lp -> ComposerLinkPreview(lp) { linkDismissed = lp.url; linkPreview = null } }
              if (editing == null) replying?.let { rr -> ReplyBar(core, rr) { replying = null } }
              Composer(draft, { if (it.length > draft.length) core.userTyping(peer); draft = it }, editing = editing != null, preparing = preparing,
                sendOriginal = sendOriginal, onToggleOriginal = { sendOriginal = !sendOriginal }, recorder = recorder,
                sendOnEnter = core.sendOnEnter(),
                onAttach = { act ->
                    when (act) {
                        AttachAction.photos -> pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        AttachAction.camera -> showCamera = true
                        AttachAction.file -> pickFile.launch(arrayOf("*/*"))
                        AttachAction.location -> showLocation = true
                        AttachAction.games -> showGames = true
                    }
                },
                gamesAllowed = ChatID.listId(peer) == null,
                stickersOpen = showStickers, onStickers = { showStickers = !showStickers },
                onVoice = { data, meta -> core.sendAttachment(data, meta, "", peer) },
                hasStaged = staged.isNotEmpty() && editing == null,
                staged = if (staged.isEmpty() || editing != null) null else { { StagedStrip(staged, onEdit = { editingStaged = it }, onRemove = { s -> staged.remove(s); (s.media as? CapturedMedia.Video)?.file?.delete() }) } },
                onSend = {
                    val e = editing
                    if (e == null && staged.isNotEmpty()) { sendStaged(); return@Composer }
                    if (e != null) { if (core.canEdit(e)) core.edit(e.id, peer, draft) else Toast.makeText(ctx, L.s(R.string.s0448), Toast.LENGTH_SHORT).show(); editing = null }
                    else { core.send(draft, peer, linkPreview?.takeIf { it.url == previewUrl }, reply = replying); replying = null }
                    draft = ""; linkPreview = null; linkDismissed = null
                })
              // 1.8 (iOS 2.8.3): the sticker panel takes the keyboard's place, same height
              if (showStickers) StickerPanel(core, peer, Modifier.fillMaxWidth().height(290.dp))
              androidx.activity.compose.BackHandler(enabled = showStickers) { showStickers = false }
            }
        }
    }, overlay = {
        if (searching) ChatSearchBar(query, { query = it; hit = 0 }, if (query.isBlank()) "" else if (matches.isEmpty()) L.s(R.string.s0848) else L.s(R.string.s0058, hit + 1, matches.size),
            up = { if (matches.isNotEmpty()) hit = (hit + 1) % matches.size }, down = { if (matches.isNotEmpty()) hit = (hit - 1 + matches.size) % matches.size },
            close = { searching = false; query = "" })
        else ChatHeader(core, peer, connected, groups.hashCode() + lists.hashCode(), back, onInfo = { if (direct) showContact = true else showInfo = true },
            onCall = { startCall(peer, it) })
    })

    if (showGames) GamePickerSheet(core, peer) { showGames = false }
    openGame?.let { (gid_, chat_) -> if (chat_ == peer) FullScreen({ core.openGame.value = null }) { GameScreen(core, gid_, chat_) { core.openGame.value = null } } }

    memberInfo?.let { u -> ContactInfoScreen(core, u, onDismiss = { memberInfo = null }, onCall = { startCall(u, it) },
        onSearch = { memberInfo = null }, onEncryption = { memberInfo = null }, onReset = { memberInfo = null }, onCleared = { memberInfo = null }) }
    if (showContact) ContactInfoScreen(core, peer, onDismiss = { showContact = false }, onCall = { startCall(peer, it) },
        onSearch = { searching = true },
        onEncryption = { showContact = false; showSafety = true }, onReset = { showContact = false; confirmResetGlobal.value = true },
        onCleared = { showContact = false })
    if (showInfo) ChatInfoScreen(core, peer, onDismiss = { showInfo = false }, onDeleted = { showInfo = false; back() })
    editingStaged?.let { s ->
        androidx.compose.ui.window.Dialog({ editingStaged = null }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                MediaEditor(s.media, L.s(R.string.x017), onRetake = { editingStaged = null }) { m, cap ->
                    val i = staged.indexOfFirst { it.id == s.id }
                    if (i >= 0) scope.launch { withContext(Dispatchers.IO) { StagedMedia.from(ctx, s.id, m) }?.let { staged[i] = it } }
                    if (cap.isNotBlank()) draft = cap
                    editingStaged = null
                }
            }
        }
    }
    if (showCamera) CameraCapture(L.s(R.string.s0112), onDismiss = { showCamera = false }) { m, cap ->
        val original = sendOriginal
        when (m) {
            is CapturedMedia.Photo -> scope.launch {
                val item = withContext(Dispatchers.IO) { MediaPrep.image(m.data, original) }
                if (item == null) Toast.makeText(ctx, L.s(R.string.s0538), Toast.LENGTH_SHORT).show() else core.sendAttachment(item.first, item.second, cap, peer)
            }
            is CapturedMedia.Video -> scope.launch {
                val item = withContext(Dispatchers.IO) { MediaPrep.video(ctx, contentUri(ctx, m.file)) }
                m.file.delete()
                if (item == null) Toast.makeText(ctx, L.s(R.string.s0538), Toast.LENGTH_SHORT).show() else core.sendAttachment(item.first, item.second.copy(mime = "video/mp4"), cap, peer)
            }
        }
    }
    if (showLocation) LocationSheet(core.chatTitle(peer), onSend = { lat, lon, place -> core.sendLocation(lat, lon, place, peer) },
        onDismiss = { showLocation = false })
    viewer?.let { (f, video, mime) -> MediaViewer(f, video, mime, allowExport = core.canExport(peer)) { viewer = null } }

    val safetyReq by SafetyRequest.open
    LaunchedEffect(safetyReq) { if (safetyReq) { SafetyRequest.open.value = false; if (direct) showSafety = true } }
    var confirmReset by confirmResetGlobal
    var confirmDeleteChat by remember { mutableStateOf(false) }
    // 1.9.14: forward picker, language-pack prompt, auto-translate of new / visible messages
    forwarding?.let { fm -> ForwardDialog(core, fm) { forwarding = null } }
    val askDl by core.tools.askDownload.collectAsStateWithLifecycle()
    if (askDl != null) GlassAlertDialog(onDismissRequest = { core.tools.confirmDownload(false) },
        title = { Text(L.s(R.string.x018)) },
        text = { Text(L.s(R.string.x019), color = PM.secondary) },
        confirmButton = { TextButton({ core.tools.confirmDownload(true) }) { Text(L.s(R.string.x020)) } },
        dismissButton = { TextButton({ core.tools.confirmDownload(false) }) { Text(L.s(R.string.s0152)) } })
    val msgCount = conv?.messages?.size ?: 0
    LaunchedEffect(peer, msgCount) { core.tools.autoScan(peer) }
    if (confirmReset) GlassAlertDialog(onDismissRequest = { confirmReset = false },
        title = { Text(L.s(R.string.s0147)) },
        text = { Text(L.s(R.string.s1046, core.displayName(peer)), color = PM.secondary) },
        confirmButton = { TextButton({ confirmReset = false; core.resetEncryption(peer) }) { Text(L.s(R.string.s0144)) } },
        dismissButton = { TextButton({ confirmReset = false }) { Text(L.s(R.string.s0152)) } })
    if (confirmDeleteChat) GlassAlertDialog(onDismissRequest = { confirmDeleteChat = false },
        title = { Text(L.s(R.string.s0663)) },
        text = { Text(L.s(R.string.s0612), color = PM.secondary) },
        confirmButton = { TextButton({ confirmDeleteChat = false; core.deleteChat(peer); back() }) { Text(L.s(R.string.s0653), color = PM.danger) } },
        dismissButton = { TextButton({ confirmDeleteChat = false }) { Text(L.s(R.string.s0152)) } })
    if (showSafety) {
        val n = core.safetyNumber(peer)
        GlassAlertDialog(onDismissRequest = { showSafety = false }, confirmButton = { TextButton({ showSafety = false }) { Text(L.s(R.string.s0584)) } },
            dismissButton = {
                // 1.7: contact actions (iOS contact info): reset encryption, delete chat
                Row {
                    TextButton({ showSafety = false; confirmReset = true }) { Text(L.s(R.string.s0146)) }
                    TextButton({ showSafety = false; confirmDeleteChat = true }) { Text(L.s(R.string.s0662), color = PM.danger) }
                }
            },
            title = { Text(L.s(R.string.s0717)) },
            text = {
                Column {
                    Text(n?.chunked(5)?.chunked(4)?.joinToString("\n") { it.joinToString("  ") } ?: L.s(R.string.s1062),
                        fontSize = 18.sp, style = TextStyle(textDirection = TextDirection.Ltr), modifier = Modifier.fillMaxWidth())
                    Text(L.s(R.string.s0791, peer), color = PM.secondary,
                        fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
                }
            })
    }
}

/** iOS chat header: glass back circle (leading), centered avatar + name + @handle, glass call circle (trailing), soft fade. */
@Composable
private fun ChatHeader(core: Core, peer: String, connected: Boolean, @Suppress("UNUSED_PARAMETER") namesKey: Int, back: () -> Unit, onInfo: () -> Unit, onCall: (Boolean) -> Unit) {
    Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(
        0f to PM.chatTop, 0.55f to PM.chatTop.copy(alpha = 0.8f), 1f to PM.chatTop.copy(alpha = 0f)))) {
        // 1.8: iOS nav bar: every item 44 high (back circle, name capsule, call capsule), 8 apart, never touching
        Row(Modifier.statusBarsPadding().fillMaxWidth().height(64.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassCircleButton(PMIcon.chevronBack, L.s(R.string.s0702), onClick = back)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Row(Modifier.height(44.dp).glass(RoundedCornerShape(50))
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onInfo).padding(start = 7.dp, end = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ChatAvatar(core, peer, 30.dp)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(core.chatTitle(peer), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = PM.text, maxLines = 1)
                        val typing by core.typing.collectAsStateWithLifecycle()
                        val presence by core.presence.collectAsStateWithLifecycle()
                        // 1.8 (iOS 2.8): «يكتب…» first, then last seen / online; groups keep the member count
                        val sub = if (!connected) L.s(R.string.s0634) else core.typingText(peer, typing).ifEmpty {
                            if (ChatID.isDirect(peer)) core.presenceText(peer).also { presence.size } else core.chatSubtitle(peer) }
                        if (sub.isNotEmpty()) Text(sub, fontSize = 11.sp, color = PM.secondary, maxLines = 1,
                            style = TextStyle(textDirection = TextDirection.Content))
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            val hdrCall by core.calls.state.collectAsStateWithLifecycle()
            val inCall = hdrCall?.takeIf { ChatID.isDirect(peer) && it.group == null && !it.multi && it.peer == peer && it.phase != io.github.za7ef.projectm.core.CallPhase.incoming }
            if (inCall != null) {
                // 1.9.30: in a call with this person: yellow (voice) / green (video) blinking pill; tap returns
                InCallPill(callShowsVideo(inCall)) { core.calls.setMinimized(false) }
            } else if (ChatID.isDirect(peer) && core.isContact(peer)) {
                GlassCapsule(Triple<PMIcon, String, () -> Unit>(PMIcon.video, L.s(R.string.s0979)) { onCall(true) }, Triple<PMIcon, String, () -> Unit>(PMIcon.phone, L.s(R.string.s0178)) { onCall(false) })
            } else if (ChatID.gid(peer)?.let { core.groups.value[it] }?.let { !it.left && !it.voiceOff } == true) {
                VoiceChatButton(core, ChatID.gid(peer)!!)   // 1.9.23 group voice chat
            } else Spacer(Modifier.width(44.dp))   // keeps the name centred
        }
    }
}

/**
 * iMessage-like send: a new outgoing bubble rises from the composer into its place and settles from a slightly
 * smaller size (spring ≈ 0.35 s) while the list slides the other messages up (animateItem). Reduced motion → fade.
 */
@Composable
private fun FlyIn(animate: Boolean, reduceMotion: Boolean, modifier: Modifier, onDone: () -> Unit, content: @Composable () -> Unit) {
    val p = remember { androidx.compose.animation.core.Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(animate) {
        if (animate) {
            p.animateTo(1f, if (reduceMotion) androidx.compose.animation.core.tween(200)
                else androidx.compose.animation.core.spring(dampingRatio = 0.78f, stiffness = 320f))
            onDone()
        }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    Box(modifier.graphicsLayer {
        val v = p.value
        if (reduceMotion) alpha = v.coerceIn(0f, 1f)
        else {
            translationY = (1f - v) * with(density) { 64.dp.toPx() }
            scaleX = 0.82f + 0.18f * v; scaleY = scaleX
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 1f)   // RTL: mine sit on the left
            alpha = (0.3f + v).coerceAtMost(1f)
        }
    }) { content() }
}

@Composable
private fun DayCapsule(label: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = PM.secondary,
            modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.08f)).padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

/** Rows of the reversed list: messages, day capsules, and the receipt under the last outgoing message. */
private sealed class Row_(val key: String) {
    class Msg(val m: ChatMessage, val tail: Boolean, val gapAbove: Boolean) : Row_(m.id)
    class Unread(val count: Int) : Row_("unread")
    class Album(val items: List<ChatMessage>) : Row_("al-" + items.first().id)
    class Call(val c: CallRecord) : Row_("call-" + c.id + if (c.outgoing) "-o" else "-i")
    class Day(val label: String, k: String) : Row_("d-$k")
    class Receipt(val text: String, val failed: Boolean, val readers: List<String> = emptyList()) : Row_("receipt")
}

private fun dayKey(ms: Long): Int { val c = Calendar.getInstance().apply { timeInMillis = ms }; return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR) }

private fun dayLabel(ms: Long): String {
    val today = dayKey(System.currentTimeMillis())
    val yesterday = dayKey(System.currentTimeMillis() - 86_400_000L)
    val time = SimpleDateFormat("h:mm a", io.github.za7ef.projectm.core.L.arLocale()).format(Date(ms))
    return when (dayKey(ms)) {
        today -> L.s(R.string.s0441, time)
        yesterday -> L.s(R.string.s0098, time)
        else -> SimpleDateFormat("EEEE d MMMM", io.github.za7ef.projectm.core.L.arLocale()).format(Date(ms)) + " " + time
    }
}

private fun buildRows(messages: List<ChatMessage>, isList: Boolean = false, calls: List<CallRecord> = emptyList(),
                      firstUnread: String? = null, unreadCount: Int = 0): List<Row_> {
    val out = ArrayList<Row_>(messages.size + calls.size + 8)
    val lastOut = messages.indexOfLast { it.outgoing && it.system != true }
    val callsDesc = calls.sortedByDescending { it.date }
    var ci = 0
    // 1.9.5: photos/videos sent together (same album id, same author) become one stack row
    fun albumKey(m: ChatMessage?): String? {
        val a = m?.attachment ?: return null
        if (m.deleted == true || a.album == null || (a.kind != AttachmentKind.image && a.kind != AttachmentKind.video)) return null
        return a.album + (if (m.outgoing) "o" else "i") + (m.sender ?: "")
    }
    val pending = ArrayList<ChatMessage>()
    // walk newest → oldest (the list is reversed)
    for (i in messages.indices.reversed()) {
        val m = messages[i]
        // 1.9.5: call bubbles newer than this message go first (= below it on screen)
        while (ci < callsDesc.size && callsDesc[ci].date >= m.date) { out.add(Row_.Call(callsDesc[ci])); ci++ }
        val next = messages.getOrNull(i + 1)
        val prev = messages.getOrNull(i - 1)
        if (i == lastOut) receipt(m, isList)?.let { out.add(it) }   // iOS: status line under the last outgoing message
        val ak = albumKey(m)
        if (ak != null && (albumKey(next) == ak || albumKey(prev) == ak)) {
            pending.add(0, m)
            if (albumKey(prev) == ak) continue          // older members still to come
            out.add(Row_.Album(pending.toList())); pending.clear()
            if (m.id == firstUnread && unreadCount > 0) out.add(Row_.Unread(unreadCount))
            if (prev == null || dayKey(prev.date) != dayKey(m.date) || m.date - prev.date > 3_600_000) out.add(Row_.Day(dayLabel(m.date), m.id))
            continue
        }
        val sameAsNext = next != null && next.outgoing == m.outgoing && next.sender == m.sender && next.system != true && next.date - m.date < 60_000 && dayKey(next.date) == dayKey(m.date)
        val newDay = prev == null || dayKey(prev.date) != dayKey(m.date) || m.date - prev.date > 3_600_000
        val sameAsPrev = !newDay && prev != null && prev.outgoing == m.outgoing && prev.sender == m.sender && prev.system != true && m.date - prev.date < 60_000
        out.add(Row_.Msg(m, tail = !sameAsNext, gapAbove = !sameAsPrev))
        if (m.id == firstUnread && unreadCount > 0) out.add(Row_.Unread(unreadCount))   // shows above the message
        if (newDay) out.add(Row_.Day(dayLabel(m.date), m.id))
    }
    while (ci < callsDesc.size) { out.add(Row_.Call(callsDesc[ci])); ci++ }
    return out
}

/** 1.9.5: «N رسالة غير مقروءة» above the first unread message, like WhatsApp. */
@Composable
private fun UnreadBar(count: Int) {
    Text(if (count == 1) L.s(R.string.x021) else L.s(R.string.x022, count), color = PM.secondary, fontSize = 12.sp,
        fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp).background(Color.White.copy(alpha = 0.08f)).padding(vertical = 5.dp))
}

/** 1.9.5: a call in the chat: icon, «مكالمة صوتية/فيديو», outcome or duration, time. Tap = call back, same type. */
@Composable
private fun CallBubble(c: CallRecord, onCall: () -> Unit) {
    val missed = c.outcome == CallOutcome.failed || (!c.outgoing && c.outcome != CallOutcome.completed)
    val sub = when {
        c.outcome == CallOutcome.completed -> { val s = c.duration.toInt(); if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
        c.outcome == CallOutcome.failed -> L.s(R.string.x023)
        c.outcome == CallOutcome.busy && c.outgoing -> L.s(R.string.x024)
        c.outgoing -> L.s(R.string.x025)
        else -> L.s(R.string.x026)
    }
    val tint = if (missed) PM.danger else PM.accent
    val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(c.date))
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            if (!c.outgoing) Spacer(Modifier.weight(1f))
            CompositionLocalProvider(LocalLayoutDirection provides io.github.za7ef.projectm.core.L.dir) {
                Row(Modifier.width(240.dp).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.1f)).clickable(onClick = onCall)
                    .padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(34.dp).clip(CircleShape).background(tint.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                        Glyph(if (c.video) PMIcon.video else PMIcon.phone, tint, Modifier.size(16.dp))
                        Glyph(if (c.outgoing) PMIcon.arrowOut else PMIcon.arrowIn, if (missed) PM.danger else Color(0xFF34C759),
                            Modifier.size(10.dp).align(Alignment.BottomEnd))
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(if (c.video) L.s(R.string.x027) else L.s(R.string.x028), color = PM.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(sub, color = if (missed) PM.danger else PM.secondary, fontSize = 12.sp)
                    }
                    Text(time, color = PM.secondary, fontSize = 11.sp)
                }
            }
            if (c.outgoing) Spacer(Modifier.weight(1f))
        }
    }
}

private fun receipt(m: ChatMessage, isList: Boolean): Row_.Receipt? = when (m.status) {
    ChatStatus.sending, ChatStatus.queued -> Row_.Receipt(L.s(R.string.s1108), false)
    // groups and lists: who read it (pairwise receipts); lists also say how many it reached
    ChatStatus.sent -> when {
        m.readBy.isNotEmpty() -> Row_.Receipt(L.s(R.string.s0799, m.readBy.size), false, m.readBy.toList())
        isList && m.sentTo != null -> Row_.Receipt(L.s(R.string.s0103, m.sentTo), false)
        else -> Row_.Receipt(L.s(R.string.s0588), false)
    }
    ChatStatus.read -> Row_.Receipt(L.s(R.string.s0609), false)
    ChatStatus.failed -> Row_.Receipt(L.s(R.string.s0872), true)
    ChatStatus.received -> null
}

/** iMessage bubble with the tail on the outer bottom corner (same geometry as the iOS BubbleShape). */
private class BubbleShape(val tail: Boolean, val tailOnRight: Boolean) : Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val d = density.density
        val w = 6f * d
        val bodyW = size.width - w
        // 1.9.5: iMessage-soft corners (squircle-like: the curve starts further out and eases in) and the iMessage tail
        val sR = minOf(18f * 1.28f * d, size.height / 2, bodyW / 2)
        val c = sR * 0.2f
        val minY = 0f; val maxY = size.height
        fun x(v: Float) = if (tailOnRight) v else size.width - v
        val minX = 0f; val maxX = bodyW
        val p = Path()
        p.moveTo(x(minX + sR), minY)
        p.lineTo(x(maxX - sR), minY)
        p.cubicTo(x(maxX - c), minY, x(maxX), minY + c, x(maxX), minY + sR)
        if (tail && size.height >= 28 * d) {
            p.lineTo(x(maxX), maxY - 11 * d)
            p.cubicTo(x(maxX), maxY - 1 * d, x(maxX + w), maxY, x(maxX + w), maxY)
            p.cubicTo(x(maxX + w - 4 * d), maxY + 0.5f * d, x(maxX - 3.5f * d), maxY - 1 * d, x(maxX - 7 * d), maxY - 4 * d)
            p.cubicTo(x(maxX - 11 * d), maxY, x(maxX - 16 * d), maxY, x(maxX - 16 * d), maxY)
        } else {
            p.lineTo(x(maxX), maxY - sR)
            p.cubicTo(x(maxX), maxY - c, x(maxX - c), maxY, x(maxX - sR), maxY)
        }
        p.lineTo(x(minX + sR), maxY)
        p.cubicTo(x(minX + c), maxY, x(minX), maxY - c, x(minX), maxY - sR)
        p.lineTo(x(minX), minY + sR)
        p.cubicTo(x(minX), minY + c, x(minX + c), minY, x(minX + sR), minY)
        p.close()
        return Outline.Generic(p)
    }
}

@Composable
private fun KeyChangedBanner(accept: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF3A2414)), modifier = Modifier.fillMaxWidth().padding(10.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(L.s(R.string.s1095), fontSize = 13.sp)
            TextButton(accept) { Text(L.s(R.string.s0795)) }
        }
    }
}

@Composable
private fun Bubble(core: Core, peer: String, m: ChatMessage, tail: Boolean, gapAbove: Boolean, onOpen: (File, AttachmentKind) -> Unit,
                   onEdit: () -> Unit, onCopy: () -> Unit, highlight: Boolean = false,
                   onReply: () -> Unit = {}, onForward: () -> Unit = {}, onMember: (String) -> Unit = {}) {
    // 1.8: «سمة الدردشة» colours (per chat, like iOS); text turns black on light bubbles
    val custom = if (m.outgoing) core.chatColor(peer, "sentColor") else core.chatColor(peer, "receivedColor")
    // 1.9.5 iMessage glass: incoming = ~50 % dark-gray tint (the wallpaper shows through), outgoing slightly translucent
    val fill = custom ?: (if (m.outgoing) PM.outBubble else Color(0xFF434343).copy(alpha = 0.45f))   // 1.9.6: flat solid sent; received = iMessage-sampled 45 % gray 0.26
    val ink = if (custom == null && !m.outgoing) Color.White else Appearance.textOn(fill.copy(alpha = 1f))   // 1.8.2: iOS auto-contrast (WCAG luminance)
    val ts = Appearance.textSize         // 1.8.2: «حجم النص»
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (m.system == true) {
        // 1.7: the «تغيّر رمز الأمان» line opens the safety number
        val keyNote = m.extra["keyNote"] != null
        Text((if (keyNote) "🔒 " else "") + m.text, color = PM.secondary, fontSize = 12.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().then(if (keyNote) Modifier.clickable { SafetyRequest.open.value = true } else Modifier).padding(6.dp))
        return
    }
    // mine on the physical LEFT like iOS Arabic (RTL layout: Alignment.End is the left edge)
    Column(Modifier.fillMaxWidth().padding(top = if (gapAbove) 8.dp else 2.dp), horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start) {
        // groups: the sender's name above the first bubble of a run
        if (!m.outgoing && gapAbove && m.sender != null) Text(core.displayName(m.sender), color = PM.secondary, fontSize = 12.sp,
            maxLines = 1, modifier = Modifier.padding(start = if (peer.startsWith("g:")) 50.dp else 14.dp, end = 14.dp, bottom = 2.dp))
        // 1.9.15: groups: the sender's avatar (28 dp) on the bubbles' outer side, only on the last bubble of a run;
        // the other rows keep the same blank so the bubbles line up. Tap = the member's info.
        val lane = !m.outgoing && m.sender != null && peer.startsWith("g:")
        Row(verticalAlignment = Alignment.Bottom) {
        if (lane) Box(Modifier.padding(start = 6.dp, end = 2.dp, bottom = 2.dp).size(28.dp)) {
            if (tail) Box(Modifier.clip(CircleShape).clickable { onMember(m.sender!!) }) { Avatar(core, m.sender!!, 28.dp) }
        }
        Box {
            val att = m.deleted != true && m.attachment != null
            val sticker = att && m.attachment?.kind == AttachmentKind.sticker
            val media = att && m.attachment?.kind.let { it == AttachmentKind.image || it == AttachmentKind.video || it == AttachmentKind.location || it == AttachmentKind.gif }
            // 1.9.5: photos/videos and link previews fill the bubble edge to edge, like WhatsApp
            val lpFlush = m.deleted != true && !att && !m.hasGame && m.statusRef == null && !core.isRestricted(peer) && m.extra["link"] != null
            val flush = lpFlush || (att && m.attachment?.kind.let { it == AttachmentKind.image || it == AttachmentKind.video })
            val inset = if (flush) 0.dp else if (media) 3.dp else if (att) 4.dp else 14.dp
            val shape = BubbleShape(tail, tailOnRight = !m.outgoing)   // iOS: tailOnRight = (RTL) != outgoing
            val tailPad = 6.dp
            Column(
                Modifier.widthIn(max = 290.dp)
                    .then(if (sticker) Modifier else Modifier.clip(shape).background(fill)
                        .then(if (custom == null && !m.outgoing) Modifier.border(1.dp, Color.White.copy(alpha = 0.1f), shape) else Modifier))   // faint iMessage rim
                    .then(if (highlight) Modifier.border(2.dp, Color(0xFFFFD60A), shape) else Modifier)
                    .combinedClickable(onClick = {}, onLongClick = { if (m.deleted != true) menu = true })
                    // the tail lives in the extra 6 dp on the outer side (RTL: end = left for mine, start = right for theirs)
                    .then(if (flush) Modifier else Modifier.padding(start = inset + (if (m.outgoing) 0.dp else tailPad),
                        end = inset + (if (m.outgoing) tailPad else 0.dp), top = if (media) 3.dp else if (att) 4.dp else 8.dp, bottom = if (media) 3.dp else if (att) 4.dp else 8.dp))
            ) {
                if (m.hasGame && m.deleted != true) {
                    GameCard(core, peer, m, ink)
                } else if (att) {
                    if (m.deleted != true && (m.isForwarded || m.replyRef != null)) Box(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) { MessageExtras(core, peer, m, ink) }
                    if (flush) {
                        // 1.9.12: the bubble is exactly the photo's width (256 dp); the caption wraps inside it and the
                        // time sits at the end of the last line when it fits (WhatsApp: a reserved blank tail on the text)
                        Column(Modifier.width(256.dp)) {
                            AttachmentContent(core, peer, m, flush = true, onOpen = onOpen)
                            if (m.text.isNotEmpty()) Box(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 5.dp, bottom = 5.dp)) {
                                Text(m.text + "\u2003\u2003\u2003\u2003\u00A0", fontSize = ts.sp, lineHeight = (ts * 1.3f).sp, color = ink,
                                    style = TextStyle(textDirection = TextDirection.Content), modifier = Modifier.fillMaxWidth())
                                Text(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(m.date)),
                                    fontSize = 11.sp, color = ink.copy(alpha = 0.65f), maxLines = 1,
                                    modifier = Modifier.align(Alignment.BottomEnd))
                            }
                        }
                    } else {
                        AttachmentContent(core, peer, m, flush = false, onOpen = onOpen)
                        if (m.attachment?.kind == AttachmentKind.voice) m.transcript?.let { TranscriptBlock(it, ink) }
                        if (m.text.isNotEmpty()) Text(m.text, fontSize = ts.sp, lineHeight = (ts * 1.3f).sp, color = ink,
                            style = TextStyle(textDirection = TextDirection.Content),
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 4.dp))
                    }
                } else {
                    // a reply to a status: the status label as a quote
                    // iOS StatusQuote: a bar, «رد على تحديث» in bold, then the status label
                    if (m.statusRef != null && m.deleted != true) Row(Modifier.padding(bottom = 4.dp).clip(RoundedCornerShape(8.dp))
                        .background(ink.copy(alpha = 0.12f)).height(IntrinsicSize.Min).padding(6.dp)) {
                        Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(50)).background(ink.copy(alpha = 0.8f)))
                        Column(Modifier.padding(start = 6.dp)) {
                            Text(L.s(R.string.s0705), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = ink)
                            Text(m.statusRef, fontSize = 12.sp, color = ink, maxLines = 2)
                        }
                    }
                    // 1.9.14: «تمت إعادة التوجيه», the quoted message, «تمت الترجمة» (tap = original / translation)
                    if (m.deleted != true) MessageExtras(core, peer, m, ink)
                    // 1.9.2: the sender's link preview (never in a restricted chat)
                    val lp = if (m.deleted != true && !core.isRestricted(peer)) remember(m.extra["link"]) { io.github.za7ef.projectm.core.LinkPreview.fromJson(m.extra["link"]) } else null
                    // 1.9.5: like WhatsApp, the previewed URL is hidden from the text when its card is shown (copy/forward keep the full text)
                    val shown = if (m.translation != null && !m.showOriginal) m.shownText
                        else if (lp != null && m.text.contains(lp.url)) m.text.replaceFirst(lp.url, "").trim() else m.text
                    val body = when {
                        m.deleted == true -> AnnotatedString(L.s(R.string.s1109))
                        m.hasGame -> AnnotatedString(L.s(R.string.s1104))
                        else -> linkified(shown, ink)
                    }
                    lp?.let { LinkPreviewCard(it, ink, flush = lpFlush) }
                    val fx = if (lpFlush && lp != null) Modifier.widthIn(max = 262.dp).padding(horizontal = 12.dp)
                        else if (lpFlush) Modifier.padding(horizontal = 20.dp, vertical = 8.dp)   // unreadable preview: the normal text bubble
                        else Modifier
                    if (body.text.isNotEmpty()) Text(body, fontSize = ts.sp, lineHeight = (ts * 1.3f).sp, color = if (m.deleted == true) PM.secondary else ink,
                        style = TextStyle(textDirection = TextDirection.Content), modifier = fx.then(if (lpFlush && lp != null) Modifier.padding(top = 6.dp) else Modifier))
                    if (m.edited == true || core.isStarred(m)) Text((if (core.isStarred(m)) "★ " else "") + (if (m.edited == true) L.s(R.string.s1006) else ""),
                        fontSize = 11.sp, color = ink.copy(alpha = 0.6f), modifier = fx)
                    if (lpFlush && lp != null) BubbleTime(m.date, ink)
                }
            }
            val file = core.localFile(m)
            GlassMenu(menu, { menu = false }, alignLeft = m.outgoing, preferAbove = false, items = buildList {
                // 1.9.14 (WhatsApp order): رد، إعادة توجيه، نسخ، ترجمة، تحويل إلى نص
                val plain = m.system != true && m.deleted != true && !m.hasGame && m.extra["call"] == null
                if (plain && core.canSend(peer)) add(GlassMenuItem(L.s(R.string.x029), PMIcon.undo) { onReply() })
                if (plain && (m.text.isNotEmpty() || file != null || m.attachment?.kind == AttachmentKind.location)) add(GlassMenuItem(L.s(R.string.x030), PMIcon.arrowOut) { onForward() })
                add(GlassMenuItem(if (core.isStarred(m)) L.s(R.string.s0155) else L.s(R.string.s0610), PMIcon.star) { core.toggleStar(peer, m.id) })
                if (m.text.isNotEmpty()) add(GlassMenuItem(L.s(R.string.s1009), PMIcon.doc) { onCopy() })
                if (plain && m.text.isNotEmpty()) {
                    if (m.translation == null && m.id !in core.tools.sameLanguage) add(GlassMenuItem(L.s(R.string.x031), PMIcon.textFormat) { core.tools.translate(m, peer, manual = true) })
                    else add(GlassMenuItem(if (m.showOriginal) L.s(R.string.x032) else L.s(R.string.x033), PMIcon.textFormat) { core.tools.toggleOriginal(peer, m.id) })
                }
                if (plain && m.attachment?.kind == AttachmentKind.voice && m.transcript == null) add(GlassMenuItem(L.s(R.string.x034), PMIcon.bubbles) { core.tools.transcribe(m, peer) })
                val export = core.canExport(peer)   // 1.8: restricted chat: no share / save on either side
                if (file != null && export) add(GlassMenuItem(L.s(R.string.s0942), PMIcon.share) { shareFile(ctx, file, m.attachment?.mime ?: "*/*") })
                if (file != null && export && m.attachment?.kind == AttachmentKind.sticker) add(GlassMenuItem(L.s(R.string.s0137), PMIcon.sticker) { core.stickers.addMine(file.readBytes()) })
                if (file != null && export && m.attachment?.kind == AttachmentKind.gif) add(GlassMenuItem(L.s(R.string.s0679), PMIcon.download) { core.stickers.saveGif(file.readBytes(), m.attachment!!) })
                if (core.canEdit(m)) add(GlassMenuItem(L.s(R.string.s0506), PMIcon.compose) { onEdit() })
                if (m.outgoing && m.status == ChatStatus.failed) add(GlassMenuItem(L.s(R.string.s0142), PMIcon.send) { core.retry(m.id, peer) })
                add(GlassMenuItem(L.s(R.string.s0653), PMIcon.trash, danger = true) { confirmDelete = true })
            }, header = {
                Column {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        REACTIONS.forEach { e ->
                            Text(e, fontSize = 24.sp, modifier = Modifier.clip(CircleShape)
                                .background(if (m.reaction == e) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                                .combinedClickable(onClick = { core.react(if (m.reaction == e) null else e, m.id, peer); menu = false }).padding(6.dp))
                        }
                    }
                    Text(SimpleDateFormat("h:mm a · d/M/yyyy", io.github.za7ef.projectm.core.L.arLocale()).format(Date(m.date)), color = PM.secondary, fontSize = 12.sp,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                }
            })
        }
        }
        m.reaction?.let {
            Text(it, fontSize = 15.sp, modifier = Modifier.offset(y = (-6).dp).padding(horizontal = 10.dp)
                .clip(RoundedCornerShape(50)).background(PM.surface2).padding(horizontal = 6.dp, vertical = 1.dp))
        }
    }
    if (confirmDelete) {
        GlassAlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text(L.s(R.string.s0659)) },
            text = if (m.outgoing && !core.canDeleteForEveryone(m, peer) && m.deleted != true) ({ Text(L.s(R.string.s0310)) }) else null,
            confirmButton = {
                Column {
                    if (core.canDeleteForEveryone(m, peer)) TextButton({ core.deleteForEveryone(m.id, peer); confirmDelete = false }) { Text(L.s(R.string.s0666), color = PM.danger) }
                    TextButton({ core.deleteForMe(m.id, peer); confirmDelete = false }) { Text(L.s(R.string.s0667), color = PM.danger) }
                    TextButton({ confirmDelete = false }) { Text(L.s(R.string.s0152)) }
                }
            })
    }
}

/** 1.7: lets a chat line ask the chat screen to show the safety number. */
object SafetyRequest { val open = androidx.compose.runtime.mutableStateOf(false) }

/** 1.8: iOS TypingBubble: three dots pulsing in a received-colour bubble. */
@Composable
private fun TypingBubble() {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "typing")
    val phase: Float by t.animateFloat(initialValue = 0f, targetValue = 3f, animationSpec = androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween<Float>(1200, easing = androidx.compose.animation.core.LinearEasing)), label = "p")
    Box(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp)) {
        Row(Modifier.align(Alignment.CenterStart).clip(RoundedCornerShape(18.dp)).background(PM.inBubble).padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(3) { i ->
                val d: Float = ((phase - i + 3f) % 3f).let { v -> if (v < 1f) v else 0f }
                val a: Float = 0.35f + 0.65f * kotlin.math.sin(d * 3.1415927f)
                Box(Modifier.size(8.dp).clip(CircleShape).background(PM.secondary.copy(alpha = a)))
            }
        }
    }
}

/** 1.8: iOS-style search field in place of the chat header, with ˄ ˅ and «إلغاء». */
@Composable
private fun ChatSearchBar(q: String, set: (String) -> Unit, count: String, up: () -> Unit, down: () -> Unit, close: () -> Unit) {
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to PM.chatTop, 0.6f to PM.chatTop.copy(alpha = 0.85f), 1f to PM.chatTop.copy(alpha = 0f)))) {
        Row(Modifier.statusBarsPadding().fillMaxWidth().height(64.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(44.dp).glass(RoundedCornerShape(50)).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.search, PM.secondary, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                BasicTextField(q, set, singleLine = true, textStyle = TextStyle(color = PM.text, fontSize = 17.sp, textDirection = TextDirection.Content),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(PM.accent), modifier = Modifier.weight(1f).focusRequester(focus),
                    decorationBox = { inner -> Box { if (q.isEmpty()) Text(L.s(R.string.s0459), color = PM.tertiary, fontSize = 17.sp); inner() } })
                if (count.isNotEmpty()) Text(count, color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 6.dp))
                Glyph(PMIcon.chevronUp, PM.accent, Modifier.size(28.dp).clip(CircleShape).clickable(onClick = up).padding(5.dp))
                Glyph(PMIcon.chevronDown, PM.accent, Modifier.size(28.dp).clip(CircleShape).clickable(onClick = down).padding(5.dp))
            }
            Text(L.s(R.string.s0152), color = PM.accent, fontSize = 17.sp, modifier = Modifier.padding(start = 12.dp).clickable(onClick = close))
        }
    }
}

/** 1.9.5: the time at the bottom of an edge-to-edge bubble (photo + caption, link preview). */
@Composable
private fun ColumnScope.BubbleTime(date: Long, ink: Color) {
    Text(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(date)), color = ink.copy(alpha = 0.65f), fontSize = 11.sp,
        modifier = Modifier.align(Alignment.End).padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 6.dp))
}

/** 1.9.5: a photo/video waiting in the composer. Videos live as a file in the camera cache (the editor and FileProvider need one). */
class StagedMedia(val id: String, val media: CapturedMedia, val thumb: androidx.compose.ui.graphics.ImageBitmap?) {
    val isVideo get() = media is CapturedMedia.Video
    companion object {
        fun load(ctx: android.content.Context, uri: android.net.Uri, video: Boolean): StagedMedia? = runCatching {
            val id = java.util.UUID.randomUUID().toString()
            if (video) {
                val f = File(File(ctx.cacheDir, "camera").apply { mkdirs() }, "staged-$id.mp4")
                ctx.contentResolver.openInputStream(uri)?.use { inp -> f.outputStream().use { inp.copyTo(it) } } ?: return null
                from(ctx, id, CapturedMedia.Video(f))
            } else {
                val d = MediaPrep.readAll(ctx, uri) ?: return null
                from(ctx, id, CapturedMedia.Photo(d))
            }
        }.getOrNull()

        fun from(ctx: android.content.Context, id: String, m: CapturedMedia): StagedMedia? = runCatching {
            val thumb = when (m) {
                is CapturedMedia.Photo -> MediaPrep.decode(m.data, 240)
                is CapturedMedia.Video -> android.media.MediaMetadataRetriever().run {
                    try { setDataSource(m.file.path); getFrameAtTime(0) } finally { release() }
                }
            }
            StagedMedia(id, m, thumb?.asImageBitmap())
        }.getOrNull()
    }
}

/** Thumbnails above the text field (horizontal scroll), each with ✕; tap = the editor. */
@Composable
private fun StagedStrip(items: List<StagedMedia>, onEdit: (StagedMedia) -> Unit, onRemove: (StagedMedia) -> Unit) {
  // 1.9.13 (iMessage): a hairline under the strip
  Column {
   run {
    androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(items, key = { it.id }) { s ->
            Box(Modifier.size(88.dp, 110.dp)) {
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(PM.surface2).clickable { onEdit(s) }, contentAlignment = Alignment.Center) {
                    s.thumb?.let { androidx.compose.foundation.Image(it, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                    if (s.isVideo) Box(Modifier.size(30.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                        Glyph(PMIcon.play, Color.White, Modifier.size(13.dp))
                    }
                }
                Box(Modifier.align(Alignment.TopEnd).padding(4.dp).size(24.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f))
                    .clickable { onRemove(s) }.semantics { contentDescription = L.s(R.string.x035) }, contentAlignment = Alignment.Center) {
                    Glyph(PMIcon.close, Color.White, Modifier.size(11.dp))
                }
            }
        }
    }
   }
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).height(0.5.dp).background(PM.secondary.copy(alpha = 0.35f)))
  }
}

/** 1.9.5: per-row jelly offset. graphicsLayer reads the spring and the row's place in the viewport at draw time,
 *  so only the layer is updated each frame (no recomposition, no relayout). */
private fun Modifier.jellyRow(state: androidx.compose.foundation.lazy.LazyListState, key: Any, lag: androidx.compose.animation.core.Animatable<Float, *>): Modifier =
    graphicsLayer {
        val l = lag.value
        if (l == 0f) { translationY = 0f; return@graphicsLayer }
        val info = state.layoutInfo
        val it = info.visibleItemsInfo.firstOrNull { it.key == key }
        val h = (info.viewportEndOffset - info.viewportStartOffset).toFloat().coerceAtLeast(1f)
        val k = if (it == null) 1f else (kotlin.math.abs(it.offset + it.size / 2f - h / 2f) / (h / 2f)).coerceAtMost(1f)
        translationY = l * (0.25f + 0.75f * k)
    }
