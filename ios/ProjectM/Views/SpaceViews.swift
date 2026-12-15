// Copyright © 2026 za7ef
// 2.10.26 (Android SpaceViews.kt): a group's voice chat as a space: a host, speakers, listeners who ask to speak,
// emoji reactions, and a small bar to keep listening while using the rest of the app.
import SwiftUI

private let spaceReactions = ["❤️", "😂", "👏", "🔥", "💯", "😮", "🙏", "👍"]
private let spaceBackground = LinearGradient(colors: [Color(red: 0.23, green: 0.16, blue: 0.43), Color(red: 0.10, green: 0.08, blue: 0.20), Color(white: 0.05)],
                                             startPoint: .top, endPoint: .bottom)

struct SpaceView: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    @State private var person: String?
    @State private var showHands = false
    @State private var showReact = false
    @State private var confirmEnd = false
    @State private var inviteSeen = false

    var gid: String { call.gid ?? "" }
    var sp: VoiceChatState { model.voiceChats[gid] ?? VoiceChatState() }
    var ended: Bool { if case .ended = call.phase { return true } else { return false } }
    var host: Bool { model.canHost(gid) }
    var speaker: Bool { sp.speakers.contains(model.me) }

    var body: some View {
        ZStack(alignment: .bottom) {
            spaceBackground.ignoresSafeArea()
            VStack(spacing: 0) {
                header
                Label("مشفّرة من طرف لطرف", systemImage: "lock.fill")
                    .font(Theme.plex("Regular", 12)).foregroundStyle(.white.opacity(0.85))
                    .padding(.horizontal, 12).padding(.vertical, 5).glassEffect(.regular, in: .capsule)
                if !inviteSeen, sp.invited.contains(model.me), !speaker, !ended { invite }
                ScrollView {
                    VStack(alignment: .leading, spacing: 10) {
                        label(String(localized: "المتحدثون") + " · \(sp.speakers.count)")
                        people(sp.speakers, size: 68)
                        label(String(localized: "المستمعون") + " · \(sp.listeners.count)").padding(.top, 14)
                        if sp.listeners.isEmpty {
                            Text("لا يوجد مستمعون بعد").font(Theme.plex("Regular", 14)).foregroundStyle(.white.opacity(0.55))
                        }
                        people(sp.listeners, size: 54)
                    }
                    .padding(16)
                }
                controls
            }
            if showReact {
                HStack(spacing: 4) {
                    ForEach(spaceReactions, id: \.self) { e in
                        Button { model.spaceReact(gid, e); showReact = false } label: { Text(e).font(.system(size: 28)).padding(6) }
                            .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 10).padding(.vertical, 6)
                .glassEffect(.regular, in: .capsule)
                .padding(.bottom, 96)
                .transition(.scale.combined(with: .opacity))
            }
        }
        .foregroundStyle(.white)
        .environment(\.colorScheme, .dark)
        .animation(.smooth, value: showReact)
        .animation(.smooth, value: sp)
        .sheet(item: Binding(get: { person.map { IdentifiedUser(id: $0) } }, set: { person = $0?.id })) { u in
            SpacePersonSheet(gid: gid, user: u.id).presentationDetents([.medium])
        }
        .sheet(isPresented: $showHands) { SpaceHandsSheet(gid: gid).presentationDetents([.medium, .large]) }
        .confirmationDialog("إنهاء الغرفة الصوتية للجميع؟", isPresented: $confirmEnd, titleVisibility: .visible) {
            Button("إنهاء", role: .destructive) { model.spaceAction(gid, "end") }
        }
    }

    var header: some View {
        HStack {
            Button { call.minimized = true } label: {
                Image(systemName: "chevron.down").font(.system(size: 17, weight: .semibold)).frame(width: 40, height: 40)
            }
            .glassEffect(.regular.interactive(), in: .circle)
            .accessibilityLabel("تصغير")
            Spacer()
            VStack(spacing: 3) {
                Text(call.title ?? String(localized: "غرفة صوتية")).font(Theme.plex("SemiBold", 18)).lineLimit(1)
                HStack(spacing: 6) {
                    if ended { CallView.statusLine(call) } else {
                        SpaceLiveTag()
                        Text("\(sp.people) شخص")
                    }
                }
                .font(Theme.plex("Regular", 13)).foregroundStyle(.white.opacity(0.8))
            }
            Spacer()
            if host && !ended {
                Button { confirmEnd = true } label: { Text("إنهاء").font(Theme.plex("SemiBold", 14)).padding(.horizontal, 12).frame(height: 36) }
                    .glassEffect(.regular.tint(.red).interactive(), in: .capsule)
            } else { Color.clear.frame(width: 40, height: 40) }
        }
        .padding(.horizontal, 16).padding(.vertical, 8)
    }

    var invite: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("المضيف يدعوك للكلام").font(Theme.plex("SemiBold", 16))
            HStack(spacing: 10) {
                Button { model.spaceAction(gid, "speak") } label: { Text("تحدّث").frame(maxWidth: .infinity).frame(height: 44) }
                    .glassEffect(.regular.tint(Theme.accent).interactive(), in: .capsule)
                Button { inviteSeen = true } label: { Text("لاحقًا").frame(maxWidth: .infinity).frame(height: 44) }
                    .glassEffect(.regular.interactive(), in: .capsule)
            }
            .font(Theme.plex("SemiBold", 15))
        }
        .padding(16).glassEffect(.regular, in: .rect(cornerRadius: 20)).padding(16)
    }

    func label(_ t: String) -> some View { Text(t).font(Theme.plex("SemiBold", 13)).foregroundStyle(.white.opacity(0.7)) }

    func people(_ users: [String], size: CGFloat) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4), spacing: 14) {
            ForEach(users, id: \.self) { u in
                SpaceAvatar(call: call, user: u, sp: sp, size: size)
                    .onTapGesture { if host && u != model.me { person = u } }
            }
        }
    }

    var controls: some View {
        HStack(spacing: 10) {
            Button { model.endFromUI() } label: { Text("مغادرة").font(Theme.plex("SemiBold", 16)).foregroundStyle(.red).padding(.horizontal, 18).frame(height: 48) }
                .glassEffect(.regular.interactive(), in: .capsule)
            Spacer()
            if host && !sp.hands.isEmpty {
                circle("hand.raised.fill", String(localized: "طلبات الكلام")) { showHands = true }
                    .overlay(alignment: .topTrailing) {
                        Text("\(sp.hands.count)").font(.system(size: 11, weight: .bold)).padding(.horizontal, 5).frame(minHeight: 18)
                            .background(.red, in: .capsule)
                    }
            }
            circle("face.smiling", String(localized: "تفاعل")) { showReact.toggle() }
            AudioRouteButton(call: call, large: false)
            if speaker {
                circle(call.muted ? "mic.slash.fill" : "mic.fill", String(localized: "كتم"), on: !call.muted, big: true) { model.spaceToggleMic(gid) }
            } else {
                let raised = sp.hands.contains(model.me)
                circle("hand.raised.fill", raised ? String(localized: "إلغاء الطلب") : String(localized: "اطلب الكلام"), on: raised, big: true) {
                    model.spaceAction(gid, "hand", ["up": !raised])
                }
            }
        }
        .padding(.horizontal, 16).padding(.bottom, 18).padding(.top, 6)
        .disabled(ended)
    }

    func circle(_ icon: String, _ title: String, on: Bool = false, big: Bool = false, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: big ? 22 : 18, weight: .semibold)).frame(width: big ? 56 : 46, height: big ? 56 : 46)
        }
        .buttonStyle(.plain)
        .glassEffect(on ? Glass.regular.tint(Theme.accent).interactive() : Glass.regular.interactive(), in: .circle)
        .accessibilityLabel(title)
    }
}

private struct IdentifiedUser: Identifiable { let id: String }

private struct SpaceAvatar: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    let user: String
    let sp: VoiceChatState
    let size: CGFloat
    var body: some View {
        let talking = call.speaking.contains(user)
        VStack(spacing: 3) {
            ZStack {
                PeerAvatar(peer: user, size: size)
                    .padding(4)
                    .overlay(Circle().stroke(Color.green, lineWidth: talking ? 3 : 0))
                    .scaleEffect(talking ? 1.06 : 1)
                    .animation(talking ? .easeInOut(duration: 0.45).repeatForever() : .default, value: talking)
                if sp.speakers.contains(user), sp.muted.contains(user) {
                    Image(systemName: "mic.slash.fill").font(.system(size: 11)).frame(width: 22, height: 22).background(.red, in: .circle)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                }
                if sp.hands.contains(user) {
                    Image(systemName: "hand.raised.fill").font(.system(size: 12)).frame(width: 24, height: 24).background(Theme.accent, in: .circle)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                }
                if let r = call.reactions.last(where: { $0.user == user }) { FloatingEmoji(emoji: r.emoji).id(r.id) }
            }
            .frame(width: size + 8, height: size + 8)
            Text(user == model.me ? String(localized: "أنت") : model.displayName(user)).font(Theme.plex("Regular", 13)).lineLimit(1)
            if user == sp.host { Text("المضيف").font(Theme.plex("Regular", 11)).foregroundStyle(.white.opacity(0.6)) }
            else if sp.speakers.contains(user) { Text("متحدث").font(Theme.plex("Regular", 11)).foregroundStyle(.white.opacity(0.6)) }
        }
    }
}

private struct FloatingEmoji: View {
    let emoji: String
    @State private var t: CGFloat = 0
    var body: some View {
        Text(emoji).font(.system(size: 30))
            .offset(y: -60 * t).opacity(1 - t * t).scaleEffect(0.8 + t * 0.4)
            .onAppear { withAnimation(.easeOut(duration: 2.4)) { t = 1 } }
    }
}

struct SpaceLiveTag: View {
    @State private var on = false
    var body: some View {
        HStack(spacing: 4) {
            Circle().fill(.white).frame(width: 6, height: 6).opacity(on ? 1 : 0.45)
            Text("مباشر").font(.system(size: 11, weight: .bold))
        }
        .foregroundStyle(.white).padding(.horizontal, 7).padding(.vertical, 2).background(.red, in: .capsule)
        .onAppear { withAnimation(.easeInOut(duration: 0.7).repeatForever()) { on = true } }
    }
}

private struct SpacePersonSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let gid: String
    let user: String
    var body: some View {
        let sp = model.voiceChats[gid] ?? VoiceChatState()
        let speaker = sp.speakers.contains(user)
        NavigationStack {
            List {
                Section {
                    VStack(spacing: 6) {
                        PeerAvatar(peer: user, size: 64)
                        Text(model.displayName(user)).font(Theme.plex("SemiBold", 18))
                        Text(speaker ? "متحدث" : "مستمع").font(Theme.plex("Regular", 13)).foregroundStyle(.secondary)
                    }.frame(maxWidth: .infinity)
                }
                Section {
                    if !speaker {
                        Button(sp.hands.contains(user) ? "اسمح بالكلام" : "ادعُه للكلام", systemImage: "mic.fill") { act("role", ["role": "speaker"]) }
                    } else if user != sp.host {
                        if !sp.muted.contains(user) { Button("اكتم الصوت", systemImage: "mic.slash.fill") { act("mute") } }
                        Button("انقله للمستمعين", systemImage: "headphones") { act("role", ["role": "listener"]) }
                    }
                    if user != sp.host { Button("أزِله من الغرفة الصوتية", systemImage: "person.badge.minus", role: .destructive) { act("remove") } }
                }
            }
        }
    }
    func act(_ a: String, _ extra: [String: Any] = [:]) {
        model.spaceAction(gid, a, extra.merging(["username": user]) { $1 }); dismiss()
    }
}

private struct SpaceHandsSheet: View {
    @Environment(AppModel.self) private var model
    let gid: String
    var body: some View {
        let sp = model.voiceChats[gid] ?? VoiceChatState()
        NavigationStack {
            List(sp.hands, id: \.self) { u in
                HStack(spacing: 12) {
                    PeerAvatar(peer: u, size: 40)
                    Text(model.displayName(u)).font(Theme.plex("Medium", 16)).lineLimit(1)
                    Spacer()
                    Button("اسمح بالكلام") { model.spaceAction(gid, "role", ["username": u, "role": "speaker"]) }
                        .buttonStyle(.borderedProminent).tint(Theme.accent).font(Theme.plex("SemiBold", 14))
                }
            }
            .navigationTitle("طلبات الكلام").navigationBarTitleDisplayMode(.inline)
        }
    }
}

/// the small bar above the tab bar while a space is minimized
struct SpaceMiniBar: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    var body: some View {
        let gid = call.gid ?? ""
        let sp = model.voiceChats[gid] ?? VoiceChatState()
        HStack(spacing: 10) {
            ZStack(alignment: .leading) {
                ForEach(Array(sp.speakers.prefix(3).enumerated()), id: \.offset) { i, u in
                    PeerAvatar(peer: u, size: 36)
                        .overlay(Circle().stroke(call.speaking.contains(u) ? Color.green : Color.clear, lineWidth: 2))
                        .offset(x: CGFloat(i) * 18)
                }
            }
            .frame(width: 36 + CGFloat(max(min(sp.speakers.count, 3) - 1, 0)) * 18, alignment: .leading)
            VStack(alignment: .leading, spacing: 2) {
                Text(call.title ?? String(localized: "غرفة صوتية")).font(Theme.plex("SemiBold", 15)).lineLimit(1)
                HStack(spacing: 6) { SpaceLiveTag(); Text("\(sp.people) شخص").font(Theme.plex("Regular", 12)).foregroundStyle(.white.opacity(0.75)) }
            }
            Spacer()
            if sp.speakers.contains(model.me) {
                Button { model.spaceToggleMic(gid) } label: {
                    Image(systemName: call.muted ? "mic.slash.fill" : "mic.fill").frame(width: 40, height: 40)
                }.glassEffect(call.muted ? Glass.regular.interactive() : Glass.regular.tint(Theme.accent).interactive(), in: .circle)
            }
            Button { model.endFromUI() } label: { Image(systemName: "xmark").font(.system(size: 14, weight: .bold)).frame(width: 40, height: 40) }
                .glassEffect(.regular.tint(.red).interactive(), in: .circle)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 10).frame(height: 60)
        .background(LinearGradient(colors: [Color(red: 0.29, green: 0.21, blue: 0.56), Color(red: 0.16, green: 0.12, blue: 0.29)], startPoint: .leading, endPoint: .trailing),
                    in: .capsule)
        .contentShape(.capsule)
        .onTapGesture { call.minimized = false }
        .padding(.horizontal, 12).padding(.bottom, 64)
    }
}

/// «مباشر» on a group's row in the chats list while its space is live; tapping joins.
struct SpaceLiveChip: View {
    @Environment(AppModel.self) private var model
    let gid: String
    @State private var wave = false
    var body: some View {
        if let st = model.voiceChats[gid], st.live {
            Button {
                if let c = model.call, c.gid == gid { c.minimized = false } else { model.joinVoiceChat(gid) }
            } label: {
                HStack(spacing: 5) {
                    HStack(alignment: .center, spacing: 2) {
                        ForEach(0..<3) { i in
                            Capsule().fill(Theme.accent).frame(width: 2.5, height: wave ? ([12, 6, 10] as [CGFloat])[i] : ([5, 12, 6] as [CGFloat])[i])
                        }
                    }
                    .frame(height: 12)
                    Text("مباشر · \(st.people) شخص").font(Theme.plex("SemiBold", 12))
                }
                .foregroundStyle(Theme.accent).padding(.horizontal, 9).padding(.vertical, 3)
                .background(Theme.accent.opacity(0.18), in: .capsule)
            }
            .buttonStyle(.borderless)
            .onAppear { withAnimation(.easeInOut(duration: 0.42).repeatForever()) { wave = true } }
        }
    }
}
