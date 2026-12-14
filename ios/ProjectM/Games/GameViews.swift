// Copyright © 2026 za7ef
// 2.7 games UI: the picker from «+», the invite card inside the chat, and the full-screen game.
import SwiftUI

struct GameRef: Identifiable, Equatable {
    let id: String
    let chat: String
}

// MARK: picker («+» → «ألعاب»)

struct GamePickerSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let chat: String

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(GameKind.allCases) { k in
                        Button {
                            model.inviteGame(k, in: chat)
                            dismiss()
                        } label: {
                            Label {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(k.title).font(Theme.plex("SemiBold", 17))
                                    Text(Self.subtitle(k)).font(Theme.plex("Regular", 13)).foregroundStyle(.secondary)
                                }
                            } icon: {
                                Image(systemName: k.icon).font(.title2).frame(width: 44, height: 44)
                                    .glassEffect(.regular.tint(Theme.accent.opacity(0.35)), in: .rect(cornerRadius: 12))
                            }
                        }
                        .foregroundStyle(.primary)
                    }
                } footer: {
                    Text(ChatID.gid(chat) == nil
                         ? String(localized: "تُرسَل دعوة في المحادثة، وتبدأ اللعبة عند قبولها. كل حركة مشفّرة من طرف لطرف.")
                         : String(localized: "تُرسَل دعوة للمجموعة، وأول عضو يقبلها يلعب معك، ويتابع الباقون. كل حركة مشفّرة من طرف لطرف."))
                }
            }
            .navigationTitle("ألعاب")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } } }
        }
        .scrollEdgeEffectStyle(.soft, for: .all)
        .presentationDetents([.medium])
    }

    static func subtitle(_ k: GameKind) -> String {
        switch k {
        case .ttt: return String(localized: "ثلاثة في خط على لوحة ٣×٣")
        case .connect4: return String(localized: "أسقط القطع وصفّ أربعًا")
        case .chess: return String(localized: "القواعد كاملة: التبييت والأخذ بالتجاوز والترقية")
        }
    }
}

// MARK: card in the chat

struct GameCard: View {
    @Environment(AppModel.self) private var model
    let session: GameSession
    let chat: String
    let color: Color

    var me: String { model.me }
    var name: (String) -> String { { model.displayName($0) } }

    var line: String {
        let s = session
        switch s.phase {
        case .invited:
            if s.inviter == me { return s.invitee.map { String(localized: "بانتظار \(String(describing: name($0)))…") } ?? String(localized: "بانتظار من يقبل…") }
            return s.invitee == nil || s.invitee == me ? String(localized: "\(String(describing: name(s.inviter))) يدعوك للعب") : String(localized: "دعوة لـ \(String(describing: name(s.invitee!)))")
        case .starting: return String(localized: "جارٍ البدء…")
        case .declined: return s.inviter == me ? String(localized: "رُفضت الدعوة") : String(localized: "رفضت الدعوة")
        case .cancelled: return String(localized: "أُلغيت الدعوة")
        case .active:
            guard let g = Rules.replay(s.kind, s.moves), g.turn < s.players.count else { return "" }
            let p = s.players[g.turn]
            if s.index(of: me) == nil { return String(localized: "\(String(describing: name(s.players[0]))) ضد \(String(describing: name(s.players[1])))") }
            return p == me ? String(localized: "دورك") : String(localized: "دور \(String(describing: name(p)))")
        case .finished:
            return s.resultText(me: me, name: name) ?? String(localized: "انتهت")
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Image(systemName: session.kind.icon).font(.title2).frame(width: 42, height: 42)
                    .glassEffect(.regular, in: .rect(cornerRadius: 12))
                VStack(alignment: .leading, spacing: 2) {
                    Text(session.kind.title).font(Theme.plex("SemiBold", 16))
                    Text(line).font(Theme.plex("Regular", 13)).opacity(0.85)
                }
            }
            buttons
        }
        .foregroundStyle(color)
        .padding(12)
        .frame(width: 240, alignment: .leading)
    }

    @ViewBuilder var buttons: some View {
        let s = session
        if s.phase == .invited && s.inviter != me && (s.invitee == nil || s.invitee == me) {
            HStack(spacing: 8) {
                if s.invitee == me {
                    Button("رفض") { model.declineGame(s.id, in: chat) }.buttonStyle(.glass)
                }
                Button("قبول") { model.acceptGame(s.id, in: chat) }
                    .buttonStyle(.glassProminent)
            }
            .font(Theme.plex("Medium", 14))
        } else if (s.phase == .invited || s.phase == .starting) && s.inviter == me {
            Button("إلغاء الدعوة") { model.cancelGame(s.id, in: chat) }
                .buttonStyle(.glass).font(Theme.plex("Medium", 14))
        } else if s.phase == .active || s.phase == .finished {
            Button(s.phase == .active ? (s.index(of: me) != nil ? String(localized: "افتح اللعبة") : String(localized: "تابع")) : String(localized: "عرض")) {
                model.openGame = GameRef(id: s.id, chat: chat)
            }
            .buttonStyle(.glassProminent).font(Theme.plex("Medium", 14))
        }
    }
}

// MARK: full-screen game

struct GameScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let ref: GameRef
    @State private var confirmResign = false

    var session: GameSession? { model.game(ref.id, in: ref.chat) }

    var body: some View {
        NavigationStack {
            Group {
                if let s = session { content(s) } else { ContentUnavailableView("اللعبة غير متاحة", systemImage: "gamecontroller") }
            }
            .navigationTitle(session?.kind.title ?? "")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Image(systemName: "xmark") }.accessibilityLabel("إغلاق")
                }
                if let s = session, s.phase == .active, s.index(of: model.me) != nil {
                    ToolbarItem(placement: .primaryAction) {
                        Button("انسحاب", role: .destructive) { confirmResign = true }
                    }
                }
            }
            .confirmationDialog("الانسحاب من هذه اللعبة؟", isPresented: $confirmResign, titleVisibility: .visible) {
                Button("انسحاب", role: .destructive) { model.resignGame(ref.id, in: ref.chat) }
            }
        }
        .scrollEdgeEffectStyle(.soft, for: .all)
        .onAppear { model.syncGame(ref.id, in: ref.chat) }
    }

    func content(_ s: GameSession) -> some View {
        let mine = s.index(of: model.me)
        return ScrollView {
            VStack(spacing: 18) {
                PlayersBar(session: s)
                board(s, mine: mine)
                    .environment(\.layoutDirection, .leftToRight)
                    .padding(.horizontal, 12)
                footer(s)
            }
            .padding(.vertical, 12)
        }
    }

    @ViewBuilder func board(_ s: GameSession, mine: Int?) -> some View {
        let play: (String) -> Void = { mv in _ = model.playGame(ref.id, in: ref.chat, move: mv) }
        switch s.kind {
        case .ttt: TicTacToeBoard(moves: s.moves, mine: s.phase == .active ? mine : nil, play: play)
        case .connect4: ConnectFourBoard(moves: s.moves, mine: s.phase == .active ? mine : nil, play: play)
        case .chess: ChessBoardView(moves: s.moves, mine: s.phase == .active ? mine : nil, flipped: mine == 1, play: play)
        }
    }

    @ViewBuilder func footer(_ s: GameSession) -> some View {
        if s.phase == .finished {
            VStack(spacing: 12) {
                Text(s.resultText(me: model.me, name: { model.displayName($0) }) ?? String(localized: "انتهت"))
                    .font(Theme.plex("SemiBold", 18))
                    .padding(.horizontal, 18).padding(.vertical, 10)
                    .glassEffect(.regular, in: .capsule)
                if s.index(of: model.me) != nil {
                    if s.rematch == nil {
                        Button("مباراة جديدة") { model.rematchGame(ref.id, in: ref.chat); dismiss() }
                            .buttonStyle(.glassProminent).font(Theme.plex("Medium", 16))
                    } else {
                        Text("أُرسلت دعوة لمباراة جديدة في المحادثة").font(Theme.plex("Regular", 13)).foregroundStyle(.secondary)
                    }
                }
            }
        }
    }
}

struct PlayersBar: View {
    @Environment(AppModel.self) private var model
    let session: GameSession

    var body: some View {
        let g = Rules.replay(session.kind, session.moves)
        let turn = session.phase == .active ? g?.turn : nil
        HStack(spacing: 12) {
            ForEach(Array(session.players.enumerated()), id: \.offset) { pair in
                chip(index: pair.offset, user: pair.element, active: turn == pair.offset)
            }
        }
        .padding(.horizontal)
    }

    func chip(index: Int, user: String, active: Bool) -> some View {
        HStack(spacing: 8) {
            GameMark(kind: session.kind, player: index).frame(width: 22, height: 22)
            Text(user == model.me ? String(localized: "أنت") : model.displayName(user))
                .font(Theme.plex(active ? "SemiBold" : "Regular", 15)).lineLimit(1)
        }
        .padding(.horizontal, 14).padding(.vertical, 9)
        .frame(maxWidth: .infinity)
        .glassEffect(active ? .regular.tint(Theme.accent.opacity(0.45)) : .regular, in: .capsule)
    }
}

/// The player's symbol in each game.
struct GameMark: View {
    let kind: GameKind
    let player: Int
    var body: some View {
        switch kind {
        case .ttt: Image(systemName: player == 0 ? "xmark" : "circle").font(.system(size: 15, weight: .bold))
        case .connect4: Circle().fill(player == 0 ? Color.red : Color.yellow)
        case .chess: Text(player == 0 ? "♔" : "♚").font(.system(size: 20))
        }
    }
}

// MARK: boards

struct TicTacToeBoard: View {
    let moves: [String]
    let mine: Int?
    let play: (String) -> Void

    var body: some View {
        let g = (Rules.replay(.ttt, moves) as? TicTacToe) ?? TicTacToe()
        let canPlay = mine != nil && g.turn == mine && g.outcome == nil
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 3), spacing: 8) {
            ForEach(0..<9, id: \.self) { i in
                Button { play(String(i)) } label: {
                    ZStack {
                        Color.clear
                        if g.cells[i] >= 0 {
                            Image(systemName: g.cells[i] == 0 ? "xmark" : "circle")
                                .font(.system(size: 44, weight: .bold))
                                .foregroundStyle(g.line?.contains(i) == true ? Theme.accent : .primary)
                        }
                    }
                    .aspectRatio(1, contentMode: .fit)
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .glassEffect(.regular.interactive(), in: .rect(cornerRadius: 16))
                .disabled(!canPlay || g.cells[i] >= 0)
            }
        }
        .frame(maxWidth: 360)
        .animation(.smooth, value: moves)
    }
}

struct ConnectFourBoard: View {
    let moves: [String]
    let mine: Int?
    let play: (String) -> Void

    var body: some View {
        let g = (Rules.replay(.connect4, moves) as? ConnectFour) ?? ConnectFour()
        let canPlay = mine != nil && g.turn == mine && g.outcome == nil
        HStack(spacing: 4) {
            ForEach(0..<ConnectFour.cols, id: \.self) { c in
                Button { play(String(c)) } label: {
                    VStack(spacing: 4) {
                        ForEach((0..<ConnectFour.rows).reversed(), id: \.self) { r in
                            cell(g, r * ConnectFour.cols + c)
                        }
                    }
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .disabled(!canPlay || g.grid[(ConnectFour.rows - 1) * ConnectFour.cols + c] != -1)
            }
        }
        .padding(8)
        .glassEffect(.regular.tint(.blue.opacity(0.35)), in: .rect(cornerRadius: 18))
        .frame(maxWidth: 420)
        .animation(.bouncy, value: moves)
    }

    func cell(_ g: ConnectFour, _ i: Int) -> some View {
        let v = g.grid[i]
        return Circle()
            .fill(v == 0 ? Color.red : v == 1 ? Color.yellow : Color.black.opacity(0.25))
            .overlay(Circle().stroke(Color.white, lineWidth: g.winCells.contains(i) ? 3 : 0))
            .overlay(Circle().stroke(Color.white.opacity(0.6), lineWidth: g.last == i && g.winCells.isEmpty ? 1.5 : 0))
            .aspectRatio(1, contentMode: .fit)
    }
}

struct ChessBoardView: View {
    let moves: [String]
    let mine: Int?
    let flipped: Bool
    let play: (String) -> Void
    @State private var selected: Int?
    @State private var promoting: (Int, Int)?
    @State private var askPromo = false

    static let glyph: [Int: String] = [1: "♟", 2: "♞", 3: "♝", 4: "♜", 5: "♛", 6: "♚"]

    var body: some View {
        let g = (Rules.replay(.chess, moves) as? Chess) ?? Chess()
        let canPlay = mine != nil && g.turn == mine && g.outcome == nil
        let targets = selected.map { s in Set(g.legal(from: s).map(\.to)) } ?? []
        VStack(spacing: 0) {
            ForEach(0..<8, id: \.self) { row in
                HStack(spacing: 0) {
                    ForEach(0..<8, id: \.self) { col in
                        let sq = square(row, col)
                        cellView(g, sq, targets: targets)
                            .onTapGesture { if canPlay { tap(g, sq) } }
                    }
                }
            }
        }
        .clipShape(.rect(cornerRadius: 10))
        .overlay(RoundedRectangle(cornerRadius: 10).stroke(.white.opacity(0.25)))
        .frame(maxWidth: 480)
        .overlay(alignment: .bottom) {
            if g.outcome == nil && g.inCheck {
                Text("كش").font(Theme.plex("SemiBold", 15)).padding(.horizontal, 14).padding(.vertical, 6)
                    .glassEffect(.regular.tint(.red.opacity(0.5)), in: .capsule)
                    .environment(\.layoutDirection, L10n.direction)
                    .offset(y: 40)
            }
        }
        .padding(.bottom, 40)
        .onChange(of: moves) { _, _ in selected = nil }
        .confirmationDialog("ترقية البيدق إلى", isPresented: $askPromo, titleVisibility: .visible) {
            Button("وزير") { promote("q") }
            Button("طابية") { promote("r") }
            Button("فيل") { promote("b") }
            Button("حصان") { promote("n") }
        }
    }

    /// Screen row/col → board index; white at the bottom unless flipped.
    func square(_ row: Int, _ col: Int) -> Int {
        flipped ? row * 8 + (7 - col) : (7 - row) * 8 + col
    }

    func cellView(_ g: Chess, _ sq: Int, targets: Set<Int>) -> some View {
        let light = (sq / 8 + sq % 8) % 2 == 1
        let p = g.board[sq]
        let last = g.lastMove.map { $0.0 == sq || $0.1 == sq } ?? false
        let checked = g.inCheck && abs(p) == 6 && (p > 0) == g.white
        return ZStack {
            Rectangle().fill(light ? Color(red: 0.93, green: 0.89, blue: 0.80) : Color(red: 0.46, green: 0.59, blue: 0.40))
            if last { Rectangle().fill(Color.yellow.opacity(0.35)) }
            if checked { Circle().fill(RadialGradient(colors: [.red, .clear], center: .center, startRadius: 2, endRadius: 26)) }
            if selected == sq { Rectangle().stroke(Theme.accent, lineWidth: 3) }
            if p != 0 {
                Text(Self.glyph[abs(p)] ?? "")
                    .font(.system(size: 34))
                    .foregroundStyle(p > 0 ? Color.white : Color.black)
                    .shadow(color: p > 0 ? .black.opacity(0.9) : .white.opacity(0.5), radius: 0.8)
                    .minimumScaleFactor(0.4)
            }
            if targets.contains(sq) {
                Circle().fill(Color.black.opacity(0.25)).padding(p == 0 ? 15 : 2)
            }
        }
        .aspectRatio(1, contentMode: .fit)
        .contentShape(.rect)
    }

    func tap(_ g: Chess, _ sq: Int) {
        let sign = g.white ? 1 : -1
        if let s = selected, let m = g.legal(from: s).first(where: { $0.to == sq }) {
            if m.promo != 0 { promoting = (s, sq); askPromo = true; return }
            play(Chess.uci(m)); selected = nil
        } else if g.board[sq] * sign > 0 {
            selected = selected == sq ? nil : sq
        } else {
            selected = nil
        }
    }

    func promote(_ p: String) {
        guard case let (a, b)? = promoting else { return }
        play(Chess.name(a) + Chess.name(b) + p)
        promoting = nil; selected = nil
    }
}

/// Shows the open game full screen (kept out of ChatView.body for the type checker).
struct GamePresenter: ViewModifier {
    @Environment(AppModel.self) private var model
    func body(content: Content) -> some View {
        @Bindable var m = model
        content.fullScreenCover(item: $m.openGame) { ref in GameScreen(ref: ref) }
    }
}
