// Copyright © 2026 za7ef
// 2.10.2: the caller's ringback «tuut… tuut», synthesized in code (no audio files): 440+480 Hz, 1 s on / 3 s off,
// while the other side rings, until it is answered, declined, cancelled or times out.
// It plays inside the call's audio session (.playAndRecord / .voiceChat, activated by CallKit), so it follows the
// call route (earpiece, or the loudspeaker for video) and is heard with the silent switch on, like a phone call.
import AVFoundation

@MainActor
final class CallTones {
    static let shared = CallTones()

    private var engine: AVAudioEngine?
    private var observer: NSObjectProtocol?
    private let format = AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 1)!
    private lazy var ringback: AVAudioPCMBuffer? = Self.tone(format, f1: 440, f2: 480, on: 1, period: 4)

    var isPlaying: Bool { engine != nil }

    func startRingback() {
        guard engine == nil, let buf = ringback else { return }
        let e = AVAudioEngine(), p = AVAudioPlayerNode()
        e.attach(p)
        e.connect(p, to: e.mainMixerNode, format: format)
        e.mainMixerNode.outputVolume = 0.6
        do { e.prepare(); try e.start() } catch { return }
        p.scheduleBuffer(buf, at: nil, options: .loops)
        p.play()
        engine = e
        // the camera starting (video calls) or a route change stops the engine: restart it
        observer = NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: e, queue: .main) { _ in
            MainActor.assumeIsolated {
                guard let cur = CallTones.shared.engine, cur === e, !e.isRunning else { return }
                do { try e.start(); p.scheduleBuffer(buf, at: nil, options: .loops); p.play() } catch {}
            }
        }
    }

    /// Before the call's own audio engine starts, and at every end.
    func stop() {
        if let o = observer { NotificationCenter.default.removeObserver(o); observer = nil }
        guard let e = engine else { return }
        engine = nil
        e.stop()
    }

    /// `on` seconds of the two summed sines (20 ms fades, no clicks), then silence up to `period`.
    nonisolated static func tone(_ f: AVAudioFormat, f1: Double, f2: Double, on: Double, period: Double) -> AVAudioPCMBuffer? {
        let sr = f.sampleRate, n = Int(sr * period), m = Int(sr * on), fade = sr * 0.02
        guard let b = AVAudioPCMBuffer(pcmFormat: f, frameCapacity: AVAudioFrameCount(n)), let out = b.floatChannelData?[0] else { return nil }
        b.frameLength = AVAudioFrameCount(n)
        for i in 0..<n {
            guard i < m else { out[i] = 0; continue }
            let t = Double(i) / sr
            let env = min(1, min(Double(i) / fade, Double(m - i) / fade))
            out[i] = Float((sin(2 * .pi * f1 * t) + sin(2 * .pi * f2 * t)) * 0.5 * 0.22 * env)
        }
        return b
    }
}
