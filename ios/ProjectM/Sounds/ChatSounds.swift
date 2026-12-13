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

    /// ~0.2 s of band-limited noise whose brightness sweeps upward, with a soft attack and a quick tail: a light "fff-sh".
    nonisolated static func makeSwoosh(_ f: AVAudioFormat) -> AVAudioPCMBuffer? {
        let sr = f.sampleRate, n = Int(sr * 0.2)
        guard let b = AVAudioPCMBuffer(pcmFormat: f, frameCapacity: AVAudioFrameCount(n)), let out = b.floatChannelData?[0] else { return nil }
        b.frameLength = AVAudioFrameCount(n)
        var seed: UInt32 = 0x9E3779B9
        var lp = 0.0, lp2 = 0.0
        for i in 0..<n {
            let t = Double(i) / Double(n)
            seed = seed &* 1_664_525 &+ 1_013_904_223
            let noise = Double(Int32(bitPattern: seed)) / Double(Int32.max)
            // one-pole low-pass whose cutoff rises from ~600 Hz to ~5 kHz, then high-pass by subtracting a slower one
            let cut = 600 + 4400 * t * t
            let a = 1 - exp(-2 * Double.pi * cut / sr)
            lp += a * (noise - lp)
            lp2 += 0.02 * (lp - lp2)
            let env = min(1, t / 0.25) * pow(1 - t, 1.6)
            out[i] = Float((lp - lp2) * env * 0.9)
        }
        return b
    }

    /// ~70 ms sine dropping from 950 Hz to 520 Hz with a fast decay and a tiny click-free attack: a soft "pop".
    nonisolated static func makePop(_ f: AVAudioFormat) -> AVAudioPCMBuffer? {
        let sr = f.sampleRate, n = Int(sr * 0.07)
        guard let b = AVAudioPCMBuffer(pcmFormat: f, frameCapacity: AVAudioFrameCount(n)), let out = b.floatChannelData?[0] else { return nil }
        b.frameLength = AVAudioFrameCount(n)
        var phase = 0.0
        for i in 0..<n {
            let t = Double(i) / Double(n)
            let freq = 520 + 430 * exp(-t * 6)
            phase += 2 * Double.pi * freq / sr
            let env = min(1, Double(i) / (sr * 0.003)) * exp(-t * 7)
            out[i] = Float(sin(phase) * env * 0.5)
        }
        return b
    }
}
