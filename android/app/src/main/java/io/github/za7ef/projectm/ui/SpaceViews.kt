// Copyright © 2026 za7ef
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
// 1.9.24 (iOS SpaceViews.swift): a group's voice chat as a space: a host, speakers, listeners who ask to speak,
// emoji reactions, and a small bar to keep listening while using the rest of the app.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.CallPhase
import io.github.za7ef.projectm.core.CallState
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.SpaceState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

private val spaceBg = Brush.verticalGradient(listOf(Color(0xFF3B2A6E), Color(0xFF1A1433), Color(0xFF0E0E12)))
private val REACTIONS = listOf("❤️", "😂", "👏", "🔥", "💯", "😮", "🙏", "👍")

/** Who may run the space: the host, or any admin of the group (co-hosts). */
private fun canHost(core: Core, gid: String, sp: SpaceState, me: String) =
    sp.host == me || core.groups.value[gid]?.isAdmin(me) == true

@Composable
fun SpaceOverlay(core: Core, s: CallState) {
    val gid = s.group ?: return
    if (s.minimized) {
        // inside this group's chat the bar is docked above the composer instead
        val open by core.visibleChat.collectAsStateWithLifecycle()
        if (open != io.github.za7ef.projectm.data.ChatID.group(gid)) SpaceBubble(core, s, gid)
        return
    }
    BackHandler { core.calls.setMinimized(true) }
    SpaceStage(core, s, gid)
}

// MARK: full screen

@Composable
private fun SpaceStage(core: Core, s: CallState, gid: String) {
    val ctx = LocalContext.current
    val me by core.me.collectAsStateWithLifecycle()
    val groups by core.groups.collectAsStateWithLifecycle()
    val mine = me ?: ""
    val sp = s.space ?: SpaceState()
    val host = canHost(core, gid, sp, mine)
    val speaker = sp.isSpeaker(mine)
    val ended = s.phase == CallPhase.ended
    var person by remember { mutableStateOf<String?>(null) }
    var showHands by remember { mutableStateOf(false) }
    var showReact by remember { mutableStateOf(false) }
    var confirmEnd by remember { mutableStateOf(false) }
    var inviteSeen by remember { mutableStateOf(false) }
    val callId = core.voiceChats.collectAsStateWithLifecycle().value[gid]?.get("callId")?.jsonPrimitive?.contentOrNull
    Box(Modifier.fillMaxSize().background(spaceBg).clickable(enabled = false) {}) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            // header: minimize, title with the live chip, end (hosts)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassCircleButton(PMIcon.chevronDown, L.s(R.string.sp_minimize), tint = Color.White, size = 40.dp) { core.calls.setMinimized(true) }
                Column(Modifier.weight(1f).padding(horizontal = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(groups[gid]?.name ?: L.s(R.string.vc_title), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (ended) Text(s.endedReason ?: "", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                        else { LiveChip(); Text("  " + L.s(R.string.sp_count, sp.members.size), color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp) }
                    }
                }
                if (host && !ended) Box(Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(PM.danger.copy(alpha = 0.9f))
                    .clickable { confirmEnd = true }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(L.s(R.string.sp_end_short), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                } else Spacer(Modifier.size(40.dp))
            }
            Row(Modifier.align(Alignment.CenterHorizontally).glass(RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.lock, Color.White.copy(alpha = 0.85f), Modifier.size(11.dp))
                Text(L.s(R.string.s0013), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
            }
            // the host invited us to speak
            if (!inviteSeen && mine in sp.invited && !speaker && !ended) {
                Column(Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).glass(RoundedCornerShape(20.dp)).padding(16.dp)) {
                    Text(L.s(R.string.sp_invited_title), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Pill(L.s(R.string.sp_accept), PM.accent, Modifier.weight(1f)) { core.spaceAction(gid, "speak") }
                        Pill(L.s(R.string.sp_later), Color.White.copy(alpha = 0.15f), Modifier.weight(1f)) { inviteSeen = true }
                    }
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
                SectionLabel(L.s(R.string.sp_speakers) + " · " + sp.speakers.size)
                PeopleGrid(core, sp.speakers, sp, mine, 68.dp) { u -> if (host && u != mine) person = u }
                Spacer(Modifier.height(20.dp))
                SectionLabel(L.s(R.string.sp_listeners) + " · " + sp.listeners.size)
                if (sp.listeners.isEmpty()) Text(L.s(R.string.vc_alone), color = Color.White.copy(alpha = 0.55f), fontSize = 14.sp, modifier = Modifier.padding(vertical = 8.dp))
                PeopleGrid(core, sp.listeners, sp, mine, 54.dp) { u -> if (host && u != mine) person = u }
            }
            // controls
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 18.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = 0.12f))
                    .clickable(enabled = !ended) { core.calls.hangUp() }.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                    Text(L.s(R.string.sp_leave), color = PM.danger, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.weight(1f))
                if (host && sp.hands.isNotEmpty()) SpaceButton(PMIcon.hand, L.s(R.string.sp_requests), badge = sp.hands.size) { showHands = true }
                SpaceButton(PMIcon.smile, L.s(R.string.sp_react)) { showReact = !showReact }
                AudioButton(core, s, large = false, enabled = !ended)
                if (speaker) {
                    val mutedByHost = mine in sp.muted
                    SpaceButton(if (s.muted) PMIcon.micSlash else PMIcon.mic, L.s(R.string.s0809), on = !s.muted, big = true) {
                        if (mutedByHost) core.spaceAction(gid, "unmute")
                        core.calls.setMuted(!s.muted)
                    }
                } else {
                    val raised = mine in sp.hands
                    SpaceButton(PMIcon.hand, if (raised) L.s(R.string.sp_lower) else L.s(R.string.sp_raise), on = raised, big = true) {
                        core.spaceAction(gid, "hand", kotlinx.serialization.json.buildJsonObject { put("up", JsonPrimitive(!raised)) })
                        if (!raised) Toast.makeText(ctx, L.s(R.string.sp_hand_sent), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        if (showReact) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp).glass(RoundedCornerShape(28.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            REACTIONS.forEach { e -> Text(e, fontSize = 28.sp, modifier = Modifier.clip(CircleShape).clickable {
                callId?.let { core.spaceReact(gid, it, e) }; showReact = false }.padding(6.dp)) }
        }
    }
    person?.let { u -> PersonSheet(core, gid, sp, u) { person = null } }
    if (showHands) HandsSheet(core, gid, sp) { showHands = false }
    if (confirmEnd) androidx.compose.material3.AlertDialog({ confirmEnd = false },
        confirmButton = { Text(L.s(R.string.sp_end_short), color = PM.danger, modifier = Modifier.clickable { confirmEnd = false; core.spaceAction(gid, "end") }.padding(12.dp)) },
        dismissButton = { Text(L.s(R.string.s0152), color = PM.accent, modifier = Modifier.clickable { confirmEnd = false }.padding(12.dp)) },
        title = { Text(L.s(R.string.sp_end_confirm)) }, containerColor = PM.surface)
}

@Composable
private fun SectionLabel(t: String) = Text(t, color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 10.dp))

@Composable
private fun PeopleGrid(core: Core, users: List<String>, sp: SpaceState, me: String, size: Dp, onTap: (String) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalArrangement = Arrangement.spacedBy(14.dp), maxItemsInEachRow = 4) {
        users.forEach { u -> SpaceAvatar(core, u, sp, me, size, Modifier.width(78.dp).clickable { onTap(u) }) }
        repeat((4 - users.size % 4) % 4) { Spacer(Modifier.width(78.dp)) }   // keeps the last row aligned
    }
}

@Composable
private fun SpaceAvatar(core: Core, u: String, sp: SpaceState, me: String, size: Dp, modifier: Modifier) {
    val talking = u in sp.speaking
    val pulse = rememberInfiniteTransition(label = "talk").animateFloat(1f, 1.08f, infiniteRepeatable(tween(450), RepeatMode.Reverse), label = "s")
    val reaction = sp.reactions.lastOrNull { it.user == u }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.scale(if (talking) pulse.value else 1f).border(3.dp, if (talking) PM.green else Color.Transparent, CircleShape).padding(4.dp)) {
                Avatar(core, u, size)
            }
            if (sp.isSpeaker(u) && u in sp.muted) Box(Modifier.align(Alignment.BottomEnd).size(22.dp).clip(CircleShape).background(PM.danger), contentAlignment = Alignment.Center) {
                Glyph(PMIcon.micSlash, Color.White, Modifier.size(12.dp)) }
            if (u in sp.hands) Box(Modifier.align(Alignment.TopEnd).size(24.dp).clip(CircleShape).background(PM.accent), contentAlignment = Alignment.Center) {
                Glyph(PMIcon.hand, Color.White, Modifier.size(14.dp)) }
            reaction?.let { r -> key(r.at) { FloatingEmoji(r.emoji) } }
        }
        Text(if (u == me) L.s(R.string.ac_you) else core.displayName(u), color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        val role = when { u == sp.host -> L.s(R.string.sp_host); sp.isSpeaker(u) -> L.s(R.string.sp_speaker); else -> null }
        role?.let { Text(it, color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, maxLines = 1) }
    }
}

@Composable
private fun FloatingEmoji(e: String) {
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) { t.animateTo(1f, tween(2400, easing = LinearOutSlowInEasing)) }
    Text(e, fontSize = 30.sp, modifier = Modifier.graphicsLayer { translationY = -120f * t.value; alpha = 1f - t.value * t.value; scaleX = 0.8f + t.value * 0.4f; scaleY = scaleX })
}

@Composable
private fun LiveChip() {
    val a = rememberInfiniteTransition(label = "live").animateFloat(0.45f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
    Row(Modifier.clip(RoundedCornerShape(50)).background(PM.danger).padding(horizontal = 7.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(6.dp).graphicsLayer { alpha = a.value }.clip(CircleShape).background(Color.White))
        Text(" " + L.s(R.string.sp_live), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SpaceButton(icon: PMIcon, desc: String, on: Boolean = false, big: Boolean = false, badge: Int = 0, onClick: () -> Unit) {
    Box(Modifier.padding(start = 8.dp)) {
        Box(Modifier.size(if (big) 56.dp else 46.dp).clip(CircleShape)
            .then(if (on) Modifier.background(PM.accent) else Modifier.glass(CircleShape)).clickable(onClick = onClick),
            contentAlignment = Alignment.Center) { Glyph(icon, Color.White, Modifier.size(if (big) 24.dp else 20.dp)) }
        if (badge > 0) Box(Modifier.align(Alignment.TopEnd).defaultMinSize(18.dp, 18.dp).clip(CircleShape).background(PM.danger).padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center) { Text(badge.toString(), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun Pill(t: String, bg: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.height(44.dp).clip(RoundedCornerShape(22.dp)).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(t, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

// MARK: host tools

@Composable
private fun PersonSheet(core: Core, gid: String, sp: SpaceState, u: String, onDismiss: () -> Unit) {
    fun act(a: String, role: String? = null) {
        core.spaceAction(gid, a, kotlinx.serialization.json.buildJsonObject {
            put("username", JsonPrimitive(u)); role?.let { put("role", JsonPrimitive(it)) } })
        onDismiss()
    }
    ModalBottomSheet(onDismiss, containerColor = GlassSheet.color, shape = GlassSheet.shape) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Avatar(core, u, 64.dp)
            Text(core.displayName(u), color = PM.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            Text(if (sp.isSpeaker(u)) L.s(R.string.sp_speaker) else L.s(R.string.sp_listener), color = PM.secondary, fontSize = 13.sp)
            Spacer(Modifier.height(14.dp))
            ListCard {
                if (!sp.isSpeaker(u)) {
                    IOSRow(if (u in sp.hands) L.s(R.string.sp_approve) else L.s(R.string.sp_invite), PMIcon.mic, color = PM.accent) { act("role", "speaker") }
                } else if (u != sp.host) {
                    if (u !in sp.muted) { IOSRow(L.s(R.string.sp_mute), PMIcon.micSlash, color = PM.text) { act("mute") }; RowHairline(52.dp) }
                    IOSRow(L.s(R.string.sp_make_listener), PMIcon.headphones, color = PM.text) { act("role", "listener") }
                }
                if (u != sp.host) { RowHairline(52.dp); IOSRow(L.s(R.string.sp_remove), PMIcon.personMinus, color = PM.danger) { act("remove") } }
            }
        }
    }
}

@Composable
private fun HandsSheet(core: Core, gid: String, sp: SpaceState, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismiss, containerColor = GlassSheet.color, shape = GlassSheet.shape) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 28.dp)) {
            Text(L.s(R.string.sp_requests), color = PM.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 12.dp))
            ListCard {
                sp.hands.forEachIndexed { i, u ->
                    if (i > 0) RowHairline(68.dp)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(core, u, 40.dp)
                        Text(core.displayName(u), color = PM.text, fontSize = 16.sp, maxLines = 1, modifier = Modifier.weight(1f).padding(start = 12.dp))
                        Box(Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).background(PM.accent).clickable {
                            core.spaceAction(gid, "role", kotlinx.serialization.json.buildJsonObject { put("username", JsonPrimitive(u)); put("role", JsonPrimitive("speaker")) })
                        }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                            Text(L.s(R.string.sp_approve), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

// MARK: minimized bar

@Composable
fun SpaceMiniBar(core: Core, s: CallState, gid: String, docked: Boolean = false) {
    val groups by core.groups.collectAsStateWithLifecycle()
    val me by core.me.collectAsStateWithLifecycle()
    val sp = s.space ?: SpaceState()
    val mine = me ?: ""
    Box(if (docked) Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 6.dp)
        else Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 86.dp, start = 12.dp, end = 12.dp), contentAlignment = Alignment.BottomCenter) {
        Row(Modifier.fillMaxWidth().height(if (docked) 52.dp else 60.dp).clip(RoundedCornerShape(30.dp)).background(Brush.horizontalGradient(listOf(Color(0xFF4B3690), Color(0xFF2A1F4A))))
            .clickable { core.calls.setMinimized(false) }.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box { sp.speakers.take(3).forEachIndexed { i, u ->
                Box(Modifier.padding(start = (i * 18).dp).border(2.dp, if (u in sp.speaking) PM.green else Color(0xFF2A1F4A), CircleShape)) { Avatar(core, u, 36.dp) } } }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(groups[gid]?.name ?: L.s(R.string.vc_title), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (s.phase == CallPhase.ended) Text(s.endedReason ?: "", color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp)
                    else { LiveChip(); Text("  " + L.s(R.string.sp_count, sp.members.size), color = Color.White.copy(alpha = 0.75f), fontSize = 12.sp) }
                }
            }
            if (sp.isSpeaker(mine)) Box(Modifier.size(40.dp).clip(CircleShape).background(if (s.muted) Color.White.copy(alpha = 0.15f) else PM.accent)
                .clickable { if (mine in sp.muted) core.spaceAction(gid, "unmute"); core.calls.setMuted(!s.muted) }, contentAlignment = Alignment.Center) {
                Glyph(if (s.muted) PMIcon.micSlash else PMIcon.mic, Color.White, Modifier.size(18.dp)) }
            Box(Modifier.padding(start = 8.dp).size(40.dp).clip(CircleShape).background(PM.danger).clickable { core.calls.hangUp() }, contentAlignment = Alignment.Center) {
                Glyph(PMIcon.close, Color.White, Modifier.size(16.dp)) }
        }
    }
}

// MARK: chats list

/** «مباشر» chip with the number of people, on a group's row while its space is live; tap joins. */
@Composable
fun SpaceLiveChip(core: Core, gid: String) {
    val vc by core.voiceChats.collectAsStateWithLifecycle()
    val o = vc[gid] ?: return
    if ((o["live"] as? JsonPrimitive)?.booleanOrNull != true) return
    val n = (o["members"] as? JsonArray)?.size ?: (o["count"] as? JsonPrimitive)?.intOrNull ?: 0
    val ctx = LocalContext.current
    val perm = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) core.calls.joinVoiceChat(gid, core.groups.value[gid]?.name ?: "")?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
    }
    val wave = rememberInfiniteTransition(label = "wave")
    Row(Modifier.padding(top = 4.dp).clip(RoundedCornerShape(50)).background(PM.accentSoft).clickable {
        if (core.calls.state.value?.group == gid) { core.calls.setMinimized(false); return@clickable }
        if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
            core.calls.joinVoiceChat(gid, core.groups.value[gid]?.name ?: "")?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
        else perm.launch(android.Manifest.permission.RECORD_AUDIO)
    }.padding(horizontal = 9.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        // small animated waveform
        Row(Modifier.height(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf(0, 180, 360).forEach { d ->
                val h by wave.animateFloat(0.35f, 1f, infiniteRepeatable(tween(420, delayMillis = d), RepeatMode.Reverse), label = "h$d")
                Box(Modifier.width(2.5.dp).fillMaxHeight(h).clip(RoundedCornerShape(2.dp)).background(PM.accent))
            }
        }
        Text("  " + L.s(R.string.sp_live) + " · " + L.s(R.string.sp_count, n), color = PM.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}


/** 1.9.29: outside the group's chat, a live voice group we're in floats as a draggable bubble (group avatar,
 *  speaking pulse, red live dot). It snaps to the nearest side edge, stays inside the safe area and keeps its spot. */
@Composable
fun SpaceBubble(core: Core, s: CallState, gid: String) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("space_bubble", android.content.Context.MODE_PRIVATE) }
    val sp = s.space ?: SpaceState()
    val talking = sp.speaking.isNotEmpty()
    val pulse by rememberInfiniteTransition(label = "b").animateFloat(1f, 1.12f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "p")
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp), contentAlignment = androidx.compose.ui.AbsoluteAlignment.TopLeft) {
        val dens = androidx.compose.ui.platform.LocalDensity.current
        val sizePx = with(dens) { 64.dp.toPx() }
        val maxX = (constraints.maxWidth - sizePx).coerceAtLeast(0f)
        val maxY = (constraints.maxHeight - sizePx).coerceAtLeast(0f)
        val x = remember { Animatable(if (prefs.getBoolean("left", false)) 0f else maxX) }
        val y = remember { Animatable(prefs.getFloat("y", 0.7f) * maxY) }
        Box(Modifier.absoluteOffset { androidx.compose.ui.unit.IntOffset(x.value.toInt(), y.value.toInt()) }.size(64.dp)
            .pointerInput(maxX, maxY) {
                detectDragGestures(onDragEnd = {
                    val left = x.value < maxX / 2
                    prefs.edit().putBoolean("left", left).putFloat("y", if (maxY > 0) y.value / maxY else 0f).apply()
                    scope.launch { x.animateTo(if (left) 0f else maxX, spring(dampingRatio = 0.7f)) }
                }) { ch, d -> ch.consume()
                    scope.launch { x.snapTo((x.value + d.x).coerceIn(0f, maxX)); y.snapTo((y.value + d.y).coerceIn(0f, maxY)) } }
            }
            .clickable { core.calls.setMinimized(false) }
            .semantics { contentDescription = L.s(R.string.vc_title) }, contentAlignment = Alignment.Center) {
            Box(Modifier.size(64.dp).scale(if (talking) pulse else 1f).border(3.dp, if (talking) PM.green else Color(0xFF4B3690), CircleShape))
            ChatAvatar(core, io.github.za7ef.projectm.data.ChatID.group(gid), 54.dp)
            Box(Modifier.align(Alignment.TopEnd).padding(4.dp).size(14.dp).clip(CircleShape).background(Color.White).padding(2.dp).clip(CircleShape).background(PM.danger))
        }
    }
}
