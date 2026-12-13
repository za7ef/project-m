// Copyright © 2026 za7ef
// 2.8: send «swoosh» and receive «pop», synthesized in code at launch (no sound files, nothing from Apple).
// AVAudioSession .ambient + mixWithOthers: silent when the ring/silent switch is on, never interrupts music.
import AVFoundation
import Foundation

@MainActor
final class ChatSounds {
    static let shared = ChatSounds()

    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private let format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 1)!
    private lazy var swoosh: AVAudioPCMBuffer? = Self.makeSwoosh(format)
    private lazy var pop: AVAudioPCMBuffer? = Self.makePop(format)
    private var ready = false
    /// true while a voice note is recording
    var suppressed = false

    private func start() -> Bool {
        if ready, engine.isRunning { return true }
        do {
            // a voice note playing (.playback) keeps its category; otherwise use .ambient so the silent switch mutes us
            let s = AVAudioSession.sharedInstance()
            if s.category != .playback { try s.setCategory(.ambient, options: [.mixWithOthers]) }
            if !ready {
                engine.attach(player)
                engine.connect(player, to: engine.mainMixerNode, format: format)
                engine.mainMixerNode.outputVolume = 0.55
            }
            try engine.start()
            ready = true
            return true
        } catch { return false }
    }

    func playSend() { play(swoosh) }
    func playReceive() { play(pop) }

    private func play(_ b: AVAudioPCMBuffer?) {
        // calls and voice recording own the audio session: stay quiet then (calls run in .voiceChat mode)
        let s = AVAudioSession.sharedInstance()
        guard let b, !suppressed, s.mode != .voiceChat, start() else { return }
        player.scheduleBuffer(b, at: nil, options: .interrupts)
        if !player.isPlaying { player.play() }
    }

    /// 2.8.1: iMessage-like send whoosh, synthesized (no Apple audio). 0.25 s of airy noise through a band-pass whose
    /// centre rises 700 → 2800 Hz (exponential, accelerating at the end = slight pitch rise). Q tightens 0.9 → 3.5 over
    /// the last 30 % so the tail turns from "air" into a soft pitched "fwip". The level swells to ~75 % and then falls
    /// fast. No oscillator tone, nothing above ~4 kHz. Peak-normalised to 0.11 (≈ −18 dB below 2.8).
    nonisolated static func makeSwoosh(_ f: AVAudioFormat) -> AVAudioPCMBuffer? {
        let sr = f.sampleRate, n = Int(sr * 0.25)
        guard let b = AVAudioPCMBuffer(pcmFormat: f, frameCapacity: AVAudioFrameCount(n)), let out = b.floatChannelData?[0] else { return nil }
        b.frameLength = AVAudioFrameCount(n)
        var seed: UInt32 = 0x9E3779B9
        var x1 = 0.0, x2 = 0.0, y1 = 0.0, y2 = 0.0
        var peak = 0.0
        for i in 0..<n {
            let t = Double(i) / Double(n)
            seed = seed &* 1_664_525 &+ 1_013_904_223
            let x = Double(Int32(bitPattern: seed)) / Double(Int32.max)
            let fc = 700 * pow(2800.0 / 700.0, pow(t, 1.6))
            let q = t < 0.7 ? 0.9 : 0.9 + 2.6 * (t - 0.7) / 0.3
            let w = 2 * Double.pi * fc / sr
            let alpha = sin(w) / (2 * q)
            let y = (alpha * x - alpha * x2 + 2 * cos(w) * y1 - (1 - alpha) * y2) / (1 + alpha)
            x2 = x1; x1 = x; y2 = y1; y1 = y
            // swell (raised cosine to 75 %), then a quick soft cut-off for the "fwip"
            let env = t < 0.75 ? 0.5 - 0.5 * cos(Double.pi * t / 0.75) : pow(cos(0.5 * Double.pi * (t - 0.75) / 0.25), 1.5)
            // the tighter Q at the end lowers the band-pass energy; lift it so the fwip is heard
            let v = y * env * (1 + 0.6 * max(0, t - 0.7) / 0.3)
            peak = max(peak, abs(v))
            out[i] = Float(v)
        }
        if peak > 0 { let g = Float(0.11 / peak); for i in 0..<n { out[i] *= g } }
        return b
    }

    /// 2.8.1 softer receive pop: 60 ms sine 680 → 440 Hz, 6 ms attack, smooth decay, half the old level.
    nonisolated static func makePop(_ f: AVAudioFormat) -> AVAudioPCMBuffer? {
        let sr = f.sampleRate, n = Int(sr * 0.06)
        guard let b = AVAudioPCMBuffer(pcmFormat: f, frameCapacity: AVAudioFrameCount(n)), let out = b.floatChannelData?[0] else { return nil }
        b.frameLength = AVAudioFrameCount(n)
        var phase = 0.0
        for i in 0..<n {
            let t = Double(i) / Double(n)
            let freq = 440 + 240 * exp(-t * 5)
            phase += 2 * Double.pi * freq / sr
            let attack = min(1, Double(i) / (sr * 0.006))
            let env = (0.5 - 0.5 * cos(Double.pi * attack)) * pow(1 - t, 2.2)
            out[i] = Float(sin(phase) * env * 0.25)
        }
        return b
    }
}
