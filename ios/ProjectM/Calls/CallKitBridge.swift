// Copyright © 2026 za7ef
// CallKit integration: system call UI, audio session activation, and interruptions (a phone call, Siri).
// Without push notifications, incoming calls are reported only while the app is open.
import AVFoundation
import CallKit

final class CallKitBridge: NSObject, CXProviderDelegate {
    let provider: CXProvider
    let controller = CXCallController()
    weak var model: AppModel?

    override init() {
        let cfg = CXProviderConfiguration()
        cfg.supportsVideo = true          // 2.8
        cfg.maximumCallGroups = 1
        cfg.maximumCallsPerCallGroup = 1
        cfg.supportedHandleTypes = [.generic]
        cfg.includesCallsInRecents = false
        provider = CXProvider(configuration: cfg)
        super.init()
        provider.setDelegate(self, queue: nil)
    }

    func startOutgoing(_ uuid: UUID, peer: String, video: Bool = false) {
        let action = CXStartCallAction(call: uuid, handle: CXHandle(type: .generic, value: peer))
        action.isVideo = video
        controller.request(CXTransaction(action: action)) { [weak self] e in
            if let e { pmCallLog.error("callKit start request failed: \(CallDiag.describe(e))"); self?.fallback("start") }
        }
    }

    private func fallback(_ action: String) {
        DispatchQueue.main.async { MainActor.assumeIsolated { self.model?.callKitUnavailable(action) } }
    }

    func reportIncoming(_ uuid: UUID, peer: String, video: Bool = false) {
        let u = CXCallUpdate()
        u.remoteHandle = CXHandle(type: .generic, value: peer)
        u.localizedCallerName = peer
        u.hasVideo = video
        u.supportsHolding = false; u.supportsGrouping = false; u.supportsUngrouping = false; u.supportsDTMF = false
        provider.reportNewIncomingCall(with: uuid, update: u) { _ in }
    }

    func requestAnswer(_ uuid: UUID) { controller.request(CXTransaction(action: CXAnswerCallAction(call: uuid))) { [weak self] e in if e != nil { self?.fallback("answer") } } }
    func requestEnd(_ uuid: UUID) { controller.request(CXTransaction(action: CXEndCallAction(call: uuid))) { [weak self] e in if e != nil { self?.fallback("end") } } }
    func requestMute(_ uuid: UUID, _ on: Bool) { controller.request(CXTransaction(action: CXSetMutedCallAction(call: uuid, muted: on))) { [weak self] e in if e != nil { self?.fallback("mute") } } }

    func reportConnecting(_ uuid: UUID) { provider.reportOutgoingCall(with: uuid, startedConnectingAt: nil); pmCallLog.info("callKit: reported connecting") }
    func reportConnected(_ uuid: UUID) { provider.reportOutgoingCall(with: uuid, connectedAt: nil) }
    func reportEnded(_ uuid: UUID, _ reason: CXCallEndedReason) { provider.reportCall(with: uuid, endedAt: nil, reason: reason) }

    // MARK: CXProviderDelegate (main queue)

    func providerDidReset(_ provider: CXProvider) { MainActor.assumeIsolated { model?.callEndedBySystem() } }

    func provider(_ provider: CXProvider, perform action: CXStartCallAction) {
        do { try CallAudio.configureSession() } catch { pmCallLog.error("configure on start: \(CallDiag.describe(error))") }
        action.fulfill()
        pmCallLog.info("callKit start action fulfilled")
    }

    func provider(_ provider: CXProvider, perform action: CXAnswerCallAction) {
        try? CallAudio.configureSession()
        MainActor.assumeIsolated { model?.acceptIncomingCall() }
        action.fulfill()
    }

    func provider(_ provider: CXProvider, perform action: CXEndCallAction) {
        MainActor.assumeIsolated { model?.hangUp(fromSystem: true) }
        action.fulfill()
    }

    func provider(_ provider: CXProvider, perform action: CXSetMutedCallAction) {
        MainActor.assumeIsolated { model?.setMuted(action.isMuted, fromSystem: true) }
        action.fulfill()
    }

    func provider(_ provider: CXProvider, didActivate audioSession: AVAudioSession) {
        MainActor.assumeIsolated { model?.audioSessionActivated() }
    }

    func provider(_ provider: CXProvider, didDeactivate audioSession: AVAudioSession) {
        pmCallLog.info("callKit didDeactivate")
        MainActor.assumeIsolated { CallTones.shared.finishBusyNow(); CallTones.shared.stop() }   // 2.10.3: nothing of ours plays on a dead session
    }
}
