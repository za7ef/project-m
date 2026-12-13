// Copyright © 2026 za7ef
import SwiftUI

struct ChatListView: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""
    @State private var path: [String] = []
    @State private var showNew = false

    var filtered: [Conversation] {
        let q = search.trimmingCharacters(in: .whitespaces).lowercased()
        return model.sortedChats.filter { q.isEmpty || ($0.peer.contains(q.hasPrefix("@") ? String(q.dropFirst()) : q) || model.displayName($0.peer).localizedCaseInsensitiveContains(q)) }
    }

    var body: some View {
        NavigationStack(path: $path) {
            List {
                ForEach(filtered) { c in
                    // a plain button + own chevron (next to the time, like iMessage) instead of the system disclosure
                    Button { path.append(c.peer) } label: { ChatRow(conversation: c).contentShape(.rect) }
                        .buttonStyle(.plain)
                        .listRowSeparator(.hidden, edges: c.id == filtered.first?.id ? .top : [])
                        .alignmentGuide(.listRowSeparatorLeading) { d in d[.leading] + 10 + 12 + 50 + 12 }
                        .swipeActions(edge: .trailing) {
                            Button(role: .destructive) { withAnimation { model.deleteChat(c.peer) } } label: {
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
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showNew = true } label: { Image(systemName: "square.and.pencil") }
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
            .sheet(isPresented: $showNew) {
                NewChatSheet { peer in
                    showNew = false
                    path.append(peer)
                }
            }
        }
    }
}

struct ChatRow: View {
    @Environment(AppModel.self) private var model
    let conversation: Conversation
    var body: some View {
        HStack(spacing: 12) {
            Circle().fill(conversation.unread > 0 ? Theme.accent : .clear).frame(width: 10, height: 10)
            PeerAvatar(peer: conversation.peer)
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 6) {
                    Text(model.displayName(conversation.peer)).font(Theme.plex("SemiBold", 17)).lineLimit(1)
                    Spacer(minLength: 8)
                    Text(conversation.lastDate == .distantPast ? "" : Self.stamp(conversation.lastDate))
                        .font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
                    Image(systemName: "chevron.forward")
                        .font(.system(size: 12, weight: .semibold)).foregroundStyle(.tertiary)
                }
                Text(conversation.messages.last?.preview ?? " ")
                    .font(Theme.plex("Regular", 15)).foregroundStyle(.secondary).lineLimit(2)
            }
        }
        .padding(.vertical, 4)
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
