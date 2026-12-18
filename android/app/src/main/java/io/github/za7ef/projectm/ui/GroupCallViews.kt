// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
// 1.9.23 (iOS GroupCallViews.swift): calls with more people, adding people to a call, and group voice chats.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.CallPhase
import io.github.za7ef.projectm.core.CallState
import io.github.za7ef.projectm.core.Calls
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.MemberStatus
import io.github.za7ef.projectm.core.Participant

private val stageBg = Brush.verticalGradient(listOf(Color(0xFF2A1F4A), Color(0xFF0E0E12)))

/** Who is in a bigger call, as one line: «سارة، أحمد و٢ آخرين» style (names only, joined). */
private fun names(core: Core, s: CallState): String =
    s.participants.joinToString(if (L.rtl) "\u060C " else ", ") { core.displayName(it.user) }.ifEmpty { L.s(R.string.ac_waiting) }

/** Call with more people (or a group voice chat): a grid of everyone, with the same glass controls as a call. */
@Composable
fun GroupCallStage(core: Core, s: CallState, status: String, toggleCamera: () -> Unit) {
    var showPeople by remember { mutableStateOf(false) }
    var showAdd by remember { mutableStateOf(false) }
    val voiceChat = s.group != null
    val title = if (voiceChat) core.groups.collectAsStateWithLifecycle().value[s.group]?.name ?: L.s(R.string.vc_title) else names(core, s)
    Box(Modifier.fillMaxSize().background(stageBg).clickable(enabled = false) {}) {
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp)) {
            // header: participants on the leading side, title in the middle
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassCircleButton(PMIcon.contacts, L.s(R.string.ac_participants), tint = Color.White, size = 42.dp) { showPeople = true }
                Column(Modifier.weight(1f).padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (voiceChat) Row(verticalAlignment = Alignment.CenterVertically) {
                        Glyph(PMIcon.waveBubble, Color.White.copy(alpha = 0.85f), Modifier.size(14.dp))
                        Text(" " + L.s(R.string.vc_title), color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
                    }
                    Text(title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(status, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
                }
                if (!voiceChat) GlassCircleButton(PMIcon.personPlus, L.s(R.string.ac_add), tint = Color.White, size = 42.dp) { showAdd = true }
                else Spacer(Modifier.size(42.dp))
            }
            Row(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp).glass(RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.lock, Color.White.copy(alpha = 0.85f), Modifier.size(11.dp))
                Text(L.s(R.string.s0013), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
            }
            val tiles = s.participants.size + 1
            val cols = if (tiles <= 2) 1 else 2
            Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 14.dp)) {
                LazyVerticalGrid(GridCells.Fixed(cols), Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    item(key = "me") { SelfTile(core, s, tiles) }
                    items(s.participants, key = { it.side }) { p -> PersonTile(core, p, tiles) }
                }
                if (voiceChat && s.participants.isEmpty() && s.phase == CallPhase.active)
                    Text(L.s(R.string.vc_alone), color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
            }
            // controls
            val ended = s.phase == CallPhase.ended
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                Row(Modifier.fillMaxWidth().padding(bottom = 22.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    if (!voiceChat) {
                        StageButton(if (s.cameraOn) PMIcon.video else PMIcon.videoSlash, L.s(R.string.s0357), s.cameraOn, !ended && s.phase == CallPhase.active) { toggleCamera() }
                        if (s.cameraOn) StageButton(PMIcon.flipCamera, L.s(R.string.s0477), false, !ended) { core.calls.flipCamera() }
                    } else {
                        StageButton(PMIcon.bell, L.s(R.string.vc_notify), false, !ended) {
                            core.notifyVoiceChat(s.group!!); Toast.makeText(core.appContext, L.s(R.string.vc_notify), Toast.LENGTH_SHORT).show()
                        }
                    }
                    StageButton(PMIcon.mic, L.s(R.string.s0809), s.muted, !ended) { core.calls.setMuted(!s.muted) }
                    AudioButton(core, s, large = false, enabled = !ended)
                    Box(Modifier.size(58.dp).clip(CircleShape).background(PM.danger).clickable(enabled = !ended) { core.calls.hangUp() },
                        contentAlignment = Alignment.Center) {
                        Glyph(PMIcon.phone, Color.White, Modifier.size(24.dp).graphicsLayer { rotationZ = 135f })
                    }
                }
            }
        }
    }
    if (showPeople) ParticipantsSheet(core, s, onAdd = { showPeople = false; showAdd = true }) { showPeople = false }
    if (showAdd) AddPeopleSheet(core, s) { showAdd = false }
}

@Composable
private fun StageButton(icon: PMIcon, desc: String, on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(52.dp).alpha(if (enabled) 1f else 0.4f).clip(CircleShape)
        .then(if (on) Modifier.background(Color.White) else Modifier.glass(CircleShape))
        .clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Glyph(icon, if (on) Color.Black else Color.White, Modifier.size(22.dp))
    }
}

private fun tileHeight(tiles: Int) = when { tiles <= 2 -> 230.dp; tiles <= 4 -> 210.dp; else -> 150.dp }

@Composable
private fun TileFrame(tiles: Int, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().height(tileHeight(tiles)).clip(RoundedCornerShape(22.dp)).glass(RoundedCornerShape(22.dp)), content = content)
}

@Composable
private fun SelfTile(core: Core, s: CallState, tiles: Int) {
    val me by core.me.collectAsStateWithLifecycle()
    TileFrame(tiles) {
        if (s.cameraOn) LocalPreview(core, Modifier.fillMaxSize())
        else Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(core, me ?: "", if (tiles > 4) 54.dp else 76.dp)
        }
        TileLabel(L.s(R.string.ac_you) + if (s.muted) " · 🔇" else "", null)
    }
}

@Composable
private fun PersonTile(core: Core, p: Participant, tiles: Int) {
    TileFrame(tiles) {
        if (p.camera && p.status == MemberStatus.joined) TileVideo(core, p.side, Modifier.fillMaxSize())
        else Column(Modifier.align(Alignment.Center).alpha(if (p.status == MemberStatus.joined) 1f else 0.55f), horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(core, p.user, if (tiles > 4) 54.dp else 76.dp)
        }
        TileLabel(core.displayName(p.user), if (p.status == MemberStatus.calling) L.s(R.string.ac_calling) else null)
    }
}

@Composable
private fun BoxScope.TileLabel(name: String, sub: String?) {
    Column(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
        Text(name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            style = TextStyle(shadow = androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.6f), blurRadius = 10f)))
        sub?.let { Text(it, color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp) }
    }
}

/** One person's camera in the grid (filled, like a call's big video). */
@Composable
private fun TileVideo(core: Core, side: Int, modifier: Modifier) {
    AndroidView({ c -> TextureView(c).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            var surf: android.view.Surface? = null
            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                surf = android.view.Surface(st); core.calls.setTileSurface(side, surf)
            }
            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                core.calls.dropTileSurface(side, surf); surf?.release(); surf = null; return true
            }
            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
        }
    } }, modifier.background(Color.Black))
}

/** Everyone in the call and whether they are in or still ringing; «إضافة أشخاص» on top (not in a voice chat). */
@Composable
fun ParticipantsSheet(core: Core, s: CallState, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val me by core.me.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = GlassSheet.color, shape = GlassSheet.shape) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Text(L.s(R.string.ac_participants) + "  " + L.s(R.string.ac_count, s.participants.size + 1, Calls.MAX_PEOPLE),
                color = PM.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 12.dp))
            ListCard {
                if (s.group == null && s.phase != CallPhase.ended) {
                    Row(Modifier.fillMaxWidth().clickable(onClick = onAdd).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(PM.accentSoft), contentAlignment = Alignment.Center) {
                            Glyph(PMIcon.personPlus, PM.accent, Modifier.size(20.dp))
                        }
                        Text(L.s(R.string.ac_add), color = PM.accent, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 12.dp))
                    }
                    RowHairline(68.dp)
                }
                PersonRow(core, me ?: "", L.s(R.string.ac_you), L.s(R.string.ac_in))
                s.participants.forEach { p ->
                    RowHairline(68.dp)
                    PersonRow(core, p.user, core.displayName(p.user), if (p.status == MemberStatus.joined) L.s(R.string.ac_in) else L.s(R.string.ac_calling))
                }
            }
        }
    }
}

@Composable
private fun PersonRow(core: Core, user: String, name: String, status: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(core, user, 40.dp)
        Text(name, color = PM.text, fontSize = 16.sp, modifier = Modifier.weight(1f).padding(start = 12.dp), maxLines = 1)
        Text(status, color = PM.secondary, fontSize = 13.sp)
    }
}

/** Contact picker: search, chosen people as chips, a counter against the limit, «إضافة إلى المكالمة». */
@Composable
fun AddPeopleSheet(core: Core, s: CallState, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val contacts by core.contacts.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf("") }
    val picked = remember { mutableStateListOf<String>() }
    val inCall = s.participants.map { it.user }.toSet()
    val room = Calls.MAX_PEOPLE - 1 - s.participants.size
    val list = contacts.contacts.filter { it !in inCall }
        .filter { q.isBlank() || core.displayName(it).contains(q, true) || it.contains(q, true) }
        .sortedBy { core.displayName(it).lowercase() }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = GlassSheet.color, shape = GlassSheet.shape) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L.s(R.string.ac_add), color = PM.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(L.s(R.string.ac_count, picked.size + s.participants.size + 1, Calls.MAX_PEOPLE), color = PM.secondary, fontSize = 14.sp)
            }
            Row(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(PM.surface2).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.search, PM.secondary, Modifier.size(16.dp))
                Box(Modifier.weight(1f).padding(start = 8.dp)) {
                    if (q.isEmpty()) Text(L.s(R.string.ac_search), color = PM.secondary, fontSize = 16.sp)
                    BasicTextField(q, { q = it }, singleLine = true, textStyle = TextStyle(color = PM.text, fontSize = 16.sp), cursorBrush = SolidColor(PM.accent), modifier = Modifier.fillMaxWidth())
                }
            }
            if (picked.isNotEmpty()) LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(picked.toList(), key = { it }) { u ->
                    Column(Modifier.width(60.dp).clickable { picked.remove(u) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box { Avatar(core, u, 48.dp)
                            Box(Modifier.align(Alignment.TopEnd).size(18.dp).clip(CircleShape).background(PM.surface2), contentAlignment = Alignment.Center) {
                                Glyph(PMIcon.close, PM.text, Modifier.size(10.dp)) } }
                        Text(core.displayName(u), color = PM.text, fontSize = 11.sp, maxLines = 1, textAlign = TextAlign.Center)
                    }
                }
            }
            LazyColumn(Modifier.weight(1f).padding(top = 10.dp)) {
                items(list, key = { it }) { u ->
                    val on = u in picked
                    Row(Modifier.fillMaxWidth().clickable {
                        if (on) picked.remove(u) else if (picked.size < room) picked.add(u)
                        else Toast.makeText(ctx, L.s(R.string.vc_full, Calls.MAX_PEOPLE), Toast.LENGTH_SHORT).show()
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(core, u, 44.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(core.displayName(u), color = PM.text, fontSize = 16.sp, maxLines = 1)
                            Text("@$u", color = PM.secondary, fontSize = 13.sp, maxLines = 1)
                        }
                        Box(Modifier.size(24.dp).clip(CircleShape).then(if (on) Modifier.background(PM.accent) else Modifier.border(1.5.dp, PM.tertiary, CircleShape)),
                            contentAlignment = Alignment.Center) { if (on) Glyph(PMIcon.check, Color.White, Modifier.size(14.dp)) }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 14.dp).height(50.dp).clip(RoundedCornerShape(25.dp))
                .background(if (picked.isEmpty()) PM.accent.copy(alpha = 0.4f) else PM.accent)
                .clickable(enabled = picked.isNotEmpty()) {
                    for (u in picked) core.calls.addPerson(u)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
                    onDismiss()
                }, contentAlignment = Alignment.Center) {
                Text(L.s(R.string.ac_add_to_call), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

// MARK: group voice chat

/** Header button of a group chat: opens the start/join sheet; tinted when a voice chat is live. */
@Composable
fun VoiceChatButton(core: Core, gid: String) {
    val groups by core.groups.collectAsStateWithLifecycle()
    val vc by core.voiceChats.collectAsStateWithLifecycle()
    val g = groups[gid] ?: return
    if (g.left || g.voiceOff) return
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(gid) { core.refreshVoice(gid) }
    val live = vc[gid]?.get("live")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content == "true" } == true
    val callSt by core.calls.state.collectAsStateWithLifecycle()
    val inside = callSt?.group == gid
    if (live && !inside) {
        // 1.9.28: a live voice group we're not in: a gently pulsing red «LIVE» pill; tap joins as a listener
        val ctx = LocalContext.current
        val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) core.calls.joinVoiceChat(gid, g.name)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
            else Toast.makeText(ctx, L.s(R.string.s0218), Toast.LENGTH_LONG).show()
        }
        val a by rememberInfiniteTransition(label = "live").animateFloat(0.55f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "a")
        Box(Modifier.height(30.dp).clip(RoundedCornerShape(8.dp)).background(PM.danger.copy(alpha = a)).clickable {
            if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                core.calls.joinVoiceChat(gid, g.name)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
            else perm.launch(android.Manifest.permission.RECORD_AUDIO)
        }.semantics { contentDescription = L.s(R.string.vc_title) }.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
            Text("LIVE", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)
        }
        return
    }
    GlassCircleButton(PMIcon.waveBubble, L.s(R.string.vc_title), tint = if (live) PM.green else PM.accent, size = 40.dp) { if (inside) core.calls.setMinimized(false) else open = true }
    if (open) VoiceChatSheet(core, gid) { open = false }
}

@Composable
fun VoiceChatSheet(core: Core, gid: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val groups by core.groups.collectAsStateWithLifecycle()
    val vc by core.voiceChats.collectAsStateWithLifecycle()
    val g = groups[gid] ?: return
    val st = vc[gid]
    val live = (st?.get("live") as? kotlinx.serialization.json.JsonPrimitive)?.content == "true"
    val inside = (st?.get("members") as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } ?: emptyList()
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) { core.calls.joinVoiceChat(gid, g.name)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }; onDismiss() }
        else Toast.makeText(ctx, L.s(R.string.s0218), Toast.LENGTH_LONG).show()
    }
    ModalBottomSheet(onDismiss, containerColor = GlassSheet.color, shape = GlassSheet.shape) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(g.name, color = PM.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(L.s(R.string.vc_members, g.members.size), color = PM.secondary, fontSize = 13.sp)
            Box(Modifier.padding(vertical = 22.dp).size(110.dp).clip(CircleShape)
                .background(Brush.linearGradient(listOf(PM.accent, PM.accent.copy(alpha = 0.55f)))), contentAlignment = Alignment.Center) {
                Glyph(PMIcon.waveBubble, Color.White, Modifier.size(54.dp))
            }
            if (live) {
                Text(L.s(R.string.vc_live, inside.size), color = PM.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    inside.take(6).forEach { u -> Box(Modifier.border(2.dp, PM.surface, CircleShape)) { Avatar(core, u, 36.dp) } }
                }
            } else {
                Text(L.s(R.string.vc_start_title), color = PM.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                Text(L.s(R.string.vc_start_sub), color = PM.secondary, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
            }
            Box(Modifier.padding(top = 24.dp).fillMaxWidth().height(50.dp).clip(RoundedCornerShape(25.dp)).background(PM.accent).clickable {
                if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    core.calls.joinVoiceChat(gid, g.name)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }; onDismiss()
                } else perm.launch(android.Manifest.permission.RECORD_AUDIO)
            }, contentAlignment = Alignment.Center) {
                Text(if (live) L.s(R.string.vc_join) else L.s(R.string.vc_start), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
