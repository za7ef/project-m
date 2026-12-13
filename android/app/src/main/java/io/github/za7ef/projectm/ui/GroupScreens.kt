// Copyright © 2026 za7ef
// Groups and broadcast lists (iOS GroupViews.swift): new group / new list, the member picker and the info page.
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
private fun FullScreen(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PMTheme { Box(Modifier.fillMaxSize().background(PM.bg)) { content() } }
    }
}

@Composable
private fun InfoCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(PM.surface), content = content)
}

/**
 * New group (name + members), new broadcast list (name + recipients), or editing members.
 * `exclude`: people already in the group (adding members).
 */
@Composable
fun MemberPicker(core: Core, title: String, confirm: String, askName: Boolean, initialName: String = "", initial: Set<String> = emptySet(),
                 exclude: Set<String> = emptySet(), max: Int = GroupInfo.MAX_MEMBERS - 1,
                 onDone: (name: String, members: List<String>) -> Unit, onDismiss: () -> Unit, allowEmpty: Boolean = false) {
    val contacts by core.contacts.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf(initialName) }
    var picked by remember { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    val people = remember(contacts, query) {
        contacts.contacts.filter { it !in exclude }.filter { query.isBlank() || it.contains(query.trim(), true) || core.displayName(it).contains(query.trim(), true) }
            .sortedBy { core.displayName(it).lowercase() }
    }
    FullScreen(onDismiss) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp, bottom = 40.dp)) {
            if (askName) item {
                OutlinedTextField(name, { if (it.length <= GroupInfo.MAX_NAME) name = it }, singleLine = true, label = { Text("الاسم") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
            }
            item {
                OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("بحث") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
            }
            item { SectionTitle(if (picked.isEmpty()) "اختر جهات الاتصال" else "تم اختيار ${picked.size}") }
            if (people.isEmpty()) item {
                Text("لا توجد جهات اتصال لإضافتها.", color = PM.secondary, modifier = Modifier.padding(32.dp))
            }
            items(people, key = { it }) { u ->
                val on = u in picked
                Row(Modifier.fillMaxWidth().clickable {
                    picked = if (on) picked - u else if (picked.size < max) picked + u else picked
                }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(core, u, 40.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(core.displayName(u), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text("@$u", color = PM.secondary, fontSize = 13.sp, maxLines = 1)
                    }
                    Box(Modifier.size(24.dp).clip(CircleShape).background(if (on) PM.accent else PM.surface2), contentAlignment = Alignment.Center) {
                        if (on) Glyph(PMIcon.check, Color.White, Modifier.size(14.dp))
                    }
                }
            }
        }
        SoftTopBar(title, back = onDismiss, actions = {
            TextButton(onClick = { onDone(name.trim(), picked.toList()) }, enabled = (allowEmpty || picked.isNotEmpty()) && (!askName || name.isNotBlank())) {
                Text(confirm, color = if ((allowEmpty || picked.isNotEmpty()) && (!askName || name.isNotBlank())) PM.accent else PM.tertiary, fontWeight = FontWeight.SemiBold)
            }
        })
    }
}

/** Group info: photo, name, description, members and admin tools; or a broadcast list's name and recipients. */
@Composable
fun ChatInfoScreen(core: Core, chat: String, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val gid = ChatID.gid(chat)
    if (gid != null) GroupInfoScreen(core, gid, onDismiss, onDeleted)
    else ChatID.listId(chat)?.let { ListInfoScreen(core, it, onDismiss, onDeleted) }
}

@Composable
private fun GroupInfoScreen(core: Core, gid: String, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val groups by core.groups.collectAsStateWithLifecycle()
    val me by core.me.collectAsStateWithLifecycle()
    val g = groups[gid] ?: GroupInfo(gid)
    val admin = !g.left && g.isAdmin(me ?: "")
    var editing by remember { mutableStateOf(false) }
    var name by remember(g.name) { mutableStateOf(g.name) }
    var about by remember(g.about) { mutableStateOf(g.about ?: "") }
    var adding by remember { mutableStateOf(false) }
    var memberMenu by remember { mutableStateOf<String?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) scope.launch {
            val jpg = withContext(Dispatchers.IO) { squareJpeg(ctx, u) }
            if (jpg == null) Toast.makeText(ctx, "تعذّر قراءة الصورة.", Toast.LENGTH_SHORT).show()
            else core.updateGroup(gid, g.name, jpg, g.about) { ok -> if (!ok) Toast.makeText(ctx, "تعذّر حفظ الصورة.", Toast.LENGTH_SHORT).show() }
        }
    }
    FullScreen(onDismiss) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp, bottom = 40.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.clip(CircleShape).clickable(enabled = admin) { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        ChatAvatar(core, ChatID.group(gid), 96.dp)
                    }
                    if (admin) Text(if (g.photo == null) "إضافة صورة" else "تغيير الصورة", color = PM.accent, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 6.dp).clickable { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
                    if (editing) {
                        OutlinedTextField(name, { if (it.length <= GroupInfo.MAX_NAME) name = it }, singleLine = true, label = { Text("اسم المجموعة") },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
                        OutlinedTextField(about, { if (it.length <= 300) about = it }, label = { Text("الوصف") },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
                        Row {
                            TextButton({ editing = false; name = g.name; about = g.about ?: "" }) { Text("إلغاء") }
                            TextButton({ core.updateGroup(gid, name, g.photo, about) { ok -> if (ok) editing = false else Toast.makeText(ctx, "تعذّر الحفظ.", Toast.LENGTH_SHORT).show() } },
                                enabled = name.isNotBlank()) { Text("حفظ", fontWeight = FontWeight.SemiBold) }
                        }
                    } else {
                        Text(g.name, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp, start = 16.dp, end = 16.dp))
                        Text(if (g.left) "لم تعد عضوًا" else "مجموعة · ${g.members.size} أعضاء", color = PM.secondary, fontSize = 14.sp)
                        g.about?.let { Text(it, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
                        if (admin) TextButton({ editing = true }) { Text("تعديل الاسم والوصف") }
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(PMIcon.lock, PM.secondary, Modifier.size(12.dp))
                    Text(" الرسائل والاسم والصورة مشفّرة؛ الخادم يعرف الأعضاء فقط.", color = PM.secondary, fontSize = 12.sp)
                }
            }
            if (admin) item {
                SectionTitle("الإعدادات")
                InfoCard {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("الإرسال للمشرفين فقط", fontSize = 16.sp, modifier = Modifier.weight(1f))
                        Switch(g.adminsOnly, { core.setAdminsOnly(gid, it) })
                    }
                }
            }
            item {
                SectionTitle("${g.members.size} أعضاء")
            }
            item {
                InfoCard {
                    if (admin && g.members.size < GroupInfo.MAX_MEMBERS) {
                        Row(Modifier.fillMaxWidth().clickable { adding = true }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Glyph(PMIcon.plus, PM.accent, Modifier.size(20.dp))
                            Text("إضافة أعضاء", color = PM.accent, fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
                        }
                    }
                    g.members.sortedWith(compareBy<io.github.za7ef.projectm.data.GroupMember>({ it.username != me }, { !it.admin }, { core.displayName(it.username).lowercase() })).forEach { m ->
                        Box {
                            Row(Modifier.fillMaxWidth().clickable(enabled = admin && m.username != me) { memberMenu = m.username }
                                .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Avatar(core, m.username, 40.dp)
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(if (m.username == me) "أنت" else core.displayName(m.username), fontSize = 16.sp, maxLines = 1)
                                    Text("@${m.username}", color = PM.secondary, fontSize = 13.sp, maxLines = 1)
                                }
                                if (m.admin) Text("مشرف", color = PM.secondary, fontSize = 13.sp)
                            }
                            DropdownMenu(memberMenu == m.username, { memberMenu = null }) {
                                DropdownMenuItem({ Text(if (m.admin) "إلغاء الإشراف" else "تعيين مشرفًا") }, { core.setAdmin(gid, m.username, !m.admin); memberMenu = null })
                                DropdownMenuItem({ Text("إزالة من المجموعة", color = PM.danger) }, { core.removeMember(gid, m.username); memberMenu = null })
                            }
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(24.dp))
                InfoCard {
                    if (!g.left) Text("مغادرة المجموعة", color = PM.danger, fontSize = 16.sp,
                        modifier = Modifier.fillMaxWidth().clickable { confirmLeave = true }.padding(16.dp))
                    else Text("حذف المحادثة", color = PM.danger, fontSize = 16.sp,
                        modifier = Modifier.fillMaxWidth().clickable { core.deleteChat(ChatID.group(gid)); onDeleted() }.padding(16.dp))
                }
            }
        }
        SoftTopBar("معلومات المجموعة", back = onDismiss)
    }
    if (adding) MemberPicker(core, "إضافة أعضاء", "إضافة", askName = false, exclude = g.members.map { it.username }.toSet(),
        max = GroupInfo.MAX_MEMBERS - g.members.size, onDone = { _, users -> core.addMembers(gid, users); adding = false }, onDismiss = { adding = false })
    if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false },
        title = { Text("مغادرة «${g.name}»؟") },
        text = { Text("لن تصلك رسائل المجموعة بعد المغادرة، وتبقى المحادثة للقراءة فقط.") },
        confirmButton = { TextButton({ core.leaveGroup(gid); confirmLeave = false }) { Text("مغادرة", color = PM.danger) } },
        dismissButton = { TextButton({ confirmLeave = false }) { Text("إلغاء") } })
}

@Composable
private fun ListInfoScreen(core: Core, id: String, onDismiss: () -> Unit, onDeleted: () -> Unit) {
    val lists by core.lists.collectAsStateWithLifecycle()
    val l = lists[id] ?: BroadcastList(id, "", emptyList())
    var editing by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    FullScreen(onDismiss) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp, bottom = 40.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    ChatAvatar(core, ChatID.list(id), 96.dp)
                    Text(l.name, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
                    Text("رسالة جماعية · ${l.members.size} مستلمين", color = PM.secondary, fontSize = 14.sp)
                    Text("تصل كل رسالة لكل مستلم في محادثة خاصة، ولا يرى المستلمون بعضهم.", color = PM.secondary, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                    TextButton({ editing = true }) { Text("تعديل الاسم والمستلمين") }
                }
            }
            item {
                InfoCard {
                    l.members.forEach { u ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(core, u, 40.dp)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(core.displayName(u), fontSize = 16.sp, maxLines = 1)
                                Text(if (core.isContact(u)) "@$u" else "@$u · ليس جهة اتصال", color = PM.secondary, fontSize = 13.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(24.dp))
                InfoCard {
                    Text("حذف القائمة", color = PM.danger, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().clickable { confirmDelete = true }.padding(16.dp))
                }
            }
        }
        SoftTopBar("معلومات القائمة", back = onDismiss)
    }
    if (editing) MemberPicker(core, "تعديل القائمة", "حفظ", askName = true, initialName = l.name, initial = l.members.toSet(),
        max = BroadcastList.MAX_MEMBERS, onDone = { name, users -> core.updateList(id, name, users); editing = false }, onDismiss = { editing = false })
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
        title = { Text("حذف «${l.name}»؟") },
        text = { Text("تُحذف القائمة ومحادثتها من هذا الهاتف. الرسائل التي وصلت للمستلمين تبقى عندهم.") },
        confirmButton = { TextButton({ core.deleteChat(ChatID.list(id)); confirmDelete = false; onDeleted() }) { Text("حذف", color = PM.danger) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("إلغاء") } })
}
