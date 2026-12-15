// Copyright © 2026 za7ef
// 1.7.6: «وسائط وروابط ومستندات» (iOS MediaLinksDocsView) and wallpapers (iOS WallpaperView / WallpaperPicker),
// default from المظهر and per chat from «سمة الدردشة». Same JSON as iOS, so a backup carries a chat's wallpaper.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.data.AttachmentKind
import io.github.za7ef.projectm.data.ChatMessage
import io.github.za7ef.projectm.data.MediaFiles
import io.github.za7ef.projectm.data.attachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

// MARK: links

object LinkScan {
    private val re = Regex("""(?i)\b((?:https?://|www\.)[^\s<>"']+)""")
    fun links(text: String?): List<String> = if (text.isNullOrEmpty()) emptyList() else
        re.findAll(text).map { it.value.trimEnd('.', ',', '،', ')', '!', '?', '؟') }.map { if (it.startsWith("www.", true)) "https://$it" else it }.toList()
    fun host(u: String) = runCatching { Uri.parse(u).host?.removePrefix("www.") }.getOrNull() ?: u
}

fun mediaCount(msgs: List<ChatMessage>?) = msgs?.count { it.deleted != true && (it.hasAttachment || LinkScan.links(it.text).isNotEmpty()) } ?: 0

// MARK: وسائط وروابط ومستندات

@Composable
fun MediaLinksDocsPage(core: Core, peer: String, back: () -> Unit) {
    val ctx = LocalContext.current
    val chats by core.chats.collectAsStateWithLifecycle()
    val tabs = listOf(L.s(R.string.s1035), L.s(R.string.s0724), L.s(R.string.s0934), L.s(R.string.s0741))
    var tab by remember { mutableStateOf(0) }
    var viewer by remember { mutableStateOf<Triple<File, Boolean, String>?>(null) }
    val msgs = (chats[peer]?.messages ?: emptyList()).filter { it.deleted != true }.reversed()
    val fmt = remember { SimpleDateFormat(L.s(R.string.s0035), io.github.za7ef.projectm.core.L.fmtLocale()) }
    Box(Modifier.fillMaxSize().background(PM.bg)) {
        Column(Modifier.fillMaxSize().padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 60.dp)) {
            Row(Modifier.fillMaxWidth().padding(16.dp).height(32.dp).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = 0.10f)).padding(2.dp)) {
                tabs.forEachIndexed { i, t ->
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(7.dp)).background(if (tab == i) Color.White.copy(alpha = 0.22f) else Color.Transparent)
                        .clickable { tab = i }, contentAlignment = Alignment.Center) { Text(t, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
                }
            }
            when (tab) {
                0 -> {
                    val kinds = setOf(AttachmentKind.image, AttachmentKind.video, AttachmentKind.gif, AttachmentKind.sticker)
                    val items = msgs.filter { it.attachment?.kind in kinds }
                    if (items.isEmpty()) EmptyTab(L.s(R.string.s0842)) else
                        LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp), contentPadding = PaddingValues(bottom = listBottomPadding())) {
                            items(items, key = { it.id }) { m -> GridThumb(core, peer, m) { f, video, mime -> viewer = Triple(f, video, mime) } }
                        }
                }
                1 -> {
                    val items = msgs.flatMap { m -> LinkScan.links(m.text).map { m to it } }
                    if (items.isEmpty()) EmptyTab(L.s(R.string.s0836)) else
                        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = listBottomPadding())) {
                            item {
                                IOSCard(top = 0) {
                                    items.forEach { (m, u) ->
                                        Row(Modifier.fillMaxWidth().clickable { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) } }
                                            .padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Glyph(PMIcon.share, PM.accent, Modifier.size(22.dp))
                                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                                Text(LinkScan.host(u), fontSize = 16.sp, color = PM.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(u, fontSize = 12.sp, color = PM.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(textDirection = TextDirection.Ltr))
                                                Text((if (m.outgoing) L.s(R.string.s0099) else core.displayName(peer)) + " · " + fmt.format(Date(m.date)), fontSize = 11.sp, color = PM.tertiary)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                }
                else -> {
                    val kind = if (tab == 2) AttachmentKind.file else AttachmentKind.voice
                    val items = msgs.filter { it.attachment?.kind == kind }
                    if (items.isEmpty()) EmptyTab(if (tab == 2) L.s(R.string.s0840) else L.s(R.string.s0837)) else
                        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, listBottomPadding()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(items.size) { i ->
                                val m = items[i]
                                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PM.surface).padding(10.dp)) {
                                    Text((if (m.outgoing) L.s(R.string.s0099) else core.displayName(peer)) + " · " + fmt.format(Date(m.date)), color = PM.secondary, fontSize = 12.sp,
                                        modifier = Modifier.padding(bottom = 4.dp))
                                    AttachmentContent(core, peer, m) { f, k -> viewer = Triple(f, k == AttachmentKind.video, m.attachment?.mime ?: "") }
                                }
                            }
                        }
                }
            }
        }
        SoftTopBar(L.s(R.string.s1036), back = back)
    }
    viewer?.let { (f, video, mime) -> MediaViewer(f, video, mime, allowExport = core.canExport(peer)) { viewer = null } }
}

@Composable
private fun EmptyTab(t: String) {
    Column(Modifier.fillMaxSize().padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Glyph(PMIcon.photo, PM.secondary, Modifier.size(40.dp))
        Text(t, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
    }
}

@Composable
private fun GridThumb(core: Core, peer: String, m: ChatMessage, open: (File, Boolean, String) -> Unit) {
    val a = m.attachment ?: return
    val downloading by core.downloading.collectAsStateWithLifecycle()
    val local = remember(a.localFile, m.id in downloading) { core.localFile(m) }
    val img: ImageBitmap? by produceState<ImageBitmap?>(null, local, a.thumb) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (local != null && a.kind != AttachmentKind.video) {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(local.path, o)
                    var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 300) s *= 2
                    BitmapFactory.decodeFile(local.path, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
                } else a.thumb?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
            }.getOrNull()
        }
    }
    Box(Modifier.aspectRatio(1f).background(Color.White.copy(alpha = 0.06f)).clickable {
        if (local != null) open(local, a.kind == AttachmentKind.video, a.mime ?: "") else core.download(m.id, peer)
    }, contentAlignment = Alignment.Center) {
        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = if (a.kind == AttachmentKind.sticker) ContentScale.Fit else ContentScale.Crop) }
        if (a.kind == AttachmentKind.video) Glyph(PMIcon.play, Color.White, Modifier.size(26.dp))
        if (a.kind == AttachmentKind.gif) Text("GIF", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp))
        if (local == null && m.id !in downloading) Glyph(PMIcon.download, Color.White, Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp))
    }
}

// MARK: wallpapers

private fun rgba(c: Color) = buildJsonObject { put("r", c.red.toDouble()); put("g", c.green.toDouble()); put("b", c.blue.toDouble()); put("a", c.alpha.toDouble()) }
private fun color(e: JsonElement) = (e as? JsonObject)?.let { o ->
    fun d(k: String, def: Double = 0.0) = (o[k] as? JsonPrimitive)?.doubleOrNull ?: def
    Color(d("r").toFloat().coerceIn(0f, 1f), d("g").toFloat().coerceIn(0f, 1f), d("b").toFloat().coerceIn(0f, 1f), d("a", 1.0).toFloat().coerceIn(0f, 1f))
}
private fun wp(kind: String, colors: List<Color>, photo: String? = null, dim: Double = 0.0) = buildJsonObject {
    put("kind", kind); put("colors", JsonArray(colors.map(::rgba))); photo?.let { put("photoFile", it) }; put("dim", dim)
}
private fun kind(w: JsonObject?) = (w?.get("kind") as? JsonPrimitive)?.contentOrNull ?: "none"
private fun colors(w: JsonObject?) = (w?.get("colors") as? JsonArray)?.mapNotNull(::color) ?: emptyList()
private fun dim(w: JsonObject?) = (w?.get("dim") as? JsonPrimitive)?.doubleOrNull ?: 0.2

/** iOS Wallpaper.solids / gradients. */
private val SOLIDS = listOf(Color(0.93f, 0.90f, 0.85f), Color(0.80f, 0.88f, 0.95f), Color(0.86f, 0.93f, 0.86f), Color(0.12f, 0.13f, 0.16f), Color(0.25f, 0.15f, 0.30f))
private val GRADIENTS = listOf(
    listOf(Color(0.36f, 0.25f, 0.85f), Color(0.95f, 0.40f, 0.60f)), listOf(Color(0.05f, 0.45f, 0.85f), Color(0.20f, 0.85f, 0.75f)),
    listOf(Color(1f, 0.62f, 0.25f), Color(0.95f, 0.30f, 0.35f)), listOf(Color(0.10f, 0.12f, 0.20f), Color(0.25f, 0.30f, 0.45f)),
    listOf(Color(0.75f, 0.90f, 0.70f), Color(0.35f, 0.65f, 0.55f)))
// 1.9.5: animated (same presets as iOS 2.10.6)
private val ANIMATED = listOf(
    "aurora" to listOf(Color(0.03f, 0.02f, 0.10f), Color(0.55f, 0.25f, 1f), Color(0.30f, 0.20f, 0.95f)),
    "aurora" to listOf(Color(0.01f, 0.05f, 0.08f), Color(0.20f, 0.95f, 0.60f), Color(0.10f, 0.60f, 0.85f)),
    "aurora" to listOf(Color(0.06f, 0.02f, 0.06f), Color(1f, 0.35f, 0.55f), Color(0.95f, 0.60f, 0.25f)),
    "mesh" to listOf(Color(0.55f, 0.85f, 0.30f), Color(0.98f, 0.85f, 0.25f), Color(0.20f, 0.60f, 0.35f)),
    "mesh" to listOf(Color(0.10f, 0.40f, 0.90f), Color(0.25f, 0.85f, 0.90f), Color(0.05f, 0.15f, 0.45f)),
    "mesh" to listOf(Color(0.95f, 0.45f, 0.30f), Color(0.98f, 0.75f, 0.40f), Color(0.70f, 0.20f, 0.50f)))

/** Draws a wallpaper; «none» = the app's normal chat background. */
@Composable
fun WallpaperView(w: JsonObject?, modifier: Modifier = Modifier, preview: Boolean = false) {
    val ctx = LocalContext.current
    val k = kind(w); val cs = colors(w)
    val photo = (w?.get("photoFile") as? JsonPrimitive)?.contentOrNull
    val img: ImageBitmap? by produceState<ImageBitmap?>(null, photo) {
        value = photo?.let { withContext(Dispatchers.IO) { MediaFiles.existing(ctx, it)?.let { f -> runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull() } } }
    }
    Box(modifier) {
        when (k) {
            "solid" -> Box(Modifier.fillMaxSize().background(cs.firstOrNull() ?: Color.LightGray))
            "gradient" -> Box(Modifier.fillMaxSize().background(Brush.linearGradient(cs.ifEmpty { listOf(PM.chatTop, PM.chatBottom) }.let { if (it.size == 1) it + it else it })))
            "aurora", "mesh" -> AnimatedWallpaper(k, cs, preview = preview)   // 1.9.9: picker = continuous drift
            "photo" -> img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                ?: Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(PM.chatTop, PM.chatBottom))))
            else -> Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(PM.chatTop, PM.chatBottom))))
        }
        if (k != "none" && dim(w) > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim(w).toFloat())))
    }
}

/** The chat's own wallpaper if set, otherwise the default. */
@Composable
fun ChatWallpaper(core: Core, chat: String, modifier: Modifier = Modifier) {
    val tick by core.wallpaperTick.collectAsStateWithLifecycle()
    val chats by core.chats.collectAsStateWithLifecycle()
    val w = remember(tick, chats[chat]?.extra) { core.wallpaper(chat) }
    WallpaperView(w, modifier)
}

/** iOS WallpaperPicker: default (`chat == null`) or one chat's wallpaper. */
@Composable
fun WallpaperPage(core: Core, chat: String?, back: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tick by core.wallpaperTick.collectAsStateWithLifecycle()
    val current = remember(tick) { core.wallpaper(chat) }
    var dimV by remember(tick) { mutableStateOf(dim(current).toFloat()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching {
                    val b = ctx.contentResolver.openInputStream(uri)?.use { io.github.za7ef.projectm.core.MediaPrep.decode(it.readBytes(), 2048) } ?: return@runCatching null
                    val jpeg = ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
                    MediaFiles.save(ctx, jpeg, "wallpaper-" + UUID.randomUUID().toString().uppercase(), "jpg")
                }.getOrNull()
            }
            if (name != null) core.setWallpaper(chat, wp("photo", emptyList(), name, 0.15))
        }
    }
    fun same(w: JsonObject) = kind(w) == kind(current) && colors(w) == colors(current)
    ListPage(if (chat == null) L.s(R.string.s0688) else L.s(R.string.s0691), back) {
        item {
            WallpaperView(current, preview = true, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().height(180.dp).clip(RoundedCornerShape(18.dp)))
        }
        item {
            IOSHeader(L.s(R.string.s0095))
            Swatch(SOLIDS.map { wp("solid", listOf(it)) }, ::same) { core.setWallpaper(chat, it) }
        }
        item {
            IOSHeader(L.s(R.string.s0486))
            Swatch(GRADIENTS.map { wp("gradient", it) }, ::same) { core.setWallpaper(chat, it) }
        }
        item {
            IOSHeader("متحركة")
            Swatch(ANIMATED.map { (k, c) -> wp(k, c) }, ::same) { core.setWallpaper(chat, it) }
            IOSFooter("تتحرك عند فتح المحادثة وعند ظهور لوحة المفاتيح أو اختفائها، ثم تهدأ وتتوقف.")
            BgMotion.lastError.value?.let { Text("تشخيص: $it", color = PM.danger, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 36.dp)) }
        }
        item {
            IOSCard {
                IOSRow(L.s(R.string.s0745), PMIcon.photo) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                if (kind(current) != "none") Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Text(L.s(R.string.s0293), fontSize = 14.sp)
                    Slider(dimV, { dimV = it }, valueRange = 0f..0.8f, onValueChangeFinished = {
                        current?.let { c -> core.setWallpaper(chat, JsonObject(c + ("dim" to JsonPrimitive(dimV.toDouble())))) }
                    })
                }
            }
            IOSFooter(L.s(R.string.s0344) + if (chat == null) L.s(R.string.s0017) else "")
        }
        item {
            IOSCard {
                if (chat != null && core.chatHasWallpaper(chat)) IOSRow(L.s(R.string.s0191), color = PM.accent) { core.setWallpaper(chat, null) }
                IOSRow(L.s(R.string.s0463), color = PM.danger) { core.setWallpaper(chat, wp("none", emptyList(), dim = 0.2)) }
            }
        }
    }
}

@Composable
private fun Swatch(list: List<JsonObject>, selected: (JsonObject) -> Boolean, pick: (JsonObject) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        list.forEach { w ->
            WallpaperView(w, preview = true, modifier = Modifier.size(54.dp, 80.dp).clip(RoundedCornerShape(10.dp))
                .border(3.dp, if (selected(w)) PM.accent else Color.Transparent, RoundedCornerShape(10.dp)).clickable { pick(w) })
        }
    }
}
