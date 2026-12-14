// Copyright © 2026 za7ef
// 2.7 games: pure rule engines. A game's state is always rebuilt by replaying its move list, so both phones
// validate every move the same way and a game resumes exactly after the app is reopened.
import Foundation

enum GameKind: String, Codable, CaseIterable, Identifiable {
    case ttt, connect4, chess
    var id: String { rawValue }
    var title: String {
        switch self {
        case .ttt: return String(localized: "إكس أو")
        case .connect4: return String(localized: "أربعة بصف")
        case .chess: return String(localized: "شطرنج")
        }
    }
    var icon: String {
        switch self {
        case .ttt: return "number"
        case .connect4: return "circle.grid.3x3.fill"
        case .chess: return "checkerboard.rectangle"
        }
    }
}

/// How a finished position ended. `winner` is 0 (first player) or 1 (second); nil = draw.
struct GameOutcome: Equatable {
    var winner: Int?
    var reason: String
}

/// The common face of every engine. Player 0 always moves first.
protocol GameRules {
    var turn: Int { get }
    var outcome: GameOutcome? { get }
    /// Applies a move in wire form; returns false (and changes nothing) if it is illegal.
    mutating func play(_ move: String) -> Bool
}

enum Rules {
    static func replay(_ kind: GameKind, _ moves: [String]) -> (any GameRules)? {
        var g: any GameRules
        switch kind {
        case .ttt: g = TicTacToe()
        case .connect4: g = ConnectFour()
        case .chess: g = Chess()
        }
        for m in moves {
            guard g.outcome == nil, g.play(m) else { return nil }
        }
        return g
    }
}

// MARK: إكس أو — move = cell "0"…"8"

struct TicTacToe: GameRules {
    var cells = [Int](repeating: -1, count: 9)   // -1 empty, 0 = X, 1 = O
    var turn = 0
    var outcome: GameOutcome?
    var line: [Int]?

    static let lines = [[0, 1, 2], [3, 4, 5], [6, 7, 8], [0, 3, 6], [1, 4, 7], [2, 5, 8], [0, 4, 8], [2, 4, 6]]

    mutating func play(_ move: String) -> Bool {
        guard outcome == nil, let i = Int(move), (0..<9).contains(i), cells[i] == -1 else { return false }
        cells[i] = turn
        if let l = Self.lines.first(where: { $0.allSatisfy { cells[$0] == turn } }) {
            line = l
            outcome = GameOutcome(winner: turn, reason: String(localized: "ثلاثة في خط"))
        } else if !cells.contains(-1) {
            outcome = GameOutcome(winner: nil, reason: String(localized: "تعادل"))
        }
        turn = 1 - turn
        return true
    }
}

// MARK: أربعة بصف — 7 columns × 6 rows, move = column "0"…"6"

struct ConnectFour: GameRules {
    static let cols = 7, rows = 6
    var grid = [Int](repeating: -1, count: 42)   // index = row * 7 + col, row 0 = bottom
    var turn = 0
    var outcome: GameOutcome?
    var winCells: [Int] = []
    var last: Int?

    func at(_ r: Int, _ c: Int) -> Int { (0..<Self.rows).contains(r) && (0..<Self.cols).contains(c) ? grid[r * Self.cols + c] : -2 }

    mutating func play(_ move: String) -> Bool {
        guard outcome == nil, let c = Int(move), (0..<Self.cols).contains(c),
              let r = (0..<Self.rows).first(where: { grid[$0 * Self.cols + c] == -1 }) else { return false }
        grid[r * Self.cols + c] = turn
        last = r * Self.cols + c
        for (dr, dc) in [(0, 1), (1, 0), (1, 1), (1, -1)] {
            var run = [r * Self.cols + c]
            for s in [1, -1] {
                var k = 1
                while at(r + dr * k * s, c + dc * k * s) == turn { run.append((r + dr * k * s) * Self.cols + c + dc * k * s); k += 1 }
            }
            if run.count >= 4 { winCells = run; outcome = GameOutcome(winner: turn, reason: String(localized: "أربعة بصف")); break }
        }
        if outcome == nil, !grid.contains(-1) { outcome = GameOutcome(winner: nil, reason: String(localized: "تعادل: امتلأت اللوحة")) }
        turn = 1 - turn
        return true
    }
}

// MARK: شطرنج — full rules. Move = UCI ("e2e4", "e7e8q", castling as the king's move "e1g1").
// Board index = rank * 8 + file, a1 = 0, h8 = 63. Pieces: + white, − black; 1 P, 2 N, 3 B, 4 R, 5 Q, 6 K.

struct Chess: GameRules {
    var board: [Int] = Chess.start
    var white = true                     // side to move
    var castle = [true, true, true, true] // white O-O, white O-O-O, black O-O, black O-O-O
    var ep: Int?                         // en-passant target square
    var halfmove = 0
    var seen: [String: Int] = [:]        // repetition counts
    var outcome: GameOutcome?
    var lastMove: (Int, Int)?

    var turn: Int { white ? 0 : 1 }

    static let start: [Int] = {
        var b = [Int](repeating: 0, count: 64)
        let back = [4, 2, 3, 5, 6, 3, 2, 4]
        for f in 0..<8 { b[f] = back[f]; b[8 + f] = 1; b[48 + f] = -1; b[56 + f] = -back[f] }
        return b
    }()

    init() { seen[key] = 1 }

    /// Position setup from FEN (used by tests).
    init?(fen: String) {
        let f = fen.split(separator: " ")
        guard f.count >= 4 else { return nil }
        board = [Int](repeating: 0, count: 64)
        let map: [Character: Int] = ["p": 1, "n": 2, "b": 3, "r": 4, "q": 5, "k": 6]
        var r = 7, c = 0
        for ch in f[0] {
            if ch == "/" { r -= 1; c = 0 }
            else if let n = ch.wholeNumberValue { c += n }
            else if let v = map[Character(ch.lowercased())], r >= 0, c < 8 { board[r * 8 + c] = ch.isUppercase ? v : -v; c += 1 }
            else { return nil }
        }
        white = f[1] == "w"
        castle = [f[2].contains("K"), f[2].contains("Q"), f[2].contains("k"), f[2].contains("q")]
        ep = f[3] == "-" ? nil : Self.sq(f[3])
        seen[key] = 1
    }

    func perft(_ depth: Int) -> Int {
        if depth == 0 { return 1 }
        var n = 0
        for m in legal() { var c = self; c.make(m); n += c.perft(depth - 1) }
        return n
    }

    var key: String { board.map(String.init).joined(separator: ",") + "|\(white)|\(castle)|\(ep ?? -1)" }

    struct Move: Equatable { var from: Int; var to: Int; var promo: Int = 0 }

    static func sq(_ s: Substring) -> Int? {
        guard s.count == 2, let f = s.first?.asciiValue, let r = s.last?.asciiValue,
              (97...104).contains(f), (49...56).contains(r) else { return nil }
        return Int(r - 49) * 8 + Int(f - 97)
    }
    static func name(_ i: Int) -> String { String(UnicodeScalar(UInt8(97 + i % 8))) + String(i / 8 + 1) }
    static func uci(_ m: Move) -> String {
        name(m.from) + name(m.to) + (m.promo == 0 ? "" : ["", "", "n", "b", "r", "q"][m.promo])
    }

    // MARK: attacks and move generation

    /// Is square `s` attacked by the side `byWhite`?
    func attacked(_ s: Int, byWhite: Bool) -> Bool {
        let sign = byWhite ? 1 : -1
        let r = s / 8, f = s % 8
        func piece(_ rr: Int, _ ff: Int) -> Int? { (0..<8).contains(rr) && (0..<8).contains(ff) ? board[rr * 8 + ff] : nil }
        // pawns attack forward diagonally, so look one rank "behind" from the attacker's view
        let pr = r - sign
        for df in [-1, 1] where piece(pr, f + df) == sign * 1 { return true }
        for (dr, df) in [(1, 2), (2, 1), (-1, 2), (-2, 1), (1, -2), (2, -1), (-1, -2), (-2, -1)] where piece(r + dr, f + df) == sign * 2 { return true }
        for dr in -1...1 { for df in -1...1 where (dr, df) != (0, 0) && piece(r + dr, f + df) == sign * 6 { return true } }
        for (dr, df) in [(1, 0), (-1, 0), (0, 1), (0, -1), (1, 1), (1, -1), (-1, 1), (-1, -1)] {
            let straight = dr == 0 || df == 0
            var k = 1
            while let p = piece(r + dr * k, f + df * k) {
                if p != 0 {
                    if p == sign * 5 || p == sign * (straight ? 4 : 3) { return true }
                    break
                }
                k += 1
            }
        }
        return false
    }

    func king(_ isWhite: Bool) -> Int { board.firstIndex(of: isWhite ? 6 : -6) ?? 0 }
    var inCheck: Bool { attacked(king(white), byWhite: !white) }

    func pseudo() -> [Move] {
        var out: [Move] = []
        let sign = white ? 1 : -1
        for s in 0..<64 {
            let p = board[s] * sign
            guard p > 0 else { continue }
            let r = s / 8, f = s % 8
            func add(_ rr: Int, _ ff: Int) -> Bool {   // returns true if the ray may continue
                guard (0..<8).contains(rr), (0..<8).contains(ff) else { return false }
                let t = rr * 8 + ff, q = board[t] * sign
                if q > 0 { return false }
                out.append(Move(from: s, to: t))
                return q == 0
            }
            switch p {
            case 1:
                let dir = sign, startRank = white ? 1 : 6, lastRank = white ? 7 : 0
                func pawn(_ t: Int) {
                    if t / 8 == lastRank { for pr in [5, 4, 3, 2] { out.append(Move(from: s, to: t, promo: pr)) } }
                    else { out.append(Move(from: s, to: t)) }
                }
                let one = s + 8 * dir
                if (0..<64).contains(one), board[one] == 0 {
                    pawn(one)
                    let two = s + 16 * dir
                    if r == startRank, board[two] == 0 { out.append(Move(from: s, to: two)) }
                }
                for df in [-1, 1] where (0..<8).contains(f + df) {
                    let t = (r + dir) * 8 + f + df
                    guard (0..<64).contains(t) else { continue }
                    if board[t] * sign < 0 || t == ep { pawn(t) }
                }
            case 2:
                for (dr, df) in [(1, 2), (2, 1), (-1, 2), (-2, 1), (1, -2), (2, -1), (-1, -2), (-2, -1)] { _ = add(r + dr, f + df) }
            case 6:
                for dr in -1...1 { for df in -1...1 where (dr, df) != (0, 0) { _ = add(r + dr, f + df) } }
                // castling: rights kept, squares between empty, king not in, through or into check
                let base = white ? 0 : 56, ci = white ? 0 : 2
                if s == base + 4, !attacked(s, byWhite: !white) {
                    if castle[ci], board[base + 5] == 0, board[base + 6] == 0, board[base + 7] == sign * 4,
                       !attacked(base + 5, byWhite: !white), !attacked(base + 6, byWhite: !white) {
                        out.append(Move(from: s, to: base + 6))
                    }
                    if castle[ci + 1], board[base + 3] == 0, board[base + 2] == 0, board[base + 1] == 0, board[base] == sign * 4,
                       !attacked(base + 3, byWhite: !white), !attacked(base + 2, byWhite: !white) {
                        out.append(Move(from: s, to: base + 2))
                    }
                }
            default:
                let dirs: [(Int, Int)] = p == 3 ? [(1, 1), (1, -1), (-1, 1), (-1, -1)]
                    : p == 4 ? [(1, 0), (-1, 0), (0, 1), (0, -1)]
                    : [(1, 0), (-1, 0), (0, 1), (0, -1), (1, 1), (1, -1), (-1, 1), (-1, -1)]
                for (dr, df) in dirs {
                    var k = 1
                    while add(r + dr * k, f + df * k) { k += 1 }
                }
            }
        }
        return out
    }

    /// Applies a move without checking legality.
    mutating func make(_ m: Move) {
        let p = board[m.from], sign = p > 0 ? 1 : -1
        let capture = board[m.to] != 0
        // en passant capture removes the pawn behind the target
        if abs(p) == 1, m.to == ep, !capture { board[m.to - 8 * sign] = 0 }
        board[m.to] = m.promo != 0 ? m.promo * sign : p
        board[m.from] = 0
        // castling moves the rook too
        if abs(p) == 6, abs(m.to - m.from) == 2 {
            if m.to > m.from { board[m.from + 1] = board[m.from + 3]; board[m.from + 3] = 0 }
            else { board[m.from - 1] = board[m.from - 4]; board[m.from - 4] = 0 }
        }
        // rights are lost when the king or a rook moves, or a rook is captured on its square
        for (sq, i) in [(4, 0), (4, 1), (7, 0), (0, 1), (60, 2), (60, 3), (63, 2), (56, 3)] where m.from == sq || m.to == sq { castle[i] = false }
        ep = abs(p) == 1 && abs(m.to - m.from) == 16 ? (m.from + m.to) / 2 : nil
        halfmove = abs(p) == 1 || capture ? 0 : halfmove + 1
        white.toggle()
        lastMove = (m.from, m.to)
    }

    func legal() -> [Move] {
        pseudo().filter { m in
            var c = self
            c.make(m)
            return !c.attacked(c.king(white), byWhite: c.white)
        }
    }

    func legal(from s: Int) -> [Move] { legal().filter { $0.from == s } }

    mutating func play(_ move: String) -> Bool {
        guard outcome == nil, move.count == 4 || move.count == 5,
              let a = Self.sq(move.prefix(2)), let b = Self.sq(move.dropFirst(2).prefix(2)) else { return false }
        let promo = move.count == 5 ? (["n": 2, "b": 3, "r": 4, "q": 5][String(move.suffix(1))] ?? -1) : 0
        guard promo >= 0, let m = legal().first(where: { $0 == Move(from: a, to: b, promo: promo) }) else { return false }
        make(m)
        seen[key, default: 0] += 1
        settle()
        return true
    }

    /// Checkmate, stalemate, and the automatic draws.
    mutating func settle() {
        if legal().isEmpty {
            outcome = inCheck ? GameOutcome(winner: white ? 1 : 0, reason: String(localized: "كش مات")) : GameOutcome(winner: nil, reason: String(localized: "تعادل: لا حركات (ستيل ميت)"))
        } else if halfmove >= 100 {
            outcome = GameOutcome(winner: nil, reason: String(localized: "تعادل: قاعدة الخمسين نقلة"))
        } else if (seen[key] ?? 0) >= 3 {
            outcome = GameOutcome(winner: nil, reason: String(localized: "تعادل: تكرار الوضع ثلاث مرات"))
        } else if insufficient {
            outcome = GameOutcome(winner: nil, reason: String(localized: "تعادل: قطع لا تكفي للمات"))
        }
    }

    /// K v K, K + minor v K, and K + B v K + B with bishops on the same color.
    var insufficient: Bool {
        let rest = board.enumerated().filter { $0.element != 0 && abs($0.element) != 6 }
        if rest.isEmpty { return true }
        if rest.count == 1, [2, 3].contains(abs(rest[0].element)) { return true }
        if rest.count == 2, rest.allSatisfy({ abs($0.element) == 3 }), rest[0].element != rest[1].element {
            let color = { (i: Int) in (i / 8 + i % 8) % 2 }
            return color(rest[0].offset) == color(rest[1].offset)
        }
        return false
    }
}
