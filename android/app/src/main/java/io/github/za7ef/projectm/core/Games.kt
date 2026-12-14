// Copyright © 2026 za7ef
// 1.8: games inside chats, a 1:1 port of iOS Games/GameEngines.swift + the GameSession model.
// A game's state is always rebuilt by replaying its move list, so both phones validate every move the same way.
// Wire and storage shapes match iOS exactly (PROTOCOL.md §Games), so Android ↔ iOS games work both ways.
package io.github.za7ef.projectm.core

import io.github.za7ef.projectm.R

import kotlinx.serialization.json.*

enum class GameKind(val title: String, val subtitle: String) {
    ttt(L.s(R.string.s0151), L.s(R.string.s0632)),
    connect4(L.s(R.string.s0083), L.s(R.string.s0086)),
    chess(L.s(R.string.s0738), L.s(R.string.s0356));
    companion object { fun of(s: String?) = entries.firstOrNull { it.name == s } }
}

enum class GamePhase { invited, starting, active, finished, declined, cancelled }

data class GameSession(
    val id: String,
    val kind: GameKind,
    val inviter: String,
    val invitee: String?,
    val players: List<String>,
    val phase: GamePhase,
    val moves: List<String> = emptyList(),
    val resigned: String? = null,
    val rematch: String? = null,
) {
    fun index(u: String?): Int? = players.indexOf(u).takeIf { it >= 0 }

    fun resultText(me: String, name: (String) -> String): String? {
        resigned?.let { return if (it == me) L.s(R.string.s0450) else L.s(R.string.s0047, name(it)) }
        if (phase != GamePhase.finished && phase != GamePhase.active) return null
        val o = Rules.replay(kind, moves)?.outcome ?: return null
        val w = o.winner
        if (w == null || w >= players.size) return o.reason
        return (if (players[w] == me) L.s(R.string.s0782) else L.s(R.string.s0053, name(players[w]))) + " · " + o.reason
    }

    /** Swift Codable shape (enum raw values, optionals omitted). */
    fun toJson(): JsonObject = buildJsonObject {
        put("id", id); put("kind", kind.name); put("inviter", inviter)
        invitee?.let { put("invitee", it) }
        put("players", JsonArray(players.map(::JsonPrimitive))); put("phase", phase.name)
        put("moves", JsonArray(moves.map(::JsonPrimitive)))
        resigned?.let { put("resigned", it) }; rematch?.let { put("rematch", it) }
    }

    companion object {
        fun from(e: JsonElement?): GameSession? = runCatching {
            val o = e as? JsonObject ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun l(k: String) = (o[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            GameSession(s("id") ?: return null, GameKind.of(s("kind")) ?: return null, s("inviter") ?: return null, s("invitee"),
                l("players"), GamePhase.entries.firstOrNull { it.name == s("phase") } ?: return null, l("moves"), s("resigned"), s("rematch"))
        }.getOrNull()
    }
}

data class GameOutcome(val winner: Int?, val reason: String)

interface GameRules {
    val turn: Int
    val outcome: GameOutcome?
    fun play(move: String): Boolean
}

object Rules {
    fun replay(kind: GameKind, moves: List<String>): GameRules? {
        val g: GameRules = when (kind) { GameKind.ttt -> TicTacToe(); GameKind.connect4 -> ConnectFour(); GameKind.chess -> Chess() }
        for (m in moves) if (g.outcome != null || !g.play(m)) return null
        return g
    }
}

// MARK: إكس أو — move = cell "0"…"8"

class TicTacToe : GameRules {
    val cells = IntArray(9) { -1 }
    override var turn = 0
    override var outcome: GameOutcome? = null
    var line: List<Int>? = null

    companion object {
        val lines = listOf(listOf(0, 1, 2), listOf(3, 4, 5), listOf(6, 7, 8), listOf(0, 3, 6), listOf(1, 4, 7), listOf(2, 5, 8), listOf(0, 4, 8), listOf(2, 4, 6))
    }

    override fun play(move: String): Boolean {
        val i = move.toIntOrNull() ?: return false
        if (outcome != null || i !in 0..8 || cells[i] != -1) return false
        cells[i] = turn
        val l = lines.firstOrNull { ln -> ln.all { cells[it] == turn } }
        if (l != null) { line = l; outcome = GameOutcome(turn, L.s(R.string.s0631)) }
        else if (-1 !in cells) outcome = GameOutcome(null, L.s(R.string.s0499))
        turn = 1 - turn
        return true
    }
}

// MARK: أربعة بصف — 7 columns × 6 rows, move = column "0"…"6"

class ConnectFour : GameRules {
    companion object { const val COLS = 7; const val ROWS = 6 }
    val grid = IntArray(42) { -1 }   // index = row * 7 + col, row 0 = bottom
    override var turn = 0
    override var outcome: GameOutcome? = null
    var winCells: List<Int> = emptyList()
    var last: Int? = null

    fun at(r: Int, c: Int) = if (r in 0 until ROWS && c in 0 until COLS) grid[r * COLS + c] else -2

    override fun play(move: String): Boolean {
        val c = move.toIntOrNull() ?: return false
        if (outcome != null || c !in 0 until COLS) return false
        val r = (0 until ROWS).firstOrNull { grid[it * COLS + c] == -1 } ?: return false
        grid[r * COLS + c] = turn
        last = r * COLS + c
        for ((dr, dc) in listOf(0 to 1, 1 to 0, 1 to 1, 1 to -1)) {
            val run = mutableListOf(r * COLS + c)
            for (s in listOf(1, -1)) {
                var k = 1
                while (at(r + dr * k * s, c + dc * k * s) == turn) { run.add((r + dr * k * s) * COLS + c + dc * k * s); k++ }
            }
            if (run.size >= 4) { winCells = run; outcome = GameOutcome(turn, L.s(R.string.s0083)); break }
        }
        if (outcome == null && -1 !in grid) outcome = GameOutcome(null, L.s(R.string.s0500))
        turn = 1 - turn
        return true
    }
}

// MARK: شطرنج — full rules. Move = UCI ("e2e4", "e7e8q", castling as the king's move "e1g1").
// Board index = rank * 8 + file, a1 = 0. Pieces: + white, − black; 1 P, 2 N, 3 B, 4 R, 5 Q, 6 K.

class Chess private constructor(
    var board: IntArray, var white: Boolean, var castle: BooleanArray, var ep: Int?, var halfmove: Int,
    var seen: MutableMap<String, Int>, override var outcome: GameOutcome?, var lastMove: Pair<Int, Int>?,
) : GameRules {
    constructor() : this(START.copyOf(), true, booleanArrayOf(true, true, true, true), null, 0, mutableMapOf(), null, null) { seen[key] = 1 }

    fun copy() = Chess(board.copyOf(), white, castle.copyOf(), ep, halfmove, seen.toMutableMap(), outcome, lastMove)

    override val turn get() = if (white) 0 else 1

    data class Move(val from: Int, val to: Int, val promo: Int = 0)

    companion object {
        val START: IntArray = IntArray(64).also { b ->
            val back = intArrayOf(4, 2, 3, 5, 6, 3, 2, 4)
            for (f in 0 until 8) { b[f] = back[f]; b[8 + f] = 1; b[48 + f] = -1; b[56 + f] = -back[f] }
        }
        fun sq(s: String): Int? {
            if (s.length != 2) return null
            val f = s[0] - 'a'; val r = s[1] - '1'
            return if (f in 0..7 && r in 0..7) r * 8 + f else null
        }
        fun name(i: Int) = "${'a' + i % 8}${i / 8 + 1}"
        fun uci(m: Move) = name(m.from) + name(m.to) + (if (m.promo == 0) "" else listOf("", "", "n", "b", "r", "q")[m.promo])
        private val KNIGHT = listOf(1 to 2, 2 to 1, -1 to 2, -2 to 1, 1 to -2, 2 to -1, -1 to -2, -2 to -1)
        private val ALL8 = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1, 1 to 1, 1 to -1, -1 to 1, -1 to -1)
    }

    /** Same text as iOS so threefold repetition counts the same positions. */
    val key: String get() = board.joinToString(",") + "|$white|[${castle.joinToString(", ")}]|${ep ?: -1}"

    private fun piece(rr: Int, ff: Int): Int? = if (rr in 0..7 && ff in 0..7) board[rr * 8 + ff] else null

    fun attacked(s: Int, byWhite: Boolean): Boolean {
        val sign = if (byWhite) 1 else -1
        val r = s / 8; val f = s % 8
        val pr = r - sign
        for (df in listOf(-1, 1)) if (piece(pr, f + df) == sign * 1) return true
        for ((dr, df) in KNIGHT) if (piece(r + dr, f + df) == sign * 2) return true
        for (dr in -1..1) for (df in -1..1) if ((dr != 0 || df != 0) && piece(r + dr, f + df) == sign * 6) return true
        for ((dr, df) in ALL8) {
            val straight = dr == 0 || df == 0
            var k = 1
            while (true) {
                val p = piece(r + dr * k, f + df * k) ?: break
                if (p != 0) { if (p == sign * 5 || p == sign * (if (straight) 4 else 3)) return true; break }
                k++
            }
        }
        return false
    }

    fun king(isWhite: Boolean) = board.indexOf(if (isWhite) 6 else -6).let { if (it < 0) 0 else it }
    val inCheck get() = attacked(king(white), !white)

    fun pseudo(): List<Move> {
        val out = mutableListOf<Move>()
        val sign = if (white) 1 else -1
        for (s in 0 until 64) {
            val p = board[s] * sign
            if (p <= 0) continue
            val r = s / 8; val f = s % 8
            fun add(rr: Int, ff: Int): Boolean {
                if (rr !in 0..7 || ff !in 0..7) return false
                val t = rr * 8 + ff; val q = board[t] * sign
                if (q > 0) return false
                out.add(Move(s, t)); return q == 0
            }
            when (p) {
                1 -> {
                    val dir = sign; val startRank = if (white) 1 else 6; val lastRank = if (white) 7 else 0
                    fun pawn(t: Int) { if (t / 8 == lastRank) for (pr in listOf(5, 4, 3, 2)) out.add(Move(s, t, pr)) else out.add(Move(s, t)) }
                    val one = s + 8 * dir
                    if (one in 0..63 && board[one] == 0) {
                        pawn(one)
                        val two = s + 16 * dir
                        if (r == startRank && board[two] == 0) out.add(Move(s, two))
                    }
                    for (df in listOf(-1, 1)) if (f + df in 0..7) {
                        val t = (r + dir) * 8 + f + df
                        if (t !in 0..63) continue
                        if (board[t] * sign < 0 || t == ep) pawn(t)
                    }
                }
                2 -> for ((dr, df) in KNIGHT) add(r + dr, f + df)
                6 -> {
                    for (dr in -1..1) for (df in -1..1) if (dr != 0 || df != 0) add(r + dr, f + df)
                    val base = if (white) 0 else 56; val ci = if (white) 0 else 2
                    if (s == base + 4 && !attacked(s, !white)) {
                        if (castle[ci] && board[base + 5] == 0 && board[base + 6] == 0 && board[base + 7] == sign * 4 &&
                            !attacked(base + 5, !white) && !attacked(base + 6, !white)) out.add(Move(s, base + 6))
                        if (castle[ci + 1] && board[base + 3] == 0 && board[base + 2] == 0 && board[base + 1] == 0 && board[base] == sign * 4 &&
                            !attacked(base + 3, !white) && !attacked(base + 2, !white)) out.add(Move(s, base + 2))
                    }
                }
                else -> {
                    val dirs = when (p) { 3 -> listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1); 4 -> listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1); else -> ALL8 }
                    for ((dr, df) in dirs) { var k = 1; while (add(r + dr * k, f + df * k)) k++ }
                }
            }
        }
        return out
    }

    fun make(m: Move) {
        val p = board[m.from]; val sign = if (p > 0) 1 else -1
        val capture = board[m.to] != 0
        if (kotlin.math.abs(p) == 1 && m.to == ep && !capture) board[m.to - 8 * sign] = 0
        board[m.to] = if (m.promo != 0) m.promo * sign else p
        board[m.from] = 0
        if (kotlin.math.abs(p) == 6 && kotlin.math.abs(m.to - m.from) == 2) {
            if (m.to > m.from) { board[m.from + 1] = board[m.from + 3]; board[m.from + 3] = 0 }
            else { board[m.from - 1] = board[m.from - 4]; board[m.from - 4] = 0 }
        }
        for ((sq, i) in listOf(4 to 0, 4 to 1, 7 to 0, 0 to 1, 60 to 2, 60 to 3, 63 to 2, 56 to 3)) if (m.from == sq || m.to == sq) castle[i] = false
        ep = if (kotlin.math.abs(p) == 1 && kotlin.math.abs(m.to - m.from) == 16) (m.from + m.to) / 2 else null
        halfmove = if (kotlin.math.abs(p) == 1 || capture) 0 else halfmove + 1
        white = !white
        lastMove = m.from to m.to
    }

    fun legal(): List<Move> = pseudo().filter { m -> val c = copy(); c.make(m); !c.attacked(c.king(white), c.white) }
    fun legal(from: Int) = legal().filter { it.from == from }

    override fun play(move: String): Boolean {
        if (outcome != null || (move.length != 4 && move.length != 5)) return false
        val a = sq(move.substring(0, 2)) ?: return false
        val b = sq(move.substring(2, 4)) ?: return false
        val promo = if (move.length == 5) mapOf("n" to 2, "b" to 3, "r" to 4, "q" to 5)[move.substring(4)] ?: return false else 0
        val m = legal().firstOrNull { it == Move(a, b, promo) } ?: return false
        make(m)
        seen[key] = (seen[key] ?: 0) + 1
        settle()
        return true
    }

    private fun settle() {
        outcome = when {
            legal().isEmpty() -> if (inCheck) GameOutcome(if (white) 1 else 0, L.s(R.string.s0817)) else GameOutcome(null, L.s(R.string.s0504))
            halfmove >= 100 -> GameOutcome(null, L.s(R.string.s0502))
            (seen[key] ?: 0) >= 3 -> GameOutcome(null, L.s(R.string.s0501))
            insufficient -> GameOutcome(null, L.s(R.string.s0503))
            else -> null
        }
    }

    val insufficient: Boolean get() {
        val rest = board.withIndex().filter { it.value != 0 && kotlin.math.abs(it.value) != 6 }
        if (rest.isEmpty()) return true
        if (rest.size == 1 && kotlin.math.abs(rest[0].value) in listOf(2, 3)) return true
        if (rest.size == 2 && rest.all { kotlin.math.abs(it.value) == 3 } && rest[0].value != rest[1].value) {
            fun color(i: Int) = (i / 8 + i % 8) % 2
            return color(rest[0].index) == color(rest[1].index)
        }
        return false
    }
}

val io.github.za7ef.projectm.data.ChatMessage.game: GameSession? get() = GameSession.from(extra["game"])
