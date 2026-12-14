// Copyright © 2026 za7ef
// 2.7 in-app camera (AVFoundation): tap = photo, hold = video up to 30 s with a progress ring, flip, flash,
// latest-photo thumbnail that opens the photo library, then a preview with a caption and send.
// Used by the statuses tab and by the chat «+» → «الكاميرا».
import AVFoundation
import AVKit
import Photos
import PhotosUI
import SwiftUI

enum CapturedMedia {
    case photo(Data)
    case video(URL)
}

// MARK: capture engine

@MainActor @Observable
final class CameraEngine {
    let session = AVCaptureSession()
    var front = false
    var flash = false
    var recording = false
    var recordStart: Date?
    var denied = false
    var ready = false

    nonisolated static let maxVideo: TimeInterval = 30

    private let queue = DispatchQueue(label: "pm.camera")
    private let photoOut = AVCapturePhotoOutput()
    private let movieOut = AVCaptureMovieFileOutput()
    private var videoInput: AVCaptureDeviceInput?
    private var delegate: CaptureDelegate?
    private var stopTask: Task<Void, Never>?
    var onMedia: ((CapturedMedia) -> Void)?

    func start() {
        Task {
            let cam = await AVCaptureDevice.requestAccess(for: .video)
            guard cam else { denied = true; return }
            _ = await AVCaptureDevice.requestAccess(for: .audio)   // video sound; photos work without it
            let s = session, p = photoOut, m = movieOut, front = front
            let input: AVCaptureDeviceInput? = await withCheckedContinuation { c in
                queue.async {
                    s.beginConfiguration()
                    s.sessionPreset = .high
                    var vin: AVCaptureDeviceInput?
                    if let d = Self.device(front: front), let i = try? AVCaptureDeviceInput(device: d), s.canAddInput(i) { s.addInput(i); vin = i }
                    if let mic = AVCaptureDevice.default(for: .audio), let i = try? AVCaptureDeviceInput(device: mic), s.canAddInput(i) { s.addInput(i) }
                    if s.canAddOutput(p) { s.addOutput(p) }
                    if s.canAddOutput(m) { s.addOutput(m) }
                    m.maxRecordedDuration = CMTime(seconds: Self.maxVideo, preferredTimescale: 600)
                    s.commitConfiguration()
                    s.startRunning()
                    c.resume(returning: vin)
                }
            }
            videoInput = input
            ready = true
        }
    }

    func stop() {
        let s = session
        queue.async { if s.isRunning { s.stopRunning() } }
    }

    nonisolated static func device(front: Bool) -> AVCaptureDevice? {
        AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: front ? .front : .back)
    }

    func flip() {
        guard !recording else { return }
        front.toggle()
        let s = session, old = videoInput, front = front
        queue.async {
            s.beginConfiguration()
            if let old { s.removeInput(old) }
            var added: AVCaptureDeviceInput?
            if let d = Self.device(front: front), let i = try? AVCaptureDeviceInput(device: d), s.canAddInput(i) { s.addInput(i); added = i }
            else if let old, s.canAddInput(old) { s.addInput(old); added = old }
            s.commitConfiguration()
            let result = added
            Task { @MainActor in self.videoInput = result }
        }
    }

    func photo() {
        guard ready, !recording else { return }
        let settings = AVCapturePhotoSettings()
        if photoOut.supportedFlashModes.contains(.on) { settings.flashMode = flash ? .on : .off }
        let d = CaptureDelegate()
        d.onPhoto = { [weak self] data in
            Task { @MainActor in
                self?.delegate = nil
                if let data { self?.onMedia?(.photo(data)) }
            }
        }
        delegate = d
        if let c = photoOut.connection(with: .video) { c.isVideoMirrored = front }
        photoOut.capturePhoto(with: settings, delegate: d)
    }

    func startVideo() {
        guard ready, !recording, !movieOut.isRecording else { return }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".mov")
        setTorch(flash)
        let d = CaptureDelegate()
        d.onMovie = { [weak self] u in
            Task { @MainActor in
                guard let self else { return }
                self.recording = false; self.recordStart = nil; self.delegate = nil
                self.setTorch(false)
                if let u { self.onMedia?(.video(u)) }
            }
        }
        delegate = d
        if let c = movieOut.connection(with: .video) { c.isVideoMirrored = front }
        movieOut.startRecording(to: url, recordingDelegate: d)
        recording = true
        recordStart = Date()
        stopTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(Self.maxVideo))
            if !Task.isCancelled { self?.stopVideo() }
        }
    }

    func stopVideo() {
        stopTask?.cancel(); stopTask = nil
        if movieOut.isRecording { movieOut.stopRecording() }
    }

    private func setTorch(_ on: Bool) {
        guard !front, let d = videoInput?.device, d.hasTorch else { return }
        try? d.lockForConfiguration()
        d.torchMode = on ? .on : .off
        d.unlockForConfiguration()
    }
}

final class CaptureDelegate: NSObject, AVCapturePhotoCaptureDelegate, AVCaptureFileOutputRecordingDelegate, @unchecked Sendable {
    var onPhoto: ((Data?) -> Void)?
    var onMovie: ((URL?) -> Void)?

    func photoOutput(_ output: AVCapturePhotoOutput, didFinishProcessingPhoto photo: AVCapturePhoto, error: Error?) {
        onPhoto?(error == nil ? photo.fileDataRepresentation() : nil)
    }

    func fileOutput(_ output: AVCaptureFileOutput, didFinishRecordingTo url: URL, from connections: [AVCaptureConnection], error: Error?) {
        // reaching maxRecordedDuration reports an "error" but the file is complete
        let ok = error == nil || ((error as NSError?)?.userInfo[AVErrorRecordingSuccessfullyFinishedKey] as? Bool ?? false)
        onMovie?(ok ? url : nil)
    }
}

struct CameraPreviewLayer: UIViewRepresentable {
    let session: AVCaptureSession
    final class Host: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }
    func makeUIView(context: Context) -> Host {
        let h = Host()
        h.preview.session = session
        h.preview.videoGravity = .resizeAspectFill
        h.backgroundColor = .black
        return h
    }
    func updateUIView(_ v: Host, context: Context) {}
}

// MARK: camera screen

struct CameraCaptureView: View {
    @Environment(\.dismiss) private var dismiss
    /// «إرسال كتحديث» for statuses, «إرسال» in a chat.
    let sendTitle: String
    let onSend: (CapturedMedia, String) -> Void

    @State private var engine = CameraEngine()
    @State private var captured: CapturedMedia?
    @State private var pickerItem: PhotosPickerItem?
    @State private var thumb: UIImage?
    @State private var pressing = false
    @State private var holdTask: Task<Void, Never>?
    @State private var loading = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let captured {
                // 2.7: the editor flattens filters, text, stickers and drawing before anything is encrypted
                MediaEditor(media: captured, sendTitle: sendTitle,
                            onRetake: { self.captured = nil },
                            onSend: { result, caption in onSend(result, caption); dismiss() })
            } else {
                camera
            }
        }
        .environment(\.colorScheme, .dark)
        .statusBarHidden()
        .onAppear {
            engine.onMedia = { m in captured = m }
            engine.start()
            loadThumb()
        }
        .onDisappear { engine.stopVideo(); engine.stop() }
        .onChange(of: pickerItem) { _, it in if let it { loadPicked(it) } }
    }

    var camera: some View {
        let inset = ScreenInsets.current
        return ZStack {
            if engine.denied {
                ContentUnavailableView("لا يمكن الوصول إلى الكاميرا", systemImage: "camera.fill",
                                       description: Text("اسمح بالوصول إلى الكاميرا من «الإعدادات»، أو اختر من الصور."))
            } else {
                CameraPreviewLayer(session: engine.session).ignoresSafeArea()
            }
            VStack {
                HStack {
                    circleButton(engine.flash ? "bolt.fill" : "bolt.slash", label: String(localized: "الفلاش")) { engine.flash.toggle() }
                    Spacer()
                    if engine.recording, let start = engine.recordStart {
                        TimelineView(.periodic(from: start, by: 1)) { ctx in
                            Text(CallView.duration(ctx.date.timeIntervalSince(start)))
                                .font(.system(size: 15, weight: .semibold)).monospacedDigit()
                                .padding(.horizontal, 12).padding(.vertical, 6)
                                .background(.red, in: .capsule)
                        }
                    }
                    Spacer()
                    circleButton("xmark", label: String(localized: "إغلاق")) { dismiss() }
                }
                .environment(\.layoutDirection, .leftToRight)
                .padding(.horizontal, 16).padding(.top, inset.top + 8)
                Spacer()
                Text("اضغط للصورة، واضغط مطولًا للفيديو")
                    .font(Theme.plex("Regular", 13)).foregroundStyle(.white.opacity(0.85))
                    .opacity(engine.recording ? 0 : 1)
                HStack {
                    PhotosPicker(selection: $pickerItem, matching: .any(of: [.images, .videos])) {
                        Group {
                            if let thumb { Image(uiImage: thumb).resizable().scaledToFill() }
                            else { Image(systemName: "photo.on.rectangle").font(.title2).foregroundStyle(.white) }
                        }
                        .frame(width: 48, height: 48)
                        .clipShape(.rect(cornerRadius: 10))
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(.white.opacity(0.8), lineWidth: 1.5))
                    }
                    .accessibilityLabel("الصور")
                    .opacity(engine.recording ? 0 : 1)
                    Spacer()
                    shutter
                    Spacer()
                    circleButton("arrow.triangle.2.circlepath.camera", label: String(localized: "تبديل الكاميرا")) { engine.flip() }
                        .opacity(engine.recording ? 0 : 1)
                }
                .padding(.horizontal, 28).padding(.bottom, max(inset.bottom, 12) + 16)
            }
            .ignoresSafeArea()
            if loading { ProgressView().controlSize(.large) }
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    func circleButton(_ icon: String, label: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 20, weight: .semibold)).foregroundStyle(.white)
                .frame(width: 48, height: 48)
        }
        .glassEffect(.regular.interactive(), in: .circle)
        .accessibilityLabel(label)
    }

    /// Tap = photo; hold (0.3 s) = video until release or 30 s, with a ring filling up.
    var shutter: some View {
        ZStack {
            Circle().stroke(.white, lineWidth: 5).frame(width: 80, height: 80)
            if engine.recording, let start = engine.recordStart {
                TimelineView(.animation) { ctx in
                    Circle()
                        .trim(from: 0, to: min(1, ctx.date.timeIntervalSince(start) / CameraEngine.maxVideo))
                        .stroke(.red, style: StrokeStyle(lineWidth: 6, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                        .frame(width: 92, height: 92)
                }
            }
            RoundedRectangle(cornerRadius: engine.recording ? 8 : 33)
                .fill(engine.recording ? Color.red : Color.white)
                .frame(width: engine.recording ? 34 : 66, height: engine.recording ? 34 : 66)
                .animation(.spring(duration: 0.25), value: engine.recording)
        }
        .frame(width: 96, height: 96)
        .scaleEffect(pressing ? 0.92 : 1)
        .contentShape(.circle)
        .gesture(DragGesture(minimumDistance: 0)
            .onChanged { _ in
                guard !pressing else { return }
                pressing = true
                holdTask = Task { @MainActor in
                    try? await Task.sleep(for: .milliseconds(300))
                    if !Task.isCancelled && pressing {
                        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                        engine.startVideo()
                    }
                }
            }
            .onEnded { _ in
                pressing = false
                holdTask?.cancel(); holdTask = nil
                if engine.recording { engine.stopVideo() }
                else { UIImpactFeedbackGenerator(style: .light).impactOccurred(); engine.photo() }
            })
        .accessibilityLabel("التقاط")
        .accessibilityAddTraits(.isButton)
    }

    /// Latest photo, only if the library is already shared with the app (no permission prompt just for this).
    func loadThumb() {
        let st = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        guard st == .authorized || st == .limited else { return }
        let o = PHFetchOptions()
        o.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        o.fetchLimit = 1
        guard let a = PHAsset.fetchAssets(with: o).firstObject else { return }
        PHImageManager.default().requestImage(for: a, targetSize: CGSize(width: 120, height: 120), contentMode: .aspectFill, options: nil) { img, _ in
            Task { @MainActor in if let img { thumb = img } }
        }
    }

    func loadPicked(_ it: PhotosPickerItem) {
        loading = true
        Task { @MainActor in
            defer { loading = false; pickerItem = nil }
            if it.supportedContentTypes.contains(where: { $0.conforms(to: .movie) }) {
                if let m = try? await it.loadTransferable(type: PickedMovie.self) { captured = .video(m.url) }
            } else if let d = try? await it.loadTransferable(type: Data.self) {
                captured = .photo(d)
            }
        }
    }
}

// MARK: preview

struct CapturePreview: View {
    let media: CapturedMedia
    let sendTitle: String
    let onRetake: () -> Void
    let onSend: (String) -> Void
    @State private var caption = ""
    @State private var player: AVPlayer?
    @FocusState private var typing: Bool

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            content.ignoresSafeArea()
            VStack {
                HStack {
                    Button(action: onRetake) {
                        Image(systemName: "xmark").font(.system(size: 20, weight: .semibold)).foregroundStyle(.white).frame(width: 48, height: 48)
                    }
                    .glassEffect(.regular.interactive(), in: .circle)
                    .accessibilityLabel("إعادة الالتقاط")
                    Spacer()
                }
                .environment(\.layoutDirection, .leftToRight)
                .padding(.horizontal, 16).padding(.top, 8)
                Spacer()
                HStack(spacing: 10) {
                    TextField("أضف تعليقًا…", text: $caption, axis: .vertical)
                        .lineLimit(1...4)
                        .focused($typing)
                        .padding(.horizontal, 16).padding(.vertical, 12)
                        .glassEffect(.regular, in: .rect(cornerRadius: 22))
                    Button { player?.pause(); onSend(caption) } label: {
                        Label(sendTitle, systemImage: "paperplane.fill").font(Theme.plex("SemiBold", 15))
                            .padding(.horizontal, 16).padding(.vertical, 12)
                    }
                    .buttonStyle(.glassProminent)
                }
                .padding(.horizontal, 14).padding(.bottom, 14)
            }
        }
        .onDisappear { player?.pause() }
    }

    @ViewBuilder var content: some View {
        switch media {
        case .photo(let d):
            if let img = UIImage(data: d) { Image(uiImage: img).resizable().scaledToFit() }
        case .video(let u):
            VideoPlayer(player: player)
                .onAppear {
                    let p = AVPlayer(url: u)
                    player = p
                    p.play()
                }
        }
    }
}
