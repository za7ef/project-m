// Copyright © 2026 za7ef
// 2.10.2: the caller's ringback «tuut… tuut», synthesized in code (no audio files): 440+480 Hz, 1 s on / 3 s off,
// while the other side rings, until it is answered, declined, cancelled or times out.
// It plays inside the call's audio session (.playAndRecord / .voiceChat, activated by CallKit), so it follows the
// call route (earpiece, or the loudspeaker for video) and is heard with the silent switch on, like a phone call.
import AVFoundation
import os

/// 2.10.6: call-audio diagnostics (Console.app, subsystem io.github.za7ef.projectm, category calls).
/// 2.10.9: also kept on the device (last 200 lines with times) for Settings → حول التطبيق → سجل تشخيص المكالمات.
let pmCallLog = CallDiag()

struct CallDiag: Sendable {
    private static let sys = Logger(subsystem: "io.github.za7ef.projectm", category: "calls")
    static let key = "pm.callDiag"
    func info(_ s: String) { Self.sys.info("\(s, privacy: .public)"); Self.add(s) }
    func error(_ s: String) { Self.sys.error("\(s, privacy: .public)"); Self.add("⚠️ " + s) }
    private static func add(_ s: String) {
        let f = DateFormatter(); f.dateFormat = "HH:mm:ss.SSS"; f.locale = Locale(identifier: "en_US_POSIX")
        let line = f.string(from: Date()) + "  " + s
        DispatchQueue.main.async {
            var a = UserDefaults.standard.stringArray(forKey: key) ?? []
            a.append(line); if a.count > 200 { a.removeFirst(a.count - 200) }
            UserDefaults.standard.set(a, forKey: key)
        }
    }
    static var lines: [String] { UserDefaults.standard.stringArray(forKey: key) ?? [] }
    static func clear() { UserDefaults.standard.removeObject(forKey: key) }
    /// AVAudioSession/OSStatus errors as their four-char code too (e.g. '!pri' = CallKit owns the session)
    static func describe(_ e: Error) -> String {
        let n = e as NSError
        var code = ""
        let c = UInt32(truncatingIfNeeded: n.code)
        let chars = [24, 16, 8, 0].map { UInt8((c >> UInt32($0)) & 0xFF) }
        if chars.allSatisfy({ $0 >= 32 && $0 < 127 }) { code = " '" + String(decoding: chars, as: UTF8.self) + "'" }
        return "\(n.domain) \(n.code)\(code): \(n.localizedDescription)"
    }
}

@MainActor
final class CallTones {
    static let shared = CallTones()

    private var engine: AVAudioEngine?
    private var observer: NSObjectProtocol?
    private let format = AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 1)!
    private lazy var ringback: AVAudioPCMBuffer? = Self.tone(format, f1: 440, f2: 480, on: 1, period: 4, level: 0.5)
    /// 2.10.6: the outgoing call's ringback is wanted (checked before each retry, so a retry never outlives the ringing)
    var ringbackWanted: () -> Bool = { true }

    var isPlaying: Bool { engine != nil }

    /// 2.10.6: true when the ringback activated the audio session itself because CallKit had not (yet). CallKit only
    /// activates an outgoing call's session late (in practice once the call is reported connecting, i.e. after the
    /// answer), so the old start point, didActivate while still ringing, never came and the caller heard nothing.
    private(set) var ownsSession = false

    /// Activates the (already .playAndRecord/.voiceChat) session for the ringback when CallKit hasn't.
    func activateSessionForRingback() -> Bool {
        do {
            try CallAudio.configureSession()
            try AVAudioSession.sharedInstance().setActive(true)
            ownsSession = true
            pmCallLog.info("ringback: session activated by the app")
            return true
        } catch {
            pmCallLog.error("ringback: session activation failed: \(CallDiag.describe(error))")
            return false
        }
    }

    /// CallKit took the session over (didActivate): it is no longer ours to deactivate.
    func sessionTakenByCallKit() { ownsSession = false }

    /// At the end of a call CallKit never activated: give the session back (music resumes).
    func releaseOwnedSession() {
        guard ownsSession else { return }
        ownsSession = false
        DispatchQueue.global(qos: .userInitiated).async {
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }

    func startRingback(attempt: Int = 0) {
        guard engine == nil, pendingEnd == nil, ringbackWanted(), let buf = ringback else { return }
        let e = AVAudioEngine(), p = AVAudioPlayerNode()
        e.attach(p)
        e.connect(p, to: e.mainMixerNode, format: format)
        e.mainMixerNode.outputVolume = 1.0      // 2.10.6: was 0.6 × 0.22 peak ≈ −18 dBFS, too quiet in the earpiece
        let s = AVAudioSession.sharedInstance()
        do { e.prepare(); try e.start()
            pmCallLog.info("ringback: playing (attempt \(attempt)); route \(s.currentRoute.outputs.map { $0.portType.rawValue }.joined(separator: ",")), vol \(String(format: "%.2f", s.outputVolume)), cat \(s.category.rawValue)/\(s.mode.rawValue)")
        } catch {
            pmCallLog.error("ringback: engine start failed (attempt \(attempt)): \(CallDiag.describe(error))")
            // 2.10.6: right after CallKit activates the session the engine can fail to start once; retry instead of
            // silently giving up (which left the caller with no ringback at all)
            if attempt < 4 {
                Task { @MainActor in
                    try? await Task.sleep(for: .milliseconds(250))
                    CallTones.shared.startRingback(attempt: attempt + 1)
                }
            }
            return
        }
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
        pmCallLog.info("ringback: stop")
        engine = nil
        e.stop()
    }

    // MARK: 2.10.3 busy / declined tone

    private lazy var busy: AVAudioPCMBuffer? = Self.tone(format, f1: 480, f2: 620, on: 0.25, period: 0.5, reps: 3, trimLast: true)
    private var pendingEnd: (() -> Void)?
    private var busyToken = 0

    /// Plays 3 × 0.25 s of 480+620 Hz in the still-active call session, then runs `done` (the delayed CallKit end).
    /// `done` always runs exactly once: when the tone finishes, after a 1.6 s safety timer, or at once via finishBusyNow().
    func playBusy(_ done: @escaping () -> Void) {
        finishBusyNow()
        stop()
        pendingEnd = done
        busyToken += 1
        let token = busyToken
        guard let buf = busy else { finishBusyNow(); return }
        let e = AVAudioEngine(), p = AVAudioPlayerNode()
        e.attach(p)
        e.connect(p, to: e.mainMixerNode, format: format)
        e.mainMixerNode.outputVolume = 0.6
        do { e.prepare(); try e.start() } catch { finishBusyNow(); return }
        engine = e
        p.scheduleBuffer(buf, at: nil, options: []) {
            DispatchQueue.main.async { MainActor.assumeIsolated { CallTones.shared.finishBusy(token) } }
        }
        p.play()
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(1.6))
            CallTones.shared.finishBusy(token)
        }
    }

    private func finishBusy(_ token: Int) { if token == busyToken { finishBusyNow() } }

    /// Stops the busy tone (if any) and runs its pending CallKit end now: the end button, a new call, a system end.
    func finishBusyNow() {
        guard let done = pendingEnd else { return }
        pendingEnd = nil
        stop()
        done()
    }

    /// `on` seconds of the two summed sines (20 ms fades, no clicks), then silence up to `period`.
    nonisolated static func tone(_ f: AVAudioFormat, f1: Double, f2: Double, on: Double, period: Double, reps: Int = 1, trimLast: Bool = false, level: Double = 0.22) -> AVAudioPCMBuffer? {
        let sr = f.sampleRate, per = Int(sr * period), m = Int(sr * on), fade = sr * 0.02
        let n = per * reps - (trimLast ? per - m : 0)
        guard let b = AVAudioPCMBuffer(pcmFormat: f, frameCapacity: AVAudioFrameCount(n)), let out = b.floatChannelData?[0] else { return nil }
        b.frameLength = AVAudioFrameCount(n)
        for j in 0..<n {
            let i = j % per
            guard i < m else { out[j] = 0; continue }
            let t = Double(i) / sr
            let env = min(1, min(Double(i) / fade, Double(m - i) / fade))
            out[j] = Float((sin(2 * .pi * f1 * t) + sin(2 * .pi * f2 * t)) * 0.5 * level * env)
        }
        return b
    }
}
