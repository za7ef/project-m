// Copyright © 2026 za7ef
// 2.6 screen share inside a 1:1 call. See PROTOCOL.md §Screen share.
//
// Sender:  ReplayKit extension (or in-app capture) → H.264 → [localhost] → ScreenSender → fragments → MediaRelay (kind 2)
// Receiver: MediaRelay → ScreenReceiver (reassembly, loss detection) → AVSampleBufferDisplayLayer (hardware decode)
// Control (kind 3): PLI (send a keyframe), start/stop, receiver reports for adaptive bitrate.
import AVFoundation
import Network
import ReplayKit
import UIKit
import VideoToolbox

enum ScreenWire {
    // kind 2 payload: u32 unitId | u16 index | u16 count | u8 unitType (ScreenLink.config / .frame) | chunk
    static let fragHeader = 9
    static let chunk = 1200                 // + 9 + 63 bytes of relay/crypto overhead < 1400 (relay MAX_PACKET)
    static let maxUnit = 1_500_000
    // kind 3 ops
    static let pli: UInt8 = 1
    static let started: UInt8 = 2
    static let stopped: UInt8 = 3
    static let report: UInt8 = 4            // u16 lossPermille | u16 fps
    static let bye: UInt8 = 5               // 2.8.2: the sender hung up (sent 3× over the relay; signaling «end» is also sent)
    // 2.8: optional second byte of `started`: what the stream is (older clients send only the op = screen)
    static let srcScreen: UInt8 = 1
    static let srcCamera: UInt8 = 2

    static func fragments(unitId: UInt32, type: UInt8, _ body: Data) -> [Data] {
        let n = max(1, (body.count + chunk - 1) / chunk)
        guard n <= 0xffff else { return [] }
        var out: [Data] = []
        out.reserveCapacity(n)
        for i in 0..<n {
            let a = body.startIndex + i * chunk
            let b = min(a + chunk, body.endIndex)
            var d = BE.u32(unitId) + BE.u16(i) + BE.u16(n)
            d.append(type)
            d.append(body[a..<b])
            out.append(d)
        }
        return out
    }
}

// MARK: sender

/// Lives for one call. Accepts exactly one local connection from the broadcast extension, or captures in-app.
final class ScreenSender: @unchecked Sendable {
    private let queue = DispatchQueue(label: "pm.screen.send")
    private var listener: NWListener?
    private var conn: NWConnection?
    private var inbox = Data()
    private var authed = false
    private var unitId: UInt32 = 0
    private weak var relay: MediaRelay?
    private var bitrate = 1_200_000
    private var inApp: ScreenEncoder?
    private var lastPLI = Date.distantPast
    /// Main-actor UI hook: sharing started / stopped.
    var onState: ((Bool) -> Void)?
    // 2.8 camera video (same H.264 stream; the camera and screen sharing never run together)
    private var camera: CameraSource?
    private var firstSent = false       // 2.10.13 diag
    private var cameraLive = false     // false while an outgoing video call rings: preview only, nothing sent
    /// Main-actor UI hook: camera on/off, with the capture session for the local preview.
    var onCamera: ((AVCaptureSession?) -> Void)?

    init(relay: MediaRelay) { self.relay = relay }

    func listen() {
        queue.async { [self] in tryListen(0) }
    }

    private func tryListen(_ i: Int) {
        guard i < ScreenLink.ports.count, let port = NWEndpoint.Port(rawValue: ScreenLink.ports[i]) else { return }
        let params = NWParameters.tcp
        params.requiredInterfaceType = .loopback
        params.acceptLocalOnly = true
        guard let l = try? NWListener(using: params, on: port) else { tryListen(i + 1); return }
        l.newConnectionHandler = { [weak self] c in self?.accept(c) }
        l.stateUpdateHandler = { [weak self] st in
            if case .failed = st { l.cancel(); self?.queue.async { self?.tryListen(i + 1) } }
        }
        listener = l
        l.start(queue: queue)
    }

    private func accept(_ c: NWConnection) {
        // one sharer at a time; a second connection is refused
        guard conn == nil, inApp == nil else { c.cancel(); return }
        conn = c; authed = false; inbox = Data()
        c.stateUpdateHandler = { [weak self] st in
            switch st {
            case .failed, .cancelled: self?.queue.async { self?.ended(c) }
            default: break
            }
        }
        c.start(queue: queue)
        read(c)
    }

    private func read(_ c: NWConnection) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 256 * 1024) { [weak self] data, _, done, err in
            guard let self, self.conn === c else { return }
            if let data { self.inbox.append(data) }
            if !self.authed {
                guard self.inbox.count >= ScreenLink.magic.count else { return self.read(c) }
                guard self.inbox.prefix(ScreenLink.magic.count) == ScreenLink.magic else { c.cancel(); return }
                self.inbox = Data(self.inbox.dropFirst(ScreenLink.magic.count))
                self.authed = true
                self.started()
                self.tell(ScreenLink.bitrate, BE.u32(UInt32(self.bitrate)))
            }
            guard let msgs = ScreenLink.drain(&self.inbox) else { c.cancel(); return }
            for (t, body) in msgs {
                switch t {
                case ScreenLink.config, ScreenLink.frame: self.forward(t, body)
                case ScreenLink.bye: c.cancel(); return
                default: break
                }
            }
            if done || err != nil { c.cancel() } else { self.read(c) }
        }
    }

    private func ended(_ c: NWConnection) {
        guard conn === c else { return }
        conn = nil
        if authed { stopped() }
        authed = false
    }

    private func started() {
        if camera != nil { stopCameraLocked(announce: false) }     // the screen takes over the stream
        relay?.send(.videoCtl, Data([ScreenWire.started, ScreenWire.srcScreen]))
        let cb = onState
        DispatchQueue.main.async { cb?(true) }
    }

    private func stopped() {
        relay?.send(.videoCtl, Data([ScreenWire.stopped]))
        let cb = onState
        DispatchQueue.main.async { cb?(false) }
    }

    private func forward(_ type: UInt8, _ body: Data) {
        guard body.count <= ScreenWire.maxUnit else { return }
        unitId &+= 1
        if type == ScreenLink.frame && !firstSent { firstSent = true; pmCallLog.info("video: first frame sent (key \(body.first == 1), \(body.count) B)") }
        relay?.sendBatch(.video, ScreenWire.fragments(unitId: unitId, type: type, body))
    }

    private func tell(_ type: UInt8, _ body: Data) {
        conn?.send(content: ScreenLink.message(type, body), completion: .idempotent)
    }

    /// From the relay queue: the viewer's control messages.
    func control(_ d: Data) {
        queue.async { [self] in
            guard let op = d.first else { return }
            switch op {
            case ScreenWire.pli:
                // at most two keyframes a second, whatever the viewer asks
                guard Date().timeIntervalSince(lastPLI) > 0.25 else { return }   // 2.10.13: was 0.5
                lastPLI = Date()
                pmCallLog.info("video: keyframe requested by peer")
                tell(ScreenLink.wantKey, Data()); inApp?.requestKeyframe(); camera?.encoder.requestKeyframe()
            case ScreenWire.report:
                guard let loss = BE.r16(d, 1) else { return }
                // simple AIMD: back off on loss, creep up when clean
                bitrate = loss > 50 ? Int(Double(bitrate) * 0.7) : loss > 10 ? Int(Double(bitrate) * 0.9) : Int(Double(bitrate) * 1.08)
                bitrate = min(max(bitrate, 250_000), 2_500_000)
                tell(ScreenLink.bitrate, BE.u32(UInt32(bitrate))); inApp?.setBitrate(bitrate); camera?.encoder.setBitrate(bitrate)
            default: break
            }
        }
    }

    /// Asks the extension to end (the call ended or the user tapped stop).
    func stopSharing() {
        queue.async { [self] in
            tell(ScreenLink.stop, Data())
            if inApp != nil { stopInApp() }
        }
    }

    // MARK: 2.8 camera

    func startCamera(front: Bool, live: Bool) {
        queue.async { [self] in
            guard conn == nil, inApp == nil else { return }       // screen sharing has the stream
            if let camera { camera.switchTo(front: front); if live { goLiveLocked() }; return }
            let cam = CameraSource(front: front)
            cam.encoder.setBitrate(bitrate)
            cam.encoder.onConfig = { [weak self] d in self?.queue.async { if self?.cameraLive == true { self?.forward(ScreenLink.config, d) } } }
            cam.encoder.onFrame = { [weak self] d in self?.queue.async { if self?.cameraLive == true { self?.forward(ScreenLink.frame, d) } } }
            camera = cam
            cameraLive = false
            cam.start()
            if live { goLiveLocked() }
            let cb = onCamera, session = cam.session
            DispatchQueue.main.async { cb?(session) }
        }
    }

    /// The call connected: start sending the camera that was previewing.
    func cameraGoLive() { queue.async { [self] in goLiveLocked() } }

    private func goLiveLocked() {
        guard let cam = camera, !cameraLive else { return }
        cameraLive = true
        pmCallLog.info("video: going live")
        relay?.send(.videoCtl, Data([ScreenWire.started, ScreenWire.srcCamera]))
        cam.encoder.requestKeyframe()
        // 2.10.13: «started» is one unreliable packet and the first keyframe can be lost while the path settles:
        // repeat both over the first 2 s (the viewer ignores a repeated «started» once its picture shows)
        for ms in [300, 700, 1200, 2000] {
            queue.asyncAfter(deadline: .now() + .milliseconds(ms)) { [weak self] in
                guard let self, self.cameraLive, let cam = self.camera else { return }
                self.relay?.send(.videoCtl, Data([ScreenWire.started, ScreenWire.srcCamera]))
                cam.encoder.requestKeyframe()
            }
        }
    }

    func switchCamera(front: Bool) { queue.async { [self] in camera?.switchTo(front: front) } }

    func stopCamera() { queue.async { [self] in stopCameraLocked(announce: true) } }

    private func stopCameraLocked(announce: Bool) {
        guard let cam = camera else { return }
        cam.stop(); camera = nil
        let wasLive = cameraLive
        cameraLive = false
        if announce && wasLive { relay?.send(.videoCtl, Data([ScreenWire.stopped])) }
        let cb = onCamera
        DispatchQueue.main.async { cb?(nil) }
    }

    // MARK: in-app fallback (only Project M's own screen; for when the extension can't run)

    func startInApp(_ done: @escaping @Sendable (Bool) -> Void) {
        queue.async { [self] in
            guard conn == nil, inApp == nil else { done(false); return }
            if camera != nil { stopCameraLocked(announce: false) }
            let enc = ScreenEncoder()
            enc.setBitrate(bitrate)
            enc.onConfig = { [weak self] d in self?.queue.async { self?.forward(ScreenLink.config, d) } }
            enc.onFrame = { [weak self] d in self?.queue.async { self?.forward(ScreenLink.frame, d) } }
            inApp = enc
            let q = queue
            DispatchQueue.main.async {
                RPScreenRecorder.shared().isMicrophoneEnabled = false
                RPScreenRecorder.shared().startCapture(handler: { sample, type, err in
                    guard err == nil, type == .video, let pb = CMSampleBufferGetImageBuffer(sample) else { return }
                    enc.encode(pb, time: CMSampleBufferGetPresentationTimeStamp(sample), rotation: 1)
                }, completionHandler: { [weak self] err in
                    q.async {
                        guard let self else { return }
                        if err == nil { self.started(); done(true) } else { self.inApp = nil; done(false) }
                    }
                })
            }
        }
    }

    private func stopInApp() {
        inApp?.stop(); inApp = nil
        DispatchQueue.main.async { RPScreenRecorder.shared().stopCapture(handler: nil) }
        stopped()
    }

    func close() {
        queue.async { [self] in
            tell(ScreenLink.stop, Data())
            if inApp != nil { stopInApp() }
            if camera != nil { stopCameraLocked(announce: true) }
            conn?.cancel(); conn = nil
            listener?.cancel(); listener = nil
        }
    }
}

// MARK: receiver

/// Reassembles frames and feeds the display layer. Called on the relay queue.
final class ScreenReceiver: @unchecked Sendable {
    let layer = AVSampleBufferDisplayLayer()
    /// Main-actor UI hooks.
    var onActive: ((Bool) -> Void)?
    var onRotation: ((UInt8) -> Void)?
    var sendCtl: ((Data) -> Void)?
    /// 2.8: true when the other side's stream is their camera (not their screen).
    var onCamera: ((Bool) -> Void)?

    private struct Partial { var type: UInt8; var count: Int; var parts: [Int: Data]; var born: Date }
    private var partial: [UInt32: Partial] = [:]
    private var format: CMVideoFormatDescription?
    private var lastUnit: UInt32 = 0
    private var needKey = true
    private var firstShown = false   // 2.10.13 diag
    private var enqueued = 0         // 2.10.14 diag
    private var lastPLI = Date.distantPast
    private var received = 0, lost = 0, frames = 0
    private var lastReport = Date()
    private var rotation: UInt8 = 1
    private var active = false
    private var lastFrameAt = Date()

    init() {
        layer.videoGravity = .resizeAspect
        layer.backgroundColor = UIColor.black.cgColor
    }

    func control(_ d: Data) {
        guard let op = d.first else { return }
        if op == ScreenWire.started {
            let cam = d.count > 1 && d[d.startIndex + 1] == ScreenWire.srcCamera
            let l = layer, cb = onCamera
            DispatchQueue.main.async { l.videoGravity = cam ? .resizeAspectFill : .resizeAspect; cb?(cam) }
            pmCallLog.info("video: peer started (\(cam ? "camera" : "screen")), shown yet: \(firstShown)")
            // a repeated «started» after the picture shows changes nothing (it used to drop frames until a keyframe)
            if !(active && firstShown) { setActive(true); needKey = true; pli(force: true) }
        }
        if op == ScreenWire.stopped { setActive(false); reset() }
    }

    func fragment(_ d: Data) {
        guard d.count > ScreenWire.fragHeader, let id = BE.r32(d, 0), let idx = BE.r16(d, 4), let n = BE.r16(d, 6),
              n > 0, idx < n, n <= ScreenWire.maxUnit / ScreenWire.chunk + 1 else { return }
        let type = d[d.startIndex + 8]
        let chunk = Data(d.dropFirst(ScreenWire.fragHeader))
        if !active { setActive(true) }
        lastFrameAt = Date()
        // units older than what we already completed are stale
        if lastUnit != 0, id &- lastUnit > 0x8000_0000 || id == lastUnit { return }
        var p = partial[id] ?? Partial(type: type, count: n, parts: [:], born: Date())
        guard p.count == n else { return }
        p.parts[idx] = chunk
        received += 1
        if p.parts.count == n {
            partial[id] = nil
            var body = Data(capacity: n * ScreenWire.chunk)
            for i in 0..<n { if let c = p.parts[i] { body.append(c) } }
            complete(id, type, body)
        } else {
            partial[id] = p
        }
        expire()
        maybeReport()
    }

    private func complete(_ id: UInt32, _ type: UInt8, _ body: Data) {
        // a gap in unit ids means a whole frame was lost: wait for a keyframe
        if lastUnit != 0, id &- lastUnit > 1, type == ScreenLink.frame, !isKey(body) {
            lost += Int(id &- lastUnit) - 1
            needKey = true
            pli()
        }
        lastUnit = id
        if type == ScreenLink.config { setFormat(body); return }
        guard type == ScreenLink.frame, body.count > 6 else { return }
        let key = isKey(body)
        if needKey && !key { pli(); return }
        // 2.8.7: a keyframe with no format (its config unit was lost) asks for a new keyframe right away,
        // instead of showing nothing until the periodic keyframe 4 s later
        if format == nil { needKey = true; pli(force: key); return }
        if key { needKey = false }
        if !firstShown { firstShown = true; pmCallLog.info("video: first frame decoded → renderer (key \(key))") }
        let rot = body[body.startIndex + 1]
        if rot != rotation { rotation = rot; let cb = onRotation; DispatchQueue.main.async { cb?(rot) } }
        enqueue(Data(body.dropFirst(6)))
        frames += 1
    }

    private func isKey(_ body: Data) -> Bool { body.first == 1 }

    /// Incomplete frames older than 800 ms are given up (2.8.3: was 400 ms, too short for a paced keyframe).
    private func expire() {
        let now = Date()
        for (id, p) in partial where now.timeIntervalSince(p.born) > 0.8 {
            partial[id] = nil
            lost += 1
            if p.type == ScreenLink.frame { needKey = true; pli() }
        }
        if partial.count > 64 { partial.removeAll(); needKey = true; pli() }
    }

    private func setFormat(_ c: Data) {
        guard let spsLen = BE.r16(c, 4), let ppsLen = BE.r16(c, 6 + spsLen), c.count >= 8 + spsLen + ppsLen else { return }
        let sps = [UInt8](c[(c.startIndex + 6)..<(c.startIndex + 6 + spsLen)])
        let pps = [UInt8](c[(c.startIndex + 8 + spsLen)..<(c.startIndex + 8 + spsLen + ppsLen)])
        var fd: CMVideoFormatDescription?
        let status = sps.withUnsafeBufferPointer { s in
            pps.withUnsafeBufferPointer { p in
                let ptrs: [UnsafePointer<UInt8>] = [s.baseAddress!, p.baseAddress!]
                let sizes = [sps.count, pps.count]
                return CMVideoFormatDescriptionCreateFromH264ParameterSets(allocator: nil, parameterSetCount: 2, parameterSetPointers: ptrs,
                                                                           parameterSetSizes: sizes, nalUnitHeaderLength: 4, formatDescriptionOut: &fd)
            }
        }
        guard status == noErr, let fd else { return }
        if let old = format, CMFormatDescriptionEqual(old, otherFormatDescription: fd) { return }
        format = fd
        layer.sampleBufferRenderer.flush()
    }

    private func enqueue(_ avcc: Data) {
        guard let format, !avcc.isEmpty else { return }
        let renderer = layer.sampleBufferRenderer
        if renderer.status == .failed { pmCallLog.error("remote video: renderer failed: \(renderer.error.map { CallDiag.describe($0) } ?? "-")"); renderer.flush(); needKey = true; pli(); return }
        if renderer.requiresFlushToResumeDecoding { pmCallLog.info("remote video: renderer needed a flush"); renderer.flush() }
        var block: CMBlockBuffer?
        guard CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: avcc.count, blockAllocator: nil,
                                                 customBlockSource: nil, offsetToData: 0, dataLength: avcc.count, flags: 0,
                                                 blockBufferOut: &block) == noErr, let block else { return }
        let copied = avcc.withUnsafeBytes { raw in
            CMBlockBufferReplaceDataBytes(with: raw.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: avcc.count)
        }
        guard copied == noErr else { return }
        var sample: CMSampleBuffer?
        var size = avcc.count
        guard CMSampleBufferCreateReady(allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 1,
                                        sampleTimingEntryCount: 0, sampleTimingArray: nil, sampleSizeEntryCount: 1,
                                        sampleSizeArray: &size, sampleBufferOut: &sample) == noErr, let sample else { return }
        if let atts = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true), CFArrayGetCount(atts) > 0 {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(atts, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(dict, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                                 Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        renderer.enqueue(sample)
        enqueued += 1
        if enqueued <= 3 || enqueued == 30 || enqueued == 120 {
            let l = layer, n = enqueued
            DispatchQueue.main.async {
                pmCallLog.info("remote video: enqueued \(n), status \(l.sampleBufferRenderer.status.rawValue), ready \(l.sampleBufferRenderer.isReadyForMoreMediaData), layer \(Int(l.bounds.width))×\(Int(l.bounds.height)), in window \(l.superlayer != nil), hidden \(l.isHidden), opacity \(l.opacity)")
            }
        }
    }

    /// 2.10.34: a video call's media path just opened: ask for a keyframe every 300 ms until the first picture
    /// shows (up to ~5 s), instead of waiting for the sender's «started» or a stray fragment to trigger the first ask.
    func expectVideo() {
        for i in 1...16 {
            DispatchQueue.global(qos: .userInteractive).asyncAfter(deadline: .now() + .milliseconds(300 * i)) { [weak self] in
                guard let self, !self.firstShown else { return }
                self.pli(force: true)
            }
        }
    }

    private func pli(force: Bool = false) {
        // 2.10.13: until the first picture shows, ask every 300 ms (was every 500 ms at best)
        guard force || Date().timeIntervalSince(lastPLI) > (firstShown ? 0.5 : 0.3) else { return }
        lastPLI = Date()
        if !firstShown { pmCallLog.info("video: asking peer for a keyframe") }
        sendCtl?(Data([ScreenWire.pli]))
    }

    private func maybeReport() {
        let now = Date()
        guard now.timeIntervalSince(lastReport) >= 1 else { return }
        let total = received + lost
        let permille = total > 0 ? min(1000, lost * 1000 / total) : 0
        sendCtl?(Data([ScreenWire.report]) + BE.u16(permille) + BE.u16(frames))
        received = 0; lost = 0; frames = 0
        lastReport = now
    }

    /// Called every second from the call: no video for 5 s while active = the sharer is gone.
    func tick() {
        // 2.8.3: a pause keeps the last picture (was: wipe to black); only an explicit «stopped» clears it
        if active, Date().timeIntervalSince(lastFrameAt) > 5 { needKey = true; partial.removeAll(); pli(force: true) }
    }

    private func setActive(_ on: Bool) {
        guard active != on else { return }
        active = on
        let cb = onActive
        DispatchQueue.main.async { cb?(on) }
    }

    private func reset() {
        partial.removeAll(); lastUnit = 0; needKey = true; format = nil; firstShown = false
        let l = layer
        DispatchQueue.main.async { l.sampleBufferRenderer.flush(removingDisplayedImage: true, completionHandler: nil) }
    }
}

// MARK: 2.8 camera source

/// Front/back camera → portrait, upright pixel buffers → ScreenEncoder. Runs on its own capture queue.
final class CameraSource: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, @unchecked Sendable {
    let session = AVCaptureSession()
    let encoder = ScreenEncoder()
    private let output = AVCaptureVideoDataOutput()
    private let q = DispatchQueue(label: "pm.camera")
    private var front: Bool
    private var firstCaptured = false   // 2.10.13 diag

    init(front: Bool) {
        self.front = front
        super.init()
        encoder.fps = 24
    }

    func start() {
        q.async { [self] in
            session.beginConfiguration()
            // never let the camera touch the call's audio session (CallKit owns it)
            session.automaticallyConfiguresApplicationAudioSession = false
            session.sessionPreset = .hd1280x720
            // keeps capturing while the call is in Picture in Picture, where iOS allows it
            if session.isMultitaskingCameraAccessSupported { session.isMultitaskingCameraAccessEnabled = true }
            attachInput()
            output.alwaysDiscardsLateVideoFrames = true
            output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange]
            output.setSampleBufferDelegate(self, queue: q)
            if session.canAddOutput(output) { session.addOutput(output) }
            orient()
            session.commitConfiguration()
            session.startRunning()
        }
    }

    private func attachInput() {
        for i in session.inputs { session.removeInput(i) }
        guard let dev = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: front ? .front : .back),
              let input = try? AVCaptureDeviceInput(device: dev), session.canAddInput(input) else { return }
        session.addInput(input)
    }

    /// Portrait buffers, so the receiver needs no rotation (rotation byte 1 = up).
    private func orient() {
        guard let c = output.connection(with: .video) else { return }
        if c.isVideoRotationAngleSupported(90) { c.videoRotationAngle = 90 }
        // the other side sees the true (unmirrored) image, like FaceTime; only the local preview is mirrored
        if c.isVideoMirroringSupported { c.automaticallyAdjustsVideoMirroring = false; c.isVideoMirrored = false }
    }

    func switchTo(front f: Bool) {
        q.async { [self] in
            guard f != front else { return }
            front = f
            session.beginConfiguration()
            attachInput()
            orient()
            session.commitConfiguration()
            encoder.requestKeyframe()
        }
    }

    func stop() {
        q.async { [self] in session.stopRunning(); encoder.stop() }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sample: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let pb = CMSampleBufferGetImageBuffer(sample) else { return }
        if !firstCaptured { firstCaptured = true; pmCallLog.info("video: camera started (first frame captured)") }
        encoder.encode(pb, time: CMSampleBufferGetPresentationTimeStamp(sample), rotation: 1)
    }
}
