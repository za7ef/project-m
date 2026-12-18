// Copyright © 2026 za7ef
// 1.8: exact copy of iOS ContactInfoView (tap the chat header): big avatar, name, @handle (tap copies),
// voice / video / search circles, media, encryption, clear / block / remove.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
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

@Composable
fun ContactInfoScreen(core: Core, peer: String, onDismiss: () -> Unit, onCall: (Boolean) -> Unit, onSearch: () -> Unit,
                      onEncryption: () -> Unit, onReset: () -> Unit, onCleared: () -> Unit) {
    val ctx = LocalContext.current
    val chats by core.chats.collectAsStateWithLifecycle()
    val profiles by core.profiles.collectAsStateWithLifecycle()
    val connected by core.connected.collectAsStateWithLifecycle()
    val presence by core.presence.collectAsStateWithLifecycle()
    var copied by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var sub by remember { mutableStateOf<String?>(null) }
    var lockError by remember { mutableStateOf<String?>(null) }
    val conv = chats[peer]
    val media = mediaCount(conv?.messages)
    val contact = core.isContact(peer)
    val canCall = contact && connected
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(1500); copied = false } }
    FullScreen(onDismiss) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 64.dp, bottom = listBottomPadding())) {
            item {
                Column(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    profiles[peer]?.status?.takeIf { it.isNotBlank() }?.let {
                        Text(it, fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 3,
                            modifier = Modifier.padding(bottom = 14.dp).glass(RoundedCornerShape(22.dp)).padding(horizontal = 16.dp, vertical = 10.dp))
                    }
                    Avatar(core, peer, 150.dp)
                    Text(core.displayName(peer), fontSize = 28.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp))
                    Text(if (copied) L.s(R.string.s0594) else "@$peer", fontSize = 17.sp, fontWeight = FontWeight.Medium, color = PM.secondary,
                        style = TextStyle(textDirection = TextDirection.Ltr), modifier = Modifier.padding(top = 4.dp).clickable {
                            ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("handle", "@$peer"))
                            copied = true
                        })
                    core.presenceText(peer).takeIf { presence.isNotEmpty() && it.isNotEmpty() }?.let { Text(it, color = PM.secondary, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp)) }
                    Row(Modifier.fillMaxWidth().padding(top = 18.dp, start = 16.dp, end = 16.dp)) {
                        CircleAction(L.s(R.string.s0975), PMIcon.phone, canCall, Modifier.weight(1f)) { onDismiss(); onCall(false) }
                        CircleAction(L.s(R.string.s0979), PMIcon.video, canCall, Modifier.weight(1f)) { onDismiss(); onCall(true) }
                        CircleAction(L.s(R.string.s0459), PMIcon.search, true, Modifier.weight(1f)) { onDismiss(); onSearch() }
                    }
                }
            }
            item {
                val starred = conv?.messages?.count { core.isStarred(it) } ?: 0
                IOSCard {
                    IOSRow(L.s(R.string.s1036), PMIcon.photo, value = if (media == 0) L.s(R.string.s0847) else "$media", chevron = true) { sub = "media" }
                    IOSRow(L.s(R.string.s0999), PMIcon.star, value = if (starred == 0) L.s(R.string.s0858) else "$starred", chevron = true) { sub = "starred" }
                }
                IOSCard {
                    IOSRow(L.s(R.string.s0255), PMIcon.bell, value = if (core.isMuted(peer)) L.s(R.string.s0985) else null, chevron = true) { sub = "mute" }
                    IOSRow(L.s(R.string.s0731), PMIcon.palette, chevron = true) { sub = "theme" }
                    IOSRow(L.s(R.string.s0684), PMIcon.save, value = when (core.saveMedia(peer)) { "always" -> L.s(R.string.s0693); "never" -> L.s(R.string.s0078); else -> L.s(R.string.s0270) }, chevron = true) { sub = "save" }
                }
            }
            item {
                IOSCard {
                    // 1.8 (iOS 2.8 privacy section): disappearing, chat lock, restricted, then encryption
                    if (io.github.za7ef.projectm.data.ChatID.isDirect(peer)) {
                        IOSRow(L.s(R.string.s0330), PMIcon.hourglass, value = Core.DisappearTimer.title(core.disappear(peer)), chevron = true) { sub = "disappear" }
                        Column(Modifier.fillMaxWidth()) {
                            IOSRow(L.s(R.string.s0803), PMIcon.lock, toggle = core.isLocked(peer), onToggle = { on ->
                                lockError = null
                                AppLock.authenticate(ctx, if (on) L.s(R.string.s0803) else L.s(R.string.s0161)) { ok ->
                                    if (ok) { core.setLocked(peer, on); if (on) onDismiss() } else lockError = L.s(R.string.s0873)
                                }
                            })
                            Text(lockError ?: L.s(R.string.s0235), fontSize = 12.sp, color = if (lockError == null) PM.secondary else PM.danger,
                                modifier = Modifier.padding(start = 62.dp, end = 20.dp, bottom = 10.dp).offset(y = (-6).dp))
                        }
                        IOSRow(L.s(R.string.s0697), PMIcon.eyeSlash, value = if (core.isRestricted(peer)) L.s(R.string.s0969) else L.s(R.string.s0908), chevron = true) { sub = "restricted" }
                    }
                    // 1.9.14 «ترجمة تلقائية»: this phone only, into this phone's language; nothing is sent to the other side
                    var autoTr by remember(peer) { mutableStateOf(core.tools.isAuto(peer)) }
                    IOSRow(L.s(R.string.x037), PMIcon.textFormat, toggle = autoTr, onToggle = { autoTr = it; core.tools.setAuto(peer, it) })
                    Column(Modifier.fillMaxWidth().clickable { sub = "enc" }.padding(horizontal = 20.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) { Glyph(PMIcon.lock, PM.accent, Modifier.size(24.dp)) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(L.s(R.string.s0288), fontSize = 17.sp)
                                Text(if (core.isVerified(peer)) L.s(R.string.s0591) else L.s(R.string.s0332), fontSize = 12.sp, color = PM.secondary)
                            }
                            Glyph(PMIcon.chevronSmall, PM.tertiary, Modifier.size(14.dp))
                        }
                    }
                }
            }
            item {
                IOSCard {
                    IOSRow(L.s(R.string.s0937), PMIcon.trash, color = PM.danger, iconColor = PM.danger) { confirm = "clear" }
                    if (contact) {
                        IOSRow(L.s(R.string.s0676, core.displayName(peer)), PMIcon.hand, color = PM.danger, iconColor = PM.danger) { confirm = "block" }
                        IOSRow(L.s(R.string.s0665), PMIcon.personMinus, color = PM.danger, iconColor = PM.danger) { confirm = "remove" }
                    }
                    // 1.8: report this account to the developer (sealed to the developer's key)
                    IOSRow(io.github.za7ef.projectm.core.SupportText.reportUser + " @$peer", PMIcon.megaphone, color = PM.danger, iconColor = PM.danger) { sub = "report" }
                }
            }
        }
        SoftTopBar(L.s(R.string.s0959), back = onDismiss)
        // sub-pages slide over the info page (iOS NavigationLink)
        when (sub) {
            "media" -> MediaLinksDocsPage(core, peer) { sub = null }
            "wallpaper" -> Box(Modifier.fillMaxSize().background(PM.bg)) { WallpaperPage(core, peer) { sub = "theme" } }
            "starred" -> Box(Modifier.fillMaxSize().background(PM.bg)) { StarredPage(core, peer) { sub = null } }
            "save" -> Box(Modifier.fillMaxSize().background(PM.bg)) { SaveMediaPage(core, peer) { sub = null } }
            "mute" -> Box(Modifier.fillMaxSize().background(PM.bg)) { MutePage(core, peer) { sub = null } }
            "theme" -> Box(Modifier.fillMaxSize().background(PM.bg)) { ChatThemePage(core, peer, onWallpaper = { sub = "wallpaper" }) { sub = null } }
            "disappear" -> Box(Modifier.fillMaxSize().background(PM.bg)) { DisappearingPage(core, peer) { sub = null } }
            "restricted" -> Box(Modifier.fillMaxSize().background(PM.bg)) { RestrictedPage(core, peer) { sub = null } }
            "report" -> Box(Modifier.fillMaxSize().background(PM.bg)) { ReportFormPage(core, "user", peer) { sub = null } }
            "enc" -> Box(Modifier.fillMaxSize().background(PM.bg)) { EncryptionPage(core, peer, { sub = null }, onReset = { sub = null; onReset() }) }
        }
        if (sub != null) androidx.activity.compose.BackHandler { sub = null }
    }
    confirm?.let { c ->
        GlassAlertDialog(onDismissRequest = { confirm = null },
            title = { Text(when (c) { "clear" -> L.s(R.string.s0941); "block" -> L.s(R.string.s0675, peer); else -> L.s(R.string.s0654, peer) }) },
            text = { if (c != "clear") Text(if (c == "block") L.s(R.string.s0884) else L.s(R.string.s0883)) },
            confirmButton = {
                TextButton({
                    confirm = null
                    when (c) {
                        "clear" -> { core.clearChat(peer); onCleared() }
                        "block" -> core.contact(Core.ContactAction.block, peer) { e -> if (e != null) Toast.makeText(ctx, e, Toast.LENGTH_SHORT).show() else onDismiss() }
                        else -> core.contact(Core.ContactAction.remove, peer) { e -> if (e != null) Toast.makeText(ctx, e, Toast.LENGTH_SHORT).show() else onDismiss() }
                    }
                }) { Text(when (c) { "clear" -> L.s(R.string.s0937); "block" -> L.s(R.string.s0674); else -> L.s(R.string.s0665) }, color = PM.danger) }
            },
            dismissButton = { TextButton({ confirm = null }) { Text(L.s(R.string.s0152)) } })
    }
}

@Composable
private fun CircleAction(title: String, icon: PMIcon, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.alpha(if (enabled) 1f else 0.4f).clickable(enabled = enabled, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(66.dp, 52.dp).glass(RoundedCornerShape(50)), contentAlignment = Alignment.Center) { Glyph(icon, PM.text, Modifier.size(22.dp)) }
        Text(title, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
    }
}
