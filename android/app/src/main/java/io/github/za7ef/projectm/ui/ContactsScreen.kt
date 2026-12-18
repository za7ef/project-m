// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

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
            item {
                // 1.9.17: add by QR
                Row(verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.weight(1f)) { LargeTitle(Tab.contacts.title) }
                    Box(Modifier.padding(end = 16.dp, bottom = 10.dp)) { GlassCircleButton(PMIcon.qr, L.s(R.string.x073)) { core.showMyQR.value = true } }
                }
            }
            item {
                GlassSearchField(search, { v -> search = v.lowercase().replace(" ", ""); error = null; sentTo = null }, L.s(R.string.s0025),
                    Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
            }
            if (query.isNotEmpty()) item {
                ListCard(Modifier.padding(top = 12.dp)) {
                    val rowMod = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)
                    when {
                        query == me -> Text(L.s(R.string.s1017), color = PM.secondary, fontSize = 15.sp, modifier = rowMod)
                        query in state.contacts -> Text(L.s(R.string.s0023, query), color = Color(0xFF30D158), fontSize = 15.sp, modifier = rowMod)
                        query in state.outgoing || sentTo == query -> Text(L.s(R.string.s0587, query), color = PM.secondary, fontSize = 15.sp, modifier = rowMod)
                        query in state.incoming -> Text(L.s(R.string.s0796, query), color = PM.accent, fontSize = 15.sp,
                            modifier = Modifier.clickable { act(ContactAction.accept, query) }.then(rowMod))
                        query in state.blocked -> Text(L.s(R.string.s1020), color = PM.secondary, fontSize = 15.sp, modifier = rowMod)
                        queryValid -> Text(L.s(R.string.s0118, query), color = PM.accent, fontSize = 15.sp,
                            modifier = Modifier.clickable { val q = query; core.contact(ContactAction.request, q) { e -> if (e == null) sentTo = q else error = e } }.then(rowMod))
                        else -> Text(L.s(R.string.s0207), color = PM.secondary, fontSize = 15.sp, modifier = rowMod)
                    }
                }
                error?.let { Text(it, color = PM.danger, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 36.dp, vertical = 6.dp)) }
            }
            if (state.incoming.isNotEmpty()) {
                item { SectionTitle(L.s(R.string.s0754)) }
                item {
                    ListCard {
                        state.incoming.forEachIndexed { i, u ->
                            if (i > 0) RowHairline(68.dp)
                            PersonRow(core, u, "@$u", null) {
                                PillButton(L.s(R.string.s0714), prominent = false) { act(ContactAction.reject, u) }
                                Spacer(Modifier.width(8.dp))
                                PillButton(L.s(R.string.s0794), prominent = true) { act(ContactAction.accept, u) }
                            }
                        }
                    }
                }
            }
            item { SectionTitle(L.s(R.string.s0646)) }
            item {
                ListCard {
                    val list = filtered(state.contacts.sortedBy { core.displayName(it).lowercase() })
                    list.forEachIndexed { i, u ->
                        if (i > 0) RowHairline(68.dp)
                        Box {
                            PersonRow(core, u, "@$u" + (core.profile(u)?.status?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                                onClick = { openChat(u) }, onLongClick = { menuFor = u }, chevron = true) {}
                            GlassMenu(menuFor == u, { menuFor = null }, alignLeft = false, preferAbove = false, items = listOf(
                                GlassMenuItem(L.s(R.string.s0125), PMIcon.trash, danger = true) { act(ContactAction.remove, u) },
                                GlassMenuItem(L.s(R.string.s0674), PMIcon.lock, danger = true) { confirmBlock = u }))
                        }
                    }
                    if (state.contacts.isEmpty()) Text(L.s(R.string.s0174), color = PM.secondary, fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
                }
            }
            if (state.outgoing.isNotEmpty()) {
                item { SectionTitle(L.s(R.string.s0752)) }
                item {
                    ListCard {
                        state.outgoing.forEachIndexed { i, u ->
                            if (i > 0) RowHairline(68.dp)
                            PersonRow(core, u, L.s(R.string.s0456), null, title = "@$u") { PillButton(L.s(R.string.s0152), prominent = false) { act(ContactAction.cancel, u) } }
                        }
                    }
                }
            }
            if (state.blocked.isNotEmpty()) {
                item { SectionTitle(L.s(R.string.s0373)) }
                item {
                    ListCard {
                        state.blocked.forEachIndexed { i, u ->
                            if (i > 0) RowHairline(16.dp)
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("@$u", fontSize = 16.sp, modifier = Modifier.weight(1f))
                                PillButton(L.s(R.string.s0157), prominent = false) { act(ContactAction.unblock, u) }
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
            title = { Text(L.s(R.string.s0677, u)) },
            text = { Text(L.s(R.string.s0620)) },
            confirmButton = { TextButton({ act(ContactAction.block, u); confirmBlock = null }) { Text(L.s(R.string.s0674), color = PM.danger) } },
            dismissButton = { TextButton({ confirmBlock = null }) { Text(L.s(R.string.s0152)) } })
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
