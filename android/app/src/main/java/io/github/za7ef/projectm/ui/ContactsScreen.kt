// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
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
    var adding by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val report: (String?) -> Unit = { err -> if (err != null) Toast.makeText(ctx, err, Toast.LENGTH_LONG).show() }
    LaunchedEffect(Unit) { core.reloadContacts() }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = tabListPadding()) {
            item { LargeTitle(Tab.contacts.title) }
            if (state.incoming.isNotEmpty()) {
                item { SectionTitle("طلبات الإضافة") }
                items(state.incoming, key = { "in-$it" }) { u ->
                    PersonRow(core, u, sub = "يريد إضافتك") {
                        TextButton({ core.contact(ContactAction.accept, u, report) }) { Text("قبول") }
                        TextButton({ core.contact(ContactAction.reject, u, report) }) { Text("رفض", color = PM.secondary) }
                    }
                }
            }
            item { SectionTitle("جهات الاتصال") }
            if (state.contacts.isEmpty()) item {
                Text("لا توجد جهات اتصال. اضغط «+» وأضف معرّف الشخص (@).", color = PM.secondary, modifier = Modifier.padding(20.dp))
            }
            items(state.contacts.sortedBy { core.displayName(it).lowercase() }, key = { "c-$it" }) { u ->
                PersonRow(core, u, sub = core.profile(u)?.status?.takeIf { it.isNotBlank() } ?: "@$u",
                    onClick = { openChat(u) }) {
                    IconButton({ manage = u }) { Icon(Icons.Filled.MoreVert, "خيارات") }
                }
            }
            if (state.outgoing.isNotEmpty()) {
                item { SectionTitle("طلبات مرسلة") }
                items(state.outgoing, key = { "out-$it" }) { u ->
                    PersonRow(core, u, sub = "بانتظار القبول") {
                        TextButton({ core.contact(ContactAction.cancel, u, report) }) { Text("إلغاء", color = PM.secondary) }
                    }
                }
            }
            if (state.blocked.isNotEmpty()) {
                item { SectionTitle("المحظورون") }
                items(state.blocked, key = { "b-$it" }) { u ->
                    PersonRow(core, u, sub = "محظور") {
                        TextButton({ core.contact(ContactAction.unblock, u, report) }) { Text("إلغاء الحظر") }
                    }
                }
            }
        }
        SoftTopBar("", actions = { GlassCircleButton(PMIcon.plus, "إضافة", tint = PM.accent) { adding = true } })
    }

    if (adding) {
        var handle by remember { mutableStateOf("") }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { adding = false },
            title = { Text("إضافة جهة اتصال") },
            text = {
                Column {
                    OutlinedTextField(handle, { handle = it.trim().lowercase().removePrefix("@") }, singleLine = true,
                        label = { Text("المعرّف @") }, shape = RoundedCornerShape(14.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false))
                    err?.let { Text(it, color = PM.danger, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
                    Text("يصل الطلب باسم المستخدم فقط، وتبدأ المراسلة بعد قبوله.", color = PM.secondary, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {
                TextButton({ core.contact(ContactAction.request, handle) { e -> if (e == null) adding = false else err = e } },
                    enabled = Core.HANDLE_RE.matches(handle)) { Text("إرسال الطلب") }
            },
            dismissButton = { TextButton({ adding = false }) { Text("إلغاء") } })
    }

    manage?.let { u ->
        var confirm by remember { mutableStateOf<ContactAction?>(null) }
        AlertDialog(onDismissRequest = { manage = null },
            title = { Text(core.displayName(u)) },
            text = { Text("@$u", color = PM.secondary) },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    TextButton({ openChat(u); manage = null }) { Text("مراسلة") }
                    TextButton({ confirm = ContactAction.remove }) { Text("إزالة من جهات الاتصال", color = PM.danger) }
                    TextButton({ confirm = ContactAction.block }) { Text("حظر", color = PM.danger) }
                    TextButton({ manage = null }) { Text("إغلاق") }
                }
            })
        confirm?.let { a ->
            AlertDialog(onDismissRequest = { confirm = null },
                title = { Text(if (a == ContactAction.block) "حظر @$u؟" else "إزالة @$u؟") },
                text = { Text("لن يُبلَّغ بذلك، ولن يرى تحديثات ملفك الشخصي بعدها.", color = PM.secondary) },
                confirmButton = { TextButton({ core.contact(a, u, report); confirm = null; manage = null }) { Text("تأكيد", color = PM.danger) } },
                dismissButton = { TextButton({ confirm = null }) { Text("إلغاء") } })
        }
    }
}

@Composable
private fun PersonRow(core: Core, user: String, sub: String, onClick: (() -> Unit)? = null, trailing: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(core, user, 44.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(core.displayName(user), fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(sub, color = PM.secondary, fontSize = 13.sp, maxLines = 1)
        }
        trailing()
    }
}
