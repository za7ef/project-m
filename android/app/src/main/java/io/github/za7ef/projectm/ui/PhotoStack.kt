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
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
    val flyX = remember { Animatable(0f) }           // 1.11: the card being tucked behind / pulled out from behind
    var flyId by remember { mutableStateOf<Int?>(null) }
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
                    // 1.11: iMessage-style physical deck (same as iOS 2.12). The top card follows the finger with rotation;
                    // on release (distance or fling velocity) it is thrown out, swaps z-order at the midpoint and springs
                    // back tucked behind the deck with its tilt, while the other cards step forward. The other way reverses it.
                    else -> Box(Modifier.size(240.dp, 280.dp)
                        .pointerInput(n) {
                            val vt = androidx.compose.ui.input.pointer.util.VelocityTracker()
                            detectHorizontalDragGestures(
                                onDragStart = { vt.resetTracking() },
                                onDragEnd = end@{
                                    val v = drag.value
                                    val vel = vt.calculateVelocity().x
                                    if (flyId != null) return@end
                                    val throwIt = kotlin.math.abs(v) > 70f * density || (kotlin.math.abs(vel) > 900f * density && kotlin.math.abs(v) > 12f * density)
                                    if (!throwIt) { scope.launch { drag.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = 500f)) }; return@end }
                                    val side = if ((if (kotlin.math.abs(v) > 1f) v else vel) < 0) -1f else 1f
                                    val forward = side < 0
                                    val i = if (forward) top else (top - 1 + n) % n
                                    scope.launch {
                                        flyX.snapTo(if (forward) v else 0f); flyId = i; drag.snapTo(0f)
                                        flyX.animateTo(side * 185f * density, spring(dampingRatio = 0.85f, stiffness = 700f))
                                        top = if (forward) (top + 1) % n else i      // midpoint: z-order swaps here
                                        flyX.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 260f))
                                        flyId = null
                                    }
                                },
                                onDragCancel = { scope.launch { drag.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = 500f)) } },
                            ) { ch, dx -> vt.addPosition(ch.uptimeMillis, ch.position); if (flyId == null) scope.launch { drag.snapTo(drag.value + dx) } }
                        }
                        .clickable { gallery = top }, contentAlignment = Alignment.Center) {
                        val dir = if (outgoing) -1f else 1f
                        for (i in 0 until n) {
                            val s = (i - top + n) % n
                            if (s >= 4 && i != flyId) continue
                            key(list[i].id) {
                                // the slot is animated per card, so cards step forward/back smoothly when the top changes
                                val d by androidx.compose.animation.core.animateFloatAsState(minOf(s, 3).toFloat(),
                                    spring(dampingRatio = 0.8f, stiffness = 260f), label = "slot")
                                val sign = if (s % 2 == 0) -1f else 1f
                                StackCard(core, list[i], 200.dp, 250.dp, Modifier.zIndex((n - s).toFloat())
                                    .graphicsLayer {
                                        val extra = (if (i == top) drag.value else 0f) + (if (i == flyId) flyX.value else 0f)
                                        translationX = d * 6f * dir * density + extra
                                        translationY = -4f * d * density - kotlin.math.abs(extra) * 0.06f
                                        rotationZ = d * 4f * sign + extra / (14f * density)
                                        val sc = 1f - d * 0.035f; scaleX = sc; scaleY = sc
                                    })
                            }
                        }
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
                if (caption.isNotEmpty()) CompositionLocalProvider(LocalLayoutDirection provides io.github.za7ef.projectm.core.L.dir) {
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
            // 1.11: swipe down closes, also while a page is still loading
            val pull = remember { Animatable(0f) }
            val chatsNow by core.chats.collectAsStateWithLifecycle()
            Box(Modifier.fillMaxSize().background(Color.Black)
                .graphicsLayer { translationY = pull.value }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = { if (pull.value > 120f * density) { gallery = null } else { scope.launch { pull.animateTo(0f, spring(dampingRatio = 0.8f)) } } },
                        onDragCancel = { scope.launch { pull.animateTo(0f, spring(dampingRatio = 0.8f)) } },
                    ) { _, dy -> scope.launch { pull.snapTo(maxOf(0f, pull.value + dy)) } }
                }) {
                HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
                    // 1.11: the live message, so a finished download shows up instead of spinning forever
                    val m = chatsNow[peer]?.messages?.firstOrNull { it.id == list[i].id } ?: list[i]
                    val img = rememberPhoto(core, m)
                    val local = core.localFile(m)
                    var attempt by remember(m.id) { mutableStateOf(0) }
                    var timedOut by remember(m.id) { mutableStateOf(false) }
                    val failed = timedOut || m.attachment?.failed == true
                    if (local == null) LaunchedEffect(m.id, attempt) {
                        timedOut = false
                        repeat(15) {
                            core.download(m.id, peer)          // restarts it if paging or the stack cancelled it (no-op while running)
                            kotlinx.coroutines.delay(3000)
                            if (core.localFile(m) != null) return@LaunchedEffect
                        }
                        timedOut = true
                    }
                    if (local != null) {
                        // 1.11: one layer like iOS: the zoomable photo / video with Close, Save and Share right here
                        MediaPage(local, m.attachment?.kind == AttachmentKind.video,
                            m.attachment?.mime ?: if (m.attachment?.kind == AttachmentKind.video) "video/mp4" else "image/jpeg",
                            allowExport = core.canExport(peer), paged = n > 1) { gallery = null }
                    } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        if (failed) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(io.github.za7ef.projectm.core.L.s(io.github.za7ef.projectm.R.string.x091), color = Color.White, fontSize = 15.sp)
                            Text(io.github.za7ef.projectm.core.L.s(io.github.za7ef.projectm.R.string.s0145), color = Color.White, fontSize = 15.sp,
                                modifier = Modifier.padding(top = 12.dp).clip(RoundedCornerShape(50)).background(PM.accent)
                                    .clickable { attempt++ }.padding(horizontal = 18.dp, vertical = 8.dp))
                        }
                        else CircularProgressIndicator(color = Color.White)   // drawn only; touches pass through
                        // the same Close button as the viewer, so loading pages can be left too
                        Box(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(16.dp)) {
                            GlassCircleButton(PMIcon.close, io.github.za7ef.projectm.core.L.s(io.github.za7ef.projectm.R.string.s0150)) { gallery = null }
                        }
                    }
                }
                Text("${pager.currentPage + 1} / $n", color = Color.White, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 26.dp))
            }
        }
    }

}
