// Copyright © 2026 za7ef
// 1.8: the sticker panel, a port of iOS Stickers/StickerPanel.swift (inline, in the keyboard's place like WhatsApp):
// tabs «الأخيرة · ملصقاتي · عبارات · GIF» with the «+» create menu beside them. The panel stays open after sending.
package io.github.za7ef.projectm.ui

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
    val haptics = LocalHapticFeedback.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    fun pulse() = haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            maker = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(uri)?.use { io.github.za7ef.projectm.core.MediaPrep.decode(it.readBytes(), 1200) } }.getOrNull() }
        }
    }
    val pickGif = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val d = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() }
            if (d == null || !store.saveGif(d)) core.lastError.value = "الملف المختار ليس GIF."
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
                            STab.mine -> Text("ملصقاتي", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            STab.pack -> Text("عبارات", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            STab.gifs -> Text("GIF", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            Box(Modifier.padding(start = 8.dp)) {
                Box(Modifier.size(36.dp, 32.dp).clickable { menu = true }, contentAlignment = Alignment.Center) { Glyph(PMIcon.plus, PM.accent, Modifier.size(20.dp)) }
                GlassMenu(menu, { menu = false }, alignLeft = false, items = listOf(
                    GlassMenuItem("ملصق من صورة", PMIcon.photo) { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    GlassMenuItem("حفظ GIF من الملفات", PMIcon.download) { pickGif.launch("image/gif") },
                ))
            }
        }
        val cells = GridCells.Fixed(4)
        when (tab) {
            STab.recent -> if (lib.recents.isEmpty()) Empty("ما أرسلت ملصقات بعد", PMIcon.clock) else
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
            STab.mine -> if (lib.mine.isEmpty()) Empty("أضف ملصقًا من صورة بزر «+»، أو اضغط مطولًا على ملصق وصلك", PMIcon.sticker) else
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
            STab.gifs -> if (lib.gifs.isEmpty()) Empty("احفظ GIF من محادثة (ضغط مطوّل) أو من ملفاتك بزر «+»", PMIcon.gif) else
                LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(lib.gifs, key = { it.id }) { g ->
                        store.file(g.file)?.let { f ->
                            Box(Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(12.dp))
                                .combinedClickable(onLongClick = { removing = g.id to true }) { pulse(); store.sendGif(g, chat) }) {
                                AnimatedGif(f, Modifier.fillMaxSize())
                            }
                        }
                    }
                }
        }
    }

    maker?.let { src ->
        var outline by remember { mutableStateOf(true) }
        val png = remember(src, outline) { StickerStore.fromPhoto(src, outline) }
        val img = remember(png) { BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap() }
        GlassAlertDialog(onDismissRequest = { maker = null }, title = { Text("ملصق جديد") }, text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(220.dp).clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = 0.08f)).padding(12.dp)) {
                    img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("إطار أبيض", fontSize = 17.sp, modifier = Modifier.weight(1f))
                    IOSSwitch(outline) { outline = it }
                }
            }
        }, confirmButton = { TextButton({ store.addMine(png); tab = STab.mine; maker = null }) { Text("إضافة") } },
            dismissButton = { TextButton({ maker = null }) { Text("إلغاء") } })
    }
    removing?.let { (id, gif) ->
        GlassAlertDialog(onDismissRequest = { removing = null }, title = { Text(if (gif) "حذف GIF؟" else "حذف الملصق؟") },
            confirmButton = { TextButton({ if (gif) store.removeGif(id) else store.removeMine(id); removing = null }) { Text("حذف", color = PM.danger) } },
            dismissButton = { TextButton({ removing = null }) { Text("إلغاء") } })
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
        img?.let { Image(it, "ملصق", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}
