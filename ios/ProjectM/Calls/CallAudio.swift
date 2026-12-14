// Copyright © 2026 za7ef
// Voice path with Apple frameworks only:
// microphone -> AVAudioEngine voice processing (echo cancel, noise suppression, gain) -> 48 kHz mono
// -> Opus 20 ms frames (AVAudioConverter, a system codec) -> MediaRelay; and the reverse for playback.
import AVFoundation

final class CallAudio: @unchecked Sendable {
    static let rate = 48_000.0
    static let frame: AVAudioFrameCount = 960            // 20 ms
    static let maxQueuedFrames = 5                        // ~100 ms jitter buffer, older audio is dropped

    private let engine = AVAudioEngine()
    private let player = AVAudioPlayerNode()
    private let pcm = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: rate, channels: 1, interleaved: false)!
    private let opus: AVAudioFormat
    private var encoder: AVAudioConverter?
    private var decoder: AVAudioConverter?
    private var inConverter: AVAudioConverter?
    private var fifo: [Float] = []
    private var queued = 0
    private let lock = NSLock()
    var muted = false { didSet { engine.inputNode.isVoiceProcessingInputMuted = muted } }
    var onEncoded: ((Data) -> Void)?
    /// Called (on the audio thread) with the input level 0...1, for the speaking indicator.
    var onLevel: ((Float) -> Void)?

    init() {
        var d = AudioStreamBasicDescription(mSampleRate: Self.rate, mFormatID: kAudioFormatOpus, mFormatFlags: 0, mBytesPerPacket: 0,
                                            mFramesPerPacket: Self.frame, mBytesPerFrame: 0, mChannelsPerFrame: 1, mBitsPerChannel: 0, mReserved: 0)
        opus = AVAudioFormat(streamDescription: &d)!
    }

    static func configureSession() throws {
        let s = AVAudioSession.sharedInstance()
        try s.setCategory(.playAndRecord, mode: .voiceChat, options: [.allowBluetooth, .allowBluetoothA2DP])
        try s.setPreferredSampleRate(rate)
        try s.setPreferredIOBufferDuration(0.01)
    }

    static func setSpeaker(_ on: Bool) {
        try? AVAudioSession.sharedInstance().overrideOutputAudioPort(on ? .speaker : .none)
    }

    /// Starts capture and playback. The audio session must already be active (CallKit activates it).
    func start() throws {
        guard let enc = AVAudioConverter(from: pcm, to: opus), let dec = AVAudioConverter(from: opus, to: pcm) else {
            throw NSError(domain: "pm.audio", code: 1, userInfo: [NSLocalizedDescriptionKey: String(localized: "Opus غير متاح على هذا الجهاز.")])
        }
        enc.bitRate = 32_000
        encoder = enc; decoder = dec

        let input = engine.inputNode
        try input.setVoiceProcessingEnabled(true)
        let inFormat = input.outputFormat(forBus: 0)
        inConverter = AVAudioConverter(from: inFormat, to: pcm)

        engine.attach(player)
        engine.connect(player, to: engine.mainMixerNode, format: pcm)
        input.installTap(onBus: 0, bufferSize: 960, format: inFormat) { [weak self] buf, _ in self?.capture(buf) }
        engine.prepare()
        try engine.start()
        player.play()
        // 2.8.3: a route change (speaker turned on when the camera starts, Bluetooth, the camera's capture session)
        // stops AVAudioEngine silently; without a restart the call had picture but no sound in either direction.
        configObserver = NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: nil) { [weak self] _ in
            self?.restart()
        }
    }

    private var configObserver: NSObjectProtocol?

    private func restart() {
        lock.lock(); queued = 0; lock.unlock()   // buffers scheduled before the stop never complete
        guard !engine.isRunning else { return }
        engine.prepare()
        try? engine.start()
        player.play()
    }

    func stop() {
        if let o = configObserver { NotificationCenter.default.removeObserver(o); configObserver = nil }
        engine.inputNode.removeTap(onBus: 0)
        player.stop()
        engine.stop()
        try? engine.inputNode.setVoiceProcessingEnabled(false)
    }

    // MARK: capture -> Opus

    private func capture(_ buf: AVAudioPCMBuffer) {
        guard let conv = inConverter else { return }
        let outCap = AVAudioFrameCount(Double(buf.frameLength) * Self.rate / buf.format.sampleRate) + 32
        guard let out = AVAudioPCMBuffer(pcmFormat: pcm, frameCapacity: outCap) else { return }
        var given = false
        conv.convert(to: out, error: nil) { _, status in
            if given { status.pointee = .noDataNow; return nil }
            given = true; status.pointee = .haveData; return buf
        }
        guard let ch = out.floatChannelData?[0], out.frameLength > 0 else { return }
        let samples = UnsafeBufferPointer(start: ch, count: Int(out.frameLength))
        var peak: Float = 0
        for v in samples { peak = max(peak, abs(v)) }
        onLevel?(min(peak * 2, 1))
        fifo.append(contentsOf: samples)
        while fifo.count >= Int(Self.frame) {
            let chunk = Array(fifo.prefix(Int(Self.frame)))
            fifo.removeFirst(Int(Self.frame))
            if !muted, let pkt = encode(chunk) { onEncoded?(pkt) }
        }
    }

    private func encode(_ samples: [Float]) -> Data? {
        guard let enc = encoder, let inBuf = AVAudioPCMBuffer(pcmFormat: pcm, frameCapacity: Self.frame) else { return nil }
        inBuf.frameLength = Self.frame
        samples.withUnsafeBufferPointer { inBuf.floatChannelData![0].update(from: $0.baseAddress!, count: samples.count) }
        let out = AVAudioCompressedBuffer(format: opus, packetCapacity: 1, maximumPacketSize: max(enc.maximumOutputPacketSize, 1275))
        var given = false
        var err: NSError?
        let st = enc.convert(to: out, error: &err) { _, status in
            if given { status.pointee = .noDataNow; return nil }
            given = true; status.pointee = .haveData; return inBuf
        }
        guard st != .error, out.packetCount > 0, out.byteLength > 0 else { return nil }
        return Data(bytes: out.data, count: Int(out.byteLength))
    }

    // MARK: Opus -> speaker

    func play(_ packet: Data) {
        guard let dec = decoder, !packet.isEmpty else { return }
        lock.lock(); defer { lock.unlock() }
        if queued >= Self.maxQueuedFrames { return }      // too far behind: drop to keep latency low
        let comp = AVAudioCompressedBuffer(format: opus, packetCapacity: 1, maximumPacketSize: packet.count)
        packet.withUnsafeBytes { comp.data.copyMemory(from: $0.baseAddress!, byteCount: packet.count) }
        comp.byteLength = UInt32(packet.count)
        comp.packetCount = 1
        comp.packetDescriptions?[0] = AudioStreamPacketDescription(mStartOffset: 0, mVariableFramesInPacket: 0, mDataByteSize: UInt32(packet.count))
        guard let out = AVAudioPCMBuffer(pcmFormat: pcm, frameCapacity: Self.frame * 2) else { return }
        var given = false
        let st = dec.convert(to: out, error: nil) { _, status in
            if given { status.pointee = .noDataNow; return nil }
            given = true; status.pointee = .haveData; return comp
        }
        guard st != .error, out.frameLength > 0 else { return }
        queued += 1
        player.scheduleBuffer(out) { [weak self] in
            guard let self else { return }
            lock.lock(); queued -= 1; lock.unlock()
        }
    }
}
