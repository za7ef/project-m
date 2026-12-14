// Copyright © 2026 za7ef
// 2.5 «التحديثات» (iOS StatusViews.swift): the Updates tab, the text/photo/video composer and the full-screen viewer.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.MediaPrep
import io.github.za7ef.projectm.data.StatusItem
import io.github.za7ef.projectm.data.StatusKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private fun bgColor(i: Int?): Color {
    val (r, g, b) = StatusItem.BACKGROUNDS[(i ?: 0).coerceIn(0, StatusItem.BACKGROUNDS.size - 1)]
    return Color(r.toFloat(), g.toFloat(), b.toFloat())
}

private fun ago(ms: Long): String {
    val m = ((System.currentTimeMillis() - ms) / 60_000L).coerceAtLeast(0)
    return when {
        m < 1 -> L.s(R.string.s0237)
        m < 60 -> L.s(R.string.s0792, m)
        else -> L.s(R.string.s0793, m / 60)
    }
}

/** Avatar with a ring split into one arc per status: accent for unseen, gray for seen. */
@Composable
private fun RingAvatar(core: Core, user: String, items: List<StatusItem>, size: Dp) {
    Box(Modifier.size(size + 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val n = items.size.coerceAtLeast(1)
            val gap = if (n > 1) 6f else 0f
            val sweep = 360f / n
            for (i in 0 until n) {
                val unseen = items.getOrNull(i)?.let { it.seen != true } ?: false
                drawArc(if (unseen) PM.accent else PM.tertiary, -90f + i * sweep + gap / 2, sweep - gap, false,
                    style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        Avatar(core, user, size)
    }
}

@Composable
fun UpdatesScreen(core: Core) {
    val ctx = LocalContext.current
    val statuses by core.statuses.collectAsStateWithLifecycle()
    val contacts by core.contacts.collectAsStateWithLifecycle()
    val me by core.me.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { core.purgeStatuses() }
    // refresh "x minutes ago" and expiry once a minute
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); tick++; core.purgeStatuses() } }
    val mine = remember(statuses, tick) { core.myStatuses }
    val owners = remember(statuses, contacts, tick) { core.statusOwners(false) }
    val muted = remember(statuses, contacts, tick) { core.statusOwners(true) }
    val recent = owners.filter { core.hasUnseenStatus(it) }
    val seen = owners.filter { !core.hasUnseenStatus(it) }
    var viewing by remember { mutableStateOf<String?>(null) }
    var writing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Pair<android.net.Uri, Boolean>?>(null) }   // uri, isVideo
    var privacy by remember { mutableStateOf(false) }
    var posting by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) pending = u to (ctx.contentResolver.getType(u)?.startsWith("video") == true)
    }
    fun done(e: String?) { posting = false; if (e != null) Toast.makeText(ctx, e, Toast.LENGTH_LONG).show() }

    // iOS 2.7: the camera button opens the camera directly (Android: the system camera until the in-app one lands)
    var shot by remember { mutableStateOf<java.io.File?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = shot
        if (ok && f != null) pending = contentUri(ctx, f) to false else f?.delete()
    }
    var camera by remember { mutableStateOf(false) }
    var showMuted by remember { mutableStateOf(false) }

    // iOS StatusTabView: insetGrouped List; sections = my row, «آخر التحديثات», muted (collapsed), footer label
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = tabListPadding()) {
            item { LargeTitle(L.s(R.string.s0282)) }
            item {
                ListCard(Modifier.padding(top = 4.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { if (mine.isNotEmpty()) viewing = me else writing = true }
                        .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            if (mine.isEmpty()) Box(Modifier.padding(4.dp)) { Avatar(core, me ?: "", 56.dp) }
                            else RingAvatar(core, me ?: "", mine.map { it.copy(seen = true) }, 56.dp)
                            // iOS: green «+» badge with a dark ring, on the outer bottom corner
                            Box(Modifier.align(Alignment.BottomEnd).size(24.dp).clip(CircleShape).background(Color.Black).padding(2.dp)
                                .clip(CircleShape).background(Color(0xFF30D158)), contentAlignment = Alignment.Center) {
                                Glyph(PMIcon.plus, Color.White, Modifier.size(12.dp))
                            }
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(L.s(R.string.s0483), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Text(if (posting) L.s(R.string.s0640) else if (mine.isEmpty()) L.s(R.string.s0223) else "${mine.size} · ${ago(mine.last().created)}",
                                color = PM.secondary, fontSize = 15.sp)
                        }
                    }
                }
            }
            val recentAll = recent + seen
            if (recentAll.isNotEmpty()) {
                item { SectionTitle(L.s(R.string.s0066)) }
                item {
                    ListCard {
                        recentAll.forEachIndexed { i, u ->
                            if (i > 0) RowHairline()
                            OwnerRow(core, u) { viewing = u }
                        }
                    }
                }
            }
            if (muted.isNotEmpty()) item {
                ListCard(Modifier.padding(top = 20.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { showMuted = !showMuted }.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(L.s(R.string.s0986, muted.size), fontSize = 17.sp, modifier = Modifier.weight(1f))
                        Glyph(if (showMuted) PMIcon.chevronDown else PMIcon.chevronSmall, PM.accent, Modifier.size(16.dp))
                    }
                    if (showMuted) muted.forEach { u -> RowHairline(16.dp); OwnerRow(core, u, dim = true) { viewing = u } }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(start = 36.dp, end = 36.dp, top = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(PMIcon.lock, PM.secondary, Modifier.size(15.dp))
                    Text(L.s(R.string.s0283), color = PM.secondary, fontSize = 13.sp,
                        modifier = Modifier.padding(start = 10.dp))
                }
            }
        }
        // iOS toolbar: eye.slash alone on the leading (right) side; pencil + camera.fill in one capsule on the trailing (left) side
        SoftTopBar("", leading = { GlassCircleButton(PMIcon.eyeSlash, L.s(R.string.s0687), tint = PM.accent) { privacy = true } }) {
            GlassCapsule(
                Triple<PMIcon, String, () -> Unit>(PMIcon.pencil, L.s(R.string.s0482)) { writing = true },
                Triple<PMIcon, String, () -> Unit>(PMIcon.cameraFill, L.s(R.string.s0357)) { camera = true })
        }
    }

    viewing?.let { start ->
        // the viewer walks through the owners in list order (mine stays alone)
        val order = if (start == me) listOf(start) else (recent + seen + muted)
        StatusViewer(core, order, order.indexOf(start).coerceAtLeast(0), onClose = { viewing = null })
    }
    if (writing) TextStatusComposer(onDismiss = { writing = false }) { t, bg -> writing = false; posting = true; core.postTextStatus(t, bg) { done(it) } }
    pending?.let { (uri, video) ->
        MediaStatusComposer(uri, video, onDismiss = { pending = null }) { caption ->
            pending = null; posting = true
            if (video) core.postVideoStatus(uri, caption) { done(it) } else core.postImageStatus(uri, caption) { done(it) }
        }
    }
    if (privacy) StatusPrivacyPage(core) { privacy = false }
    if (camera) CameraCapture(L.s(R.string.s0119), onDismiss = { camera = false }) { m, cap ->
        posting = true
        when (m) {
            is CapturedMedia.Photo -> {
                val f = java.io.File(java.io.File(ctx.cacheDir, "camera").apply { mkdirs() }, java.util.UUID.randomUUID().toString() + ".jpg").apply { writeBytes(m.data) }
                core.postImageStatus(contentUri(ctx, f), cap) { done(it) }
            }
            is CapturedMedia.Video -> core.postVideoStatus(contentUri(ctx, m.file), cap) { done(it) }
        }
    }
}

/** iOS StatusPrivacyView: every contact with an eye; tap to hide/show. */
@Composable
private fun StatusPrivacyPage(core: Core, close: () -> Unit) {
    val contacts by core.contacts.collectAsStateWithLifecycle()
    var except by remember { mutableStateOf(core.statusExcept()) }
    androidx.activity.compose.BackHandler { close() }
    Box(Modifier.fillMaxSize().background(PM.bg)) {
        ListPage(L.s(R.string.s0687), close) {
            item {
                IOSHeader(L.s(R.string.s1003))
                IOSCard(top = 0) {
                    contacts.contacts.forEach { c ->
                        val hidden = c in except
                        Row(Modifier.fillMaxWidth().clickable {
                            except = if (hidden) except - c else except + c
                            core.setStatusExcept(except)
                        }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(core, c, 36.dp)
                            Text(core.displayName(c), fontSize = 17.sp, modifier = Modifier.weight(1f).padding(start = 12.dp))
                            Glyph(if (hidden) PMIcon.eyeSlash else PMIcon.eye, if (hidden) PM.danger else PM.secondary, Modifier.size(22.dp))
                        }
                    }
                }
                IOSFooter(L.s(R.string.s0647))
            }
        }
    }
}

@Composable
private fun QuickButton(label: String, icon: PMIcon, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(18.dp)).background(PM.surface).clickable(onClick = onClick).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Glyph(icon, PM.accent, Modifier.size(22.dp))
        Text(label, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp), maxLines = 1)
    }
}

@Composable
private fun OwnerRow(core: Core, user: String, dim: Boolean = false, onClick: () -> Unit) {
    val items = core.statusesOf(user)
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { menu = true }).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // iOS contextMenu: mute / unmute this person's statuses (anchored to this row)
        GlassMenu(menu, { menu = false }, alignLeft = false, preferAbove = false, items = listOf(
            if (user in core.statusMuted()) GlassMenuItem(L.s(R.string.s0159), PMIcon.calls) { core.toggleStatusMute(user) }
            else GlassMenuItem(L.s(R.string.s0812), PMIcon.close) { core.toggleStatusMute(user) }))
        RingAvatar(core, user, items, 50.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(core.displayName(user), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = if (dim) PM.secondary else PM.text, maxLines = 1)
            Text(items.lastOrNull()?.let { ago(it.created) } ?: "", color = PM.secondary, fontSize = 15.sp)
        }
    }
}

@Composable
private fun TextStatusComposer(onDismiss: () -> Unit, post: (String, Int) -> Unit) {
    var text by remember { mutableStateOf("") }
    var bg by remember { mutableIntStateOf(0) }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PMTheme {
            Box(Modifier.fillMaxSize().background(bgColor(bg)).systemBarsPadding().imePadding()) {
                TextField(text, { if (it.length <= StatusItem.MAX_TEXT) text = it },
                    placeholder = { Text(L.s(R.string.s0236), fontSize = 28.sp, color = Color.White.copy(alpha = 0.6f), textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
                    textStyle = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = Color.White, textAlign = TextAlign.Center, textDirection = TextDirection.Content),
                    colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = Color.White),
                    modifier = Modifier.align(Alignment.Center).fillMaxWidth().padding(24.dp))
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassCircleButton(PMIcon.close, L.s(R.string.s0150), tint = Color.White, onClick = onDismiss)
                    Spacer(Modifier.weight(1f))
                    // tap to cycle the six backgrounds shared with the iPhone
                    Box(Modifier.size(36.dp).clip(CircleShape).background(bgColor((bg + 1) % StatusItem.BACKGROUNDS.size))
                        .clickable { bg = (bg + 1) % StatusItem.BACKGROUNDS.size })
                }
                Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
                    GlassCircleButton(PMIcon.send, L.s(R.string.s1013), tint = if (text.isBlank()) Color.White.copy(alpha = 0.4f) else Color.White, size = 54.dp) {
                        if (text.isNotBlank()) post(text, bg)
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaStatusComposer(uri: android.net.Uri, video: Boolean, onDismiss: () -> Unit, post: (String) -> Unit) {
    val ctx = LocalContext.current
    var caption by remember { mutableStateOf("") }
    val img: ImageBitmap? by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (video) android.media.MediaMetadataRetriever().let { r ->
                    try { r.setDataSource(ctx, uri); r.getFrameAtTime(0)?.asImageBitmap() } finally { r.release() }
                } else MediaPrep.readAll(ctx, uri)?.let { MediaPrep.decode(it, 2048)?.asImageBitmap() }
            }.getOrNull()
        }
    }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PMTheme {
            Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().imePadding()) {
                img?.let { Image(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                if (video) Box(Modifier.align(Alignment.Center).size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)), contentAlignment = Alignment.Center) {
                    Glyph(PMIcon.play, Color.White, Modifier.size(28.dp))
                }
                GlassCircleButton(PMIcon.close, L.s(R.string.s0150), tint = Color.White, onClick = onDismiss)
                Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(caption, { if (it.length <= StatusItem.MAX_TEXT) caption = it }, placeholder = { Text(L.s(R.string.s0089)) },
                        maxLines = 3, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    GlassCircleButton(PMIcon.send, L.s(R.string.s1013), tint = PM.accent, size = 50.dp) { post(caption) }
                }
            }
        }
    }
}

/** Full-screen viewer: progress bars, tap right/left for next/previous (RTL: right = previous), hold to pause. */
@Composable
private fun StatusViewer(core: Core, owners: List<String>, startOwner: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val all by core.statuses.collectAsStateWithLifecycle()
    val me by core.me.collectAsStateWithLifecycle()
    var ownerIdx by remember { mutableIntStateOf(startOwner) }
    val owner = owners.getOrNull(ownerIdx)
    val items = remember(all, owner) { owner?.let { core.statusesOf(it) } ?: emptyList() }
    // start at the first unseen one
    var idx by remember(owner) { mutableIntStateOf(items.indexOfFirst { it.seen != true }.let { if (it < 0) 0 else it }) }
    var progress by remember { mutableFloatStateOf(0f) }
    var paused by remember { mutableStateOf(false) }
    var reply by remember { mutableStateOf("") }
    var showViewers by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val item = items.getOrNull(idx)
    val mine = owner == me

    fun next() {
        if (idx < items.size - 1) idx++ else if (ownerIdx < owners.size - 1) ownerIdx++ else onClose()
    }
    fun prev() {
        if (idx > 0) idx-- else if (ownerIdx > 0) ownerIdx--
    }
    if (owner == null || (items.isEmpty())) { LaunchedEffect(Unit) { onClose() }; return }
    if (item == null) { LaunchedEffect(items.size) { idx = (items.size - 1).coerceAtLeast(0) }; return }

    LaunchedEffect(item.id) {
        progress = 0f
        if (!item.ready) core.openStatus(item.id)
        core.markStatusSeen(item.id)
    }
    val holding = paused || reply.isNotEmpty() || showViewers || confirmDelete
    LaunchedEffect(item.id, item.ready, holding) {
        if (!item.ready || holding) return@LaunchedEffect
        val total = if (item.kind == StatusKind.video) ((item.duration ?: 15.0) * 1000).toLong().coerceIn(3000, 31_000) else 5_000L + (item.text?.length ?: 0) * 25L
        val stepMs = 50L
        while (progress < 1f) { delay(stepMs); progress += stepMs.toFloat() / total }
        next()
    }

    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PMTheme {
            Box(Modifier.fillMaxSize().background(if (item.kind == StatusKind.text) bgColor(item.bg) else Color.Black)) {
                // content
                Box(Modifier.fillMaxSize().pointerInput(item.id) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        paused = true
                        val t0 = System.currentTimeMillis()
                        val up = waitForUpOrCancellation()
                        paused = false
                        if (up != null && System.currentTimeMillis() - t0 < 250) {
                            // RTL reading order: tapping the left side goes forward
                            if (down.position.x < size.width / 2f) next() else prev()
                        }
                    }
                }, contentAlignment = Alignment.Center) {
                    StatusContent(core, item)
                }
                // top: progress bars + owner
                // iOS header: 2.5 pt bars, avatar 36 + name/time, trash (mine) and a plain ✕, on a black→clear gradient
                Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.5f), Color.Transparent)))
                    .statusBarsPadding().padding(horizontal = 12.dp).padding(top = 8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        items.forEachIndexed { i, _ ->
                            val f = when { i < idx -> 1f; i == idx -> progress.coerceIn(0f, 1f); else -> 0f }
                            Box(Modifier.weight(1f).height(2.5.dp).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.3f))) {
                                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Color.White))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(core, owner, 36.dp)
                        Column(Modifier.weight(1f).padding(start = 8.dp)) {
                            Text(if (mine) L.s(R.string.s0483) else core.displayName(owner), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text(ago(item.created), color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
                        }
                        if (mine) Box(Modifier.size(40.dp).clickable { confirmDelete = true }, contentAlignment = Alignment.Center) {
                            Glyph(PMIcon.trash, Color.White, Modifier.size(20.dp))
                        }
                        Box(Modifier.size(40.dp).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                            Glyph(PMIcon.close, Color.White, Modifier.size(18.dp))
                        }
                    }
                }
                // bottom: caption, reply (theirs) or viewers + delete (mine)
                // iOS footer: centered caption, then a glass «eye N» capsule (mine) or a glass reply capsule + prominent send (theirs)
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.5f))))
                    .navigationBarsPadding().imePadding().padding(start = 12.dp, end = 12.dp, bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (item.kind != StatusKind.text && !item.text.isNullOrEmpty()) Text(item.text, color = Color.White, fontSize = 16.sp,
                        textAlign = TextAlign.Center, style = TextStyle(textDirection = TextDirection.Content),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                    Spacer(Modifier.height(10.dp))
                    if (mine) Row(Modifier.glass(RoundedCornerShape(50)).clickable { showViewers = true }.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Glyph(PMIcon.eye, Color.White, Modifier.size(18.dp))
                        Text(" ${item.viewers?.size ?: 0}", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    } else Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).heightIn(min = 44.dp).glass(RoundedCornerShape(22.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
                            contentAlignment = Alignment.CenterStart) {
                            if (reply.isEmpty()) Text(L.s(R.string.s0706), color = Color.White.copy(alpha = 0.7f), fontSize = 17.sp)
                            androidx.compose.foundation.text.BasicTextField(reply, { reply = it }, maxLines = 4,
                                textStyle = TextStyle(color = Color.White, fontSize = 17.sp, textDirection = TextDirection.Content),
                                cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.White), modifier = Modifier.fillMaxWidth())
                        }
                        if (reply.isNotBlank()) {
                            Spacer(Modifier.width(8.dp))
                            Box(Modifier.size(44.dp).clip(CircleShape).background(PM.accent).clickable {
                                core.replyToStatus(item, reply); reply = ""
                                Toast.makeText(ctx, L.s(R.string.s0586), Toast.LENGTH_SHORT).show()
                            }, contentAlignment = Alignment.Center) { Glyph(PMIcon.send, Color.White, Modifier.size(20.dp)) }
                        }
                    }
                }
            }
            if (showViewers) ModalBottomSheet({ showViewers = false }, containerColor = GlassSheet.color, shape = GlassSheet.shape) {
                val v = item.viewers.orEmpty().entries.sortedByDescending { it.value }
                Text(L.s(R.string.s0737, v.size), fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                if (v.isEmpty()) Text(L.s(R.string.s0827), color = PM.secondary, modifier = Modifier.padding(20.dp))
                v.forEach { (u, t) ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(core, u, 36.dp)
                        Text(core.displayName(u), fontSize = 16.sp, modifier = Modifier.weight(1f).padding(start = 12.dp))
                        Text(ago(t), color = PM.secondary, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(32.dp))
            }
            if (confirmDelete) GlassAlertDialog(onDismissRequest = { confirmDelete = false },
                title = { Text(L.s(R.string.s0668)) },
                text = { Text(L.s(R.string.s1083)) },
                confirmButton = { TextButton({ core.deleteStatus(item.id); confirmDelete = false }) { Text(L.s(R.string.s0653), color = PM.danger) } },
                dismissButton = { TextButton({ confirmDelete = false }) { Text(L.s(R.string.s0152)) } })
        }
    }
}

@Composable
private fun StatusContent(core: Core, item: StatusItem) {
    when {
        !item.ready -> {
            if (item.failed == true) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(L.s(R.string.s0540), color = Color.White)
                TextButton({ core.openStatus(item.id) }) { Text(L.s(R.string.s0145), color = Color.White) }
            } else CircularProgressIndicator(color = Color.White)
        }
        item.kind == StatusKind.text -> Text(item.text ?: "", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center, lineHeight = 36.sp, style = TextStyle(textDirection = TextDirection.Content), modifier = Modifier.padding(28.dp))
        item.kind == StatusKind.image -> {
            val f = core.statusFile(item)
            val img: ImageBitmap? by produceState<ImageBitmap?>(null, f) {
                value = f?.let { withContext(Dispatchers.IO) { runCatching { MediaPrep.decode(it.readBytes(), 2048)?.asImageBitmap() }.getOrNull() } }
            }
            img?.let { Image(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
        }
        else -> core.statusFile(item)?.let { f ->
            AndroidView({ c -> VideoView(c).apply { setVideoPath(f.absolutePath); setOnPreparedListener { it.isLooping = false; start() } } },
                Modifier.fillMaxWidth(), onRelease = { it.stopPlayback() })
        } ?: Text(L.s(R.string.s0556), color = Color.White)
    }
}
