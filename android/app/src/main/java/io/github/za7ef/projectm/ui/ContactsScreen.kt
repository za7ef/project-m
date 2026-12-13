// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.Core.ContactAction

@Composable
fun ContactsScreen(core: Core, openChat: (String) -> Unit) {
    val state by core.contacts.collectAsStateWithLifecycle()
    val me by core.me.collectAsStateWithLifecycle()
    var search by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var sentTo by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var confirmBlock by remember { mutableStateOf<String?>(null) }
    val act: (ContactAction, String) -> Unit = { a, u -> core.contact(a, u) { e -> error = e } }
    // a leading @ is accepted: «@deathgun» and «deathgun» search the same user
    val query = search.trim().lowercase().removePrefix("@")
    val queryValid = Core.HANDLE_RE.matches(query)
    fun filtered(l: List<String>) = if (query.isEmpty()) l else l.filter { it.contains(query) || core.displayName(it).contains(query, ignoreCase = true) }
    LaunchedEffect(Unit) { core.reloadContacts() }

    // iOS ContactsView: searchable «@اسم_المستخدم» drives the add section; insetGrouped sections, no toolbar buttons
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = tabListPadding()) {
            item { LargeTitle(Tab.contacts.title) }
            item {
                GlassSearchField(search, { v -> search = v.lowercase().replace(" ", ""); error = null; sentTo = null }, "@اسم_المستخدم",
                    Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
            }
            if (query.isNotEmpty()) item {
                ListCard(Modifier.padding(top = 12.dp)) {
                    val rowMod = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)
                    when {
                        query == me -> Text("هذا اسم حسابك.", color = PM.secondary, fontSize = 15.sp, modifier = rowMod)
                        query in state.contacts -> Text("@$query ضمن جهات الاتصال", color = Color(0xFF30D158), fontSize = 15.sp, modifier = rowMod)
                        query in state.outgoing || sentTo == query -> Text("تم إرسال الطلب إلى @$query", color = PM.secondary, fontSize = 15.sp, modifier = rowMod)
                        query in state.incoming -> Text("قبول طلب @$query", color = PM.accent, fontSize = 15.sp,
                            modifier = Modifier.clickable { act(ContactAction.accept, query) }.then(rowMod))
                        query in state.blocked -> Text("هذا المستخدم محظور.", color = PM.secondary, fontSize = 15.sp, modifier = rowMod)
                        queryValid -> Text("إرسال طلب إضافة إلى $query", color = PM.accent, fontSize = 15.sp,
                            modifier = Modifier.clickable { val q = query; core.contact(ContactAction.request, q) { e -> if (e == null) sentTo = q else error = e } }.then(rowMod))
                        else -> Text("اسم المستخدم من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _", color = PM.secondary, fontSize = 15.sp, modifier = rowMod)
                    }
                }
                error?.let { Text(it, color = PM.danger, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 36.dp, vertical = 6.dp)) }
            }
            if (state.incoming.isNotEmpty()) {
                item { SectionTitle("طلبات واردة") }
                item {
                    ListCard {
                        state.incoming.forEachIndexed { i, u ->
                            if (i > 0) RowHairline(68.dp)
                            PersonRow(core, u, "@$u", null) {
                                PillButton("رفض", prominent = false) { act(ContactAction.reject, u) }
                                Spacer(Modifier.width(8.dp))
                                PillButton("قبول", prominent = true) { act(ContactAction.accept, u) }
                            }
                        }
                    }
                }
            }
            item { SectionTitle("جهات الاتصال") }
            item {
                ListCard {
                    val list = filtered(state.contacts.sortedBy { core.displayName(it).lowercase() })
                    list.forEachIndexed { i, u ->
                        if (i > 0) RowHairline(68.dp)
                        Box {
                            PersonRow(core, u, "@$u" + (core.profile(u)?.status?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                                onClick = { openChat(u) }, onLongClick = { menuFor = u }, chevron = true) {}
                            GlassMenu(menuFor == u, { menuFor = null }, alignLeft = false, preferAbove = false, items = listOf(
                                GlassMenuItem("إزالة", PMIcon.trash, danger = true) { act(ContactAction.remove, u) },
                                GlassMenuItem("حظر", PMIcon.lock, danger = true) { confirmBlock = u }))
                        }
                    }
                    if (state.contacts.isEmpty()) Text("ابحث باسم المستخدم في الأعلى لإرسال طلب إضافة.", color = PM.secondary, fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
                }
            }
            if (state.outgoing.isNotEmpty()) {
                item { SectionTitle("طلبات مرسلة") }
                item {
                    ListCard {
                        state.outgoing.forEachIndexed { i, u ->
                            if (i > 0) RowHairline(68.dp)
                            PersonRow(core, u, "بانتظار القبول", null, title = "@$u") { PillButton("إلغاء", prominent = false) { act(ContactAction.cancel, u) } }
                        }
                    }
                }
            }
            if (state.blocked.isNotEmpty()) {
                item { SectionTitle("المحظورون") }
                item {
                    ListCard {
                        state.blocked.forEachIndexed { i, u ->
                            if (i > 0) RowHairline(16.dp)
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("@$u", fontSize = 16.sp, modifier = Modifier.weight(1f))
                                PillButton("إلغاء الحظر", prominent = false) { act(ContactAction.unblock, u) }
                            }
                        }
                    }
                }
            }
        }
        SoftTopBar("")
    }

    confirmBlock?.let { u ->
        GlassAlertDialog(onDismissRequest = { confirmBlock = null },
            title = { Text("حظر $u؟") },
            text = { Text("تُزال جهة الاتصال، ولن تصلك منه طلبات أو رسائل، ولن يُبلَّغ بالحظر.") },
            confirmButton = { TextButton({ act(ContactAction.block, u); confirmBlock = null }) { Text("حظر", color = PM.danger) } },
            dismissButton = { TextButton({ confirmBlock = null }) { Text("إلغاء") } })
    }
}

/** iOS .glass / .glassProminent capsule button. */
@Composable
fun PillButton(label: String, prominent: Boolean, onClick: () -> Unit) {
    Box(Modifier.height(34.dp).then(if (prominent) Modifier.clip(RoundedCornerShape(50)).background(PM.accent) else Modifier.glass(RoundedCornerShape(50)))
        .clickable(onClick = onClick).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (prominent) Color.White else PM.accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun PersonRow(core: Core, user: String, sub: String, onClick: (() -> Unit)?, onLongClick: (() -> Unit)? = null,
                      title: String? = null, chevron: Boolean = false, trailing: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick) else Modifier)
        .padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(core, user, 40.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title ?: core.displayName(user), fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1)
            Text(sub, color = PM.secondary, fontSize = 12.sp, maxLines = 1)
        }
        trailing()
        if (chevron) Glyph(PMIcon.chevronSmall, PM.tertiary, Modifier.size(13.dp))
    }
}
