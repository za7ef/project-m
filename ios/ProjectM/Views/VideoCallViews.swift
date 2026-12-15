// Copyright © 2026 za7ef
// 2.8 1:1 video calls: the other side full screen, our camera in a draggable corner preview, system Picture in
// Picture for the remote video when the app goes to the background. Apple frameworks only (AVKit, AVFoundation).
import AVFoundation
import AVKit
import SwiftUI
import UIKit

/// Full-screen video layout, shown by CallView when either side has a camera on.
struct VideoCallStage: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    @State private var chrome = true
    @State private var corner: Alignment = .topLeading
    @State private var drag: CGSize = .zero
    @State private var swapped = false          // tap the small preview: swap big/small

    var body: some View {
        let inset = ScreenInsets.current
        ZStack {
            Color.black
            big
            if smallVisible {
                GeometryReader { g in
                    small
                        .frame(width: 110, height: 165)
                        .clipShape(.rect(cornerRadius: 18, style: .continuous))
                        .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(.white.opacity(0.25), lineWidth: 1))
                        .shadow(color: .black.opacity(0.35), radius: 10, y: 4)
                        .offset(drag)
                        .padding(.horizontal, 14)
                        .padding(.top, inset.top + (chrome ? 64 : 12))
                        .padding(.bottom, inset.bottom + (chrome ? 210 : 16))
                        .frame(width: g.size.width, height: g.size.height, alignment: corner)
                        .gesture(DragGesture()
                            .onChanged { drag = $0.translation }
                            .onEnded { v in
                                // snap to the nearest corner, like FaceTime
                                let end = v.predictedEndLocation
                                let left = end.x < g.size.width / 2, top = end.y < g.size.height / 2
                                withAnimation(.spring(duration: 0.35, bounce: 0.2)) {
                                    corner = top ? (left ? .topLeading : .topTrailing) : (left ? .bottomLeading : .bottomTrailing)
                                    drag = .zero
                                }
                            })
                        .onTapGesture { withAnimation(.smooth) { swapped.toggle() } }
                        .environment(\.layoutDirection, .leftToRight)
                }
            }
        }
        .ignoresSafeArea()
        .contentShape(.rect)
        .onTapGesture { withAnimation(.smooth) { chrome.toggle() } }
        .overlay(alignment: .top) {
            if chrome {
                VStack(spacing: 4) {
                    Text(model.displayName(call.peer)).font(Theme.plex("SemiBold", 20))
                    CallStatusText(call: call).font(Theme.plex("Medium", 14)).opacity(0.85)
                }
                .foregroundStyle(.white)
                .shadow(color: .black.opacity(0.5), radius: 6)
                .padding(.top, 8)
                .transition(.opacity)
            }
        }
        .overlay(alignment: .bottom) {
            if chrome {
                VideoCallControls(call: call)
                    .zIndex(10)   // 2.8.5: always above the video layers
                    .padding(.bottom, 24)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .statusBarHidden(!chrome)
        .background { if let layer = model.screenReceiver?.layer, call.remoteCamera { PiPHost(layer: layer) } }
    }

    var remoteVisible: Bool { call.remoteCamera && call.remoteSharing }
    var smallVisible: Bool { remoteVisible && call.cameraOn }

    @ViewBuilder var big: some View {
        if remoteVisible && !(swapped && call.cameraOn), let layer = model.screenReceiver?.layer {
            DisplayLayerView(layer: layer)
        } else if call.cameraOn, let s = call.previewSession as? AVCaptureSession {
            CameraPreview(session: s, mirrored: call.frontCamera)
        } else {
            // camera off on both sides: the avatar, as in a voice call
            VStack(spacing: 14) {
                PeerAvatar(peer: call.peer, size: 120)
                Text("الكاميرا متوقفة").font(Theme.plex("Medium", 15)).foregroundStyle(.white.opacity(0.7))
            }
        }
    }

    @ViewBuilder var small: some View {
        if swapped, let layer = model.screenReceiver?.layer {
            DisplayLayerView(layer: layer)
        } else if let s = call.previewSession as? AVCaptureSession {
            CameraPreview(session: s, mirrored: call.frontCamera)
        }
    }
}

struct CallStatusText: View {
    let call: ActiveCall
    var body: some View {
        switch call.phase {
        case .calling: Text(call.peerRinging ? String(localized: "يرن…") : String(localized: "جارٍ الاتصال…"))
        case .incoming: Text(call.video ? String(localized: "مكالمة فيديو واردة") : String(localized: "مكالمة صوتية واردة"))
        case .connecting: Text("جارٍ التوصيل…")
        case .active:
            TimelineView(.periodic(from: .now, by: 1)) { ctx in
                Text(CallView.duration(ctx.date.timeIntervalSince(call.connectedAt ?? ctx.date))).monospacedDigit()
            }
        case .ended(let reason): Text(reason)
        }
    }
}

/// Glass controls for a video call: camera · flip · mute · speaker · end.
struct VideoCallControls: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    @State private var showAdd = false

    var body: some View {
        if call.phase == .incoming {
            GlassEffectContainer(spacing: 60) {
                HStack(spacing: 60) {
                    RoundButton(icon: "phone.down.fill", title: String(localized: "رفض"), tint: .red) { model.endFromUI() }
                    RoundButton(icon: "video.fill", title: String(localized: "رد"), tint: .green) { model.answerFromUI() }
                }
            }
        } else {
            GlassEffectContainer(spacing: 14) {
                HStack(spacing: 14) {
                    small(call.cameraOn ? "video.fill" : "video.slash.fill", String(localized: "الكاميرا"), on: call.cameraOn) { model.toggleCamera() }
                    small("arrow.triangle.2.circlepath.camera", String(localized: "تبديل الكاميرا"), disabled: !call.cameraOn) { model.flipCamera() }
                    small(call.muted ? "mic.slash.fill" : "mic.fill", String(localized: "كتم"), on: call.muted) { model.setMuted(!call.muted, fromSystem: false) }
                    AudioRouteButton(call: call, large: false)
                    small("person.badge.plus", String(localized: "إضافة شخص"), disabled: call.phase != .active) { showAdd = true }   // 2.10.25
                    Button { model.endFromUI() } label: {
                        Image(systemName: "phone.down.fill").font(.system(size: 22, weight: .semibold)).foregroundStyle(.white)
                            .frame(width: 58, height: 58)
                            .contentShape(.circle)   // 2.8.5
                    }
                    .buttonStyle(.plain)
                    .glassEffect(.regular.tint(.red).interactive(), in: .circle)
                    .accessibilityLabel("إنهاء")
                }
                .environment(\.layoutDirection, .leftToRight)
            }
            .disabled({ if case .ended = call.phase { return true } else { return false } }())
            .sheet(isPresented: $showAdd) { AddPeopleSheet(call: call) }
        }
    }

    func small(_ icon: String, _ title: String, on: Bool = false, disabled: Bool = false, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 20, weight: .semibold))
                .foregroundStyle(on ? Color.black : Color.white)
                .frame(width: 52, height: 52)
        }
        .buttonStyle(.plain)
        .glassEffect(on ? Glass.regular.tint(.white).interactive() : Glass.regular.interactive(), in: .circle)
        .disabled(disabled)
        .opacity(disabled ? 0.4 : 1)
        .accessibilityLabel(title)
    }
}

/// Local camera preview (mirrored for the front camera, like a mirror; the other side sees the true image).
struct CameraPreview: UIViewRepresentable {
    let session: AVCaptureSession
    let mirrored: Bool

    final class Host: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }

    func makeUIView(context: Context) -> Host {
        let h = Host()
        h.backgroundColor = .black
        h.preview.videoGravity = .resizeAspectFill
        h.preview.session = session
        apply(h)
        return h
    }

    func updateUIView(_ h: Host, context: Context) {
        if h.preview.session !== session { h.preview.session = session }
        apply(h)
    }

    private func apply(_ h: Host) {
        guard let c = h.preview.connection else { return }
        if c.isVideoRotationAngleSupported(90) { c.videoRotationAngle = 90 }
        if c.isVideoMirroringSupported { c.automaticallyAdjustsVideoMirroring = false; c.isVideoMirrored = mirrored }
    }
}

/// System Picture in Picture for the other side's video: starts by itself when the app goes to the background.
/// The display layer stays owned by DisplayLayerView; PiP only takes it over while the app is in the background.
struct PiPHost: UIViewRepresentable {
    let layer: AVSampleBufferDisplayLayer

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> UIView {
        let v = UIView(frame: CGRect(x: 0, y: 0, width: 2, height: 2))
        v.isUserInteractionEnabled = false
        context.coordinator.attach(layer)
        return v
    }

    func updateUIView(_ v: UIView, context: Context) {}

    static func dismantleUIView(_ v: UIView, coordinator: Coordinator) { coordinator.detach() }

    final class Coordinator: NSObject, AVPictureInPictureControllerDelegate, AVPictureInPictureSampleBufferPlaybackDelegate {
        private var pip: AVPictureInPictureController?

        func attach(_ layer: AVSampleBufferDisplayLayer) {
            guard AVPictureInPictureController.isPictureInPictureSupported(), pip == nil else { return }
            // 2.10.14: PiP takes the layer as its content source; set it up after the first pictures have shown,
            // so it can't hold back the first frames
            DispatchQueue.main.asyncAfter(deadline: .now() + 2) { [weak self] in self?.attachNow(layer) }
        }

        private func attachNow(_ layer: AVSampleBufferDisplayLayer) {
            guard pip == nil, !detached else { return }
            pmCallLog.info("remote video: PiP controller attached")
            let src = AVPictureInPictureController.ContentSource(sampleBufferDisplayLayer: layer, playbackDelegate: self)
            let p = AVPictureInPictureController(contentSource: src)
            p.canStartPictureInPictureAutomaticallyFromInline = true
            p.requiresLinearPlayback = true
            p.delegate = self
            pip = p
        }

        private var detached = false
        func detach() {
            detached = true
            pip?.stopPictureInPicture()
            pip = nil
        }

        // live call: always "playing", no timeline, no seeking
        func pictureInPictureController(_ c: AVPictureInPictureController, setPlaying playing: Bool) {}
        func pictureInPictureControllerTimeRangeForPlayback(_ c: AVPictureInPictureController) -> CMTimeRange {
            CMTimeRange(start: .negativeInfinity, duration: .positiveInfinity)
        }
        func pictureInPictureControllerIsPlaybackPaused(_ c: AVPictureInPictureController) -> Bool { false }
        func pictureInPictureController(_ c: AVPictureInPictureController, didTransitionToRenderSize newRenderSize: CMVideoDimensions) {}
        func pictureInPictureController(_ c: AVPictureInPictureController, skipByInterval skipInterval: CMTime,
                                        completion completionHandler: @escaping () -> Void) { completionHandler() }
    }
}
