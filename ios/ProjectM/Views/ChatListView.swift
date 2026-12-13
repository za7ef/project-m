// Copyright © 2026 za7ef
import SwiftUI

struct ChatListView: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""
    @State private var path: [String] = []
    @State private var showNew = false
    @State private var showNewGroup = false
    @State private var showNewList = false
    @State private var confirmGroupDelete: String?

    var filtered: [Conversation] {
        let q = search.trimmingCharacters(in: .whitespaces).lowercased()
        return model.sortedChats.filter { q.isEmpty || ($0.peer.contains(q.hasPrefix("@") ? String(q.dropFirst()) : q) || model.chatTitle($0.peer).localizedCaseInsensitiveContains(q)) }
    }

    /// No line above the first row or below the last: separators only between chats.
    static func hiddenEdges<ID: Equatable>(_ id: ID, _ ids: [ID]) -> VerticalEdge.Set {
        var e: VerticalEdge.Set = []
        if id == ids.first { e.insert(.top) }
        if id == ids.last { e.insert(.bottom) }
        return e
    }

    var body: some View {
        NavigationStack(path: $path) {
            List {
                ForEach(filtered) { c in
                    // a plain button + own chevron (next to the time, like iMessage) instead of the system disclosure
                    Button { path.append(c.peer) } label: { ChatRow(conversation: c).contentShape(.rect) }
                        .buttonStyle(.plain)
                        .listRowSeparator(.hidden, edges: Self.hiddenEdges(c.id, filtered.map(\.id)))
                        .alignmentGuide(.listRowSeparatorLeading) { d in d[.leading] + 10 + 12 + 50 + 12 }
                        .swipeActions(edge: .trailing) {
                            Button(role: .destructive) { delete(c.peer) } label: {
                                Label("حذف", systemImage: "trash")
                            }
                        }
                }
            }
            .listStyle(.plain)
            .overlay {
                if model.chats.isEmpty {
                    ContentUnavailableView("لا توجد محادثات", systemImage: "message",
                                           description: Text("أضف جهة اتصال، ثم ابدأ المحادثة من زر الكتابة."))
                }
            }
            .searchable(text: $search, prompt: "بحث")
            .navigationTitle("الرسائل")
            .scrollEdgeEffectStyle(.soft, for: .all)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button("محادثة جديدة", systemImage: "bubble.left") { showNew = true }
                        Button("مجموعة جديدة", systemImage: "person.3") { showNewGroup = true }
                        Button("رسالة جماعية", systemImage: "megaphone") { showNewList = true }
                    } label: { Image(systemName: "square.and.pencil") }
                        .accessibilityLabel("محادثة جديدة")
                }
                ToolbarItem(placement: .topBarLeading) {
                    if !model.connected {
                        Image(systemName: "wifi.exclamationmark").foregroundStyle(.secondary)
                            .accessibilityLabel("غير متصل بالخادم")
                    }
                }
            }
            .navigationDestination(for: String.self) { ChatView(peer: $0) }
            .sheet(isPresented: $showNewGroup) {
                NewGroupView { chat in showNewGroup = false; path.append(chat) }
            }
            .sheet(isPresented: $showNewList) {
                NewListView { chat in showNewList = false; path.append(chat) }
            }
            .confirmationDialog("مغادرة المجموعة وحذف المحادثة؟", isPresented: Binding(get: { confirmGroupDelete != nil }, set: { if !$0 { confirmGroupDelete = nil } }),
                                titleVisibility: .visible, presenting: confirmGroupDelete) { chat in
                Button("مغادرة وحذف", role: .destructive) {
                    Task {
                        if let gid = ChatID.gid(chat) { await model.leaveGroup(gid) }
                        model.deleteChat(chat)
                    }
                }
            }
            .sheet(isPresented: $showNew) {
                NewChatSheet { peer in
                    showNew = false
                    path.append(peer)
                }
            }
        }
    }

    /// A group we're still in has to be left first (otherwise it comes back on the next sync).
    func delete(_ chat: String) {
        if let gid = ChatID.gid(chat), !(model.groups[gid]?.left ?? true) { confirmGroupDelete = chat; return }
        if let lid = ChatID.listId(chat) { withAnimation { model.deleteList(lid) }; return }
        withAnimation { model.deleteChat(chat) }
    }
}

struct ChatRow: View {
    @Environment(AppModel.self) private var model
    let conversation: Conversation
    var body: some View {
        HStack(spacing: 12) {
            Circle().fill(conversation.unread > 0 ? Theme.accent : .clear).frame(width: 10, height: 10)
            ChatAvatar(chat: conversation.peer, size: compact ? 40 : 50)
            VStack(alignment: .leading, spacing: compact ? 1 : 3) {
                HStack(spacing: 6) {
                    Text(model.chatTitle(conversation.peer)).font(Theme.plex("SemiBold", compact ? 16 : 17)).lineLimit(1)
                    Spacer(minLength: 8)
                    Text(conversation.lastDate == .distantPast ? "" : Self.stamp(conversation.lastDate))
                        .font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
                    Image(systemName: "chevron.forward")
                        .font(.system(size: 12, weight: .semibold)).foregroundStyle(.tertiary)
                }
                if model.isTyping(conversation.peer) {
                    Text(model.typingNames(conversation.peer)).font(Theme.plex("Regular", 15)).foregroundStyle(Theme.accent).lineLimit(1)
                } else if model.settings.showPreview {
                    Text(previewLine).font(Theme.plex("Regular", 15)).foregroundStyle(.secondary).lineLimit(compact ? 1 : 2)
                }
            }
        }
        .padding(.vertical, compact ? 1 : 4)
    }

    var compact: Bool { model.settings.density == .compact }

    /// Groups: «الاسم: الرسالة».
    var previewLine: String {
        guard let m = conversation.messages.last else { return " " }
        if ChatID.gid(conversation.peer) != nil, m.system != true, m.deleted != true {
            let who = m.outgoing ? "أنت" : m.sender.map(model.displayName) ?? ""
            if !who.isEmpty { return who + ": " + m.preview }
        }
        return m.preview
    }

    /// iMessage style: today → time, yesterday → «أمس», this week → weekday, older → date.
    static func stamp(_ d: Date, now: Date = Date()) -> String {
        let cal = Calendar.current
        if cal.isDateInToday(d) { return d.formatted(date: .omitted, time: .shortened) }
        if cal.isDateInYesterday(d) { return "أمس" }
        if let days = cal.dateComponents([.day], from: cal.startOfDay(for: d), to: cal.startOfDay(for: now)).day, days < 7 {
            return d.formatted(.dateTime.weekday(.wide))
        }
        return d.formatted(.dateTime.day().month(.twoDigits).year())
    }
}

struct NewChatSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let onOpen: (String) -> Void

    var body: some View {
        NavigationStack {
            List {
                ForEach(model.contacts.contacts, id: \.self) { u in
                    Button { onOpen(u) } label: {
                        HStack(spacing: 12) {
                            PeerAvatar(peer: u, size: 40)
                            VStack(alignment: .leading, spacing: 1) {
                                Text(model.displayName(u)).font(Theme.plex("SemiBold", 16)).foregroundStyle(.primary)
                                Text("@" + u).font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                            }
                        }
                    }
                }
            }
            .overlay {
                if model.contacts.contacts.isEmpty {
                    ContentUnavailableView("لا توجد جهات اتصال", systemImage: "person.2",
                                           description: Text("أضف أشخاصًا من تبويب «جهات الاتصال». تبدأ المراسلة بعد قبولهم الطلب."))
                }
            }
            .navigationTitle("محادثة جديدة")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } } }
            .task { await model.refreshContacts() }
        }
        .presentationDetents([.medium, .large])
    }
}
