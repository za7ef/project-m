// Copyright © 2026 za7ef
import SwiftUI

struct ChatListView: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""
    @State private var path: [String] = []
    @State private var tabBarHidden = false   // 2.10.14: one source of truth for the tab bar, owned above the stack
    @State private var showNew = false
    @State private var showNewGroup = false
    @State private var showNewList = false
    @State private var confirmGroupDelete: String?
    @State private var showLocked = false      // 2.8 «الدردشات المقفلة»

    var filtered: [Conversation] {
        let q = search.trimmingCharacters(in: .whitespaces).lowercased()
        // 2.8: locked chats live behind «الدردشات المقفلة» (Face ID), never in the main list or its search
        return model.sortedChats.filter { $0.locked != true }.filter { q.isEmpty || ($0.peer.contains(q.hasPrefix("@") ? String(q.dropFirst()) : q) || model.chatTitle($0.peer).localizedCaseInsensitiveContains(q)) }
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
                if !model.lockedChats.isEmpty && search.isEmpty {
                    Button { openLocked() } label: {
                        Label("الدردشات المقفلة", systemImage: "lock.fill")
                            .font(Theme.plex("Medium", 16)).frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .listRowSeparator(.hidden)
                }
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
            .searchable(text: $search, prompt: String(localized: "بحث"))
            .navigationTitle("الدردشات")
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
            // 2.10.14 (known SwiftUI bug, SO 79562576 / 79528760): a `.hidden` tab bar inside the pushed view is
            // only re-shown after the pop finishes. One state above the stack drives it instead: the root list's
            // onAppear (fires as the pop STARTS, swipe-back included) shows it; the chat's onAppear hides it.
            // Nothing resets it in onDisappear (too late), and ChatView no longer has its own tab bar modifier.
            .toolbarVisibility(tabBarHidden ? .hidden : .visible, for: .tabBar)
            .onAppear { if tabBarHidden { withAnimation(.smooth(duration: 0.3)) { tabBarHidden = false } } }
            .navigationDestination(for: String.self) { peer in
                ChatView(peer: peer).onAppear { if !tabBarHidden { withAnimation(.smooth(duration: 0.3)) { tabBarHidden = true } } }
            }
            .navigationDestination(isPresented: $showLocked) {
                LockedChatsView { peer in path.append(peer) }
                    .onAppear { if tabBarHidden { withAnimation(.smooth(duration: 0.3)) { tabBarHidden = false } } }
            }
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

    func openLocked() {
        Task {
            if await AppLock.authenticate(reason: String(localized: "افتح الدردشات المقفلة")) { showLocked = true }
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
            ChatAvatar(chat: conversation.peer, size: compact ? 40 : 50)
            VStack(alignment: .leading, spacing: compact ? 1 : 3) {
                HStack(spacing: 6) {
                    Text(model.chatTitle(conversation.peer)).font(Theme.plex("SemiBold", compact ? 16 : 17)).lineLimit(1)
                    if conversation.isMuted {
                        Image(systemName: "bell.slash.fill").font(.system(size: 12)).foregroundStyle(.secondary)
                            .accessibilityLabel("مكتومة")
                    }
                    Spacer(minLength: 8)
                    Text(conversation.lastDate == .distantPast ? "" : Self.stamp(conversation.lastDate))
                        .font(Theme.plex("Regular", 14))
                        .foregroundStyle(conversation.unread > 0 ? AnyShapeStyle(Theme.accent) : AnyShapeStyle(.secondary))   // 2.8.3
                    Image(systemName: "chevron.forward")
                        .font(.system(size: 12, weight: .semibold)).foregroundStyle(.tertiary)
                }
                // 2.10.26: a live space in this group
                if let gid = ChatID.gid(conversation.peer) { SpaceLiveChip(gid: gid) }
                HStack(alignment: .top, spacing: 8) {
                    if model.isTyping(conversation.peer) {
                        Text(model.typingNames(conversation.peer)).font(Theme.plex("Regular", 15)).foregroundStyle(Theme.accent).lineLimit(1)
                    } else if model.settings.showPreview {
                        Text(previewLine).font(Theme.plex("Regular", 15)).foregroundStyle(.secondary).lineLimit(compact ? 1 : 2)
                    }
                    Spacer(minLength: 0)
                    // 2.8.3: WhatsApp-style unread count under the time
                    if conversation.unread > 0 {
                        Text(conversation.unread > 999 ? "999+" : "\(conversation.unread)")
                            .font(Theme.plex("SemiBold", 13)).foregroundStyle(.white).monospacedDigit()
                            .padding(.horizontal, 6).frame(minWidth: 22, minHeight: 22)
                            .background(Theme.accent, in: .capsule)
                            .accessibilityLabel("\(conversation.unread) غير مقروءة")
                    }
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
            let who = m.outgoing ? String(localized: "أنت") : m.sender.map(model.displayName) ?? ""
            if !who.isEmpty { return who + ": " + m.preview }
        }
        return m.preview
    }

    /// iMessage style: today → time, yesterday → «أمس», this week → weekday, older → date.
    static func stamp(_ d: Date, now: Date = Date()) -> String {
        let cal = Calendar.current
        if cal.isDateInToday(d) { return d.formatted(date: .omitted, time: .shortened) }
        if cal.isDateInYesterday(d) { return String(localized: "أمس") }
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

/// 2.8: chats the user locked from the contact info page. Opened only after Face ID / passcode.
struct LockedChatsView: View {
    @Environment(AppModel.self) private var model
    let open: (String) -> Void

    var body: some View {
        List {
            ForEach(model.lockedChats) { c in
                Button { open(c.peer) } label: { ChatRow(conversation: c).contentShape(.rect) }
                    .buttonStyle(.plain)
            }
        }
        .listStyle(.plain)
        .overlay {
            if model.lockedChats.isEmpty {
                ContentUnavailableView("لا توجد دردشات مقفلة", systemImage: "lock")
            }
        }
        .navigationTitle("الدردشات المقفلة")
        .navigationBarTitleDisplayMode(.inline)
        .scrollEdgeEffectStyle(.soft, for: .all)
    }
}
