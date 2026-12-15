// Copyright © 2026 za7ef
// 2.4: groups and broadcast lists. Chats are keyed by a string: "<handle>" for 1:1, "g:<gid hex>" for a group,
// "b:<uuid>" for a broadcast list.
import Foundation

enum ChatID {
    static func group(_ gid: String) -> String { "g:" + gid }
    static func list(_ id: String) -> String { "b:" + id }
    static func gid(_ chat: String) -> String? { chat.hasPrefix("g:") ? String(chat.dropFirst(2)) : nil }
    static func listId(_ chat: String) -> String? { chat.hasPrefix("b:") ? String(chat.dropFirst(2)) : nil }
    static func isDirect(_ chat: String) -> Bool { gid(chat) == nil && listId(chat) == nil }
}

struct GroupMember: Codable, Equatable, Hashable {
    var username: String
    var admin: Bool
}

/// What the device knows about a group. Name, photo and description come from the sealed group state.
struct GroupInfo: Codable, Equatable, Identifiable {
    var id: String { gid }
    var gid: String
    var name: String = String(localized: "مجموعة")
    var photo: Data?
    var about: String?
    var members: [GroupMember] = []
    var adminsOnly = false
    var voiceOff: Bool? = nil      // 2.10.25 an admin turned the group's voice chat off
    var stateUpdated: Int = 0
    var left = false               // we left or were removed: the chat stays, read-only

    static let maxMembers = 256
    static let maxName = 40

    func isAdmin(_ u: String) -> Bool { members.contains { $0.username == u && $0.admin } }
    func isMember(_ u: String) -> Bool { members.contains { $0.username == u } }
}

/// The sealed group state (name, photo, about), readable only by members.
struct GroupState: Codable {
    var name: String
    var photo: Data?
    var about: String?
    var v = 1
}

struct PendingGroupWire: Codable, Equatable {
    var sender: String
    var wire: Data
    var date: Date
}

/// Keys for one group. Kept in the Keychain with the other secrets.
struct GroupSecrets: Codable, Equatable {
    var groupKey: Data?                          // seals the group state
    var mine: SenderKey?                         // our sender key
    var peers: [String: SenderKey] = [:]         // members' sender keys
    var sentTo: [String] = []                    // members holding our current sender key
    var pending: [PendingGroupWire] = []         // messages that arrived before the sender's key (max 200)
}

/// Broadcast list: each message goes as a normal 1:1 message to every recipient.
struct BroadcastList: Codable, Equatable, Identifiable {
    var id: String
    var name: String
    var members: [String]

    static let maxMembers = 256
}
