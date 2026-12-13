// Copyright © 2026 za7ef
// Voice notes: AAC (m4a) through AVAudioRecorder, with level metering for the waveform.
import AVFoundation
import Observation

@Observable
@MainActor
final class VoiceRecorder {
    var recording = false
    var levels: [Float] = []
    var elapsed: TimeInterval = 0
    private var recorder: AVAudioRecorder?
    private var timer: Timer?
    private var url: URL?
    static let maxDuration: TimeInterval = 15 * 60

    func start() async -> Bool {
        guard await AVAudioApplication.requestRecordPermission() else { return false }
        let s = AVAudioSession.sharedInstance()
        do {
            try s.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetooth])
            try s.setActive(true)
            let u = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".m4a")
            let r = try AVAudioRecorder(url: u, settings: [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 24_000,
                                                           AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: 32_000])
            r.isMeteringEnabled = true
            guard r.record(forDuration: Self.maxDuration) else { return false }
            recorder = r; url = u; levels = []; elapsed = 0; recording = true
            timer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated { self?.tick() }
            }
            return true
        } catch { return false }
    }

    private func tick() {
        guard let r = recorder else { return }
        r.updateMeters()
        let db = r.averagePower(forChannel: 0)            // -160...0 dB
        levels.append(max(0, min(1, (db + 50) / 50)))
        elapsed = r.currentTime
    }

    /// Stops; returns the file and a 64-point waveform, or nil when cancelled / too short.
    func stop(cancel: Bool) -> (URL, Attachment)? {
        timer?.invalidate(); timer = nil
        let dur = recorder?.currentTime ?? 0
        recorder?.stop(); recorder = nil
        recording = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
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
            return UInt8(max(0, min(255, peak * 255)))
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
        timer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, let p = self.player, p.duration > 0 else { return }
                self.progress = p.currentTime / p.duration
            }
        }
    }

    func stop() {
        timer?.invalidate(); timer = nil
        player?.stop(); player = nil
        playingId = nil; progress = 0
    }

    nonisolated func audioPlayerDidFinishPlaying(_ p: AVAudioPlayer, successfully: Bool) {
        MainActor.assumeIsolated { stop() }
    }
}
