// Copyright © 2026 za7ef
import SwiftUI

struct ChatListView: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""
    @State private var path: [String] = []
    @State private var showNew = false

    var filtered: [Conversation] {
        let q = search.trimmingCharacters(in: .whitespaces).lowercased()
        return model.sortedChats.filter { q.isEmpty || $0.peer.contains(q) }
    }

    var body: some View {
        NavigationStack(path: $path) {
            List {
                ForEach(filtered) { c in
                    NavigationLink(value: c.peer) { ChatRow(conversation: c) }
                        .swipeActions(edge: .trailing) {
                            Button(role: .destructive) { withAnimation { model.deleteChat(c.peer) } } label: {
                                Label("حذف", systemImage: "trash")
                            }
                        }
                }
                Label("كل المحادثات مشفّرة من طرف لطرف", systemImage: "lock.fill")
                    .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity).listRowSeparator(.hidden)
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
    let conversation: Conversation
    var body: some View {
        HStack(spacing: 12) {
            Circle().fill(conversation.unread > 0 ? Theme.accent : .clear).frame(width: 10, height: 10)
            Avatar(name: conversation.peer)
            VStack(alignment: .leading, spacing: 3) {
                HStack {
                    Text(conversation.peer).font(Theme.plex("SemiBold", 17))
                    Spacer()
                    Text(conversation.lastDate == .distantPast ? "" : conversation.lastDate.formatted(.relative(presentation: .named)))
                        .font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
                }
                Text(conversation.messages.last?.text ?? " ")
                    .font(Theme.plex("Regular", 15)).foregroundStyle(.secondary).lineLimit(2)
            }
        }
        .padding(.vertical, 4)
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
                            Avatar(name: u, size: 40)
                            Text(u).font(Theme.plex("SemiBold", 16)).foregroundStyle(.primary)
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
