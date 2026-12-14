// Copyright © 2026 za7ef
// 1.8: games UI, a port of iOS Games/GameViews.swift: the picker from «+», the card in the chat, the full-screen game.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.*
import io.github.za7ef.projectm.data.ChatID
import io.github.za7ef.projectm.data.ChatMessage

// MARK: picker («+» → «ألعاب»)

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun GamePickerSheet(core: Core, chat: String, onDismiss: () -> Unit) {
    androidx.compose.material3.ModalBottomSheet(onDismiss, containerColor = GlassSheet.color, shape = GlassSheet.shape) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(L.s(R.string.s0094), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.Center))
                Text(L.s(R.string.s0152), color = PM.accent, fontSize = 17.sp, modifier = Modifier.align(Alignment.CenterStart).clickable(onClick = onDismiss))
            }
            IOSCard {
                GameKind.entries.forEachIndexed { i, k ->
                    if (i > 0) Box(Modifier.padding(start = 76.dp).fillMaxWidth().height(0.5.dp).background(PM.separator))
                    Row(Modifier.fillMaxWidth().clickable { core.inviteGame(k, chat); onDismiss() }.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(PM.accent.copy(alpha = 0.35f)), contentAlignment = Alignment.Center) {
                            GameKindIcon(k, PM.text, 26.dp)
                        }
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(k.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                            Text(k.subtitle, fontSize = 13.sp, color = PM.secondary)
                        }
                    }
                }
            }
            IOSFooter(if (ChatID.gid(chat) == null) L.s(R.string.s0617)
                else L.s(R.string.s0618))
        }
    }
}

/** Our own drawings for the three games (# grid, 3×3 dots, a checkerboard). */
@Composable
fun GameKindIcon(k: GameKind, color: Color, size: androidx.compose.ui.unit.Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val s = w / 24f
        when (k) {
            GameKind.ttt -> {
                val st = Stroke(2.2f * s, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                for (x in listOf(9f, 15f)) drawLine(color, Offset(x * s, 3f * s), Offset((x - 1.5f) * s, 21f * s), st.width, st.cap)
                for (y in listOf(9f, 15f)) drawLine(color, Offset(3f * s, y * s), Offset(21f * s, y * s), st.width, st.cap)
            }
            GameKind.connect4 -> for (r in 0..2) for (c in 0..2) drawCircle(color, 2.6f * s, Offset((5f + c * 7f) * s, (5f + r * 7f) * s))
            GameKind.chess -> {
                drawRoundRect(color, Offset(3f * s, 3f * s), androidx.compose.ui.geometry.Size(18f * s, 18f * s),
                    androidx.compose.ui.geometry.CornerRadius(3f * s), style = Stroke(1.8f * s))
                for (r in 0..3) for (c in 0..3) if ((r + c) % 2 == 0)
                    drawRect(color, Offset((3f + c * 4.5f) * s, (3f + r * 4.5f) * s), androidx.compose.ui.geometry.Size(4.5f * s, 4.5f * s))
            }
        }
    }
}

// MARK: card in the chat

@Composable
fun GameCard(core: Core, chat: String, m: ChatMessage, color: Color) {
    val s = m.game ?: return
    val me = core.me.collectAsStateWithLifecycle().value ?: ""
    val name: (String) -> String = { core.displayName(it) }
    val line = when (s.phase) {
        GamePhase.invited -> if (s.inviter == me) s.invitee?.let { L.s(R.string.s0454, name(it)) } ?: L.s(R.string.s0457)
            else if (s.invitee == null || s.invitee == me) L.s(R.string.s0059, name(s.inviter)) else L.s(R.string.s0698, name(s.invitee!!))
        GamePhase.starting -> L.s(R.string.s0635)
        GamePhase.declined -> if (s.inviter == me) L.s(R.string.s0725) else L.s(R.string.s0715)
        GamePhase.cancelled -> L.s(R.string.s0108)
        GamePhase.active -> {
            val g = Rules.replay(s.kind, s.moves)
            if (g == null || g.turn >= s.players.size) "" else if (s.index(me) == null) L.s(R.string.s0050, name(s.players[0]), name(s.players.getOrElse(1) { "" }))
            else if (s.players[g.turn] == me) L.s(R.string.s0701) else L.s(R.string.s0700, name(s.players[g.turn]))
        }
        GamePhase.finished -> s.resultText(me, name) ?: L.s(R.string.s0444)
    }
    Column(Modifier.width(240.dp).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).glass(RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { GameKindIcon(s.kind, color, 24.dp) }
            Column(Modifier.padding(start = 10.dp)) {
                Text(s.kind.title, color = color, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(line, color = color.copy(alpha = 0.85f), fontSize = 13.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.phase == GamePhase.invited && s.inviter != me && (s.invitee == null || s.invitee == me)) {
                if (s.invitee == me) GameButton(L.s(R.string.s0714), false) { core.declineGame(s.id, chat) }
                GameButton(L.s(R.string.s0794), true) { core.acceptGame(s.id, chat) }
            } else if ((s.phase == GamePhase.invited || s.phase == GamePhase.starting) && s.inviter == me) {
                GameButton(L.s(R.string.s0158), false) { core.cancelGame(s.id, chat) }
            } else if (s.phase == GamePhase.active || s.phase == GamePhase.finished) {
                GameButton(if (s.phase == GamePhase.active) (if (s.index(me) != null) L.s(R.string.s0234) else L.s(R.string.s0476)) else L.s(R.string.s0757), true) { core.openGame.value = s.id to chat }
            }
        }
    }
}

@Composable
private fun GameButton(title: String, prominent: Boolean, onClick: () -> Unit) {
    Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(50)).then(if (prominent) Modifier.background(PM.accent) else Modifier.glass(RoundedCornerShape(50)))
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp))
}

// MARK: full-screen game

@Composable
fun GameScreen(core: Core, id: String, chat: String, onClose: () -> Unit) {
    val chats by core.chats.collectAsStateWithLifecycle()
    val me = core.me.collectAsStateWithLifecycle().value ?: ""
    val s = chats[chat]?.messages?.firstOrNull { it.id == id }?.game
    var confirmResign by remember { mutableStateOf(false) }
    LaunchedEffect(id) { core.syncGame(id, chat) }
    BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize().background(PM.bg)) {
        if (s == null) Text(L.s(R.string.s0364), color = PM.secondary, modifier = Modifier.align(Alignment.Center))
        else {
            val mine = s.index(me)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding().padding(top = 64.dp, bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                PlayersBar(core, s, me)
                val active = if (s.phase == GamePhase.active) mine else null
                val play: (String) -> Unit = { mv -> core.playGame(id, chat, mv) }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Box(Modifier.padding(horizontal = 12.dp)) {
                        when (s.kind) {
                            GameKind.ttt -> TicTacToeBoard(s.moves, active, play)
                            GameKind.connect4 -> ConnectFourBoard(s.moves, active, play)
                            GameKind.chess -> ChessBoard(s.moves, active, mine == 1, play)
                        }
                    }
                }
                if (s.phase == GamePhase.finished) {
                    Text(s.resultText(me) { core.displayName(it) } ?: L.s(R.string.s0444), fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.glass(RoundedCornerShape(50)).padding(horizontal = 18.dp, vertical = 10.dp))
                    if (mine != null) {
                        if (s.rematch == null) GameButton(L.s(R.string.s0901), true) { core.rematchGame(id, chat); onClose() }
                        else Text(L.s(R.string.s0104), fontSize = 13.sp, color = PM.secondary)
                    }
                }
            }
        }
        // toolbar: close on the leading side, title, «انسحاب» on the trailing side (iOS cancellation / primary placements)
        Box(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp).padding(horizontal = 16.dp)) {
            Box(Modifier.align(Alignment.CenterStart)) { GlassCircleButton(PMIcon.close, L.s(R.string.s0150), onClick = onClose) }
            Text(s?.kind?.title ?: "", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.Center))
            if (s != null && s.phase == GamePhase.active && s.index(me) != null)
                Text(L.s(R.string.s0449), color = PM.danger, fontSize = 17.sp, modifier = Modifier.align(Alignment.CenterEnd)
                    .glass(RoundedCornerShape(50)).clickable { confirmResign = true }.padding(horizontal = 16.dp, vertical = 11.dp))
        }
    }
    if (confirmResign) GlassAlertDialog(onDismissRequest = { confirmResign = false }, title = { Text(L.s(R.string.s0272)) },
        confirmButton = { TextButton({ core.resignGame(id, chat); confirmResign = false }) { Text(L.s(R.string.s0449), color = PM.danger) } },
        dismissButton = { TextButton({ confirmResign = false }) { Text(L.s(R.string.s0152)) } })
}

@Composable
private fun PlayersBar(core: Core, s: GameSession, me: String) {
    val turn = if (s.phase == GamePhase.active) Rules.replay(s.kind, s.moves)?.turn else null
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        s.players.forEachIndexed { i, u ->
            val active = turn == i
            Row(Modifier.weight(1f).clip(RoundedCornerShape(50)).then(if (active) Modifier.background(PM.accent.copy(alpha = 0.45f)) else Modifier.glass(RoundedCornerShape(50)))
                .padding(horizontal = 14.dp, vertical = 9.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                GameMark(s.kind, i)
                Text(if (u == me) L.s(R.string.s0099) else core.displayName(u), fontSize = 15.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
private fun GameMark(kind: GameKind, player: Int) {
    when (kind) {
        GameKind.ttt -> XO(player, PM.text, Modifier.size(18.dp))
        GameKind.connect4 -> Box(Modifier.size(20.dp).clip(CircleShape).background(if (player == 0) Color.Red else Color.Yellow))
        GameKind.chess -> Text(if (player == 0) "♔" else "♚", fontSize = 20.sp)
    }
}

@Composable
private fun XO(v: Int, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width; val st = w * 0.16f
        if (v == 0) {
            drawLine(color, Offset(w * 0.12f, w * 0.12f), Offset(w * 0.88f, w * 0.88f), st, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(color, Offset(w * 0.88f, w * 0.12f), Offset(w * 0.12f, w * 0.88f), st, androidx.compose.ui.graphics.StrokeCap.Round)
        } else drawCircle(color, w * 0.4f, center, style = Stroke(st))
    }
}

// MARK: boards

@Composable
private fun TicTacToeBoard(moves: List<String>, mine: Int?, play: (String) -> Unit) {
    val g = (Rules.replay(GameKind.ttt, moves) as? TicTacToe) ?: TicTacToe()
    val canPlay = mine != null && g.turn == mine && g.outcome == null
    Column(Modifier.widthIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (r in 0..2) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (c in 0..2) {
                val i = r * 3 + c
                Box(Modifier.weight(1f).aspectRatio(1f).glass(RoundedCornerShape(16.dp))
                    .clickable(enabled = canPlay && g.cells[i] < 0) { play(i.toString()) }, contentAlignment = Alignment.Center) {
                    if (g.cells[i] >= 0) XO(g.cells[i], if (g.line?.contains(i) == true) PM.accent else PM.text, Modifier.fillMaxSize(0.42f))
                }
            }
        }
    }
}

@Composable
private fun ConnectFourBoard(moves: List<String>, mine: Int?, play: (String) -> Unit) {
    val g = (Rules.replay(GameKind.connect4, moves) as? ConnectFour) ?: ConnectFour()
    val canPlay = mine != null && g.turn == mine && g.outcome == null
    Row(Modifier.widthIn(max = 420.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFF0A84FF).copy(alpha = 0.35f)).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (c in 0 until ConnectFour.COLS) {
            val full = g.grid[(ConnectFour.ROWS - 1) * ConnectFour.COLS + c] != -1
            Column(Modifier.weight(1f).clickable(enabled = canPlay && !full) { play(c.toString()) }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (r in (0 until ConnectFour.ROWS).reversed()) {
                    val i = r * ConnectFour.COLS + c; val v = g.grid[i]
                    val win = i in g.winCells; val last = g.last == i && g.winCells.isEmpty()
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape)
                        .background(if (v == 0) Color.Red else if (v == 1) Color.Yellow else Color.Black.copy(alpha = 0.25f))
                        .then(if (win) Modifier.border(3.dp, Color.White, CircleShape) else if (last) Modifier.border(1.5.dp, Color.White.copy(alpha = 0.6f), CircleShape) else Modifier))
                }
            }
        }
    }
}

private val GLYPH = mapOf(1 to "♟", 2 to "♞", 3 to "♝", 4 to "♜", 5 to "♛", 6 to "♚")

@Composable
private fun ChessBoard(moves: List<String>, mine: Int?, flipped: Boolean, play: (String) -> Unit) {
    val g = remember(moves) { (Rules.replay(GameKind.chess, moves) as? Chess) ?: Chess() }
    val canPlay = mine != null && g.turn == mine && g.outcome == null
    var selected by remember(moves) { mutableStateOf<Int?>(null) }
    var promoting by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val targets = remember(selected, moves) { selected?.let { s -> g.legal(s).map { it.to }.toSet() } ?: emptySet() }
    fun square(row: Int, col: Int) = if (flipped) row * 8 + (7 - col) else (7 - row) * 8 + col
    fun tap(sq: Int) {
        val sign = if (g.white) 1 else -1
        val s = selected
        val m = s?.let { from -> g.legal(from).firstOrNull { it.to == sq } }
        if (m != null) { if (m.promo != 0) { promoting = s to sq; return }; play(Chess.uci(m)); selected = null }
        else if (g.board[sq] * sign > 0) selected = if (selected == sq) null else sq
        else selected = null
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 480.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(10.dp))) {
            for (row in 0..7) Row {
                for (col in 0..7) {
                    val sq = square(row, col)
                    val light = (sq / 8 + sq % 8) % 2 == 1
                    val p = g.board[sq]
                    val last = g.lastMove?.let { it.first == sq || it.second == sq } ?: false
                    val checked = g.inCheck && kotlin.math.abs(p) == 6 && (p > 0) == g.white
                    Box(Modifier.weight(1f).aspectRatio(1f).background(if (light) Color(0.93f, 0.89f, 0.80f) else Color(0.46f, 0.59f, 0.40f))
                        .clickable(enabled = canPlay) { tap(sq) }, contentAlignment = Alignment.Center) {
                        if (last) Box(Modifier.fillMaxSize().background(Color.Yellow.copy(alpha = 0.35f)))
                        if (checked) Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color.Red, Color.Transparent))))
                        if (selected == sq) Box(Modifier.fillMaxSize().border(3.dp, PM.accent))
                        if (p != 0) Text(GLYPH[kotlin.math.abs(p)] ?: "", fontSize = 30.sp, color = if (p > 0) Color.White else Color.Black,
                            style = TextStyle(shadow = Shadow(if (p > 0) Color.Black.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.5f), blurRadius = 2f)))
                        if (sq in targets) Box(Modifier.fillMaxSize().padding(if (p == 0) 15.dp else 2.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.25f)))
                    }
                }
            }
        }
        Box(Modifier.height(40.dp), contentAlignment = Alignment.Center) {
            if (g.outcome == null && g.inCheck) CompositionLocalProvider(LocalLayoutDirection provides io.github.za7ef.projectm.core.L.dir) {
                Text(L.s(R.string.s0816), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clip(RoundedCornerShape(50))
                    .background(Color.Red.copy(alpha = 0.5f)).padding(horizontal = 14.dp, vertical = 6.dp))
            }
        }
    }
    promoting?.let { (a, b) ->
        GlassAlertDialog(onDismissRequest = { promoting = null }, title = { Text(L.s(R.string.s0489)) }, confirmButton = {
            Column {
                listOf(L.s(R.string.s1034) to "q", L.s(R.string.s0748) to "r", L.s(R.string.s0787) to "b", L.s(R.string.s0673) to "n").forEach { (t, c) ->
                    TextButton({ play(Chess.name(a) + Chess.name(b) + c); promoting = null; selected = null }) { Text(t) }
                }
                TextButton({ promoting = null }) { Text(L.s(R.string.s0152)) }
            }
        })
    }
}
