// Copyright © 2026 za7ef
// 2.10.2: audio output picker for calls. With a Bluetooth / wired headset or car audio connected, the speaker button
// opens a menu (the phone's earpiece, the loudspeaker, and each device by its real name, with a check on the current
// route); with nothing connected it stays a simple loudspeaker toggle. Follows AVAudioSession route changes live
// (AirPods connecting mid-call take over, unplugging falls back), and the ringback follows the same route.
import AVFoundation
import Observation

struct AudioRoute: Identifiable, Equatable {
    enum Kind { case receiver, speaker, bluetooth, wired, car }
    let id: String
    let name: String
    let kind: Kind
    let icon: String
    var port: AVAudioSessionPortDescription? = nil
    static func == (a: AudioRoute, b: AudioRoute) -> Bool { a.id == b.id }
}

@MainActor @Observable
final class CallRoutes {
    static let shared = CallRoutes()

    private(set) var routes: [AudioRoute] = []
    private(set) var currentId = "receiver"
    /// A headset or car audio is connected: show the menu instead of the toggle.
    var hasExternal: Bool { routes.count > 2 }
    var current: AudioRoute? { routes.first { $0.id == currentId } }
    /// Icon for the call screen button: the device when one is in use, otherwise the loudspeaker.
    var buttonIcon: String {
        guard let c = current, c.kind != .receiver, c.kind != .speaker else { return "speaker.wave.3.fill" }
        return c.icon
    }
    /// The loudspeaker is in use (for the toggle's «on» look and ActiveCall.speaker).
    var onSpeaker: Bool { currentId == "speaker" }

    /// Keeps ActiveCall.speaker in step when the system changes the route (a headset connects or is unplugged).
    @ObservationIgnored var onRouteChange: ((Bool) -> Void)?
    /// A headset / car audio is the current output: don't force the earpiece or loudspeaker over it.
    var externalInUse: Bool { guard let k = current?.kind else { return false }; return k != .receiver && k != .speaker }
    @ObservationIgnored private var observer: NSObjectProtocol?

    private init() {
        observer = NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { let r = CallRoutes.shared; r.refresh(); r.onRouteChange?(r.onSpeaker) }
        }
    }

    nonisolated static func icon(for p: AVAudioSessionPortDescription) -> String {
        let n = p.portName.lowercased()
        switch p.portType {
        case .bluetoothHFP, .bluetoothA2DP, .bluetoothLE:
            if n.contains("airpods max") { return "airpodsmax" }
            if n.contains("airpods pro") { return "airpodspro" }
            if n.contains("airpods") { return "airpods" }
            if n.contains("beats") { return "beats.headphones" }
            return "headphones"
        case .carAudio: return "car.fill"
        case .headphones, .headsetMic, .usbAudio: return "headphones"
        default: return "speaker.wave.2.fill"
        }
    }

    private static func kind(_ t: AVAudioSession.Port) -> AudioRoute.Kind {
        switch t {
        case .builtInReceiver, .builtInMic: return .receiver
        case .builtInSpeaker: return .speaker
        case .carAudio: return .car
        case .bluetoothHFP, .bluetoothA2DP, .bluetoothLE: return .bluetooth
        default: return .wired
        }
    }

    func refresh() {
        let s = AVAudioSession.sharedInstance()
        var list = [AudioRoute(id: "receiver", name: String(localized: "الجوال"), kind: .receiver, icon: "iphone"),
                    AudioRoute(id: "speaker", name: String(localized: "مكبر الصوت"), kind: .speaker, icon: "speaker.wave.3.fill")]
        // headsets with a microphone (Bluetooth HFP, wired headset, car audio) are inputs
        for p in s.availableInputs ?? [] where p.portType != .builtInMic {
            list.append(AudioRoute(id: p.uid, name: p.portName, kind: Self.kind(p.portType), icon: Self.icon(for: p), port: p))
        }
        // output-only devices in use (wired headphones without a mic, A2DP) still show
        let out = s.currentRoute.outputs.first
        if let o = out, ![.builtInReceiver, .builtInSpeaker].contains(o.portType), !list.contains(where: { $0.name == o.portName }) {
            list.append(AudioRoute(id: o.uid, name: o.portName, kind: Self.kind(o.portType), icon: Self.icon(for: o)))
        }
        routes = list
        switch out?.portType {
        case .builtInSpeaker?: currentId = "speaker"
        case .builtInReceiver?, nil: currentId = "receiver"
        case let t?:
            let name = out?.portName ?? ""
            currentId = list.first { $0.name == name && $0.kind == Self.kind(t) }?.id ?? list.first { $0.name == name }?.id ?? "receiver"
        }
    }

    func select(_ r: AudioRoute) {
        let s = AVAudioSession.sharedInstance()
        switch r.kind {
        case .speaker:
            try? s.overrideOutputAudioPort(.speaker)
        case .receiver:
            try? s.overrideOutputAudioPort(.none)
            try? s.setPreferredInput(s.availableInputs?.first { $0.portType == .builtInMic })
        default:
            try? s.overrideOutputAudioPort(.none)
            if let p = r.port { try? s.setPreferredInput(p) }
        }
        refresh()
    }

    /// A new call starts with no preferred device: the system picks the connected headset, as before.
    func reset() { try? AVAudioSession.sharedInstance().setPreferredInput(nil); refresh() }
}
