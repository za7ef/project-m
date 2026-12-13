// Copyright © 2026 za7ef
// ReplayKit Broadcast Upload Extension: encodes the screen with VideoToolbox and hands the H.264 stream to
// Project M over localhost. The app seals it with the call key and sends it through the relay.
// Kept lean for the 50 MB extension limit: no frame copies, one hardware encoder, a small send backlog.
import Network
import ReplayKit
import VideoToolbox

final class SampleHandler: RPBroadcastSampleHandler, @unchecked Sendable {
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
            fail("افتح مكالمة في Project M أولًا، ثم ابدأ مشاركة الشاشة من شاشة المكالمة.")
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
                if !self.ready { self.connect(i + 1) } else { self.fail("انقطع الاتصال بـ Project M.") }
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
                    case ScreenLink.stop: self.fail("انتهت مشاركة الشاشة.")
                    default: break
                    }
                }
            }
            if done || err != nil { self.fail("انتهت المكالمة.") } else { self.receive(c) }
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
