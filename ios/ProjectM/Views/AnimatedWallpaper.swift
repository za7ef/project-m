// Copyright © 2026 za7ef
// 2.10.6: animated chat backgrounds (in the spirit of iOS 26 Messages' dynamic backgrounds).
// Motion = an "energy" that a kick sets high and that decays: opening the chat, the keyboard showing or hiding,
// and sending/receiving give a kick; the flow surges and slows down smoothly, and after ~10 s the TimelineView
// is paused, so a resting background costs no CPU/GPU. Phase is a pure function of time since the last kick
// (nothing is mutated per frame), drawn by a Metal shader (aurora) or a MeshGradient (mesh).
import SwiftUI

@Observable @MainActor
final class BackgroundMotion {
    static let shared = BackgroundMotion()
    private(set) var resting = true
    @ObservationIgnored private var kickAt = Date()
    @ObservationIgnored private var phase0: Double = 0
    @ObservationIgnored private var speed: Double = 0
    @ObservationIgnored private var push: Double = 0
    static let tau = 2.6        // flow decay (s); ~4τ ≈ 10 s to rest
    static let pushT = 0.28     // the keyboard push peaks after ~0.3 s, then eases back

    func phase(_ d: Date) -> Double {
        let dt = max(0, d.timeIntervalSince(kickAt))
        return phase0 + speed * Self.tau * (1 - exp(-dt / Self.tau))
    }
    /// Vertical push (fraction of the height): quick rise, smooth decay.
    func lift(_ d: Date) -> Double {
        let dt = max(0, d.timeIntervalSince(kickAt)) / Self.pushT
        return push * dt * exp(1 - dt)
    }

    /// strength 0…1; up = push upward (keyboard opening), down = closing.
    func kick(_ strength: Double, push p: Double = 0) {
        let now = Date()
        phase0 = phase(now)
        speed = 0.8 + 3.2 * strength     // 2.10.7: stronger, clearly visible surge
        push = p
        kickAt = now
        resting = false
        Task { [now] in
            try? await Task.sleep(for: .seconds(4.2 * Self.tau))
            if self.kickAt == now { self.resting = true }
        }
    }
}

struct AnimatedWallpaper: View {
    let wallpaper: Wallpaper
    /// 2.10.7: swatches and the picker preview drift gently on their own (slow, 30 fps) instead of waiting for a kick
    var preview = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var body: some View {
        let m = BackgroundMotion.shared
        TimelineView(.animation(minimumInterval: preview ? 1.0 / 30 : 1.0 / 60, paused: reduceMotion || (!preview && m.resting))) { ctx in
            let p = preview ? ctx.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 10_000) * 0.6 : m.phase(ctx.date)
            let l = preview ? 0 : m.lift(ctx.date)
            let c = wallpaper.colors.map(\.color) + Array(repeating: Color.black, count: max(0, 3 - wallpaper.colors.count))
            if wallpaper.kind == .aurora {
                GeometryReader { g in
                    Rectangle().fill(.black).colorEffect(ShaderLibrary.pmAurora(
                        .float2(g.size), .float(Float(p)), .float(Float(l)), .color(c[0]), .color(c[1]), .color(c[2])))
                }
            } else {
                mesh(p, l, c)
            }
        }
        .drawingGroup(opaque: true)
        // 2.10.7: no allowsHitTesting(false) here: inside a swatch Button it made the label untappable
        .onAppear { if !preview { m.kick(0.7) } }      // the chat (or a newly chosen background) starts moving at once
        .onChange(of: wallpaper) { _, _ in if !preview { m.kick(0.7) } }
    }

    func mesh(_ t: Double, _ lift: Double, _ c: [Color]) -> some View {
        func w(_ a: Double, _ k: Double) -> Float { Float(0.12 * sin(t * k + a)) }
        let up = Float(-lift * 0.5)
        return MeshGradient(width: 3, height: 3, points: [
            [0, 0], [0.5 + w(0, 0.7), 0], [1, 0],
            [0, 0.5 + w(1, 0.6) + up], [0.5 + w(2, 0.9), 0.5 + w(3, 0.8) + up], [1, 0.5 + w(4, 0.5) + up],
            [0, 1], [0.5 + w(5, 0.65), 1], [1, 1],
        ], colors: [
            c[0], c[1], c[2],
            c[2], c[0], c[1],
            c[1], c[2], c[0],
        ])
    }
}
