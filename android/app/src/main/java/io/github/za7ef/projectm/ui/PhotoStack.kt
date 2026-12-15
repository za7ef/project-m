package io.github.za7ef.projectm.ui

// 1.9.5: iMessage-style photo stack for photos/videos sent together (same album id).
// 2 = two tilted cards side by side, 3 = a fan, 4+ = a stack you flick through (cards behind peek out).
// Tap opens a pager of all of them.

import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import io.github.za7ef.projectm.data.ChatStatus
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.data.AttachmentKind
import io.github.za7ef.projectm.data.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import io.github.za7ef.projectm.data.attachment

@Composable
private fun rememberPhoto(core: Core, m: ChatMessage): ImageBitmap? {
    val local = core.localFile(m)
    val a = m.attachment
    val img by produceState<ImageBitmap?>(null, local, a?.thumb) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (a?.kind == AttachmentKind.image && local != null) io.github.za7ef.projectm.core.MediaPrep.decode(local.readBytes(), 720)?.asImageBitmap()
                else a?.thumb?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
            }.getOrNull()
        }
    }
    return img
}

@Composable
private fun StackCard(core: Core, m: ChatMessage, w: Dp, h: Dp, modifier: Modifier = Modifier) {
    val img = rememberPhoto(core, m)
    val shape = RoundedCornerShape(16.dp)
    Box(modifier.size(w, h).shadow(6.dp, shape).clip(shape).background(PM.surface2).border(1.5.dp, Color.White.copy(alpha = 0.9f), shape),
        contentAlignment = Alignment.Center) {
        img?.let { Image(it, null, Modifier.fillMaxSize().tiltParallax(), contentScale = ContentScale.Crop) }
        core.liveFile(m)?.let { LiveOverlay(m.id, it) }
        if (m.attachment?.kind == AttachmentKind.video) Box(Modifier.size(38.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.4f)),
            contentAlignment = Alignment.Center) { Glyph(PMIcon.play, Color.White, Modifier.size(16.dp)) }
    }
}

@Composable
fun PhotoStack(core: Core, peer: String, items: List<ChatMessage>, modifier: Modifier = Modifier,
               avatar: Boolean? = null, onMember: (String) -> Unit = {}, onOpen: (File, AttachmentKind) -> Unit) {
    val list = remember(items, peer) { items }
    val n = list.size
    val outgoing = list.first().outgoing
    var gallery by remember { mutableStateOf<Int?>(null) }
    var top by remember(list.first().id) { mutableStateOf(0) }
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val caption = list.firstOrNull { it.text.isNotEmpty() }?.text ?: ""
    LaunchedEffect(list.map { it.id }) { list.forEach { if (core.localFile(it) == null && it.attachment?.failed != true) core.download(it.id, peer) } }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        // physical sides like the bubbles: sent on the left, received on the right
        Row(modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            if (!outgoing) Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = if (outgoing) Alignment.Start else Alignment.End) {
                Box(contentAlignment = Alignment.Center) {
                when (n) {
                    2 -> Box(Modifier.size(250.dp, 220.dp).clickable { gallery = 0 }, contentAlignment = Alignment.Center) {
                        StackCard(core, list[0], 150.dp, 195.dp, Modifier.offset(x = (-42).dp).graphicsLayer { rotationZ = -6f })
                        StackCard(core, list[1], 150.dp, 195.dp, Modifier.offset(x = 42.dp, y = 6.dp).graphicsLayer { rotationZ = 6f })
                    }
                    3 -> Box(Modifier.size(270.dp, 215.dp).clickable { gallery = 1 }, contentAlignment = Alignment.Center) {
                        StackCard(core, list[0], 132.dp, 175.dp, Modifier.offset(x = (-58).dp, y = 10.dp).graphicsLayer { rotationZ = -10f })
                        StackCard(core, list[2], 132.dp, 175.dp, Modifier.offset(x = 58.dp, y = 10.dp).graphicsLayer { rotationZ = 10f })
                        StackCard(core, list[1], 140.dp, 185.dp, Modifier.zIndex(1f))
                    }
                    else -> Box(Modifier.size(240.dp, 280.dp)
                        .pointerInput(n) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    val v = drag.value
                                    scope.launch {
                                        if (kotlin.math.abs(v) > 60f * density) top = if (v < 0) (top + 1) % n else (top - 1 + n) % n
                                        drag.animateTo(0f, spring())
                                    }
                                },
                                onDragCancel = { scope.launch { drag.animateTo(0f, spring()) } },
                            ) { _, dx -> scope.launch { drag.snapTo(drag.value + dx) } }
                        }
                        .clickable { gallery = top }, contentAlignment = Alignment.Center) {
                        val dir = if (outgoing) -1f else 1f
                        for (d in minOf(3, n - 1) downTo 1) {
                            StackCard(core, list[(top + d) % n], 200.dp, 250.dp, Modifier
                                .offset(x = (d * 6 * dir).dp, y = (-4 * d).dp)
                                .graphicsLayer { rotationZ = d * 4f * (if (d % 2 == 0) -1 else 1) })
                        }
                        StackCard(core, list[top], 200.dp, 250.dp, Modifier.zIndex(1f)
                            .graphicsLayer { translationX = drag.value; rotationZ = drag.value / (20f * density) })
                        Text("${top + 1}/$n", color = Color.White, fontSize = 12.sp, modifier = Modifier.align(Alignment.TopEnd).zIndex(2f)
                            .padding(14.dp).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                }
                // 1.9.13: one combined upload ring for the album (tap = stop all); ↻ when any item failed (tap = retry)
                if (outgoing) {
                    val tr by core.transfer.collectAsStateWithLifecycle()
                    val ps = list.map { tr[it.id] }
                    if (ps.any { it != null }) {
                        val p = ps.sumOf { it ?: 1.0 } / n
                        Box(Modifier.zIndex(3f)) { GlassRing(p, "✕") { list.forEach { core.cancelTransfer(it.id) } } }
                    } else if (list.any { it.status == ChatStatus.failed }) {
                        Box(Modifier.zIndex(3f)) { GlassRing(null, "↻") { list.filter { it.status == ChatStatus.failed }.forEach { core.retry(it.id, peer) } } }
                    }
                }
                }
                if (caption.isNotEmpty()) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Text(caption, color = PM.text, fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp).widthIn(max = 260.dp)
                        .clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.1f)).padding(horizontal = 14.dp, vertical = 9.dp))
                }
            }
            if (outgoing) Spacer(Modifier.weight(1f))
            // 1.9.15: groups: the sender's avatar on the outer (right) side, bottom-aligned; a blank of the same width otherwise
            if (avatar != null) Box(Modifier.align(Alignment.Bottom).padding(start = 2.dp, end = 6.dp, bottom = 2.dp).size(28.dp)) {
                if (avatar) Box(Modifier.clip(CircleShape).clickable { onMember(list.first().sender!!) }) { Avatar(core, list.first().sender!!, 28.dp) }
            }
        }
    }

    gallery?.let { start ->
        Dialog({ gallery = null }, DialogProperties(usePlatformDefaultWidth = false)) {
            val pager = rememberPagerState(initialPage = start) { n }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
                    val m = list[i]
                    val img = rememberPhoto(core, m)
                    val local = core.localFile(m)
                    Box(Modifier.fillMaxSize().clickable {
                        // full viewer (zoom, save, share, video playback) for this one
                        if (local != null) { gallery = null; onOpen(local, m.attachment?.kind ?: AttachmentKind.image) }
                    }, contentAlignment = Alignment.Center) {
                        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        if (local == null) CircularProgressIndicator(color = Color.White)
                        else if (m.attachment?.kind == AttachmentKind.video) Box(Modifier.size(64.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)),
                            contentAlignment = Alignment.Center) { Glyph(PMIcon.play, Color.White, Modifier.size(26.dp)) }
                    }
                }
                Text("${pager.currentPage + 1} / $n", color = Color.White, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 12.dp))
                Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp).size(36.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.15f)).clickable { gallery = null }, contentAlignment = Alignment.Center) {
                    Glyph(PMIcon.close, Color.White, Modifier.size(16.dp))
                }
            }
        }
    }
}
