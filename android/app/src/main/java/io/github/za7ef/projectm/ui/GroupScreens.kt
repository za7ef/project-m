// Copyright © 2026 za7ef
// Groups and broadcast lists (iOS GroupViews.swift): new group / new list, the member picker and the info page.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.data.BroadcastList
import io.github.za7ef.projectm.data.ChatID
import io.github.za7ef.projectm.data.GroupInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Group / list avatar: the group photo, or a gradient circle with a group glyph. */
@Composable
fun ChatAvatar(core: Core, chat: String, size: Dp) {
    if (ChatID.isDirect(chat)) { Avatar(core, chat, size); return }
    val groups by core.groups.collectAsStateWithLifecycle()
    val photoBytes = ChatID.gid(chat)?.let { groups[it]?.photo }
    val photo = remember(photoBytes) { photoBytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() } }
    val g = if (ChatID.gid(chat) != null) PM.avatarGradients[2] else PM.avatarGradients[4]
    Box(Modifier.size(size).clip(CircleShape).background(Brush.verticalGradient(g)), contentAlignment = Alignment.Center) {
        if (photo != null) Image(photo, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else Glyph(if (ChatID.gid(chat) != null) PMIcon.contacts else PMIcon.send, Color.White, Modifier.size(size * 0.5f))
    }
}

@Composable
internal fun FullScreen(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PMTheme { Box(Modifier.fillMaxSize().background(PM.bg)) { content() } }
    }
}

@Composable
private fun InfoCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(PM.surface), content = content)
}

/**
 * iOS MemberPicker (search + contacts with check circles), used by new group, new list, editing a list and adding members.
 * `exclude`: people already in the group (adding members).
 */
@Composable
fun MemberPicker(core: Core, title: String, confirm: String, askName: Boolean, initialName: String = "", initial: Set<String> = emptySet(),
                 exclude: Set<String> = emptySet(), max: Int = GroupInfo.MAX_MEMBERS - 1,
                 onDone: (name: String, members: List<String>) -> Unit, onDismiss: () -> Unit, allowEmpty: Boolean = false,
                 note: String? = null, cancelTitle: String? = null) {
    val contacts by core.contacts.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf(initialName) }
    var picked by remember { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    val people = remember(contacts, query) {
        contacts.contacts.filter { it !in exclude }.filter { query.isBlank() || it.contains(query.trim(), true) || core.displayName(it).contains(query.trim(), true) }
            .sortedBy { core.displayName(it).lowercase() }
    }
    val ok = (allowEmpty || picked.isNotEmpty()) && (!askName || name.isNotBlank())
    FullScreen(onDismiss) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp, bottom = listBottomPadding())) {
            if (askName) item {
                GlassField(name, if (title.contains(L.s(R.string.s0911))) L.s(R.string.s0204) else L.s(R.string.s0203)) { if (it.length <= GroupInfo.MAX_NAME) name = it }
            }
            note?.let { n -> item { Text(n, fontSize = 12.sp, color = PM.secondary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) } }
            item { GlassField(query, L.s(R.string.s0459), search = true) { query = it } }
            if (contacts.contacts.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Glyph(PMIcon.contacts, PM.secondary, Modifier.size(44.dp))
                    Text(L.s(R.string.s0832), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                    Text(L.s(R.string.s1072), color = PM.secondary, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            if (people.isNotEmpty()) item {
                IOSCard(top = 8) {
                    people.forEach { u ->
                        val on = u in picked
                        Row(Modifier.fillMaxWidth().clickable {
                            picked = if (on) picked - u else if (picked.size < max) picked + u else picked
                        }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(core, u, 38.dp)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(core.displayName(u), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text("@$u", color = PM.secondary, fontSize = 12.sp, maxLines = 1)
                            }
                            Box(Modifier.size(22.dp).clip(CircleShape).background(if (on) PM.accent else Color.Transparent)
                                .then(if (on) Modifier else Modifier.border(1.5.dp, PM.secondary, CircleShape)), contentAlignment = Alignment.Center) {
                                if (on) Glyph(PMIcon.check, Color.White, Modifier.size(13.dp))
                            }
                        }
                    }
                }
            }
        }
        SoftTopBar(title, back = onDismiss, actions = {
            TextButton(onClick = { onDone(name.trim(), picked.toList()) }, enabled = ok) {
                Text(confirm, color = if (ok) PM.accent else PM.tertiary, fontWeight = FontWeight.SemiBold)
            }
        })
    }
}

@Composable
private fun GlassField(value: String, placeholder: String, search: Boolean = false, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).glass(RoundedCornerShape(14.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (search) Glyph(PMIcon.search, PM.secondary, Modifier.size(16.dp).padding(end = 2.dp))
        Box(Modifier.weight(1f).padding(start = if (search) 6.dp else 0.dp)) {
            if (value.isEmpty()) Text(placeholder, color = PM.tertiary, fontSize = 17.sp)
            androidx.compose.foundation.text.BasicTextField(value, onChange, singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = PM.text, fontSize = 17.sp, textDirection = androidx.compose.ui.text.style.TextDirection.Content),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(PM.accent), modifier = Modifier.fillMaxWidth())
        }
    }
}

/** iOS PhotoField: 96 circle with a camera badge; picks and square-crops a photo. */
@Composable
private fun PhotoField(photo: ByteArray?, name: String, onPick: (ByteArray) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) scope.launch {
            val jpg = withContext(Dispatchers.IO) { squareJpeg(ctx, u) }
            if (jpg == null) Toast.makeText(ctx, L.s(R.string.s0560), Toast.LENGTH_SHORT).show() else onPick(jpg)
        }
    }
    val img = remember(photo) { photo?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() } }
    Box(Modifier.size(96.dp).clickable { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(Brush.verticalGradient(PM.avatarGradients[2])), contentAlignment = Alignment.Center) {
            if (img != null) Image(img, L.s(R.string.s0743), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(name.take(1), color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(Modifier.align(Alignment.BottomEnd).size(28.dp).clip(CircleShape).background(PM.accent), contentAlignment = Alignment.Center) {
            Glyph(PMIcon.cameraFill, Color.White, Modifier.size(14.dp))
        }
    }
}

/** iOS NewGroupView: step 0 members («التالي»), step 1 «تفاصيل المجموعة» (photo, name, members) and «إنشاء». */
@Composable
fun NewGroupFlow(core: Core, onDismiss: () -> Unit, onCreated: (String) -> Unit) {
    val ctx = LocalContext.current
    var step by remember { mutableStateOf(0) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var name by remember { mutableStateOf("") }
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    if (step == 0) {
        MemberPicker(core, L.s(R.string.s0913), L.s(R.string.s0279), askName = false, initial = selected, onDismiss = onDismiss,
            onDone = { _, m -> selected = m.toSet(); step = 1 })
        return
    }
    FullScreen({ step = 0 }) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp, bottom = listBottomPadding())) {
            item { Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) { PhotoField(photo, name.ifEmpty { L.s(R.string.s0892) }) { photo = it } } }
            item {
                GlassField(name, L.s(R.string.s0204)) { if (it.length <= GroupInfo.MAX_NAME) name = it }
                IOSFooter(L.s(R.string.s0269))
            }
            item {
                IOSHeader(L.s(R.string.s0242, selected.size))
                IOSCard(top = 0) { selected.sorted().forEach { u -> IOSRow(core.displayName(u)) } }
            }
        }
        SoftTopBar(L.s(R.string.s0577), back = { step = 0 }, actions = {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else TextButton({
                busy = true
                core.createGroup(name.trim(), photo, selected.sorted()) { chat ->
                    busy = false
                    if (chat != null) onCreated(chat) else Toast.makeText(ctx, core.lastError.value ?: L.s(R.string.s0513), Toast.LENGTH_SHORT).show()
                }
            }, enabled = name.isNotBlank()) { Text(L.s(R.string.s0162), color = if (name.isNotBlank()) PM.accent else PM.tertiary, fontWeight = FontWeight.SemiBold) }
        })
    }
    androidx.activity.compose.BackHandler { step = 0 }
}

/** iOS NewListView. */
@Composable
fun NewListFlow(core: Core, editing: BroadcastList? = null, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    MemberPicker(core, if (editing == null) L.s(R.string.s0711) else L.s(R.string.s0509), if (editing == null) L.s(R.string.s0162) else L.s(R.string.s0678), askName = true,
        initialName = editing?.name ?: "", initial = editing?.members?.toSet() ?: emptySet(), max = BroadcastList.MAX_MEMBERS,
        note = L.s(R.string.s0497),
        onDismiss = onDismiss, onDone = { n, m ->
            if (editing != null) { core.updateList(editing.id, n, m.sorted()); onDone(ChatID.list(editing.id)) }
            else onDone(core.createList(n, m.sorted()))
        })
}

/** Group info or a broadcast list's info. */
@Composable
fun ChatInfoScreen(core: Core, chat: String, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val gid = ChatID.gid(chat)
    if (gid != null) GroupInfoScreen(core, gid, onDismiss, onDeleted)
    else ChatID.listId(chat)?.let { ListInfoScreen(core, it, onDismiss, onDeleted) }
}

/** iOS GroupInfoView: header, «تعديل/حفظ» (photo, name, description), «المشرف», «الأعضاء», wallpaper, leave. */
@Composable
private fun GroupInfoScreen(core: Core, gid: String, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val groups by core.groups.collectAsStateWithLifecycle()
    val me by core.me.collectAsStateWithLifecycle()
    val g = groups[gid] ?: GroupInfo(gid)
    val admin = !g.left && g.isAdmin(me ?: "")
    var editing by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(g.name) }
    var about by remember { mutableStateOf(g.about ?: "") }
    var photo by remember { mutableStateOf(g.photo) }
    var adding by remember { mutableStateOf(false) }
    var memberMenu by remember { mutableStateOf<String?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }
    var wallpaper by remember { mutableStateOf(false) }
    fun save() {
        val n = name.trim(); if (n.isEmpty()) return
        val a = about.trim()
        core.updateGroup(gid, n, photo, a.ifEmpty { null }) { ok -> if (ok) editing = false else Toast.makeText(ctx, L.s(R.string.s0524), Toast.LENGTH_SHORT).show() }
    }
    FullScreen(onDismiss) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp, bottom = listBottomPadding())) {
            item {
                Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChatAvatar(core, ChatID.group(gid), 110.dp)
                    Text(g.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Text(if (g.left) L.s(R.string.s0870) else L.s(R.string.p_group_line, L.p(R.plurals.p_members, g.members.size)), color = PM.secondary, fontSize = 14.sp)
                    g.about?.takeIf { it.isNotEmpty() }?.let { Text(it, fontSize = 14.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp)) }
                }
            }
            if (editing) {
                item { Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) { PhotoField(photo, name) { photo = it } } }
                item {
                    IOSHeader(L.s(R.string.s0506))
                    GlassField(name, L.s(R.string.s0204)) { if (it.length <= GroupInfo.MAX_NAME) name = it }
                    GlassField(about, L.s(R.string.s0439)) { if (it.length <= 300) about = it }
                }
            }
            if (admin) item {
                IOSHeader(L.s(R.string.s0384))
                IOSCard(top = 0) {
                    IOSRow(L.s(R.string.s0254), toggle = g.adminsOnly, onToggle = { core.setAdminsOnly(gid, it) })
                    IOSRow(L.s(R.string.vc_off_setting), toggle = !g.voiceOff, onToggle = { core.setVoiceOff(gid, !it) })   // 1.9.23
                    if (g.members.size < GroupInfo.MAX_MEMBERS) IOSRow(L.s(R.string.s0136), PMIcon.plus, color = PM.accent) { adding = true }
                }
                IOSFooter(L.s(R.string.s1072))
            }
            item {
                // 1.9.14 «ترجمة تلقائية» (this phone only)
                val gchat = io.github.za7ef.projectm.data.ChatID.group(gid)
                var autoTr by remember(gid) { mutableStateOf(core.tools.isAuto(gchat)) }
                IOSCard {
                    IOSRow("ترجمة تلقائية", PMIcon.textFormat, toggle = autoTr, onToggle = { autoTr = it; core.tools.setAuto(gchat, it) })
                }
                IOSFooter("تُترجم الرسائل الواردة بلغة أخرى إلى لغة التطبيق على جهازك فقط، ولا يُرسل شيء للطرف الآخر.")
            }
            item {
                IOSHeader(L.s(R.string.s0241))
                IOSCard(top = 0) {
                    g.members.forEach { m ->
                        Box {
                            Row(Modifier.fillMaxWidth().clickable(enabled = admin && m.username != me) { memberMenu = m.username }
                                .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Avatar(core, m.username, 38.dp)
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(if (m.username == me) L.s(R.string.s0099) else core.displayName(m.username), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    Text("@${m.username}", color = PM.secondary, fontSize = 12.sp, maxLines = 1)
                                }
                                if (m.admin) Text(L.s(R.string.s0946), color = PM.accent, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).background(PM.accent.copy(alpha = 0.12f)).padding(horizontal = 8.dp, vertical = 3.dp))
                            }
                            GlassMenu(memberMenu == m.username, { memberMenu = null }, alignLeft = false, preferAbove = false, items = listOf(
                                GlassMenuItem(if (m.admin) L.s(R.string.s0153) else L.s(R.string.s0566), PMIcon.star) { core.setAdmin(gid, m.username, !m.admin) },
                                GlassMenuItem(L.s(R.string.s0129), PMIcon.personMinus, danger = true) { core.removeMember(gid, m.username) }))
                        }
                    }
                }
            }
            item { IOSCard { IOSRow(L.s(R.string.s0689), PMIcon.photo, chevron = true) { wallpaper = true } } }
            item {
                IOSCard {
                    if (!g.left) IOSRow(L.s(R.string.s0961), PMIcon.arrowOut, color = PM.danger, iconColor = PM.danger) { confirmLeave = true }
                    else IOSRow(L.s(R.string.s0662), PMIcon.trash, color = PM.danger, iconColor = PM.danger) { core.deleteChat(ChatID.group(gid)); onDeleted() }
                }
                if (!g.left) IOSFooter(L.s(R.string.s0818))
            }
        }
        SoftTopBar(L.s(R.string.s0957), back = onDismiss, actions = {
            if (admin) TextButton({
                if (editing) save() else { name = g.name; about = g.about ?: ""; photo = g.photo; editing = true }
            }) { Text(if (editing) L.s(R.string.s0678) else L.s(R.string.s0506), color = PM.accent, fontWeight = FontWeight.SemiBold) }
        })
        if (wallpaper) Box(Modifier.fillMaxSize().background(PM.bg)) {
            androidx.activity.compose.BackHandler { wallpaper = false }
            WallpaperPage(core, ChatID.group(gid)) { wallpaper = false }
        }
    }
    if (adding) MemberPicker(core, L.s(R.string.s0136), L.s(R.string.s0135), askName = false, exclude = g.members.map { it.username }.toSet(),
        max = GroupInfo.MAX_MEMBERS - g.members.size, onDone = { _, users -> core.addMembers(gid, users.sorted()); adding = false }, onDismiss = { adding = false })
    if (confirmLeave) GlassAlertDialog(onDismissRequest = { confirmLeave = false },
        title = { Text(L.s(R.string.s0963)) },
        confirmButton = { TextButton({ core.leaveGroup(gid); confirmLeave = false; onDismiss() }) { Text(L.s(R.string.s0960), color = PM.danger) } },
        dismissButton = { TextButton({ confirmLeave = false }) { Text(L.s(R.string.s0152)) } })
}

/** iOS ListInfoView. */
@Composable
private fun ListInfoScreen(core: Core, id: String, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val lists by core.lists.collectAsStateWithLifecycle()
    val l = lists[id] ?: BroadcastList(id, "", emptyList())
    var editing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    FullScreen(onDismiss) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp, bottom = listBottomPadding())) {
            item {
                Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChatAvatar(core, ChatID.list(id), 90.dp)
                    Text(l.name, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(L.s(R.string.s0710, l.members.size), color = PM.secondary, fontSize = 14.sp)
                }
            }
            item {
                IOSHeader(L.s(R.string.s0382))
                IOSCard(top = 0) {
                    l.members.forEach { u ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(core, u, 34.dp)
                            Text(core.displayName(u), fontSize = 16.sp, maxLines = 1, modifier = Modifier.weight(1f).padding(start = 12.dp))
                            if (!core.isContact(u)) Text(L.s(R.string.s0876), color = PM.secondary, fontSize = 11.sp)
                        }
                    }
                }
            }
            item {
                IOSCard { IOSRow(L.s(R.string.s0660), PMIcon.trash, color = PM.danger, iconColor = PM.danger) { confirmDelete = true } }
                IOSFooter(L.s(R.string.s0615))
            }
        }
        SoftTopBar(L.s(R.string.s0956), back = onDismiss, actions = {
            TextButton({ editing = true }) { Text(L.s(R.string.s0506), color = PM.accent, fontWeight = FontWeight.SemiBold) }
        })
    }
    if (editing) NewListFlow(core, l, onDismiss = { editing = false }) { editing = false }
    if (confirmDelete) GlassAlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text(L.s(R.string.s0661)) },
        confirmButton = { TextButton({ core.deleteChat(ChatID.list(id)); confirmDelete = false; onDeleted() }) { Text(L.s(R.string.s0653), color = PM.danger) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text(L.s(R.string.s0152)) } })
}
