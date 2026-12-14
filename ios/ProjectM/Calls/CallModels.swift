// Copyright © 2026 za7ef
import Foundation
import Observation

enum CallOutcome: String, Codable {
    case completed, missed, declined, busy, noAnswer, cancelled, failed
    var label: String {
        switch self {
        case .completed: return String(localized: "مكالمة")
        case .missed: return String(localized: "فائتة")
        case .declined: return String(localized: "مرفوضة")
        case .busy: return String(localized: "مشغول")
        case .noAnswer: return String(localized: "لم يُرَد")
        case .cancelled: return String(localized: "ملغاة")
        case .failed: return String(localized: "تعذّر الاتصال")
        }
    }
}

struct CallRecord: Codable, Identifiable, Equatable {
    var id: String
    var peer: String
    var outgoing: Bool
    var video = false
    var date: Date
    var duration: TimeInterval = 0
    var outcome: CallOutcome
    var seen: Bool? = nil
}

enum CallPhase: Equatable {
    case calling          // outgoing, waiting for the other side to answer
    case incoming         // ringing on this phone
    case connecting       // accepted, waiting for the first audio packet
    case active
    case ended(String)    // reason shown briefly before the screen closes
}

@Observable
@MainActor
final class ActiveCall {
    let uuid = UUID()
    let callId: Data            // 16 random bytes, also the relay session id
    let peer: String
    let outgoing: Bool
    let secret: Data            // 32 random bytes, only ever sent inside the PM1 session
    var phase: CallPhase
    var reportedConnecting = false   // 2.10.9: CallKit already told «connecting» (right after the invite)
    var connectedAt: Date?
    var muted = false
    var speaker = false
    var level: Float = 0
    var peerRinging = false     // the other phone confirmed it is ringing
    var outcome: CallOutcome?
    // 2.6 screen share
    var sharing = false          // we are sending our screen
    var remoteSharing = false    // the other side is sending theirs
    var remoteRotation: UInt8 = 1
    // 2.8 video calls
    var video = false             // started as a video call (CallKit hasVideo, log icon)
    var cameraOn = false          // our camera is being sent
    var frontCamera = true
    var remoteCamera = false      // the other side's stream is their camera
    var previewSession: AnyObject?   // AVCaptureSession for the local preview (AnyObject keeps this file AVFoundation-free)

    init(callId: Data, peer: String, outgoing: Bool, secret: Data) {
        self.callId = callId; self.peer = peer; self.outgoing = outgoing; self.secret = secret
        phase = outgoing ? .calling : .incoming
    }

    var callIdHex: String { callId.map { String(format: "%02x", $0) }.joined() }
}
