// Copyright © 2026 za7ef
import SwiftUI
import UIKit

struct ChatView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    @State private var draft = ""
    @State private var showSafety = false
    @FocusState private var focused: Bool

    static let reactions = ["❤️", "👍", "👎", "😂", "‼️", "❓"]

    var conversation: Conversation { model.chats[peer] ?? Conversation(peer: peer) }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 4) {
                    Label("الرسائل مشفّرة من طرف لطرف", systemImage: "lock.fill")
                        .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                        .padding(.horizontal, 12).padding(.vertical, 5)
                        .glassEffect(.regular, in: .capsule)
                        .padding(.vertical, 12)
                        .onTapGesture { showSafety = true }
                    if conversation.keyChanged { KeyChangedCard(peer: peer) }
                    ForEach(Array(conversation.messages.enumerated()), id: \.element.id) { i, m in
                        if i == 0 || m.date.timeIntervalSince(conversation.messages[i - 1].date) > 3600 {
                            Text(m.date.formatted(date: .abbreviated, time: .shortened))
                                .font(Theme.plex("Medium", 12)).foregroundStyle(.secondary).padding(.top, 10)
                        }
                        let last = i == conversation.messages.count - 1 || conversation.messages[i + 1].outgoing != m.outgoing
                        BubbleRow(message: m, tail: last, peer: peer)
                            .id(m.id)
                            .transition(.asymmetric(insertion: .move(edge: .bottom).combined(with: .opacity), removal: .opacity))
                        if m.outgoing && i == conversation.messages.lastIndex(where: { $0.outgoing }) {
                            StatusLine(message: m, peer: peer)
                        }
                    }
                }
                .padding(.horizontal, 12)
                .animation(.smooth(duration: 0.3), value: conversation.messages.count)
            }
            // short chats sit at the bottom like iMessage; new content and the keyboard keep the last message above the input
            .defaultScrollAnchor(.bottom, for: .alignment)
            .defaultScrollAnchor(.bottom, for: .initialOffset)
            .defaultScrollAnchor(.bottom, for: .sizeChanges)
            .scrollDismissesKeyboard(.interactively)
            .onChange(of: conversation.messages.count) {
                if let id = conversation.messages.last?.id { withAnimation(.smooth) { proxy.scrollTo(id, anchor: .bottom) } }
            }
            .onChange(of: focused) { _, f in
                guard f, let id = conversation.messages.last?.id else { return }
                Task { try? await Task.sleep(for: .milliseconds(300)); withAnimation(.smooth) { proxy.scrollTo(id, anchor: .bottom) } }
            }
        }
        .safeAreaInset(edge: .bottom) {
            if model.isContact(peer) { inputBar } else { notContactBar }
        }
        .navigationBarTitleDisplayMode(.inline)
        // the chat owns the bottom edge (input bar): hide the tab bar for chats opened from any tab
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                if model.isContact(peer) {
                    Button { model.startCall(to: peer) } label: { Image(systemName: "phone.fill") }
                        .accessibilityLabel("اتصال صوتي")
                        .disabled(model.call != nil)
                }
            }
            ToolbarItem(placement: .principal) {
                Button { showSafety = true } label: {
                    VStack(spacing: 2) {
                        Avatar(name: peer, size: 36)
                        Text(peer).font(Theme.plex("Medium", 12)).foregroundStyle(.primary)
                    }
                }
            }
        }
        .sheet(isPresented: $showSafety) { SafetyNumberView(peer: peer) }
        .onAppear { model.open(peer: peer) }
        .onDisappear { model.activePeer = nil }
    }

    /// The server only relays messages between accepted contacts.
    var notContactBar: some View {
        Label("المراسلة متاحة بعد قبول طلب الإضافة. أرسل الطلب من «جهات الاتصال».", systemImage: "person.crop.circle.badge.questionmark")
            .font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
            .padding(14)
            .glassEffect(.regular, in: .rect(cornerRadius: 20))
            .padding(.horizontal, 12).padding(.bottom, 8)
    }

    /// iMessage-style composer: the send button lives inside the trailing end of one glass field, so the width never changes.
    var inputBar: some View {
        let empty = draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        return HStack(alignment: .bottom, spacing: 6) {
            TextField("رسالة مشفّرة", text: $draft, axis: .vertical)
                .lineLimit(1...6)
                .focused($focused)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.leading, 16).padding(.vertical, 11)
            Button {
                let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !text.isEmpty else { return }
                draft = ""
                Task { await model.send(text, to: peer) }
            } label: {
                Image(systemName: "arrow.up.circle.fill")
                    .font(.system(size: 30))
                    .symbolRenderingMode(.palette)
                    .foregroundStyle(.white, Theme.accent)
            }
            .buttonStyle(.plain)
            .frame(width: 34, height: 34)
            .padding(.trailing, 5).padding(.bottom, 5)
            .opacity(empty ? 0 : 1)
            .scaleEffect(empty ? 0.6 : 1)
            .disabled(empty)
            .accessibilityLabel("إرسال")
            .animation(.smooth(duration: 0.2), value: empty)
        }
        .frame(maxWidth: .infinity)
        .glassEffect(.regular.interactive(), in: .rect(cornerRadius: 22))
        .padding(.horizontal, 12).padding(.bottom, 8)
    }
}

/// iMessage-style bubble with a tail; drawn for the trailing side and mirrored automatically in RTL.
struct BubbleShape: Shape {
    var tail: Bool
    func path(in r: CGRect) -> Path {
        var p = Path(roundedRect: r, cornerRadius: 19, style: .continuous)
        if tail {
            let x = r.maxX, y = r.maxY
            p.move(to: CGPoint(x: x - 14, y: y - 10))
            p.addQuadCurve(to: CGPoint(x: x + 6, y: y), control: CGPoint(x: x - 2, y: y + 1))
            p.addQuadCurve(to: CGPoint(x: x - 4, y: y - 16), control: CGPoint(x: x - 4, y: y - 4))
            p.closeSubpath()
        }
        return p
    }
}

struct BubbleRow: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let tail: Bool
    let peer: String

    var body: some View {
        HStack {
            // RTL: the first child sits on the right. Sent messages go on the left, as in iOS Arabic.
            if message.outgoing { Spacer(minLength: 60) }
            Text(message.text)
                .font(Theme.plex("Regular", 17))
                .foregroundStyle(message.outgoing ? .white : .primary)
                .padding(.horizontal, 14).padding(.vertical, 9)
                .background {
                    BubbleShape(tail: tail)
                        .fill(message.outgoing ? AnyShapeStyle(Theme.accent.gradient) : AnyShapeStyle(Color(.secondarySystemFill)))
                        .scaleEffect(x: message.outgoing ? -1 : 1) // tail points to the outer edge
                }
                .overlay(alignment: message.outgoing ? .topLeading : .topTrailing) {
                    if let r = message.reaction {
                        Text(r).font(.system(size: 14)).padding(5)
                            .glassEffect(.regular, in: .circle)
                            .offset(y: -14)
                            .transition(.scale)
                    }
                }
                .contextMenu {
                    ControlGroup {
                        ForEach(ChatView.reactions, id: \.self) { e in
                            Button(e) { Task { await model.react(message.reaction == e ? nil : e, to: message.id, peer: peer) } }
                        }
                    }
                    Button("نسخ", systemImage: "doc.on.doc") { UIPasteboard.general.string = message.text }
                    if message.status == .failed {
                        Button("إعادة الإرسال", systemImage: "arrow.clockwise") { Task { await model.retry(cid: message.id, to: peer) } }
                    }
                }
                .opacity(message.status == .sending ? 0.7 : 1)
            if !message.outgoing { Spacer(minLength: 60) }
        }
        .environment(\.layoutDirection, .rightToLeft)
        .padding(.top, message.reaction == nil ? 0 : 12)
        .padding(.bottom, tail ? 6 : 0)
    }
}

struct StatusLine: View {
    let message: ChatMessage
    let peer: String
    var body: some View {
        HStack {
            Group {
                switch message.status {
                case .sending: Text("جارٍ الإرسال…")
                case .sent: Text("تم الإرسال")
                case .read: Text("تمت القراءة")
                case .failed: Text("لم يتم الإرسال — اضغط مطولًا لإعادة المحاولة").foregroundStyle(.red)
                case .received: EmptyView()
                }
            }
            .font(Theme.plex("Medium", 11)).foregroundStyle(.secondary)
            Spacer()
        }
        .environment(\.layoutDirection, .leftToRight)
        .padding(.horizontal, 6)
    }
}

struct KeyChangedCard: View {
    @Environment(AppModel.self) private var model
    let peer: String
    var body: some View {
        VStack(spacing: 8) {
            Label("تغيّر مفتاح الأمان لهذا المستخدم", systemImage: "exclamationmark.shield.fill").font(Theme.plex("SemiBold", 15))
            Text("قد يعني ذلك إعادة تثبيت التطبيق أو جهازًا جديدًا. يُنصح بالتحقق منه قبل المتابعة.")
                .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary).multilineTextAlignment(.center)
            Button("قبول المفتاح الجديد") { model.acceptNewKey(for: peer) }.buttonStyle(.glass)
        }
        .padding()
        .glassEffect(.regular.tint(.orange.opacity(0.2)), in: .rect(cornerRadius: 22))
        .padding(.vertical, 8)
    }
}
