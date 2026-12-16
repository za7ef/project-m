// Copyright © 2026 za7ef
// 2.10.25 (Android GroupCallViews.kt): calls with more than two people: a grid of people (video when their camera is on),
// who is in the call, and adding someone from contacts.
import SwiftUI
import AVFoundation

struct GroupCallStage: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    @State private var showPeople = false
    @State private var showAdd = false

    var ended: Bool { if case .ended = call.phase { return true } else { return false } }

    var body: some View {
        ZStack {
            LinearGradient(colors: [Color(red: 0.23, green: 0.16, blue: 0.43), .black], startPoint: .top, endPoint: .bottom).ignoresSafeArea()
            VStack(spacing: 10) {
                HStack {
                    Button { showPeople = true } label: {
                        Label("\(call.participants.count + 1)", systemImage: "person.2.fill")
                            .font(Theme.plex("Medium", 14)).padding(.horizontal, 12).padding(.vertical, 8)
                    }
                    .glassEffect(.regular.interactive(), in: .capsule)
                    Spacer()
                    VStack(spacing: 2) {
                        Text(call.title ?? String(localized: "مكالمة جماعية")).font(Theme.plex("SemiBold", 17)).lineLimit(1)
                        CallView.statusLine(call).font(Theme.plex("Regular", 13)).foregroundStyle(.white.opacity(0.75))
                    }
                    Spacer()
                    Button { showAdd = true } label: {
                        Image(systemName: "person.badge.plus").font(.system(size: 17, weight: .semibold)).frame(width: 40, height: 40)
                    }
                    .glassEffect(.regular.interactive(), in: .circle)
                    .disabled(ended || call.isIncoming || call.gid != nil)
                    .accessibilityLabel("إضافة شخص")
                }
                .foregroundStyle(.white)
                .padding(.horizontal, 16)

                grid.padding(.horizontal, 10)

                GlassEffectContainer(spacing: 14) {
                    HStack(spacing: 14) {
                        RoundButton(icon: call.muted ? "mic.slash.fill" : "mic.fill", title: String(localized: "كتم"), on: call.muted) {
                            model.setMuted(!call.muted, fromSystem: false)
                        }
                        AudioRouteButton(call: call)
                        RoundButton(icon: call.cameraOn ? "video.fill" : "video.slash.fill", title: String(localized: "فيديو"), on: call.cameraOn,
                                    disabled: call.phase != .active) { model.toggleCamera() }
                        RoundButton(icon: "phone.down.fill", title: String(localized: "إنهاء"), tint: .red) { model.endFromUI() }
                    }
                }
                .padding(.bottom, 24)
                .disabled(ended)
            }
        }
        .environment(\.colorScheme, .dark)
        .sheet(isPresented: $showPeople) { ParticipantsSheet(call: call, onAdd: { showPeople = false; showAdd = true }) }
        .sheet(isPresented: $showAdd) { AddPeopleSheet(call: call) }
    }

    var grid: some View {
        let n = call.participants.count + 1
        let cols = n <= 2 ? 1 : 2
        return GeometryReader { g in
            let rows = Int(ceil(Double(n) / Double(cols)))
            let gaps = CGFloat((rows - 1) * 8)
            let h = max(CGFloat(60), (g.size.height - gaps) / CGFloat(rows))
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: cols), spacing: 8) {
                SelfTile(call: call).frame(height: h)
                ForEach(call.participants) { p in PersonTile(call: call, p: p).frame(height: h) }
            }
        }
    }
}

private struct SelfTile: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    var body: some View {
        ZStack {
            Color.white.opacity(0.08)
            if call.cameraOn, let s = call.previewSession as? AVCaptureSession {
                CameraPreview(session: s, mirrored: call.frontCamera)
            } else {
                PeerAvatar(peer: model.me, size: 72)
            }
        }
        .clipShape(.rect(cornerRadius: 20, style: .continuous))
        .overlay(alignment: .bottomLeading) { TileName(name: String(localized: "أنت"), muted: call.muted) }
    }
}

private struct PersonTile: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    let p: CallParticipant
    var body: some View {
        ZStack {
            Color.white.opacity(0.08)
            if p.camera, let layer = (p.side == call.primarySide ? model.screenReceiver : model.tileReceivers[p.side])?.layer {
                DisplayLayerView(layer: layer)
            } else {
                VStack(spacing: 8) {
                    PeerAvatar(peer: p.user, size: 72)
                        .overlay(Circle().stroke(Color.green, lineWidth: call.speaking.contains(p.user) ? 3 : 0).padding(-4))
                    if !p.joined { Text("يرن…").font(Theme.plex("Regular", 13)).foregroundStyle(.white.opacity(0.7)) }
                }
            }
        }
        .clipShape(.rect(cornerRadius: 20, style: .continuous))
        .overlay(alignment: .bottomLeading) { TileName(name: model.displayName(p.user), muted: false) }
        .opacity(p.joined ? 1 : 0.7)
    }
}

private struct TileName: View {
    let name: String
    let muted: Bool
    var body: some View {
        HStack(spacing: 4) {
            if muted { Image(systemName: "mic.slash.fill").font(.system(size: 11)) }
            Text(name).font(Theme.plex("Medium", 13)).lineLimit(1)
        }
        .foregroundStyle(.white).padding(.horizontal, 10).padding(.vertical, 5)
        .glassEffect(.regular, in: .capsule).padding(8)
    }
}

struct ParticipantsSheet: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    let onAdd: () -> Void
    var body: some View {
        NavigationStack {
            List {
                if call.gid == nil, !call.isIncoming {
                    Button(action: onAdd) { Label("إضافة شخص", systemImage: "person.badge.plus").foregroundStyle(Theme.accent) }
                        .disabled(call.participants.count + 1 >= AppModel.maxPeople)
                }
                Section {
                    HStack(spacing: 12) { PeerAvatar(peer: model.me, size: 40); Text("أنت").font(Theme.plex("Medium", 16)); Spacer() }
                    ForEach(call.participants) { p in
                        HStack(spacing: 12) {
                            PeerAvatar(peer: p.user, size: 40)
                            Text(model.displayName(p.user)).font(Theme.plex("Medium", 16)).lineLimit(1)
                            Spacer()
                            Text(p.joined ? String(localized: "في المكالمة") : String(localized: "يرن…"))
                                .font(Theme.plex("Regular", 13)).foregroundStyle(p.joined ? Color.green : Color.secondary)
                        }
                    }
                } header: { Text("\(call.participants.count + 1) من \(AppModel.maxPeople)") }
            }
            .navigationTitle("في المكالمة").navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.medium, .large])
    }
}

/// WhatsApp-like picker: search, chosen people as chips, frequent contacts, then everyone A–Z with a letter index.
struct AddPeopleSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let call: ActiveCall
    @State private var query = ""
    @State private var picked: [String] = []

    var room: Int { AppModel.maxPeople - (call.participants.count + 1) }
    var candidates: [String] {
        model.contacts.contacts.filter { u in call.sideOf(u) == nil && u != model.me }
            .filter { query.isEmpty || model.displayName($0).localizedCaseInsensitiveContains(query) || $0.localizedCaseInsensitiveContains(query) }
    }
    var frequent: [String] {
        var n: [String: Int] = [:]
        for r in model.callLog.prefix(200) { n[r.peer, default: 0] += 1 }
        return candidates.filter { n[$0] != nil }.sorted { n[$0]! > n[$1]! }.prefix(5).map { $0 }
    }
    var letters: [(String, [String])] {
        let all = candidates.sorted { model.displayName($0).localizedCompare(model.displayName($1)) == .orderedAscending }
        let g = Dictionary(grouping: all) { String(model.displayName($0).prefix(1)).uppercased() }
        return g.keys.sorted { $0.localizedCompare($1) == .orderedAscending }.map { ($0, g[$0]!) }
    }

    var body: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                List {
                    if !picked.isEmpty {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                ForEach(picked, id: \.self) { u in
                                    Button { picked.removeAll { $0 == u } } label: {
                                        HStack(spacing: 6) {
                                            PeerAvatar(peer: u, size: 24)
                                            Text(model.displayName(u)).font(Theme.plex("Medium", 14)).lineLimit(1)
                                            Image(systemName: "xmark").font(.system(size: 10, weight: .bold))
                                        }
                                        .padding(.leading, 4).padding(.trailing, 10).padding(.vertical, 4)
                                        .background(Theme.accent.opacity(0.18), in: .capsule)
                                    }.buttonStyle(.plain)
                                }
                            }
                        }
                        .listRowInsets(EdgeInsets(top: 6, leading: 12, bottom: 6, trailing: 12))
                    }
                    if query.isEmpty, !frequent.isEmpty {
                        Section("متكرر") { ForEach(frequent, id: \.self) { row($0) } }
                    }
                    ForEach(letters, id: \.0) { l in
                        Section(l.0) { ForEach(l.1, id: \.self) { row($0) } }.id(l.0)
                    }
                    if candidates.isEmpty { Text("لا توجد جهات اتصال").foregroundStyle(.secondary) }
                }
                .overlay(alignment: .trailing) {
                    if query.isEmpty, letters.count > 4 {
                        VStack(spacing: 2) {
                            ForEach(letters, id: \.0) { l in
                                Button(l.0) { proxy.scrollTo(l.0, anchor: .top) }.font(.system(size: 11, weight: .semibold)).foregroundStyle(Theme.accent)
                            }
                        }.padding(.trailing, 4)
                    }
                }
            }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "بحث")
            .navigationTitle("إضافة إلى المكالمة").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
                ToolbarItem(placement: .principal) {
                    VStack(spacing: 0) {
                        Text("إضافة إلى المكالمة").font(Theme.plex("SemiBold", 16))
                        Text("\(picked.count)/\(max(room, 0))").font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                    }
                }
            }
            .safeAreaInset(edge: .bottom) {
                Button {
                    for u in picked { if let err = model.addPerson(u) { model.lastError = err; break } }
                    dismiss()
                } label: {
                    Text("إضافة إلى المكالمة").font(Theme.plex("SemiBold", 17)).frame(maxWidth: .infinity).frame(height: 50)
                }
                .buttonStyle(.glassProminent).tint(Theme.accent)
                .disabled(picked.isEmpty).padding(.horizontal, 16).padding(.bottom, 8)
            }
        }
    }

    func row(_ u: String) -> some View {
        let on = picked.contains(u)
        return Button {
            if on { picked.removeAll { $0 == u } } else if picked.count < room { picked.append(u) }
        } label: {
            HStack(spacing: 12) {
                PeerAvatar(peer: u, size: 40)
                VStack(alignment: .leading, spacing: 1) {
                    Text(model.displayName(u)).font(Theme.plex("Medium", 16)).lineLimit(1)
                    Text("@" + u).font(Theme.plex("Regular", 13)).foregroundStyle(.secondary)
                }
                Spacer()
                Image(systemName: on ? "checkmark.circle.fill" : "circle").font(.system(size: 22))
                    .foregroundStyle(on ? Theme.accent : Color.secondary)
            }
        }
        .buttonStyle(.plain)
        .disabled(!on && picked.count >= room)
    }
}
