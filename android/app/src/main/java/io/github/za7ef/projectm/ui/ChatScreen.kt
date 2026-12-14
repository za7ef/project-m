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
import io.github.za7ef.projectm.data.ChatMessage
import io.github.za7ef.projectm.data.ChatStatus
import io.github.za7ef.projectm.data.Attachment
import io.github.za7ef.projectm.data.AttachmentKind
import io.github.za7ef.projectm.data.attachment
import io.github.za7ef.projectm.core.MediaPrep
import io.github.za7ef.projectm.core.VoiceRecorder
import io.github.za7ef.projectm.core.Sounds
import io.github.za7ef.projectm.data.ChatID
import io.github.za7ef.projectm.data.readBy
import io.github.za7ef.projectm.data.sentTo
import androidx.compose.ui.graphics.graphicsLayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
    var draft by rememberSaveable { mutableStateOf("") }
    // 1.9.2: link preview for the first https URL in the draft (sender-side fetch, 600 ms after typing stops)
    var linkPreview by remember { mutableStateOf<io.github.za7ef.projectm.core.LinkPreview?>(null) }
    var linkDismissed by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<ChatMessage?>(null) }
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
            for ((data, meta) in items) { core.sendAttachment(data, meta, caption, peer); caption = "" }   // caption on the first item only
        }
    }
    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        if (uris.isNotEmpty()) {
            val original = sendOriginal
            prepareAndSend {
                uris.mapNotNull { u ->
                    val type = ctx.contentResolver.getType(u) ?: ""
                    if (type.startsWith("video/")) MediaPrep.video(ctx, u)
                    else MediaPrep.readAll(ctx, u)?.let { MediaPrep.image(it, original) }
                }
            }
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
        if (last.id !in seen && last.system != true) { if (last.outgoing) Sounds.sent(ctx) else { Sounds.received(ctx); seen.add(last.id) } }
        if (listState.firstVisibleItemIndex <= 1 || last.outgoing) listState.scrollToItem(0)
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
                    val rows = remember(messages) { buildRows(messages, ChatID.listId(peer) != null) }
                    LaunchedEffect(hitId) {
                        val i = rows.indexOfFirst { it is Row_.Msg && it.m.id == hitId }
                        if (i >= 0) listState.animateScrollToItem(i + 1)   // +1: the typing row sits first
                    }
                    LazyColumn(
                        state = listState, reverseLayout = true,
                        verticalArrangement = Arrangement.Top,
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topInset + 72.dp, bottom = 6.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        item(key = "typing") {
                            val typing by core.typing.collectAsStateWithLifecycle()
                            androidx.compose.animation.AnimatedVisibility(core.typingText(peer, typing).isNotEmpty(),
                                enter = androidx.compose.animation.scaleIn(initialScale = 0.6f) + androidx.compose.animation.fadeIn(),
                                exit = androidx.compose.animation.scaleOut(targetScale = 0.6f) + androidx.compose.animation.fadeOut()) { TypingBubble() }
                        }
                        items(rows, key = { it.key }) { r ->
                            when (r) {
                                is Row_.Day -> DayCapsule(r.label)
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
                                    onEdit = { editing = r.m; draft = r.m.text }, onCopy = {
                                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                                    cm.setPrimaryClip(android.content.ClipData.newPlainText("text", r.m.text))
                                }, highlight = r.m.id == hitId) }
                            }
                        }
                    }
                }
            }
            if (conv?.keyChanged == true) KeyChangedBanner { core.acceptNewKey(peer) }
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
                onSend = {
                    val e = editing
                    if (e != null) { if (core.canEdit(e)) core.edit(e.id, peer, draft) else Toast.makeText(ctx, L.s(R.string.s0448), Toast.LENGTH_SHORT).show(); editing = null }
                    else core.send(draft, peer, linkPreview?.takeIf { it.url == previewUrl })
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

    if (showContact) ContactInfoScreen(core, peer, onDismiss = { showContact = false }, onCall = { startCall(peer, it) },
        onSearch = { searching = true },
        onEncryption = { showContact = false; showSafety = true }, onReset = { showContact = false; confirmResetGlobal.value = true },
        onCleared = { showContact = false })
    if (showInfo) ChatInfoScreen(core, peer, onDismiss = { showInfo = false }, onDeleted = { showInfo = false; back() })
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
            if (ChatID.isDirect(peer) && core.isContact(peer)) {
                GlassCapsule(Triple<PMIcon, String, () -> Unit>(PMIcon.video, L.s(R.string.s0979)) { onCall(true) }, Triple<PMIcon, String, () -> Unit>(PMIcon.phone, L.s(R.string.s0178)) { onCall(false) })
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

private fun buildRows(messages: List<ChatMessage>, isList: Boolean = false): List<Row_> {
    val out = ArrayList<Row_>(messages.size + 8)
    val lastOut = messages.indexOfLast { it.outgoing && it.system != true }
    // walk newest → oldest (the list is reversed)
    for (i in messages.indices.reversed()) {
        val m = messages[i]
        val next = messages.getOrNull(i + 1)
        val prev = messages.getOrNull(i - 1)
        if (i == lastOut) receipt(m, isList)?.let { out.add(it) }   // iOS: status line under the last outgoing message
        val sameAsNext = next != null && next.outgoing == m.outgoing && next.sender == m.sender && next.system != true && next.date - m.date < 60_000 && dayKey(next.date) == dayKey(m.date)
        val newDay = prev == null || dayKey(prev.date) != dayKey(m.date) || m.date - prev.date > 3_600_000
        val sameAsPrev = !newDay && prev != null && prev.outgoing == m.outgoing && prev.sender == m.sender && prev.system != true && m.date - prev.date < 60_000
        out.add(Row_.Msg(m, tail = !sameAsNext, gapAbove = !sameAsPrev))
        if (newDay) out.add(Row_.Day(dayLabel(m.date), m.id))
    }
    return out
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
        val r = minOf(18f * d, size.height / 2, bodyW / 2)
        val minY = 0f; val maxY = size.height
        // draw for a right tail in "body" coordinates, mirror for the left
        fun x(v: Float) = if (tailOnRight) v else size.width - v
        val minX = 0f; val maxX = bodyW
        val p = Path()
        p.moveTo(x(minX + r), minY)
        p.lineTo(x(maxX - r), minY)
        p.quadraticBezierTo(x(maxX), minY, x(maxX), minY + r)
        if (tail) {
            p.lineTo(x(maxX), maxY - 12 * d)
            p.cubicTo(x(maxX), maxY - 4 * d, x(maxX + w * 0.5f), maxY - 0.5f * d, x(maxX + w), maxY)
            p.cubicTo(x(maxX + w * 0.2f - 4 * d), maxY + 0.5f * d, x(maxX - 5 * d), maxY - 1 * d, x(maxX - 10 * d), maxY - 3 * d)
            p.quadraticBezierTo(x(maxX - 14 * d), maxY, x(maxX - r - 4 * d), maxY)
        } else {
            p.lineTo(x(maxX), maxY - r)
            p.quadraticBezierTo(x(maxX), maxY, x(maxX - r), maxY)
        }
        p.lineTo(x(minX + r), maxY)
        p.quadraticBezierTo(x(minX), maxY, x(minX), maxY - r)
        p.lineTo(x(minX), minY + r)
        p.quadraticBezierTo(x(minX), minY, x(minX + r), minY)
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
                   onEdit: () -> Unit, onCopy: () -> Unit, highlight: Boolean = false) {
    // 1.8: «سمة الدردشة» colours (per chat, like iOS); text turns black on light bubbles
    val fill = (if (m.outgoing) core.chatColor(peer, "sentColor") else core.chatColor(peer, "receivedColor")) ?: (if (m.outgoing) PM.outBubble else PM.inBubble)
    val ink = Appearance.textOn(fill)   // 1.8.2: iOS auto-contrast (WCAG luminance)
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
            maxLines = 1, modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 2.dp))
        Box {
            val att = m.deleted != true && m.attachment != null
            val sticker = att && m.attachment?.kind == AttachmentKind.sticker
            val media = att && m.attachment?.kind.let { it == AttachmentKind.image || it == AttachmentKind.video || it == AttachmentKind.location || it == AttachmentKind.gif }
            val inset = if (media) 3.dp else if (att) 4.dp else 14.dp
            val shape = BubbleShape(tail, tailOnRight = !m.outgoing)   // iOS: tailOnRight = (RTL) != outgoing
            val tailPad = 6.dp
            Column(
                Modifier.widthIn(max = 290.dp)
                    .then(if (sticker) Modifier else Modifier.clip(shape).background(fill))
                    .then(if (highlight) Modifier.border(2.dp, Color(0xFFFFD60A), shape) else Modifier)
                    .combinedClickable(onClick = {}, onLongClick = { if (m.deleted != true) menu = true })
                    // the tail lives in the extra 6 dp on the outer side (RTL: end = left for mine, start = right for theirs)
                    .padding(start = inset + (if (m.outgoing) 0.dp else tailPad),
                        end = inset + (if (m.outgoing) tailPad else 0.dp), top = if (media) 3.dp else if (att) 4.dp else 8.dp, bottom = if (media) 3.dp else if (att) 4.dp else 8.dp)
            ) {
                if (m.hasGame && m.deleted != true) {
                    GameCard(core, peer, m, ink)
                } else if (att) {
                    AttachmentContent(core, peer, m, onOpen)
                    if (m.text.isNotEmpty()) Text(m.text, fontSize = ts.sp, lineHeight = (ts * 1.3f).sp, color = ink,
                        style = TextStyle(textDirection = TextDirection.Content), modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 4.dp))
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
                    val body = when {
                        m.deleted == true -> AnnotatedString(L.s(R.string.s1109))
                        m.hasGame -> AnnotatedString(L.s(R.string.s1104))
                        else -> linkified(m.text, ink)
                    }
                    // 1.9.2: the sender's link preview (never in a restricted chat)
                    if (m.deleted != true && !core.isRestricted(peer)) remember(m.extra["link"]) { io.github.za7ef.projectm.core.LinkPreview.fromJson(m.extra["link"]) }
                        ?.let { LinkPreviewCard(it, ink) }
                    Text(body, fontSize = ts.sp, lineHeight = (ts * 1.3f).sp, color = if (m.deleted == true) PM.secondary else ink,
                        style = TextStyle(textDirection = TextDirection.Content))
                    if (m.edited == true || core.isStarred(m)) Text((if (core.isStarred(m)) "★ " else "") + (if (m.edited == true) L.s(R.string.s1006) else ""),
                        fontSize = 11.sp, color = ink.copy(alpha = 0.6f))
                }
            }
            val file = core.localFile(m)
            GlassMenu(menu, { menu = false }, alignLeft = m.outgoing, preferAbove = false, items = buildList {
                add(GlassMenuItem(if (core.isStarred(m)) L.s(R.string.s0155) else L.s(R.string.s0610), PMIcon.star) { core.toggleStar(peer, m.id) })
                if (m.text.isNotEmpty()) add(GlassMenuItem(L.s(R.string.s1009), PMIcon.doc) { onCopy() })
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
