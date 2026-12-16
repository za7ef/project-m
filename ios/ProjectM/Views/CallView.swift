// Copyright © 2026 za7ef
import SwiftUI

/// Full-screen call UI (Liquid Glass). Shown for incoming, outgoing and active calls.
struct CallView: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    @State private var showAdd = false

    /// 2.8: video layout whenever a camera is involved (a video call, or a voice call where either side turned one on).
    var isVideo: Bool { call.video || call.cameraOn || (call.remoteCamera && call.remoteSharing) }

    var body: some View {
        stage
            .overlay(alignment: .topLeading) {
                // 2.10.34: collapse the call and keep using the app (a live voice group has its own)
                if call.gid == nil && !call.isIncoming && !call.isEnded { CallMinimizeButton(call: call) }
            }
    }

    @ViewBuilder var stage: some View {
        if call.gid != nil {
            SpaceView(call: call)           // 2.10.26 a group's space
        } else if call.multi {
            GroupCallStage(call: call)      // 2.10.25 three or more people
        } else if isVideo {
            VideoCallStage(call: call)
                .environment(\.colorScheme, .dark)
                .transition(.opacity)
        } else {
            voice
        }
    }

    var voice: some View {
        ZStack {
            LinearGradient(colors: Theme.avatarGradients[abs(call.peer.unicodeScalars.reduce(0) { $0 &+ Int($1.value) }) % Theme.avatarGradients.count]
                .map { $0.opacity(0.55) } + [.black], startPoint: .top, endPoint: .bottom)
                .ignoresSafeArea()

            VStack(spacing: 14) {
                Spacer().frame(height: 40)
                PeerAvatar(peer: call.peer, size: 120)
                    .overlay(Circle().stroke(.white.opacity(call.phase == .active ? 0.6 : 0), lineWidth: 3))
                Text(model.displayName(call.peer)).font(Theme.plex("SemiBold", 30)).foregroundStyle(.white)
                Text("@" + call.peer).font(Theme.plex("Regular", 15)).foregroundStyle(.white.opacity(0.7))
                status.font(Theme.plex("Medium", 17)).foregroundStyle(.white.opacity(0.85))
                Label("مكالمة مشفّرة من طرف لطرف", systemImage: "lock.fill")
                    .font(Theme.plex("Regular", 12)).foregroundStyle(.white.opacity(0.85))
                    .padding(.horizontal, 12).padding(.vertical, 6)
                    .glassEffect(.regular, in: .capsule)
                Spacer()
                controls
                    .padding(.bottom, 40)
            }
            .padding(.horizontal, 24)
        }
        .overlay(alignment: .top) {
            if call.remoteSharing && !call.remoteCamera && model.screenViewerHidden {
                Button { model.screenViewerHidden = false } label: {
                    Label("عرض شاشة \(model.displayName(call.peer))", systemImage: "rectangle.on.rectangle")
                        .font(Theme.plex("Medium", 14)).padding(.horizontal, 16).padding(.vertical, 10)
                }
                .glassEffect(.regular.tint(Theme.accent).interactive(), in: .capsule)
                .foregroundStyle(.white)
                .padding(.top, 8)
            }
        }
        .overlay {
            if call.remoteSharing && !call.remoteCamera && !model.screenViewerHidden, let layer = model.screenReceiver?.layer {
                RemoteScreenView(call: call, layer: layer).transition(.opacity)
            }
        }
        .animation(.smooth, value: call.remoteSharing)
        .onChange(of: call.remoteSharing) { _, on in if on { model.screenViewerHidden = false } }
        .environment(\.colorScheme, .dark)
        .sheet(isPresented: $showAdd) { AddPeopleSheet(call: call) }
    }

    @ViewBuilder var status: some View { Self.statusLine(call) }

    @ViewBuilder static func statusLine(_ call: ActiveCall) -> some View {
        switch call.phase {
        case .calling: Text(call.peerRinging ? String(localized: "يرن…") : String(localized: "جارٍ الاتصال…"))
        case .incoming: Text(call.video ? String(localized: "مكالمة فيديو واردة") : String(localized: "مكالمة صوتية واردة"))
        case .connecting: Text("جارٍ التوصيل…")
        case .active:
            TimelineView(.periodic(from: .now, by: 1)) { ctx in
                Text(Self.duration(ctx.date.timeIntervalSince(call.connectedAt ?? ctx.date))).monospacedDigit()
            }
        case .ended(let reason): Text(reason)
        }
    }

    static func duration(_ t: TimeInterval) -> String {
        let s = max(0, Int(t))
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
    }

    @ViewBuilder var controls: some View {
        if call.phase == .incoming {
            GlassEffectContainer(spacing: 60) {
                HStack(spacing: 60) {
                    RoundButton(icon: "phone.down.fill", title: String(localized: "رفض"), tint: .red) { model.endFromUI() }
                    RoundButton(icon: "phone.fill", title: String(localized: "رد"), tint: .green) { model.answerFromUI() }
                }
            }
        } else {
            VStack(spacing: 28) {
                GlassEffectContainer(spacing: 14) {
                    HStack(spacing: 14) {
                        RoundButton(icon: call.muted ? "mic.slash.fill" : "mic.fill", title: String(localized: "كتم"), on: call.muted) {
                            model.setMuted(!call.muted, fromSystem: false)
                        }
                        AudioRouteButton(call: call)
                        // 2.8: voice → video
                        RoundButton(icon: "video.fill", title: String(localized: "فيديو"), disabled: call.phase != .active) { model.startCamera() }
                        ScreenShareButton(call: call)
                    }
                }
                // 2.10.25: add someone to the call
                if !call.isIncoming {
                    Button { showAdd = true } label: {
                        Label("إضافة شخص", systemImage: "person.badge.plus").font(Theme.plex("Medium", 15))
                            .padding(.horizontal, 16).padding(.vertical, 10)
                    }
                    .glassEffect(.regular.interactive(), in: .capsule).foregroundStyle(.white)
                    .disabled(call.phase != .active)
                }
                RoundButton(icon: "phone.down.fill", title: String(localized: "إنهاء"), tint: .red) { model.endFromUI() }
            }
            .disabled({ if case .ended = call.phase { return true } else { return false } }())
        }
    }
}

struct RoundButton: View {
    let icon: String
    let title: String
    var tint: Color? = nil
    var on = false
    var disabled = false
    let action: () -> Void

    var glass: Glass {
        if let tint { return Glass.regular.tint(tint).interactive() }
        return on ? Glass.regular.tint(.white).interactive() : Glass.regular.interactive()
    }

    var body: some View {
        VStack(spacing: 8) {
            Button(action: action) {
                Image(systemName: icon)
                    .font(.system(size: 26, weight: .semibold))
                    .foregroundStyle(on ? .black : .white)
                    .frame(width: 72, height: 72)
            }
            .buttonStyle(.plain)
            .contentShape(.circle)          // 2.8.5: whole circle is tappable
            .glassEffect(glass, in: .circle)
            .disabled(disabled)
            .opacity(disabled ? 0.4 : 1)
            .accessibilityLabel(title)
            Text(title).font(Theme.plex("Regular", 13)).foregroundStyle(.white.opacity(0.9))
        }
    }
}
