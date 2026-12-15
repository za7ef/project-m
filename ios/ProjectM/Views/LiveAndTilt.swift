// Copyright © 2026 za7ef
// 2.10.6: tilt parallax on chat photos and Live Photo playback.
// Performance: the motion values live in their own @Observable (not in ChatView), read only by the small
// TiltParallax modifier of photos that are on screen; the sensor runs at 30 Hz only while at least one is visible,
// and not in Low Power Mode or with Reduce Motion. Live Photos: at most two play at once, each once, muted.
import AVFoundation
import CoreMotion
import SwiftUI
import UIKit

@Observable @MainActor
final class TiltMotion {
    static let shared = TiltMotion()
    /// 2.10.7 setting «حركة الصور مع الميلان» (default on)
    static let settingKey = "tiltPhotos"
    var x: CGFloat = 0      // −1…1, roll
    var y: CGFloat = 0      // −1…1, pitch (relative to how the phone is held)
    @ObservationIgnored private let mgr = CMMotionManager()     // the app's only CMMotionManager
    @ObservationIgnored private var users = 0
    @ObservationIgnored private var running = false
    @ObservationIgnored private var active = true
    @ObservationIgnored private var base: (Double, Double)?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []

    private init() {
        // 2.10.7: the sensor follows the app state: off in the background, back on in the foreground,
        // off in Low Power Mode, and when the setting changes
        let nc = NotificationCenter.default
        func on(_ n: Notification.Name, _ f: @escaping @MainActor (TiltMotion) -> Void) {
            observers.append(nc.addObserver(forName: n, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { if let self { f(self) } }
            })
        }
        on(UIApplication.didEnterBackgroundNotification) { $0.active = false; $0.refresh() }
        on(UIApplication.willResignActiveNotification) { $0.active = false; $0.refresh() }
        on(UIApplication.didBecomeActiveNotification) { $0.active = true; $0.refresh() }
        on(.NSProcessInfoPowerStateDidChange) { $0.refresh() }
        on(UserDefaults.didChangeNotification) { $0.refresh() }
    }

    static var enabled: Bool { UserDefaults.standard.object(forKey: settingKey) as? Bool ?? true }

    func retain() { users += 1; refresh() }
    func release() { users = max(0, users - 1); refresh() }

    /// One place decides whether the sensor runs; safe to call any number of times.
    private func refresh() {
        let want = users > 0 && active && Self.enabled && mgr.isDeviceMotionAvailable
            && !ProcessInfo.processInfo.isLowPowerModeEnabled
        if want == running { return }
        running = want
        if want {
            mgr.deviceMotionUpdateInterval = 1.0 / 30      // 30 Hz is plenty for a 5 pt shift
            base = nil
            mgr.startDeviceMotionUpdates(to: .main) { [weak self] m, _ in
                guard let self, self.running, let a = m?.attitude else { return }
                let (r0, p0) = self.base ?? (a.roll, a.pitch)
                let nx = CGFloat(max(-1, min(1, (a.roll - r0) / 0.35)))
                let ny = CGFloat(max(-1, min(1, (a.pitch - p0) / 0.35)))
                // only real changes are published, so still photos don't re-render
                if abs(nx - self.x) > 0.02 || abs(ny - self.y) > 0.02 { self.x = nx; self.y = ny }
                // the resting point slowly follows the hand, so the effect is relative tilt
                self.base = (r0 + (a.roll - r0) * 0.01, p0 + (a.pitch - p0) * 0.01)
            }
        } else {
            mgr.stopDeviceMotionUpdates()
            if x != 0 || y != 0 { withAnimation(.smooth(duration: 0.3)) { x = 0; y = 0 } }
        }
    }
}

/// Shifts the picture a few points with the tilt (scaled up 6 % so edges never show) plus a faint moving sheen.
/// Only this small modifier reads the tilt values, so the chat itself never redraws with the sensor.
struct TiltParallax: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @AppStorage(TiltMotion.settingKey) private var on = true
    func body(content: Content) -> some View {
        if reduceMotion || !on { content } else { TiltInner(content: content) }
    }
    private struct TiltInner: View {
        let content: Content
        var body: some View {
            let t = TiltMotion.shared
            // 2.10.15: the overscan follows the frame: 1 + 2·(max shift + 1 pt)/shorter side, and the shift is clamped,
            // so a short/wide photo (125 pt tall at 250 wide) never shows an empty edge (a fixed 6 % left only 3.75 pt)
            let dx = max(-1, min(1, t.x)) * 5, dy = max(-1, min(1, t.y)) * 5
            content
                .visualEffect { c, proxy in
                    let side = max(1, min(proxy.size.width, proxy.size.height))
                    return c.scaleEffect(1 + 2 * 6 / side).offset(x: dx, y: dy)
                }
                .overlay {
                    LinearGradient(colors: [.clear, .white.opacity(0.10), .clear],
                                   startPoint: UnitPoint(x: 0.2 + t.x * 0.4, y: 0), endPoint: UnitPoint(x: 0.8 + t.x * 0.4, y: 1))
                        .blendMode(.plusLighter).allowsHitTesting(false)
                }
                .clipped()      // the 6 % overscan never spills past the picture's frame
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
