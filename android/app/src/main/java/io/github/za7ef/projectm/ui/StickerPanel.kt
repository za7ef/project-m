// Copyright © 2026 za7ef
// 1.8: the sticker panel, a port of iOS Stickers/StickerPanel.swift (inline, in the keyboard's place like WhatsApp):
// tabs «الأخيرة · ملصقاتي · عبارات · GIF» with the «+» create menu beside them. The panel stays open after sending.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.BuiltInStickers
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.StickerStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class STab { recent, mine, pack, gifs }

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StickerPanel(core: Core, chat: String, modifier: Modifier = Modifier) {
    val store = core.stickers
    val lib by store.lib.collectAsStateWithLifecycle()
    var tab by remember { mutableStateOf(if (store.lib.value.recents.isEmpty()) STab.pack else STab.recent) }
    var menu by remember { mutableStateOf(false) }
    var maker by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var removing by remember { mutableStateOf<Pair<String, Boolean>?>(null) }   // (id, isGif)
    var query by remember { mutableStateOf("") }
    var gifMenu by remember { mutableStateOf<String?>(null) }       // long-pressed GIF id
    var editingTags by remember { mutableStateOf<io.github.za7ef.projectm.core.SavedGif?>(null) }
    var video by remember { mutableStateOf<android.net.Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun pulse() = haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            maker = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(uri)?.use { io.github.za7ef.projectm.core.MediaPrep.decode(it.readBytes(), 1200) } }.getOrNull() }
        }
    }
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) video = uri }
    val pickGif = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val d = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() }
            if (d == null || !store.saveGif(d)) core.lastError.value = L.s(R.string.s0416)
            else tab = STab.gifs
        }
    }

    Column(modifier.background(PM.surface).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            // segmented control (iOS .segmented)
            Row(Modifier.weight(1f).height(32.dp).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = 0.10f)).padding(2.dp)) {
                STab.entries.forEach { t ->
                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(7.dp))
                        .background(if (tab == t) Color.White.copy(alpha = 0.22f) else Color.Transparent).clickable { tab = t },
                        contentAlignment = Alignment.Center) {
                        when (t) {
                            STab.recent -> Glyph(PMIcon.clock, PM.text, Modifier.size(16.dp))
                            STab.mine -> Text(L.s(R.string.s0992), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            STab.pack -> Text(L.s(R.string.s0756), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            STab.gifs -> Text("GIF", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            Box(Modifier.padding(start = 8.dp)) {
                Box(Modifier.size(36.dp, 32.dp).clickable { menu = true }, contentAlignment = Alignment.Center) { Glyph(PMIcon.plus, PM.accent, Modifier.size(20.dp)) }
                GlassMenu(menu, { menu = false }, alignLeft = false, items = listOf(
                    GlassMenuItem(L.s(R.string.s0991), PMIcon.photo) { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    GlassMenuItem(L.s(R.string.s0164), PMIcon.video) { pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
                    GlassMenuItem(L.s(R.string.s0681), PMIcon.download) { pickGif.launch("image/gif") },
                ))
            }
        }
        val cells = GridCells.Fixed(4)
        when (tab) {
            STab.recent -> if (lib.recents.isEmpty()) Empty(L.s(R.string.s0895), PMIcon.clock) else
                LazyVerticalGrid(cells, Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(lib.recents, key = { it }) { ref ->
                        when {
                            ref.startsWith("m:") -> lib.mine.firstOrNull { "m:" + it.id == ref }?.let { s ->
                                FileSticker(store.file(s.file)) { pulse(); store.sendMine(s, chat) } }
                            ref.startsWith("b:") -> BuiltInStickers.index(ref)?.let { i -> BuiltIn(i) { pulse(); store.sendBuiltIn(i, chat) } }
                            ref.startsWith("g:") -> lib.gifs.firstOrNull { "g:" + it.id == ref }?.let { g ->
                                store.file(g.file)?.let { f -> AnimatedGif(f, Modifier.size(80.dp).clip(RoundedCornerShape(10.dp)).clickable { pulse(); store.sendGif(g, chat) }) } }
                        }
                    }
                }
            STab.mine -> if (lib.mine.isEmpty()) Empty(L.s(R.string.s0092), PMIcon.sticker) else
                LazyVerticalGrid(cells, Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(lib.mine, key = { it.id }) { s ->
                        FileSticker(store.file(s.file), onLong = { removing = s.id to false }) { pulse(); store.sendMine(s, chat) }
                    }
                }
            STab.pack -> LazyVerticalGrid(cells, Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(BuiltInStickers.words.indices.toList()) { i -> BuiltIn(i) { pulse(); store.sendBuiltIn(i, chat) } }
            }
            STab.gifs -> if (lib.gifs.isEmpty()) Empty(L.s(R.string.s0182), PMIcon.gif) else Column {
                // iOS: «بحث بالوسوم» over saved GIFs
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).height(36.dp).clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.10f)).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(PMIcon.search, PM.secondary, Modifier.size(16.dp))
                    Box(Modifier.weight(1f).padding(start = 6.dp)) {
                        if (query.isEmpty()) Text(L.s(R.string.s0460), color = PM.secondary, fontSize = 15.sp)
                        androidx.compose.foundation.text.BasicTextField(query, { query = it }, singleLine = true,
                            textStyle = androidx.compose.ui.text.TextStyle(color = PM.text, fontSize = 15.sp),
                            cursorBrush = androidx.compose.ui.graphics.SolidColor(PM.accent), modifier = Modifier.fillMaxWidth())
                    }
                }
                val q = query.trim().lowercase()
                val shown = lib.gifs.filter { g -> q.isEmpty() || g.tags.any { it.contains(q) } }
                if (shown.isEmpty()) Empty(L.s(R.string.s0831), PMIcon.search) else
                LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(shown, key = { it.id }) { g ->
                        store.file(g.file)?.let { f ->
                            Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(12.dp))
                                .combinedClickable(onLongClick = { pulse(); gifMenu = g.id }) { pulse(); store.sendGif(g, chat) }) {
                                AnimatedGif(f, Modifier.fillMaxSize())
                                GlassMenu(gifMenu == g.id, { gifMenu = null }, items = listOf(
                                    GlassMenuItem(L.s(R.string.s0438), PMIcon.pencil) { gifMenu = null; editingTags = g },
                                    GlassMenuItem(L.s(R.string.s0653), PMIcon.trash, danger = true) { gifMenu = null; store.removeGif(g.id) },
                                ))
                            }
                        }
                    }
                }
            }
        }
    }

    maker?.let { src ->
        var outline by remember { mutableStateOf(true) }
        // 1.7.6: real subject cut-out like iOS (in-house, on-device); the rounded square only when no subject is found
        val cut by produceState<ByteArray?>(null, src, outline) { value = withContext(Dispatchers.Default) { runCatching { io.github.za7ef.projectm.core.Cutout.sticker(src, outline) }.getOrNull() } ?: ByteArray(0) }
        val fallback = remember(src, outline) { StickerStore.fromPhoto(src, outline) }
        val png = cut?.takeIf { it.isNotEmpty() } ?: fallback
        val noSubject = cut?.isEmpty() == true
        val img = remember(png) { BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap() }
        GlassAlertDialog(onDismissRequest = { maker = null }, title = { Text(L.s(R.string.s0990)) }, text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(220.dp).clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = 0.08f)).padding(12.dp)) {
                    img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
                if (cut == null) Text(L.s(R.string.s0643), color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                else if (noSubject) Text(L.s(R.string.s0881), color = PM.secondary, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.s(R.string.s0140), fontSize = 17.sp, modifier = Modifier.weight(1f))
                    IOSSwitch(outline) { outline = it }
                }
            }
        }, confirmButton = { TextButton({ store.addMine(png); tab = STab.mine; maker = null }, enabled = cut != null) { Text(L.s(R.string.s0135)) } },
            dismissButton = { TextButton({ maker = null }) { Text(L.s(R.string.s0152)) } })
    }
    editingTags?.let { g ->
        var text by remember(g.id) { mutableStateOf(g.tags.joinToString(L.s(R.string.s0064))) }
        GlassAlertDialog(onDismissRequest = { editingTags = null }, title = { Text(L.s(R.string.s0438)) }, text = {
            Column {
                OutlinedTextField(text, { text = it }, singleLine = true, placeholder = { Text(L.s(R.string.s1037)) }, modifier = Modifier.fillMaxWidth())
                Text(L.s(R.string.s0621), color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }, confirmButton = { TextButton({ store.setTags(g.id, StickerStore.parseTags(text)); editingTags = null }) { Text(L.s(R.string.s0678)) } },
            dismissButton = { TextButton({ editingTags = null }) { Text(L.s(R.string.s0152)) } })
    }
    video?.let { uri ->
        // iOS VideoGifMaker: pick up to 6 s, add tags, save
        val dur = remember(uri) { io.github.za7ef.projectm.core.GifMaker.duration(ctx, uri) }
        var start by remember(uri) { mutableStateOf(0f) }
        var len by remember(uri) { mutableStateOf(minOf(3f, maxOf(0.5f, dur.toFloat()))) }
        var tags by remember(uri) { mutableStateOf("") }
        val preview by produceState<ImageBitmap?>(null, uri, start) {
            value = withContext(Dispatchers.IO) { io.github.za7ef.projectm.core.GifMaker.frame(ctx, uri, start.toDouble())?.asImageBitmap() }
        }
        GlassAlertDialog(onDismissRequest = { if (!busy) video = null }, title = { Text(L.s(R.string.s0163)) }, text = {
            Column {
                Box(Modifier.fillMaxWidth().height(180.dp).clip(RoundedCornerShape(14.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
                    preview?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
                Text(L.s(R.string.s0274).format(start), fontSize = 14.sp, modifier = Modifier.padding(top = 10.dp))
                Slider(start, { start = it; if (start + len > dur) len = maxOf(0.5f, (dur - start).toFloat()) }, valueRange = 0f..maxOf(0.01f, (dur - 0.5).toFloat()))
                Text(L.s(R.string.s0375).format(len), fontSize = 14.sp)
                Slider(len, { len = it }, valueRange = 0.5f..maxOf(0.6f, minOf(6f, (dur - start).toFloat())))
                OutlinedTextField(tags, { tags = it }, singleLine = true, placeholder = { Text(L.s(R.string.s1038)) }, modifier = Modifier.fillMaxWidth())
                if (busy) Text(L.s(R.string.s0633), color = PM.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }, confirmButton = { TextButton({
            busy = true
            scope.launch {
                val d = withContext(Dispatchers.Default) { runCatching { io.github.za7ef.projectm.core.GifMaker.fromVideo(ctx, uri, start.toDouble(), len.toDouble()) }.getOrNull() }
                busy = false
                if (d == null || !store.saveGif(d, tags = StickerStore.parseTags(tags))) core.lastError.value = L.s(R.string.s0511)
                else { tab = STab.gifs; video = null }
            }
        }, enabled = !busy && dur > 0.3) { Text(L.s(R.string.s0678)) } }, dismissButton = { TextButton({ video = null }, enabled = !busy) { Text(L.s(R.string.s0152)) } })
    }
    removing?.let { (id, gif) ->
        GlassAlertDialog(onDismissRequest = { removing = null }, title = { Text(if (gif) L.s(R.string.s0655) else L.s(R.string.s0664)) },
            confirmButton = { TextButton({ if (gif) store.removeGif(id) else store.removeMine(id); removing = null }) { Text(L.s(R.string.s0653), color = PM.danger) } },
            dismissButton = { TextButton({ removing = null }) { Text(L.s(R.string.s0152)) } })
    }
}

@Composable
private fun Empty(text: String, icon: PMIcon) {
    Column(Modifier.fillMaxWidth().padding(top = 30.dp, start = 24.dp, end = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Glyph(icon, PM.secondary, Modifier.size(40.dp))
        Text(text, color = PM.secondary, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp))
    }
}

@Composable
private fun BuiltIn(i: Int, onTap: () -> Unit) {
    val img = remember(i) { BuiltInStickers.bitmap(i).asImageBitmap() }
    Image(img, BuiltInStickers.words[i].text, Modifier.size(80.dp).clickable(onClick = onTap), contentScale = ContentScale.Fit)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileSticker(f: File?, onLong: (() -> Unit)? = null, onTap: () -> Unit) {
    val img: ImageBitmap? by produceState<ImageBitmap?>(null, f) {
        value = f?.let { withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(it.path)?.asImageBitmap() }.getOrNull() } }
    }
    Box(Modifier.size(80.dp).combinedClickable(onLongClick = onLong, onClick = onTap), contentAlignment = Alignment.Center) {
        img?.let { Image(it, L.s(R.string.s0989), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}
