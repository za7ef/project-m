// Copyright © 2026 za7ef
// 2.6 screen share, shared by the app and the ReplayKit extension.
// Hardware H.264 (VideoToolbox) + the local link between the extension and the app (localhost TCP, no App Group needed:
// sideloaders rename App Group ids, and an unsigned CI build carries no entitlements).
import CoreMedia
import Foundation
import VideoToolbox

enum ScreenLink {
    /// The app listens on the first free port of these, only during a call.
    static let ports: [UInt16] = [47391, 47392, 47393]
    static let magic = Data("PMSS1".utf8)

    // extension → app
    static let config: UInt8 = 1      // u16 w | u16 h | u16 spsLen | sps | u16 ppsLen | pps
    static let frame: UInt8 = 2       // u8 flags(1 = key) | u8 rotation (CGImagePropertyOrientation) | u32 ptsMs | AVCC NALs
    static let bye: UInt8 = 3
    // app → extension
    static let wantKey: UInt8 = 0x10
    static let bitrate: UInt8 = 0x11  // u32 bps
    static let stop: UInt8 = 0x12

    static let maxMessage = 2_000_000

    static func message(_ type: UInt8, _ body: Data) -> Data {
        var n = UInt32(body.count).bigEndian
        return Data([type]) + Data(bytes: &n, count: 4) + body
    }

    /// Pulls complete messages off the front of `buf`. Returns nil if the stream is corrupt.
    static func drain(_ buf: inout Data) -> [(UInt8, Data)]? {
        var out: [(UInt8, Data)] = []
        while buf.count >= 5 {
            let b = buf.startIndex
            let n = Int(buf[b + 1]) << 24 | Int(buf[b + 2]) << 16 | Int(buf[b + 3]) << 8 | Int(buf[b + 4])
            guard n <= maxMessage else { return nil }
            guard buf.count >= 5 + n else { break }
            out.append((buf[b], Data(buf[(b + 5)..<(b + 5 + n)])))
            buf = Data(buf[(b + 5 + n)...])
        }
        return out
    }
}

/// Byte helpers (big endian).
enum BE {
    static func u16(_ v: Int) -> Data { Data([UInt8((v >> 8) & 0xff), UInt8(v & 0xff)]) }
    static func u32(_ v: UInt32) -> Data { Data([UInt8(v >> 24), UInt8((v >> 16) & 0xff), UInt8((v >> 8) & 0xff), UInt8(v & 0xff)]) }
    static func r16(_ d: Data, _ at: Int) -> Int? {
        guard at >= 0, at + 2 <= d.count else { return nil }
        let b = d.startIndex + at
        return Int(d[b]) << 8 | Int(d[b + 1])
    }
    static func r32(_ d: Data, _ at: Int) -> UInt32? {
        guard at >= 0, at + 4 <= d.count else { return nil }
        let b = d.startIndex + at
        return UInt32(d[b]) << 24 | UInt32(d[b + 1]) << 16 | UInt32(d[b + 2]) << 8 | UInt32(d[b + 3])
    }
}

/// Hardware H.264 encoder: ~720p, real-time, no B-frames, keyframe every 4 s or on request.
/// Callbacks come on VideoToolbox's thread.
final class ScreenEncoder: @unchecked Sendable {
    var onConfig: ((Data) -> Void)?
    var onFrame: ((Data) -> Void)?

    private var session: VTCompressionSession?
    private var size = (w: 0, h: 0)
    private var forceKey = true
    private var lastConfig = Data()
    private var lastTime = CMTime.invalid
    private let lock = NSLock()
    private(set) var bitrate: Int = 1_200_000
    var fps: Double = 20

    static let maxSide = 1280

    func requestKeyframe() { lock.lock(); forceKey = true; lock.unlock() }

    func setBitrate(_ bps: Int) {
        lock.lock(); defer { lock.unlock() }
        bitrate = min(max(bps, 250_000), 3_000_000)
        if let s = session { Self.applyRate(s, bitrate) }
    }

    private static func applyRate(_ s: VTCompressionSession, _ bps: Int) {
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AverageBitRate, value: bps as CFNumber)
        // hard cap ≈ 1.5× average over one second, so a burst can't flood the relay
        let cap = [Double(bps) * 1.5 / 8, 1.0] as CFArray
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_DataRateLimits, value: cap)
    }

    /// Target size: long side ≤ 1280, even numbers, aspect kept.
    static func target(_ w: Int, _ h: Int) -> (Int, Int) {
        let scale = min(1, Double(maxSide) / Double(max(w, h)))
        return (Int(Double(w) * scale) & ~1, Int(Double(h) * scale) & ~1)
    }

    func encode(_ pb: CVPixelBuffer, time: CMTime, rotation: UInt8) {
        // frame-rate cap: ReplayKit may deliver up to 60 fps
        if lastTime.isValid, CMTimeGetSeconds(CMTimeSubtract(time, lastTime)) < 1 / fps - 0.004 { return }
        lastTime = time
        let (w, h) = Self.target(CVPixelBufferGetWidth(pb), CVPixelBufferGetHeight(pb))
        lock.lock()
        if session == nil || size.w != w || size.h != h { makeSession(w, h) }
        let key = forceKey
        forceKey = false
        let s = session
        lock.unlock()
        guard let s else { return }
        let props: CFDictionary? = key ? [kVTEncodeFrameOptionKey_ForceKeyFrame: true] as CFDictionary : nil
        VTCompressionSessionEncodeFrame(s, imageBuffer: pb, presentationTimeStamp: time, duration: .invalid,
                                        frameProperties: props, infoFlagsOut: nil) { [weak self] status, _, sample in
            guard status == noErr, let sample, let self else { return }
            self.emit(sample, rotation: rotation)
        }
    }

    private func makeSession(_ w: Int, _ h: Int) {
        if let s = session { VTCompressionSessionInvalidate(s) }
        session = nil
        var s: VTCompressionSession?
        let spec = [kVTVideoEncoderSpecification_EnableLowLatencyRateControl: true] as CFDictionary
        guard VTCompressionSessionCreate(allocator: nil, width: Int32(w), height: Int32(h), codecType: kCMVideoCodecType_H264,
                                         encoderSpecification: spec, imageBufferAttributes: nil, compressedDataAllocator: nil,
                                         outputCallback: nil, refcon: nil, compressionSessionOut: &s) == noErr, let s else { return }
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_High_AutoLevel)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        // 2.10.14 (WWDC21 10158, SO 62388991): output every frame at once; without it the encoder may hold frames
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_MaxFrameDelayCount, value: 0 as CFNumber)
        // 2.10.13: a keyframe every 1 s for the first 5 s (a viewer that missed the first one recovers fast), then 4 s
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: 1 as CFNumber)
        DispatchQueue.global().asyncAfter(deadline: .now() + 5) { [weak self] in
            guard let self else { return }
            self.lock.lock(); let cur = self.session; self.lock.unlock()
            if let cur, cur === s { VTSessionSetProperty(s, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: 4 as CFNumber) }
        }
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: fps as CFNumber)
        Self.applyRate(s, bitrate)
        VTCompressionSessionPrepareToEncodeFrames(s)
        session = s
        size = (w, h)
        forceKey = true
    }

    private func emit(_ sample: CMSampleBuffer, rotation: UInt8) {
        let atts = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]]
        let key = !(atts?.first?[kCMSampleAttachmentKey_NotSync] as? Bool ?? false)
        if key, let fd = CMSampleBufferGetFormatDescription(sample), let cfg = Self.config(fd) {
            if cfg != lastConfig { lastConfig = cfg }
            onConfig?(cfg)        // sent with every keyframe, so a late joiner or a lost config recovers
        }
        guard let bb = CMSampleBufferGetDataBuffer(sample) else { return }
        var len = 0
        var ptr: UnsafeMutablePointer<CChar>?
        guard CMBlockBufferGetDataPointer(bb, atOffset: 0, lengthAtOffsetOut: nil, totalLengthOut: &len, dataPointerOut: &ptr) == noErr,
              let ptr, len > 0 else { return }
        let ms = UInt32(truncatingIfNeeded: Int64(CMTimeGetSeconds(CMSampleBufferGetPresentationTimeStamp(sample)) * 1000))
        var out = Data([key ? 1 : 0, rotation]) + BE.u32(ms)
        out.append(Data(bytes: ptr, count: len))
        onFrame?(out)
    }

    static func config(_ fd: CMFormatDescription) -> Data? {
        var sps: UnsafePointer<UInt8>?, pps: UnsafePointer<UInt8>?
        var spsLen = 0, ppsLen = 0, count = 0
        guard CMVideoFormatDescriptionGetH264ParameterSetAtIndex(fd, parameterSetIndex: 0, parameterSetPointerOut: &sps,
                                                                parameterSetSizeOut: &spsLen, parameterSetCountOut: &count, nalUnitHeaderLengthOut: nil) == noErr,
              CMVideoFormatDescriptionGetH264ParameterSetAtIndex(fd, parameterSetIndex: 1, parameterSetPointerOut: &pps,
                                                                parameterSetSizeOut: &ppsLen, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr,
              let sps, let pps else { return nil }
        let dim = CMVideoFormatDescriptionGetDimensions(fd)
        return BE.u16(Int(dim.width)) + BE.u16(Int(dim.height)) + BE.u16(spsLen) + Data(bytes: sps, count: spsLen) + BE.u16(ppsLen) + Data(bytes: pps, count: ppsLen)
    }

    func stop() {
        lock.lock(); defer { lock.unlock() }
        if let s = session { VTCompressionSessionCompleteFrames(s, untilPresentationTimeStamp: .invalid); VTCompressionSessionInvalidate(s) }
        session = nil
    }
}
