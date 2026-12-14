// Copyright © 2026 za7ef
// UDP link to the Project M media relay (Network.framework only).
import CryptoKit
import Foundation
import Network

final class MediaRelay: @unchecked Sendable {
    enum Kind: UInt8 { case hello = 0, opus = 1, video = 2, videoCtl = 3 }   // 2.6: screen share

    private let conn: NWConnection
    private let header: Data
    private let side: UInt8
    private let sendKey: SymmetricKey
    private let recvKey: SymmetricKey
    private let queue = DispatchQueue(label: "pm.relay")
    private var seq: UInt64 = 0
    private var lastSeq: UInt64 = 0
    private var lastAudioSeq: UInt64 = 0
    private var window: UInt64 = 0           // bit i = lastSeq - i already seen (64-packet replay window)
    private var timer: DispatchSourceTimer?
    /// Called on the relay queue for every authentic packet from the other side.
    var onPacket: ((Kind, UInt64, Data) -> Void)?

    init(host: String, port: UInt16, callId: Data, side: UInt8, expiry: UInt32, ticket: Data, secret: Data) {
        header = CallCrypto.header(callId: callId, side: side, expiry: expiry, ticket: ticket)
        self.side = side
        sendKey = CallCrypto.key(secret: secret, callId: callId, side: side)
        recvKey = CallCrypto.key(secret: secret, callId: callId, side: 1 - side)
        let params = NWParameters.udp
        params.serviceClass = .interactiveVoice
        conn = NWConnection(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: port)!, using: params)
    }

    func start() {
        conn.stateUpdateHandler = { [weak self] st in if case .ready = st { self?.receive() } }
        conn.start(queue: queue)
        // keepalive: registers our address with the relay and keeps the NAT mapping open
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now(), repeating: 1)
        t.setEventHandler { [weak self] in self?.send(.hello, Data()) }
        t.resume()
        timer = t
    }

    func send(_ kind: Kind, _ data: Data) {
        queue.async { [self] in
            seq += 1
            guard let pkt = try? CallCrypto.seal(key: sendKey, side: side, seq: seq, header: header, kind: kind.rawValue, data: data) else { return }
            conn.send(content: pkt, completion: .idempotent)
        }
    }

    private func receive() {
        conn.receiveMessage { [weak self] data, _, _, err in
            guard let self else { return }
            if let data, data.count > CallCrypto.headerSize,
               case let (s, seq, k, payload)? = try? CallCrypto.open(key: recvKey, packet: data), s == 1 - side,
               let kind = Kind(rawValue: k), accept(seq) {
                // 2.6: video fragments can arrive out of order, so a sliding window replaces "seq > last"
                if kind == .opus { if seq <= lastAudioSeq { return receive() }; lastAudioSeq = seq }   // audio: late = dropped, as before
                onPacket?(kind, seq, payload)
            }
            if err == nil { receive() }
        }
    }

    /// Anti-replay with reordering: newer than anything seen, or within the last 64 and not seen before.
    private func accept(_ seq: UInt64) -> Bool {
        if seq > lastSeq {
            let shift = seq - lastSeq
            window = shift >= 64 ? 1 : (window << shift) | 1
            lastSeq = seq
            return true
        }
        let back = lastSeq - seq
        guard back < 64, window & (UInt64(1) << back) == 0 else { return false }
        window |= UInt64(1) << back
        return true
    }

    /// Several packets at once (a video frame's fragments), sealed in order on the relay queue.
    /// Paced (2.8.3): a keyframe is 50–150 fragments; sending them in one burst overflowed the socket/relay and
    /// lost the keyframe, which asked for another keyframe (black/frozen video loop). Now 16 packets every 2 ms.
    func sendBatch(_ kind: Kind, _ parts: [Data]) {
        let step = 16
        for (i, start) in stride(from: 0, to: parts.count, by: step).enumerated() {
            let slice = parts[start..<min(start + step, parts.count)]
            queue.asyncAfter(deadline: .now() + .milliseconds(2 * i)) { [self] in
                for d in slice {
                    seq += 1
                    guard let pkt = try? CallCrypto.seal(key: sendKey, side: side, seq: seq, header: header, kind: kind.rawValue, data: d) else { continue }
                    conn.send(content: pkt, completion: .idempotent)
                }
            }
        }
    }

    func stop() {
        timer?.cancel(); timer = nil
        conn.cancel()
    }

    /// 2.8.2: tell the other side we hung up, straight over the relay (works even if the WebSocket is slow),
    /// then close. Sends are queued on `queue` before the cancel, so they leave first.
    func byeAndStop() {
        // 2.8.5: bye every 100 ms for 1 s (was 3 at once), so a lossy moment can't swallow all of them
        for i in 0..<10 { queue.asyncAfter(deadline: .now() + .milliseconds(100 * i)) { [self] in self.send(.videoCtl, Data([ScreenWire.bye])) } }
        queue.asyncAfter(deadline: .now() + 1.05) { [self] in
            timer?.cancel(); timer = nil
            conn.cancel()
        }
    }
}
