// Copyright © 2026 za7ef
// 2.10.6: tilt parallax on chat photos and Live Photo playback.
// Performance: the motion values live in their own @Observable (not in ChatView), read only by the small
// TiltParallax modifier of photos that are on screen; the sensor runs at 30 Hz only while at least one is visible,
// and not in Low Power Mode or with Reduce Motion. Live Photos: at most two play at once, each once, muted.
import AVFoundation
import CoreMotion
import SwiftUI

@Observable @MainActor
final class TiltMotion {
    static let shared = TiltMotion()
    var x: CGFloat = 0      // −1…1, roll
    var y: CGFloat = 0      // −1…1, pitch (relative to how the phone was held when it started)
    @ObservationIgnored private let mgr = CMMotionManager()
    @ObservationIgnored private var users = 0
    @ObservationIgnored private var base: (Double, Double)?

    func retain() {
        users += 1
        guard users == 1, mgr.isDeviceMotionAvailable, !ProcessInfo.processInfo.isLowPowerModeEnabled else { return }
        mgr.deviceMotionUpdateInterval = 1.0 / 30
        base = nil
        mgr.startDeviceMotionUpdates(to: .main) { [weak self] m, _ in
            guard let self, let a = m?.attitude else { return }
            if self.base == nil { self.base = (a.roll, a.pitch) }
            let (r0, p0) = self.base!
            let nx = CGFloat(max(-1, min(1, (a.roll - r0) / 0.35)))
            let ny = CGFloat(max(-1, min(1, (a.pitch - p0) / 0.35)))
            // ignore sub-pixel jitter so idle photos don't re-render
            if abs(nx - self.x) > 0.02 || abs(ny - self.y) > 0.02 { self.x = nx; self.y = ny }
            // the resting point slowly follows the hand, so the effect is relative tilt
            self.base = (r0 + (a.roll - r0) * 0.01, p0 + (a.pitch - p0) * 0.01)
        }
    }

    func release() {
        users = max(0, users - 1)
        if users == 0 { mgr.stopDeviceMotionUpdates(); x = 0; y = 0 }
    }
}

/// Shifts the picture a few points with the tilt (scaled up 6 % so edges never show) plus a faint moving sheen.
struct TiltParallax: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    func body(content: Content) -> some View {
        if reduceMotion { content } else { TiltInner(content: content) }
    }
    private struct TiltInner: View {
        let content: Content
        var body: some View {
            let t = TiltMotion.shared
            content
                .scaleEffect(1.06)
                .offset(x: t.x * 5, y: t.y * 5)
                .overlay {
                    LinearGradient(colors: [.clear, .white.opacity(0.10), .clear],
                                   startPoint: UnitPoint(x: 0.2 + t.x * 0.4, y: 0), endPoint: UnitPoint(x: 0.8 + t.x * 0.4, y: 1))
                        .blendMode(.plusLighter).allowsHitTesting(false)
                }
                .onAppear { TiltMotion.shared.retain() }
                .onDisappear { TiltMotion.shared.release() }
        }
    }
}

extension View { func tiltParallax() -> some View { modifier(TiltParallax()) } }

// MARK: Live Photo

@MainActor enum LivePlayback {
    static var playing = 0
    static var played = Set<String>()     // played once this session (auto-play)
}

/// The motion of a Live Photo laid over its still: plays once (muted) when it appears, then fades back to the still.
/// Tap on «LIVE» replays it. Offscreen = stopped and released.
struct LiveMotionOverlay: View {
    let id: String
    let url: URL
    @State private var player: AVPlayer?
    @State private var visible = false
    @State private var counted = false

    var body: some View {
        ZStack(alignment: .topLeading) {
            if let player {
                PlayerLayerView(player: player).opacity(visible ? 1 : 0).allowsHitTesting(false)
            }
            Button { play() } label: {
                Text("LIVE").font(.system(size: 10, weight: .bold)).foregroundStyle(.white)
                    .padding(.horizontal, 7).padding(.vertical, 3)
                    .background(.black.opacity(0.35), in: Capsule())
            }
            .buttonStyle(.plain).padding(8)
            .accessibilityLabel(String(localized: "تشغيل الصورة الحية"))
        }
        .onAppear {
            if !LivePlayback.played.contains(id) {
                LivePlayback.played.insert(id)
                Task { try? await Task.sleep(for: .milliseconds(250)); play() }
            }
        }
        .onDisappear { stop() }
    }

    func play() {
        guard player == nil, LivePlayback.playing < 2 else { return }
        LivePlayback.playing += 1; counted = true
        let p = AVPlayer(url: url)
        p.isMuted = true
        p.preventsDisplaySleepDuringVideoPlayback = false
        player = p
        NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: p.currentItem, queue: .main) { _ in
            Task { @MainActor in
                withAnimation(.easeOut(duration: 0.3)) { visible = false }
                try? await Task.sleep(for: .milliseconds(320))
                stop()
            }
        }
        p.play()
        withAnimation(.easeIn(duration: 0.15)) { visible = true }
    }

    func stop() {
        player?.pause(); player = nil; visible = false
        if counted { LivePlayback.playing = max(0, LivePlayback.playing - 1); counted = false }
    }
}

private struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer
    final class V: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var pl: AVPlayerLayer { layer as! AVPlayerLayer }
    }
    func makeUIView(context: Context) -> V { let v = V(); v.pl.videoGravity = .resizeAspectFill; v.pl.player = player; return v }
    func updateUIView(_ v: V, context: Context) { if v.pl.player !== player { v.pl.player = player } }
}
