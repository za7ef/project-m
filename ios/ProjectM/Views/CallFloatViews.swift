// Copyright © 2026 za7ef
import SwiftUI
import AVFoundation

/// 2.10.34: what floats over the app while a call is minimized (outside the chat it belongs to).
struct MinimizedCallLayer: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let c = model.call, c.minimized {
            if let g = c.gid {
                if model.visibleChat != ChatID.group(g) { SpaceBubble(call: c, gid: g) }
            } else if CallFloat.showsVideo(c) {
                CallPiPWindow(call: c)
            } else if CallFloat.voiceBubble && (c.multi || model.visibleChat != c.peer) {
                CallBubble(call: c)
            }
        }
    }
}

@MainActor
enum CallFloat {
    /// How a minimized voice call is reached from outside its chat (pending Mohammed's choice); the
    /// draggable bubble is kept ready behind this switch. Inside the chat, the header pill returns to it.
    static let voiceBubble = true
    static func showsVideo(_ c: ActiveCall) -> Bool {
        if c.multi { return false }
        return c.video || c.cameraOn || (c.remoteCamera && c.remoteSharing)
    }
}

/// A voice call shrunk to a draggable bubble: avatar, green pulse while connected, timer underneath.
/// Snaps to the nearest side edge inside the safe area and remembers where it was left.
struct CallBubble: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    @AppStorage("callBubbleLeft") private var left = false
    @AppStorage("callBubbleY") private var relY = 0.3
    @State private var drag: CGSize = .zero
    @State private var pulse = false
    private let side: CGFloat = 64
    private let tall: CGFloat = 86

    var body: some View {
        GeometryReader { g in
            let maxX = max(g.size.width - side - 16, 0)
            let maxY = max(g.size.height - tall - 16, 0)
            let baseX: CGFloat = left ? 0 : maxX
            let baseY = CGFloat(relY) * maxY
            let px = min(max(baseX + drag.width, 0), maxX) + 8 + side / 2
            let py = min(max(baseY + drag.height, 0), maxY) + 8 + tall / 2
            content
                .position(x: px, y: py)
                .gesture(DragGesture()
                    .onChanged { v in drag = v.translation }
                    .onEnded { v in
                        let endX = min(max(baseX + v.translation.width, 0), maxX)
                        let endY = min(max(baseY + v.translation.height, 0), maxY)
                        withAnimation(.spring(duration: 0.35, bounce: 0.25)) {
                            left = endX < maxX / 2
                            relY = maxY > 0 ? Double(endY / maxY) : 0
                            drag = .zero
                        }
                    })
        }
        // 2.10.34: drag and snap in screen coordinates, never mirrored in RTL
        .environment(\.layoutDirection, .leftToRight)
    }

    var active: Bool { call.phase == .active }

    var content: some View {
        let grow: CGFloat = (active && pulse) ? 1.12 : 1.0
        let ringColor: Color = active ? .green : .white.opacity(0.5)
        return VStack(spacing: 4) {
            ZStack {
                Circle().stroke(ringColor, lineWidth: 3).frame(width: side, height: side).scaleEffect(grow)
                PeerAvatar(peer: call.peer, size: 54)
            }
            .frame(width: side, height: side)
            CallView.statusLine(call)
                .font(.system(size: 11, weight: .semibold)).monospacedDigit().lineLimit(1)
                .foregroundStyle(.white)
                .padding(.horizontal, 6).padding(.vertical, 2)
                .background(Color.green.opacity(active ? 0.9 : 0.0), in: .capsule)
                .background(Color.black.opacity(0.6), in: .capsule)
        }
        .frame(width: side + 16, height: tall)
        .contentShape(.rect)
        .onTapGesture { call.minimized = false }
        .accessibilityLabel(Text("العودة للمكالمة"))
        .onAppear { withAnimation(.easeInOut(duration: 0.8).repeatForever(autoreverses: true)) { pulse = true } }
    }
}

/// A video call shrunk to a draggable window showing the other side's video; snaps to the nearest corner.
/// The system PiP host stays attached, so backgrounding the app still hands the video to iOS PiP.
struct CallPiPWindow: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    @AppStorage("callPiPLeft") private var left = false
    @AppStorage("callPiPTop") private var top = true
    @State private var drag: CGSize = .zero
    private let w: CGFloat = 112
    private let h: CGFloat = 168

    var body: some View {
        GeometryReader { g in
            let maxX = max(g.size.width - w - 24, 0)
            let maxY = max(g.size.height - h - 24, 0)
            let baseX: CGFloat = left ? 0 : maxX
            let baseY: CGFloat = top ? 0 : maxY
            let px = min(max(baseX + drag.width, 0), maxX) + 12 + w / 2
            let py = min(max(baseY + drag.height, 0), maxY) + 12 + h / 2
            window
                .position(x: px, y: py)
                .gesture(DragGesture()
                    .onChanged { v in drag = v.translation }
                    .onEnded { v in
                        let endX = baseX + v.predictedEndTranslation.width
                        let endY = baseY + v.predictedEndTranslation.height
                        withAnimation(.spring(duration: 0.35, bounce: 0.2)) {
                            left = endX < maxX / 2
                            top = endY < maxY / 2
                            drag = .zero
                        }
                    })
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    var window: some View {
        ZStack(alignment: .bottom) {
            Color.black
            if call.remoteCamera && call.remoteSharing, let layer = model.screenReceiver?.layer {
                DisplayLayerView(layer: layer)
            } else {
                PeerAvatar(peer: call.peer, size: 56).frame(maxHeight: .infinity)
            }
            CallView.statusLine(call)
                .font(.system(size: 11, weight: .semibold)).monospacedDigit().lineLimit(1)
                .foregroundStyle(.white)
                .padding(.horizontal, 6).padding(.vertical, 2)
                .background(Color.black.opacity(0.55), in: .capsule)
                .padding(.bottom, 6)
        }
        .frame(width: w, height: h)
        .clipShape(.rect(cornerRadius: 16, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(Color.white.opacity(0.25), lineWidth: 1))
        .shadow(color: Color.black.opacity(0.35), radius: 10, y: 4)
        .contentShape(.rect)
        .onTapGesture { call.minimized = false }
        .accessibilityLabel(Text("العودة للمكالمة"))
        .background { if let layer = model.screenReceiver?.layer, call.remoteCamera { PiPHost(layer: layer) } }
    }
}

/// Inside the caller's chat: docked right above the composer, like the live voice group bar.
struct CallDockBar: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall

    var body: some View {
        HStack(spacing: 10) {
            PeerAvatar(peer: call.peer, size: 34)
            HStack(spacing: 4) {
                Text("في مكالمة")
                Text(verbatim: "·")
                CallView.statusLine(call).monospacedDigit()
            }
            .font(Theme.plex("Medium", 14)).foregroundStyle(.white).lineLimit(1)
            Spacer(minLength: 4)
            Button { call.minimized = false } label: {
                Image(systemName: "arrow.up.left.and.arrow.down.right").font(.system(size: 15, weight: .semibold))
                    .frame(width: 36, height: 36).background(Color.white.opacity(0.18), in: .circle)
            }
            .accessibilityLabel(Text("العودة للمكالمة"))
            Button { model.endFromUI() } label: {
                Image(systemName: "phone.down.fill").font(.system(size: 15, weight: .semibold))
                    .frame(width: 36, height: 36).background(Color.red, in: .circle)
            }
            .accessibilityLabel(Text("إنهاء"))
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 10).frame(height: 52)
        .background(Color.green.opacity(0.85), in: .capsule)
        .contentShape(.capsule)
        .onTapGesture { call.minimized = false }
        .padding(.horizontal, 12)
    }
}

/// The collapse button at the top of a 1:1 / group call screen.
struct CallMinimizeButton: View {
    let call: ActiveCall
    var body: some View {
        Button { withAnimation(.smooth) { call.minimized = true } } label: {
            Image(systemName: "chevron.down").font(.system(size: 17, weight: .semibold)).foregroundStyle(.white)
                .frame(width: 44, height: 44)
        }
        .glassEffect(.regular.interactive(), in: .circle)
        .accessibilityLabel(Text("تصغير"))
        .padding(.leading, 16).padding(.top, 6)
    }
}

/// 2.10.34: chat header pill while in a call with this person: yellow + phone (voice), green + video (video), blinking gently.
struct InCallPill: View {
    let video: Bool
    let action: () -> Void
    @State private var dim = false
    var body: some View {
        let tint: Color = video ? .green : .yellow
        let fg: Color = video ? .white : .black
        Button(action: action) {
            Image(systemName: video ? "video.fill" : "phone.fill")
                .font(.system(size: 15, weight: .semibold)).foregroundStyle(fg)
                .padding(.horizontal, 16).frame(height: 32)
                .background(tint.opacity(dim ? 0.55 : 1.0), in: .capsule)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("العودة للمكالمة"))
        .onAppear { withAnimation(.easeInOut(duration: 0.8).repeatForever(autoreverses: true)) { dim = true } }
    }
}
