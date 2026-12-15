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

    /// 2.10.11: ONE engine path for both tones (the busy tone's, which is audible). A fresh engine is built every
    /// time, with the mixer→output link made explicitly at the CURRENT hardware format. The ringback starts ~150 ms
    /// after CallKit's didActivate, while CallKit/VoiceChat is still settling the route and sample rate; the old
    /// code then only called e.start() on the same engine, whose output link kept the stale format (and its error
    /// was swallowed), so it said «playing» and stayed silent. Now any change rebuilds the engine from scratch.
    private func makeEngine(_ buf: AVAudioPCMBuffer, volume: Float, loops: Bool, done: (() -> Void)? = nil) throws -> (AVAudioEngine, AVAudioPlayerNode) {
        let e = AVAudioEngine(), p = AVAudioPlayerNode()
        e.attach(p)
        let hw = e.outputNode.outputFormat(forBus: 0)
        let mixFmt = AVAudioFormat(standardFormatWithSampleRate: hw.sampleRate > 0 ? hw.sampleRate : 48_000, channels: max(1, min(2, hw.channelCount)))!
        e.connect(p, to: e.mainMixerNode, format: format)
        e.connect(e.mainMixerNode, to: e.outputNode, format: mixFmt)
        e.mainMixerNode.outputVolume = volume
        e.prepare()
        try e.start()
        p.scheduleBuffer(buf, at: nil, options: loops ? .loops : []) { if let done { DispatchQueue.main.async { done() } } }
        p.play()
        pmCallLog.info("tone engine: hw \(Int(hw.sampleRate)) Hz × \(hw.channelCount), running \(e.isRunning), player \(p.isPlaying), peak \(String(format: "%.2f", Self.peak(buf)))")
        return (e, p)
    }

    private var player: AVAudioPlayerNode?
    private var watchdog: Task<Void, Never>?
    private var lastRebuild: Date?
    private var sessionObservers: [NSObjectProtocol] = []

    func startRingback(attempt: Int = 0) {
        guard engine == nil, pendingEnd == nil, ringbackWanted(), let buf = ringback else { return }
        let s = AVAudioSession.sharedInstance()
        do {
            let (e, p) = try makeEngine(buf, volume: 1.0, loops: true)
            engine = e; player = p
            pmCallLog.info("ringback: playing (attempt \(attempt)); route \(s.currentRoute.outputs.map { $0.portType.rawValue }.joined(separator: ",")), vol \(String(format: "%.2f", s.outputVolume)), cat \(s.category.rawValue)/\(s.mode.rawValue), sr \(Int(s.sampleRate))")
        } catch {
            pmCallLog.error("ringback: engine start failed (attempt \(attempt)): \(CallDiag.describe(error))")
            if attempt < 6 {
                Task { @MainActor in
                    try? await Task.sleep(for: .milliseconds(250))
                    CallTones.shared.startRingback(attempt: attempt + 1)
                }
            }
            return
        }
        // engine config change / route change / interruption end: rebuild a fresh engine (not just restart)
        let nc = NotificationCenter.default
        observer = nc.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: .main) { _ in
            MainActor.assumeIsolated { CallTones.shared.rebuildRingback("engine config change") }
        }
        if sessionObservers.isEmpty {
            sessionObservers.append(nc.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { n in
                let r = (n.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt) ?? 0
                MainActor.assumeIsolated { CallTones.shared.rebuildRingback("route change \(r)") }
            })
            sessionObservers.append(nc.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { n in
                let t = (n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt) ?? 9
                MainActor.assumeIsolated { CallTones.shared.rebuildRingback("interruption \(t == 0 ? "ended" : "began")") }
            })
        }
        // watchdog: log the engine state every second; a stopped engine or player is rebuilt
        watchdog?.cancel()
        watchdog = Task { @MainActor in
            var n = 0
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled, let e = CallTones.shared.engine, CallTones.shared.pendingEnd == nil else { return }
                let pl = CallTones.shared.player?.isPlaying ?? false
                n += 1
                if n <= 8 || !e.isRunning || !pl {
                    let s = AVAudioSession.sharedInstance()
                    pmCallLog.info("ringback tick \(n): running \(e.isRunning), player \(pl), route \(s.currentRoute.outputs.first?.portType.rawValue ?? "-"), sr \(Int(s.sampleRate))")
                }
                if !e.isRunning || !pl { CallTones.shared.rebuildRingback("watchdog") }
            }
        }
    }

    private func rebuildRingback(_ why: String) {
        guard engine != nil, pendingEnd == nil, ringbackWanted() else { return }
        // no rebuild storms: at most one per 0.5 s (a rebuild itself can post a route/config notification)
        if let l = lastRebuild, Date().timeIntervalSince(l) < 0.5 { pmCallLog.info("ringback: rebuild skipped (\(why))"); return }
        lastRebuild = Date()
        pmCallLog.info("ringback: rebuild (\(why))")
        if let o = observer { NotificationCenter.default.removeObserver(o); observer = nil }
        engine?.stop(); engine = nil; player = nil
        startRingback()
    }

    nonisolated static func peak(_ b: AVAudioPCMBuffer) -> Float {
        guard let d = b.floatChannelData?[0] else { return 0 }
        var m: Float = 0; for i in 0..<Int(b.frameLength) { m = max(m, abs(d[i])) }; return m
    }

    /// Before the call's own audio engine starts, and at every end.
    func stop() {
        if let o = observer { NotificationCenter.default.removeObserver(o); observer = nil }
        watchdog?.cancel(); watchdog = nil
        sessionObservers.forEach { NotificationCenter.default.removeObserver($0) }; sessionObservers = []
        guard let e = engine else { return }
        pmCallLog.info("tone: stop")
        engine = nil; player = nil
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
        do {
            let (e, _) = try makeEngine(buf, volume: 0.6, loops: false) { MainActor.assumeIsolated { CallTones.shared.finishBusy(token) } }
            engine = e
            pmCallLog.info("busy tone: playing")
        } catch { pmCallLog.error("busy tone failed: \(CallDiag.describe(error))"); finishBusyNow(); return }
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
