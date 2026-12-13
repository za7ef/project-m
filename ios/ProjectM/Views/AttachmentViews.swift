// Copyright © 2026 za7ef
import AVKit
import MapKit
import Photos
import QuickLook
import SwiftUI

/// Content of a bubble that carries an attachment (caption shown below).
struct AttachmentContent: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let peer: String
    @State private var viewer: URL?
    @State private var quickLook: URL?

    var a: Attachment { message.attachment ?? Attachment(kind: .file) }
    var local: URL? { model.localURL(a) }
    var busy: Bool { model.downloading.contains(message.id) }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            switch a.kind {
            case .image, .video: media
            case .file: file
            case .voice: VoiceNoteView(message: message, peer: peer)
            case .location: LocationBubble(a: a)
            }
            if !message.text.isEmpty {
                Text(message.text).font(Theme.plex("Regular", 17))
                    .foregroundStyle(message.outgoing ? Theme.current.sentColor.textColor : (Theme.current.receivedColor?.textColor ?? .primary))
                    .padding(.horizontal, 8).padding(.bottom, 4)
            }
        }
        .fullScreenCover(item: $viewer) { url in MediaViewer(url: url, isVideo: a.kind == .video) }
        .quickLookPreview($quickLook)
    }

    func openOrDownload(_ open: @escaping (URL) -> Void) {
        if let local { open(local); return }
        Task {
            await model.downloadAttachment(cid: message.id, peer: peer)
            if let u = model.localURL(model.chats[peer]?.messages.first(where: { $0.id == message.id })?.attachment) { open(u) }
        }
    }

    var aspect: CGFloat {
        guard let w = a.width, let h = a.height, w > 0, h > 0 else { return 4 / 3 }
        return min(max(CGFloat(w) / CGFloat(h), 0.5), 2)
    }

    var media: some View {
        ZStack {
            if a.kind == .image, let local, let img = UIImage(contentsOfFile: local.path) {
                Image(uiImage: img).resizable().scaledToFill()
            } else if let t = a.thumb, let img = UIImage(data: t) {
                Image(uiImage: img).resizable().scaledToFill().blur(radius: a.kind == .image ? 8 : 0)
            } else {
                Rectangle().fill(.quaternary)
            }
            if busy {
                ProgressView().controlSize(.large).padding(14).glassEffect(.regular, in: .circle)
            } else if a.kind == .video {
                Image(systemName: "play.fill").font(.system(size: 22)).foregroundStyle(.white)
                    .frame(width: 54, height: 54).glassEffect(.regular, in: .circle)
            } else if local == nil {
                Label(ByteCountFormatter.string(fromByteCount: Int64(a.size), countStyle: .file), systemImage: a.failed == true ? "exclamationmark.arrow.circlepath" : "arrow.down")
                    .font(Theme.plex("Medium", 13)).foregroundStyle(.white)
                    .padding(.horizontal, 12).padding(.vertical, 8).glassEffect(.regular, in: .capsule)
            }
            if a.kind == .video, let d = a.duration {
                Text(CallView.duration(d)).font(Theme.plex("Medium", 12)).foregroundStyle(.white).monospacedDigit()
                    .padding(.horizontal, 7).padding(.vertical, 3).glassEffect(.regular, in: .capsule)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing).padding(6)
            }
        }
        .frame(width: 240, height: 240 / aspect)
        .clipShape(.rect(cornerRadius: 15))
        .contentShape(.rect)
        .onTapGesture { openOrDownload { viewer = $0 } }
        .accessibilityLabel(a.kind == .image ? "صورة" : "فيديو")
    }

    var file: some View {
        HStack(spacing: 10) {
            ZStack {
                if busy { ProgressView() } else {
                    Image(systemName: local == nil ? "arrow.down.doc.fill" : "doc.fill").font(.system(size: 24))
                }
            }
            .frame(width: 44, height: 44)
            .glassEffect(.regular, in: .rect(cornerRadius: 10))
            VStack(alignment: .leading, spacing: 2) {
                Text(a.name ?? "ملف").font(Theme.plex("Medium", 15)).lineLimit(2)
                Text(ByteCountFormatter.string(fromByteCount: Int64(a.size), countStyle: .file) + (a.failed == true ? " · تعذّر التنزيل" : ""))
                    .font(Theme.plex("Regular", 12)).opacity(0.75)
            }
        }
        .foregroundStyle(message.outgoing ? Theme.current.sentColor.textColor : (Theme.current.receivedColor?.textColor ?? .primary))
        .padding(6)
        .frame(maxWidth: 250, alignment: .leading)
        .contentShape(.rect)
        .onTapGesture { openOrDownload { quickLook = $0 } }
    }
}

extension URL: @retroactive Identifiable { public var id: String { absoluteString } }

struct VoiceNoteView: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let peer: String
    private var player: VoicePlayer { VoicePlayer.shared }

    var body: some View {
        if let a = message.attachment { row(a) }
    }

    private func row(_ a: Attachment) -> some View {
        let playing = player.playingId == message.id
        let bars: [CGFloat] = (a.waveform?.isEmpty == false ? (a.waveform ?? []) : Array(repeating: 60, count: 40)).map { CGFloat($0) / 255 }
        let progress = playing ? CGFloat(player.progress) : 0
        return HStack(spacing: 8) {
            Button {
                if let u = model.localURL(a) { player.toggle(id: message.id, url: u) }
                else { Task { await model.downloadAttachment(cid: message.id, peer: peer) } }
            } label: {
                Group {
                    if model.downloading.contains(message.id) { ProgressView() }
                    else { Image(systemName: model.localURL(a) == nil ? "arrow.down" : playing ? "pause.fill" : "play.fill") }
                }
                .font(.system(size: 18, weight: .semibold)).frame(width: 36, height: 36)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(playing ? "إيقاف" : "تشغيل")
            // waveform reads left to right like audio, regardless of RTL; drawn into a fixed width
            ZStack(alignment: .leading) {
                WaveformShape(levels: bars).fill(.primary.opacity(0.45))
                WaveformShape(levels: bars).fill(.primary)
                    .mask(alignment: .leading) {
                        GeometryReader { g in Rectangle().frame(width: g.size.width * progress) }
                    }
            }
            .frame(width: 130, height: 26)
            .environment(\.layoutDirection, .leftToRight)
            Text(CallView.duration(a.duration ?? 0)).font(Theme.plex("Medium", 12)).monospacedDigit()
                .lineLimit(1).fixedSize()
        }
        .frame(width: 196, alignment: .leading)   // fixed like iMessage (≈210 pt with the bubble padding); never full width
        .foregroundStyle(message.outgoing ? Theme.current.sentColor.textColor : (Theme.current.receivedColor?.textColor ?? .primary))
        .padding(.horizontal, 4)
    }
}

struct LocationBubble: View {
    let a: Attachment
    @State private var snap: UIImage?
    @State private var showMap = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            // 2.7: a fixed box that the snapshot fills, then clipped, so the map can never poke out of the bubble
            Color.clear
                .frame(width: 232, height: 146)
                .overlay {
                    if let snap { Image(uiImage: snap).resizable().scaledToFill() }
                    else { Rectangle().fill(.quaternary).overlay(ProgressView()) }
                }
                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            Label(a.place ?? "الموقع", systemImage: "mappin.and.ellipse")
                .font(Theme.plex("Medium", 13)).lineLimit(2)
                .frame(width: 232, alignment: .leading)
                .padding(.horizontal, 4).padding(.bottom, 4)
        }
        .padding(4)
        .frame(width: 240)
        .contentShape(.rect)
        .onTapGesture { showMap = true }
        .fullScreenCover(isPresented: $showMap) {
            if let lat = a.lat, let lon = a.lon { LocationViewer(lat: lat, lon: lon, place: a.place) }
        }
        .task { if snap == nil, let lat = a.lat, let lon = a.lon { snap = await MediaPrep.mapSnapshot(lat: lat, lon: lon) } }
        .accessibilityLabel("موقع، اضغط للفتح في الخرائط")
    }

}

/// Full-screen viewer: pinch to zoom, double-tap, save to Photos, share.
struct MediaViewer: View {
    let url: URL
    let isVideo: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var scale: CGFloat = 1
    @State private var base: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var saved: String?

    var body: some View {
        NavigationStack {
            ZStack {
                Color.black.ignoresSafeArea()
                if isVideo {
                    VideoPlayer(player: AVPlayer(url: url))
                } else if let img = UIImage(contentsOfFile: url.path) {
                    Image(uiImage: img).resizable().scaledToFit()
                        .scaleEffect(scale).offset(offset)
                        .gesture(MagnifyGesture()
                            .onChanged { scale = max(1, min(base * $0.magnification, 6)) }
                            .onEnded { _ in base = scale; if scale == 1 { withAnimation { offset = .zero } } }
                            .simultaneously(with: DragGesture()
                                .onChanged { if scale > 1 { offset = $0.translation } }
                                .onEnded { if scale <= 1 && $0.translation.height > 120 { dismiss() } }))
                        .onTapGesture(count: 2) { withAnimation(.smooth) { scale = scale > 1 ? 1 : 2.5; base = scale; offset = .zero } }
                }
                if let saved {
                    Text(saved).font(Theme.plex("Medium", 14)).padding(.horizontal, 14).padding(.vertical, 8)
                        .glassEffect(.regular, in: .capsule).frame(maxHeight: .infinity, alignment: .bottom).padding(.bottom, 40)
                }
            }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("إغلاق", systemImage: "xmark") { dismiss() } }
                ToolbarItemGroup(placement: .bottomBar) {
                    Button("حفظ في الصور", systemImage: "square.and.arrow.down") { save() }
                    Spacer()
                    ShareLink(item: url)
                }
            }
            .environment(\.colorScheme, .dark)
        }
    }

    func save() {
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { st in
            guard st == .authorized || st == .limited else { Task { @MainActor in saved = "اسمح بالإضافة إلى الصور من «الإعدادات»." }; return }
            PHPhotoLibrary.shared().performChanges({
                if isVideo { PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url) }
                else { PHAssetChangeRequest.creationRequestForAssetFromImage(atFileURL: url) }
            }) { ok, _ in Task { @MainActor in saved = ok ? "تم الحفظ في الصور" : "تعذّر الحفظ" } }
        }
    }
}

/// Camera (UIKit's system picker), photos and videos.
struct CameraPicker: UIViewControllerRepresentable {
    var onPick: (UIImage?, URL?) -> Void
    @Environment(\.dismiss) private var dismiss

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let p = UIImagePickerController()
        p.sourceType = .camera
        p.mediaTypes = ["public.image", "public.movie"]
        p.videoQuality = .typeHigh
        p.delegate = context.coordinator
        return p
    }
    func updateUIViewController(_ vc: UIImagePickerController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(self) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let parent: CameraPicker
        init(_ p: CameraPicker) { parent = p }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            parent.onPick(info[.originalImage] as? UIImage, info[.mediaURL] as? URL)
            parent.dismiss()
        }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { parent.dismiss() }
    }
}
