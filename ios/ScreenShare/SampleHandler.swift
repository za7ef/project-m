// Copyright © 2026 za7ef
// ReplayKit Broadcast Upload Extension: encodes the screen with VideoToolbox and hands the H.264 stream to
// Project M over localhost. The app seals it with the call key and sends it through the relay.
// Kept lean for the 50 MB extension limit: no frame copies, one hardware encoder, a small send backlog.
import Network
import ReplayKit
import VideoToolbox

final class SampleHandler: RPBroadcastSampleHandler, @unchecked Sendable {
    /// 2.12: the extension has no string catalog; its four messages follow the phone language.
    private static let texts: [String: [String: String]] = [
        "ar": ["open": "افتح مكالمة في Wasm Chat أولًا، ثم ابدأ مشاركة الشاشة من شاشة المكالمة.", "lost": "انقطع الاتصال بـ Wasm Chat.", "stopped": "انتهت مشاركة الشاشة.", "ended": "انتهت المكالمة."],
        "en": ["open": "Start a call in Wasm Chat first, then start screen sharing from the call screen.", "lost": "Lost connection to Wasm Chat.", "stopped": "Screen sharing ended.", "ended": "The call ended."],
        "ur": ["open": "پہلے Wasm Chat میں کال شروع کریں، پھر کال اسکرین سے اسکرین شیئرنگ شروع کریں۔", "lost": "Wasm Chat سے رابطہ ٹوٹ گیا۔", "stopped": "اسکرین کا اشتراک ختم ہو گیا۔", "ended": "کال ختم ہوئی۔"],
        "bn": ["open": "প্রথমে Wasm Chat এ একটি কল শুরু করুন, তারপর কল স্ক্রীন থেকে স্ক্রিন শেয়ারিং শুরু করুন৷", "lost": "Wasm Chat এর সাথে সংযোগ হারিয়েছে।", "stopped": "স্ক্রিন শেয়ারিং শেষ হয়েছে।", "ended": "কল শেষ।"],
        "hi": ["open": "पहले Wasm Chat में कॉल शुरू करें, फिर कॉल स्क्रीन से स्क्रीन शेयरिंग शुरू करें।", "lost": "Wasm Chat से संपर्क टूट गया।", "stopped": "स्क्रीन साझाकरण समाप्त हो गया.", "ended": "कॉल समाप्त हो गई."],
        "id": ["open": "Mulai panggilan di Wasm Chat terlebih dahulu, lalu mulai berbagi layar dari layar panggilan.", "lost": "Koneksi terputus ke Wasm Chat.", "stopped": "Berbagi layar berakhir.", "ended": "Panggilan itu berakhir."],
        "fil": ["open": "Magsimula muna ng isang tawag sa Wasm Chat, pagkatapos ay simulan ang pagbabahagi ng screen mula sa screen ng tawag.", "lost": "Nawalan ng koneksyon sa Wasm Chat.", "stopped": "Natapos ang pagbabahagi ng screen.", "ended": "Natapos ang tawag."],
        "tr": ["open": "Önce Wasm Chat'da bir arama başlatın, ardından arama ekranından ekran paylaşımını başlatın.", "lost": "Wasm Chat ile bağlantı kesildi.", "stopped": "Ekran paylaşımı sona erdi.", "ended": "Çağrı sona erdi."],
        "fr": ["open": "Démarrez d’abord un appel dans Wasm Chat, puis démarrez le partage d’écran à partir de l’écran d’appel.", "lost": "Connexion perdue à Wasm Chat.", "stopped": "Le partage d'écran est terminé.", "ended": "L'appel s'est terminé."],
        "zh": ["open": "首先在 Wasm Chat 中发起通话，然后从通话屏幕开始屏幕共享。", "lost": "与 Wasm Chat 失去连接。", "stopped": "屏幕共享结束。", "ended": "通话结束。"],
    ]
    private static func t(_ k: String) -> String {
        let lang = Locale.preferredLanguages.first ?? "ar"
        let code = lang.hasPrefix("zh") ? "zh" : String(lang.prefix(while: { $0 != "-" && $0 != "_" }))
        return texts[code]?[k] ?? texts["en"]![k]!
    }

    private let encoder = ScreenEncoder()
    private let queue = DispatchQueue(label: "pm.screenshare")
    private var conn: NWConnection?
    private var ready = false
    private var inbox = Data()
    private var backlog = 0                  // bytes handed to the socket and not yet sent
    private static let maxBacklog = 1_500_000

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        encoder.onConfig = { [weak self] d in self?.send(ScreenLink.config, d) }
        encoder.onFrame = { [weak self] d in self?.send(ScreenLink.frame, d, droppable: true) }
        connect(0)
    }

    private func connect(_ i: Int) {
        guard i < ScreenLink.ports.count else {
            fail(Self.t("open"))
            return
        }
        let c = NWConnection(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: ScreenLink.ports[i])!, using: .tcp)
        c.stateUpdateHandler = { [weak self] st in
            guard let self else { return }
            switch st {
            case .ready:
                self.ready = true
                c.send(content: ScreenLink.magic, completion: .idempotent)
                self.receive(c)
            case .failed, .waiting:
                c.cancel()
                if !self.ready { self.connect(i + 1) } else { self.fail(Self.t("lost")) }
            default: break
            }
        }
        conn = c
        c.start(queue: queue)
    }

    private func receive(_ c: NWConnection) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 4096) { [weak self] data, _, done, err in
            guard let self else { return }
            if let data { self.inbox.append(data) }
            if let msgs = ScreenLink.drain(&self.inbox) {
                for (t, body) in msgs {
                    switch t {
                    case ScreenLink.wantKey: self.encoder.requestKeyframe()
                    case ScreenLink.bitrate: if let b = BE.r32(body, 0) { self.encoder.setBitrate(Int(b)) }
                    case ScreenLink.stop: self.fail(Self.t("stopped"))
                    default: break
                    }
                }
            }
            if done || err != nil { self.fail(Self.t("ended")) } else { self.receive(c) }
        }
    }

    private func send(_ type: UInt8, _ body: Data, droppable: Bool = false) {
        queue.async { [self] in
            guard ready, let conn else { return }
            // slow link: drop delta frames rather than queue memory; the next keyframe heals the picture
            if droppable && backlog > Self.maxBacklog && body.first != 1 { return }
            let m = ScreenLink.message(type, body)
            backlog += m.count
            conn.send(content: m, completion: .contentProcessed { [weak self] _ in
                self?.queue.async { self?.backlog -= m.count }
            })
        }
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video, ready, let pb = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let rot = (CMGetAttachment(sampleBuffer, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber)?.uint8Value ?? 1
        encoder.encode(pb, time: CMSampleBufferGetPresentationTimeStamp(sampleBuffer), rotation: rot)
    }

    override func broadcastFinished() {
        encoder.stop()
        queue.sync {
            conn?.send(content: ScreenLink.message(ScreenLink.bye, Data()), completion: .idempotent)
            conn?.cancel(); conn = nil
        }
    }

    private var finished = false

    private func fail(_ text: String) {
        guard !finished else { return }
        finished = true
        encoder.stop()
        conn?.cancel(); conn = nil
        ready = false
        finishBroadcastWithError(NSError(domain: "ProjectM.ScreenShare", code: 1, userInfo: [NSLocalizedDescriptionKey: text]))
    }
}
