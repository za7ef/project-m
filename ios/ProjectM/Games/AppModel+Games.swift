// Copyright © 2026 za7ef
// 2.7 games inside chats. A game is a chat message (its id = the game id) that carries a GameSession; every
// change travels as an end-to-end encrypted payload {kind: "game"} through the chat's normal path
// (PM1 for 1:1, Sender Keys for groups). No server change. See PROTOCOL.md §Games.
import Foundation
import UIKit

enum GamePhase: String, Codable { case invited, starting, active, finished, declined, cancelled }

struct GameSession: Codable, Equatable {
    var id: String
    var kind: GameKind
    var inviter: String
    /// Who may accept: the 1:1 peer, the named player of a rematch, or nil = anyone in the group.
    var invitee: String?
    /// players[0] moves first (X, red, white). Filled when the game starts.
    var players: [String]
    var phase: GamePhase
    var moves: [String] = []
    var resigned: String?
    var rematch: String?          // id of the rematch invite, once someone sent one

    func index(of u: String) -> Int? { players.firstIndex(of: u) }

    /// The finished result as words, from the point of view of `me`.
    func resultText(me: String, name: (String) -> String) -> String? {
        if let r = resigned { return r == me ? String(localized: "انسحبت") : String(localized: "\(String(describing: name(r))) انسحب") }
        guard phase == .finished || phase == .active, let g = Rules.replay(kind, moves), let o = g.outcome else { return nil }
        guard let w = o.winner, w < players.count else { return o.reason }
        return (players[w] == me ? String(localized: "فزت") : String(localized: "\(String(describing: name(players[w]))) فاز")) + " · " + o.reason
    }
}

extension AppModel {
    static let gameOpLimit = 600     // longest game we accept (chess moves are well under this)

    func game(_ id: String, in chat: String) -> GameSession? {
        chats[chat]?.messages.first(where: { $0.id == id })?.game
    }

    // MARK: actions (local player)

    func inviteGame(_ kind: GameKind, in chat: String, invitee: String? = nil, rematchOf: String? = nil) {
        guard ChatID.listId(chat) == nil else { return }   // broadcast lists can't host a two-way game
        let id = UUID().uuidString
        let target = invitee ?? (ChatID.gid(chat) == nil ? chat : nil)
        let s = GameSession(id: id, kind: kind, inviter: me, invitee: target, players: [me], phase: .invited)
        var m = ChatMessage(id: id, text: "🎮 " + kind.title, outgoing: true, date: Date(), status: .sending)
        m.game = s
        chats[chat, default: Conversation(peer: chat)].messages.append(m)
        if let r = rematchOf { mutateGame(r, in: chat) { $0.rematch = id } }
        persist()
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        var p: [String: Any] = ["kind": "game", "op": "invite", "id": id, "game": kind.rawValue, "v": 1]
        if let target { p["to"] = target }
        if let rematchOf { p["re"] = rematchOf }
        sendGame(p, chat: chat, cid: id)
    }

    func acceptGame(_ id: String, in chat: String) {
        guard let s = game(id, in: chat), s.phase == .invited, s.inviter != me, s.invitee == nil || s.invitee == me else { return }
        mutateGame(id, in: chat) { $0.phase = .starting }
        sendGame(["kind": "game", "op": "accept", "id": id, "v": 1], chat: chat)
    }

    func declineGame(_ id: String, in chat: String) {
        guard let s = game(id, in: chat), s.phase == .invited, s.inviter != me else { return }
        if s.invitee == me {
            mutateGame(id, in: chat) { $0.phase = .declined }
            sendGame(["kind": "game", "op": "decline", "id": id, "v": 1], chat: chat)
        }
    }

    func cancelGame(_ id: String, in chat: String) {
        guard let s = game(id, in: chat), s.inviter == me, s.phase == .invited || s.phase == .starting else { return }
        mutateGame(id, in: chat) { $0.phase = .cancelled }
        sendGame(["kind": "game", "op": "cancel", "id": id, "v": 1], chat: chat)
    }

    /// Plays our move if it is legal and our turn.
    @discardableResult
    func playGame(_ id: String, in chat: String, move: String) -> Bool {
        guard var s = game(id, in: chat), s.phase == .active, let me_ = s.index(of: me),
              var g = Rules.replay(s.kind, s.moves), g.outcome == nil, g.turn == me_, g.play(move) else { return false }
        s.moves.append(move)
        if g.outcome != nil { s.phase = .finished }
        let seq = s.moves.count
        let done = s.phase
        mutateGame(id, in: chat) { $0.moves = s.moves; $0.phase = done }
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        sendGame(["kind": "game", "op": "move", "id": id, "seq": seq, "move": move, "v": 1], chat: chat)
        return true
    }

    func resignGame(_ id: String, in chat: String) {
        guard let s = game(id, in: chat), s.phase == .active, s.index(of: me) != nil else { return }
        mutateGame(id, in: chat) { $0.phase = .finished; $0.resigned = self.me }
        sendGame(["kind": "game", "op": "resign", "id": id, "seq": s.moves.count, "v": 1], chat: chat)
    }

    /// A new invite to the same opponent; the other player moves first this time.
    func rematchGame(_ id: String, in chat: String) {
        guard let s = game(id, in: chat), s.phase == .finished, s.rematch == nil,
              let other = s.players.first(where: { $0 != me }), s.index(of: me) != nil else { return }
        inviteGame(s.kind, in: chat, invitee: other, rematchOf: id)
    }

    func resendGameInvite(_ s: GameSession, chat: String) {
        guard s.inviter == me, s.phase == .invited else {
            updateMessage(s.id, chat) { $0.status = .sent }
            return
        }
        var p: [String: Any] = ["kind": "game", "op": "invite", "id": s.id, "game": s.kind.rawValue, "v": 1]
        if let t = s.invitee { p["to"] = t }
        sendGame(p, chat: chat, cid: s.id)
    }

    /// Sent when a game opens: lets the other side catch up on any of our moves it missed.
    func syncGame(_ id: String, in chat: String) {
        guard let s = game(id, in: chat), s.phase == .active || s.phase == .finished, s.index(of: me) != nil, !s.moves.isEmpty else { return }
        var p: [String: Any] = ["kind": "game", "op": "sync", "id": id, "moves": s.moves, "v": 1]
        if let r = s.resigned, r == me { p["op"] = "resign"; p["seq"] = s.moves.count }
        sendGame(p, chat: chat)
    }

    private func sendGame(_ p: [String: Any], chat: String, cid: String? = nil) {
        Task {
            var st = ChatStatus.sent
            do { try await transmit(chat: chat, payload: p, cid: cid) } catch { st = connected ? .failed : .queued }
            if let cid { updateMessage(cid, chat) { if $0.status == .sending { $0.status = st } } }
            persist()
        }
    }

    /// copy → mutate → assign (never an optional-chain write that reads the same storage)
    func mutateGame(_ id: String, in chat: String, _ f: (inout GameSession) -> Void) {
        guard var c = chats[chat], let i = c.messages.firstIndex(where: { $0.id == id }), var s = c.messages[i].game else { return }
        f(&s)
        c.messages[i].game = s
        c.messages[i].text = "🎮 " + s.kind.title
        chats[chat] = c
    }

    // MARK: incoming

    /// Every rule is checked here, so a modified client can't make an illegal move or play out of turn.
    func handleGamePayload(_ p: [String: Any], from peer: String, chat: String, gid: String?, date: Date) {
        guard let op = p["op"] as? String, let id = p["id"] as? String, id.count <= 64 else { return }
        if op == "invite" {
            guard let k = (p["game"] as? String).flatMap(GameKind.init(rawValue:)),
                  !(chats[chat]?.messages.contains(where: { $0.id == id }) ?? false) else { return }
            var to = p["to"] as? String
            if gid == nil { to = me }                       // 1:1: the invite is always for us
            let s = GameSession(id: id, kind: k, inviter: peer, invitee: to, players: [peer], phase: .invited)
            var m = ChatMessage(id: id, text: "🎮 " + k.title, outgoing: false, date: date, status: .received)
            m.game = s
            if gid != nil { m.sender = peer }
            var c = chats[chat] ?? Conversation(peer: chat)
            c.messages.append(m)
            if let re = p["re"] as? String, let i = c.messages.firstIndex(where: { $0.id == re }), var old = c.messages[i].game,
               old.index(of: peer) != nil { old.rematch = id; c.messages[i].game = old }
            if activePeer != chat { c.unread += 1 }
            chats[chat] = c
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            return
        }
        guard let s = game(id, in: chat) else { return }
        switch op {
        case "accept":
            // only the inviter decides who plays; it answers with "start" so every group member agrees
            guard s.inviter == me, s.phase == .invited, peer != me, s.invitee == nil || s.invitee == peer else { return }
            // a rematch: the opponent moves first
            let rematch = chats[chat]?.messages.contains(where: { $0.game?.rematch == id }) ?? false
            let players = rematch ? [peer, me] : [me, peer]
            mutateGame(id, in: chat) { $0.players = players; $0.phase = .active }
            sendGame(["kind": "game", "op": "start", "id": id, "players": players, "v": 1], chat: chat)
        case "start":
            guard peer == s.inviter, s.phase == .invited || s.phase == .starting,
                  let pl = p["players"] as? [String], pl.count == 2, Set(pl).count == 2, pl.contains(peer) else { return }
            mutateGame(id, in: chat) { $0.players = pl; $0.phase = .active }
            if pl.contains(me) { UINotificationFeedbackGenerator().notificationOccurred(.success) }
        case "decline":
            guard s.inviter == me, s.phase == .invited, s.invitee == peer else { return }
            mutateGame(id, in: chat) { $0.phase = .declined }
        case "cancel":
            guard peer == s.inviter, s.phase == .invited || s.phase == .starting else { return }
            mutateGame(id, in: chat) { $0.phase = .cancelled }
        case "move":
            guard s.phase == .active, let who = s.index(of: peer), let mv = p["move"] as? String, mv.count <= 8,
                  let seq = p["seq"] as? Int, seq == s.moves.count + 1, seq <= Self.gameOpLimit,
                  var g = Rules.replay(s.kind, s.moves), g.turn == who, g.play(mv) else { return }
            let over = g.outcome != nil
            mutateGame(id, in: chat) { $0.moves.append(mv); if over { $0.phase = .finished } }
            if s.index(of: me) != nil { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
        case "sync":
            // the other player's full move list (sent when a game is opened): fills moves that got lost on the way.
            // Only moves that were the sender's turn are taken, so a sync can never move for us.
            guard s.phase == .active, let who = s.index(of: peer), let list = p["moves"] as? [String],
                  list.count > s.moves.count, list.count <= Self.gameOpLimit, Array(list.prefix(s.moves.count)) == s.moves,
                  var g = Rules.replay(s.kind, s.moves) else { return }
            var added: [String] = []
            for mv in list.dropFirst(s.moves.count) {
                guard g.outcome == nil, g.turn == who, mv.count <= 8, g.play(mv) else { break }
                added.append(mv)
            }
            guard !added.isEmpty else { return }
            let over = g.outcome != nil
            mutateGame(id, in: chat) { $0.moves += added; if over { $0.phase = .finished } }
        case "resign":
            guard s.phase == .active, s.index(of: peer) != nil else { return }
            mutateGame(id, in: chat) { $0.phase = .finished; $0.resigned = peer }
        default: break
        }
    }
}
