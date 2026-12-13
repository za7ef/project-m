// Copyright © 2026 za7ef
// Voice notes: AAC (m4a) through AVAudioRecorder, with level metering for the waveform.
import AVFoundation
import Observation

@Observable
@MainActor
final class VoiceRecorder {
    // 2.8: only the recording strip reads `levels`/`elapsed`; ChatView reads `recording`/`paused` only, so the
    // 30 Hz metering re-renders the strip and nothing else.
    var recording = false
    var paused = false
    var levels: [Float] = []
    var elapsed: TimeInterval = 0
    private var recorder: AVAudioRecorder?
    private var timer: Timer?
    private var url: URL?
    private var permitted = false
    /// A recorder built and `prepareToRecord()`-ed ahead of the press (file created, encoder ready).
    private var warm: (AVAudioRecorder, URL)?
    static let maxDuration: TimeInterval = 15 * 60
    private static let audioQueue = DispatchQueue(label: "pm.voice", qos: .userInteractive)

    nonisolated private static func makeRecorder() -> (AVAudioRecorder, URL)? {
        let u = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".m4a")
        guard let r = try? AVAudioRecorder(url: u, settings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 24_000,
                                                              AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 32_000]) else { return nil }
        r.isMeteringEnabled = true
        r.prepareToRecord()
        return (r, u)
    }

    /// 2.8: call when the chat opens. Asks for the mic once, sets the category off the main thread and prepares a
    /// recorder, so the press itself only flips state and calls `record()`.
    func prewarm() async {
        permitted = await AVAudioApplication.requestRecordPermission()
        guard permitted, warm == nil, !recording else { return }
        // the category itself is set at press time (off main): setting .playAndRecord on open would duck music
        let made: (AVAudioRecorder, URL)? = await withCheckedContinuation { c in
            Self.audioQueue.async { c.resume(returning: Self.makeRecorder()) }
        }
        if !recording { warm = made }
    }

    /// Touch-down: the UI switches to recording in the same frame; session activation and `record()` run off main.
    /// Returns false (and reverts) only when the mic isn't allowed.
    @discardableResult
    func startNow() -> Bool {
        guard !recording else { return true }
        guard permitted else { Task { await prewarm() }; return false }
        recording = true; paused = false; levels = []; elapsed = 0
        ChatSounds.shared.suppressed = true      // never switch the session to .ambient mid-recording
        let pair = warm
        warm = nil
        Self.audioQueue.async { [weak self] in
            let s = AVAudioSession.sharedInstance()
            try? s.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetooth])
            try? s.setActive(true)
            guard case let (r, u)? = pair ?? Self.makeRecorder() else {
                Task { @MainActor in self?.recording = false; ChatSounds.shared.suppressed = false }
                return
            }
            let ok = r.record(forDuration: Self.maxDuration)
            Task { @MainActor in
                guard let self else { return }
                guard ok, self.recording else {
                    // released/cancelled before the mic came up
                    r.stop(); try? FileManager.default.removeItem(at: u)
                    if !ok { self.recording = false; ChatSounds.shared.suppressed = false }
                    return
                }
                self.recorder = r; self.url = u
                let t = Timer(timeInterval: 1.0 / 30, repeats: true) { [weak self] _ in
                    Task { @MainActor in self?.tick() }
                }
                RunLoop.main.add(t, forMode: .common)
                self.timer = t
            }
        }
        return true
    }

    func togglePause() {
        guard let r = recorder else { return }
        if paused { r.record(); paused = false } else { r.pause(); paused = true }
    }

    private func tick() {
        guard let r = recorder, r.isRecording else { return }
        r.updateMeters()
        let db = r.averagePower(forChannel: 0)            // -160...0 dB
        let v = (db + 50) / 50
        levels.append(v.isFinite ? max(0, min(1, v)) : 0)
        if levels.count > 20_000 { levels.removeFirst(levels.count - 20_000) }
        elapsed = r.currentTime
    }

    /// Stops; returns the file and a 64-point waveform, or nil when cancelled / too short.
    func stop(cancel: Bool) -> (URL, Attachment)? {
        timer?.invalidate(); timer = nil
        guard recording || recorder != nil else { return nil }   // never started, or already stopped
        let dur = recorder?.currentTime ?? 0
        recorder?.stop(); recorder = nil
        recording = false; paused = false
        ChatSounds.shared.suppressed = false
        Self.audioQueue.async { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
        Task { try? await Task.sleep(for: .milliseconds(600)); await prewarm() }   // ready for the next note
        guard !cancel, dur >= 0.7, let url else { if let url { try? FileManager.default.removeItem(at: url) }; return nil }
        var a = Attachment(kind: .voice)
        a.mime = "audio/mp4"; a.duration = dur
        a.waveform = Self.downsample(levels, to: 64)
        return (url, a)
    }

    static func downsample(_ l: [Float], to n: Int) -> [UInt8] {
        guard !l.isEmpty else { return [] }
        return (0..<n).map { i in
            let a = i * l.count / n, b = max(a + 1, (i + 1) * l.count / n)
            let peak = l[a..<min(b, l.count)].max() ?? 0
            let x = peak * 255
            return UInt8(x.isFinite ? max(0, min(255, x)) : 0)
        }
    }
}

/// Plays one voice note at a time.
@Observable
@MainActor
final class VoicePlayer: NSObject, AVAudioPlayerDelegate {
    static let shared = VoicePlayer()
    var playingId: String?
    var progress: Double = 0
    private var player: AVAudioPlayer?
    private var timer: Timer?

    func toggle(id: String, url: URL) {
        if playingId == id { stop(); return }
        stop()
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
        try? AVAudioSession.sharedInstance().setActive(true)
        guard let p = try? AVAudioPlayer(contentsOf: url) else { return }
        p.delegate = self
        p.play()
        player = p; playingId = id
        let t = Timer(timeInterval: 0.05, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self, let p = self.player, p.duration > 0 else { return }
                self.progress = min(1, p.currentTime / p.duration)
            }
        }
        RunLoop.main.add(t, forMode: .common)
        timer = t
    }

    func stop() {
        timer?.invalidate(); timer = nil
        player?.stop(); player = nil
        playingId = nil; progress = 0
    }

    // the delegate isn't guaranteed to be called on the main thread: hop instead of asserting (assumeIsolated traps off-main)
    nonisolated func audioPlayerDidFinishPlaying(_ p: AVAudioPlayer, successfully: Bool) {
        Task { @MainActor in self.stop() }
    }

    nonisolated func audioPlayerDecodeErrorDidOccur(_ p: AVAudioPlayer, error: Error?) {
        Task { @MainActor in self.stop() }
    }
}

import SwiftUI

/// Bars that always fit the frame they are given (bar width adapts), so a waveform can never overflow its parent.
struct WaveformShape: Shape {
    var levels: [CGFloat]          // 0...1
    var alignTrailing = false      // recording: newest bars stay at the right end

    func path(in rect: CGRect) -> Path {
        var p = Path()
        guard rect.width > 0, rect.height > 0 else { return p }
        let slot: CGFloat = 4.5
        let maxBars = max(1, Int(rect.width / slot))
        let bars = Array(levels.suffix(maxBars))
        guard !bars.isEmpty else { return p }
        let step = alignTrailing ? slot : rect.width / CGFloat(bars.count)
        let w = max(1.5, min(2.5, step * 0.6))
        let startX = alignTrailing ? rect.maxX - CGFloat(bars.count) * step : rect.minX
        for (i, v) in bars.enumerated() {
            let lv = v.isFinite ? max(0, min(1, v)) : 0
            let h = max(3, lv * rect.height)
            let x = startX + CGFloat(i) * step + (step - w) / 2
            p.addRoundedRect(in: CGRect(x: x, y: rect.midY - h / 2, width: w, height: h), cornerSize: CGSize(width: w / 2, height: w / 2))
        }
        return p
    }
}
