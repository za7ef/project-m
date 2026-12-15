// Copyright © 2026 za7ef
import AVKit
import ImageIO
import MapKit
import Photos
import QuickLook
import SwiftUI

/// Content of a bubble that carries an attachment (caption shown below).
struct AttachmentContent: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let peer: String
    var gridThumb = false          // 2.8: square tile for «الوسائط والروابط والمستندات»
    var flush = false              // 2.10.6: photo/video fills the bubble edge to edge (the bubble shape clips it)
    @State private var viewer: URL?
    @State private var quickLook: URL?

    var a: Attachment { message.attachment ?? Attachment(kind: .file) }
    var local: URL? { model.localURL(a) }
    var busy: Bool { model.downloading.contains(message.id) }

    var body: some View {
        if gridThumb { tile } else { full }
    }

    var tile: some View {
        Color.clear
            .aspectRatio(1, contentMode: .fit)
            .overlay {
                if (a.kind == .image || a.kind == .sticker), let local, let img = UIImage(contentsOfFile: local.path) {
                    Image(uiImage: img).resizable().scaledToFill()
                } else if a.kind == .gif, let local {
                    AnimatedGifView(url: local)
                } else if let t = a.thumb, let img = UIImage(data: t) {
                    Image(uiImage: img).resizable().scaledToFill()
                } else {
                    Rectangle().fill(.quaternary)
                }
            }
            .overlay(alignment: .bottomLeading) {
                if a.kind == .video {
                    Image(systemName: "play.fill").font(.system(size: 12)).foregroundStyle(.white).padding(6)
                }
            }
            .clipped()
            .contentShape(.rect)
            .onTapGesture { openOrDownload { viewer = $0 } }
            .fullScreenCover(item: $viewer) { url in MediaViewer(url: url, isVideo: a.kind == .video, allowExport: model.canExport(peer)) }
            .accessibilityLabel(a.kind == .video ? String(localized: "فيديو") : String(localized: "صورة"))
    }

    var full: some View {
        VStack(alignment: .leading, spacing: flush ? 0 : 6) {
            switch a.kind {
            case .image, .video: media
            case .file: file
            case .voice: VoiceNoteView(message: message, peer: peer)
            case .location: LocationBubble(a: a)
            case .sticker: sticker
            case .gif: gif
            }
            if !message.text.isEmpty {
                let ink = message.outgoing ? model.sentRGBA(peer).textColor : (model.receivedRGBA(peer)?.textColor ?? .primary)
                if flush {
                    // 2.10.15: the caption block is exactly the photo's width (250). Before, the time row's
                    // maxWidth: .infinity stretched the bubble to its max width and the photo sat at one side.
                    // The time sits at the end of the last caption line when it fits (reserved blank tail), like WhatsApp.
                    // 2.10.16: one Text (caption + time run), a fixed width, no ZStack/maxWidth/fixedSize: its height
                    // is a single deterministic measurement, so the lazy list can't oscillate on it
                    (Text(message.text).font(Theme.plex("Regular", 17)).foregroundStyle(ink)
                     + Text("\u{2002}\u{2002}" + message.date.formatted(date: .omitted, time: .shortened))
                        .font(Theme.plex("Regular", 11)).foregroundStyle(ink.opacity(0.65)))
                        .multilineTextAlignment(.leading)
                        .frame(width: 230, alignment: .leading)
                        .padding(.horizontal, 10).padding(.top, 5).padding(.bottom, 6)
                } else {
                    Text(message.text).font(Theme.plex("Regular", 17))
                        .foregroundStyle(ink)
                        .padding(.horizontal, 8).padding(.bottom, 4)
                }
            }
        }
        .fullScreenCover(item: $viewer) { url in MediaViewer(url: url, isVideo: a.kind == .video, allowExport: model.canExport(peer)) }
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
                Image(uiImage: img).resizable().scaledToFill().tiltParallax()
                if let lu = model.liveURL(a) { LiveMotionOverlay(id: message.id, url: lu) }
            } else if let t = a.thumb, let img = UIImage(data: t) {
                Image(uiImage: img).resizable().scaledToFill().blur(radius: a.kind == .image && !message.outgoing ? 8 : 0)
            } else {
                Rectangle().fill(.quaternary)
            }
            if message.outgoing, let p = model.transfer[message.id] {
                // 2.10.16: upload ring (real bytes); tap = stop
                Button { model.cancelTransfer(message.id) } label: { UploadRing(progress: p) }.buttonStyle(.plain)
                    .accessibilityLabel(String(localized: "إيقاف الإرسال"))
            } else if message.outgoing && message.status == .failed {
                Button { Task { await model.retry(cid: message.id, to: peer) } } label: { UploadRing(icon: "arrow.clockwise") }.buttonStyle(.plain).accessibilityLabel(String(localized: "إعادة الإرسال"))
            } else if busy {
                // 2.10.16: incoming download: the same glass ring with real progress (tap = stop)
                if let p = model.transfer[message.id] {
                    Button { model.cancelTransfer(message.id) } label: { UploadRing(progress: p, icon: "stop.fill") }.buttonStyle(.plain)
                } else { ProgressView().controlSize(.large).padding(14).glassEffect(.regular.interactive(), in: .circle) }
            } else if a.kind == .video {
                Image(systemName: "play.fill").font(.system(size: 22)).foregroundStyle(.white)
                    .frame(width: 54, height: 54).glassEffect(.regular, in: .circle)
            } else if local == nil && !message.outgoing {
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
        .frame(width: flush ? 250 : 240, height: (flush ? 250 : 240) / aspect)
        .overlay(alignment: .bottomLeading) {
            // 2.10.6: the time on the photo itself (no caption), over a soft shadow
            if flush && message.text.isEmpty {
                Text(message.date.formatted(date: .omitted, time: .shortened)).font(Theme.plex("Medium", 11))
                    .foregroundStyle(.white).shadow(color: .black.opacity(0.6), radius: 2)
                    .padding(.horizontal, 10).padding(.vertical, 6)
                    .frame(maxWidth: .infinity, alignment: .trailing)   // physical right; a video's duration sits on the left
                    .background(LinearGradient(colors: [.clear, .black.opacity(0.35)], startPoint: .top, endPoint: .bottom))
                    .environment(\.layoutDirection, .leftToRight)
            }
        }
        .clipShape(.rect(cornerRadius: flush ? 0 : 15))
        .contentShape(.rect)
        .onTapGesture { openOrDownload { viewer = $0 } }
        .accessibilityLabel(a.kind == .image ? String(localized: "صورة") : String(localized: "فيديو"))
    }

    // 2.8: stickers have no bubble; GIFs loop muted inside the bubble like photos
    var sticker: some View {
        Group {
            if let local, let img = UIImage(contentsOfFile: local.path) {
                Image(uiImage: img).resizable().scaledToFit()
            } else if busy || (local == nil && a.failed != true) {
                ProgressView().task { if !busy { await model.downloadAttachment(cid: message.id, peer: peer) } }
            } else {
                // 2.10.6: download failed, the server copy is gone, or the file can't be read: no endless spinner
                Button {
                    if local != nil { MediaStore.delete(a.localFile); model.updateMessage(message.id, peer) { $0.attachment?.localFile = nil } }
                    model.updateMessage(message.id, peer) { $0.attachment?.failed = nil }
                    Task { await model.downloadAttachment(cid: message.id, peer: peer) }
                } label: {
                    VStack(spacing: 6) {
                        Image(systemName: "arrow.clockwise.circle").font(.system(size: 28))
                        Text("تعذّر تحميل الملصق").font(Theme.plex("Regular", 12))
                    }
                    .foregroundStyle(.secondary)
                    .frame(width: 130, height: 110)
                    .glassEffect(.regular, in: .rect(cornerRadius: 18))
                }
                .buttonStyle(.plain)
                .accessibilityHint(String(localized: "اضغط لإعادة المحاولة"))
            }
        }
        .frame(width: 160, height: 160)
        .accessibilityLabel("ملصق")
    }

    var gif: some View {
        ZStack {
            if let local {
                AnimatedGifView(url: local)
            } else if let t = a.thumb, let img = UIImage(data: t) {
                Image(uiImage: img).resizable().scaledToFill().blur(radius: 6)
            } else {
                Rectangle().fill(.quaternary)
            }
            if local == nil {
                if busy { ProgressView().controlSize(.large).padding(14).glassEffect(.regular, in: .circle) }
                else {
                    Text("GIF").font(Theme.plex("SemiBold", 14)).foregroundStyle(.white)
                        .padding(.horizontal, 12).padding(.vertical, 8).glassEffect(.regular, in: .capsule)
                }
            }
        }
        .frame(width: 240, height: 240 / aspect)
        .clipShape(.rect(cornerRadius: 15))
        .contentShape(.rect)
        .onTapGesture { openOrDownload { viewer = $0 } }
        .accessibilityLabel("صورة متحركة")
    }

    /// 2.8.6: «1.2 MB من 4 MB» while transferring, then size · type
    var sizeLine: String {
        let total = ByteCountFormatter.string(fromByteCount: Int64(a.size), countStyle: .file)
        if let p = model.transfer[message.id] {
            return ByteCountFormatter.string(fromByteCount: Int64(Double(a.size) * p), countStyle: .file) + String(localized: " من ") + total
        }
        let ext = ((a.name ?? "") as NSString).pathExtension.uppercased()
        return total + (ext.isEmpty ? "" : " · " + ext) + (a.failed == true ? String(localized: " · تعذّر التنزيل") : "")
    }

    var file: some View {
        HStack(spacing: 10) {
            // 2.8.6: WhatsApp-style. A progress ring with a stop button while uploading/downloading; the file-type icon otherwise.
            ZStack {
                if let p = model.transfer[message.id] {
                    Circle().stroke(.white.opacity(0.25), lineWidth: 3)
                    Circle().trim(from: 0, to: max(0.03, p)).stroke(.white, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                        .rotationEffect(.degrees(-90)).animation(.linear(duration: 0.2), value: p)
                    Image(systemName: "stop.fill").font(.system(size: 13))
                } else if busy { ProgressView() } else {
                    Image(systemName: local == nil ? "arrow.down.circle" : FileIcon.symbol(name: a.name, mime: a.mime)).font(.system(size: 24))
                }
            }
            .padding(4)
            .frame(width: 44, height: 44)
            .glassEffect(.regular, in: .rect(cornerRadius: 10))
            .contentShape(.rect)
            .onTapGesture {
                if model.transfer[message.id] != nil { model.cancelTransfer(message.id) }
                else if message.outgoing && message.status == .failed { Task { await model.retry(cid: message.id, to: peer) } } else { openOrDownload { quickLook = $0 } }
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(a.name ?? String(localized: "ملف")).font(Theme.plex("Medium", 15)).lineLimit(2)
                Text(sizeLine)
                    .font(Theme.plex("Regular", 12)).opacity(0.75)
            }
        }
        .foregroundStyle(message.outgoing ? model.sentRGBA(peer).textColor : (model.receivedRGBA(peer)?.textColor ?? .primary))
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
                if message.outgoing, model.transfer[message.id] != nil { model.cancelTransfer(message.id); return }
                if message.outgoing && message.status == .failed { Task { await model.retry(cid: message.id, to: peer) }; return }
                if let u = model.localURL(a) { player.toggle(id: message.id, url: u) }
                else { Task { await model.downloadAttachment(cid: message.id, peer: peer) } }
            } label: {
                Group {
                    if message.outgoing, let p = model.transfer[message.id] {   // 2.10.16: upload ring
                        ZStack {
                            Circle().stroke(.primary.opacity(0.25), lineWidth: 2.5)
                            Circle().trim(from: 0, to: max(0.03, p)).stroke(.primary, style: StrokeStyle(lineWidth: 2.5, lineCap: .round)).rotationEffect(.degrees(-90))
                            Image(systemName: "stop.fill").font(.system(size: 9))
                        }.frame(width: 26, height: 26)
                    } else if message.outgoing && message.status == .failed { Image(systemName: "arrow.clockwise") }
                    else if model.downloading.contains(message.id) { ProgressView() }
                    else { Image(systemName: model.localURL(a) == nil ? "arrow.down" : playing ? "pause.fill" : "play.fill") }
                }
                .font(.system(size: 18, weight: .semibold)).frame(width: 36, height: 36)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(playing ? String(localized: "إيقاف") : String(localized: "تشغيل"))
            // waveform reads left to right like audio, regardless of RTL; drawn into a fixed width
            ZStack(alignment: .leading) {
                WaveformShape(levels: bars).fill(.primary.opacity(0.45))
                WaveformShape(levels: bars).fill(.primary)
                    .mask(alignment: .leading) {
                        GeometryReader { g in Rectangle().frame(width: g.size.width * progress) }
                    }
            }
            .frame(width: 116, height: 26)
            .environment(\.layoutDirection, .leftToRight)
            Text(CallView.duration(a.duration ?? 0)).font(Theme.plex("Medium", 12)).monospacedDigit()
                .lineLimit(1).fixedSize()
                .frame(minWidth: 32)
        }
        // 2.8: 36 + 8 + 116 + 8 + 32 = 200 fits inside the box, so the time keeps real inner padding (2.7 overflowed 196
        // and the time touched the bubble edge)
        .frame(width: 200, alignment: .leading)
        .padding(.leading, 4).padding(.trailing, 10)
        .padding(.vertical, 2)
        .foregroundStyle(message.outgoing ? model.sentRGBA(peer).textColor : (model.receivedRGBA(peer)?.textColor ?? .primary))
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
                .frame(width: 240, height: 150)
                .overlay {
                    if let snap { Image(uiImage: snap).resizable().scaledToFill() }
                    else { Rectangle().fill(.quaternary).overlay(ProgressView()) }
                }
                .clipShape(RoundedRectangle(cornerRadius: 15, style: .continuous))
            Label(a.place ?? String(localized: "الموقع"), systemImage: "mappin.and.ellipse")
                .font(Theme.plex("Medium", 13)).lineLimit(2)
                .frame(width: 224, alignment: .leading)
                .padding(.horizontal, 8).padding(.bottom, 4)
        }
        // 2.8: every child is exactly 240 wide; the bubble adds one uniform 3 pt border (BubbleRow), nothing else pads.
        .fixedSize()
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
    var allowExport = true          // 2.8: restricted chats can't save or share
    var paged = false               // 2.10.8: inside a swipeable gallery (horizontal swipes belong to the pages)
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
                        // 2.10.8: the one-finger drag used to be attached all the time, so inside the album's paging
                        // TabView it captured every horizontal swipe and the pages never moved. Now: pinch always;
                        // pan only while zoomed; swipe-down-to-close only in the single viewer (not paged)
                        .gesture(MagnifyGesture()
                            .onChanged { scale = max(1, min(base * $0.magnification, 6)) }
                            .onEnded { _ in base = scale; if scale == 1 { withAnimation { offset = .zero } } })
                        .gesture(DragGesture().onChanged { offset = $0.translation }, isEnabled: scale > 1)
                        .gesture(DragGesture(minimumDistance: 20).onEnded { if $0.translation.height > 120 && abs($0.translation.width) < 80 { dismiss() } },
                                 isEnabled: scale <= 1 && !paged)
                        .onTapGesture(count: 2) { withAnimation(.smooth) { scale = scale > 1 ? 1 : 2.5; base = scale; offset = .zero } }
                }
                if let saved {
                    Text(saved).font(Theme.plex("Medium", 14)).padding(.horizontal, 14).padding(.vertical, 8)
                        .glassEffect(.regular, in: .capsule).frame(maxHeight: .infinity, alignment: .bottom).padding(.bottom, 40)
                }
            }
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("إغلاق", systemImage: "xmark") { dismiss() } }
                if allowExport {
                    ToolbarItemGroup(placement: .bottomBar) {
                        Button("حفظ في الصور", systemImage: "square.and.arrow.down") { save() }
                        Spacer()
                        ShareLink(item: url)
                    }
                }
            }
            .environment(\.colorScheme, .dark)
        }
    }

    func save() {
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { st in
            guard st == .authorized || st == .limited else { Task { @MainActor in saved = String(localized: "اسمح بالإضافة إلى الصور من «الإعدادات».") }; return }
            PHPhotoLibrary.shared().performChanges({
                if isVideo { PHAssetChangeRequest.creationRequestForAssetFromVideo(atFileURL: url) }
                else { PHAssetChangeRequest.creationRequestForAssetFromImage(atFileURL: url) }
            }) { ok, _ in Task { @MainActor in saved = ok ? String(localized: "تم الحفظ في الصور") : String(localized: "تعذّر الحفظ") } }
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

/// Looping, muted animated GIF (ImageIO frames into a UIImageView; no libraries).
struct AnimatedGifView: UIViewRepresentable {
    let url: URL
    func makeUIView(context: Context) -> UIImageView {
        let v = UIImageView()
        v.contentMode = .scaleAspectFill
        v.clipsToBounds = true
        v.setContentCompressionResistancePriority(.defaultLow, for: .horizontal)
        v.setContentCompressionResistancePriority(.defaultLow, for: .vertical)
        v.image = Self.animated(url)
        return v
    }
    func updateUIView(_ v: UIImageView, context: Context) {}

    static func animated(_ url: URL) -> UIImage? {
        guard let src = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
        let n = min(CGImageSourceGetCount(src), 300)
        var frames: [UIImage] = []
        var total = 0.0
        for i in 0..<n {
            guard let cg = CGImageSourceCreateImageAtIndex(src, i, nil) else { continue }
            let props = CGImageSourceCopyPropertiesAtIndex(src, i, nil) as? [CFString: Any]
            let gif = props?[kCGImagePropertyGIFDictionary] as? [CFString: Any]
            let d = (gif?[kCGImagePropertyGIFUnclampedDelayTime] as? Double) ?? (gif?[kCGImagePropertyGIFDelayTime] as? Double) ?? 0.1
            total += d < 0.02 ? 0.1 : d
            frames.append(UIImage(cgImage: cg))
        }
        if frames.count <= 1 { return frames.first }
        return UIImage.animatedImage(with: frames, duration: total)
    }
}

/// 2.8.6: SF Symbol per file type, like WhatsApp's document icons.
enum FileIcon {
    static func symbol(name: String?, mime: String?) -> String {
        let ext = ((name ?? "") as NSString).pathExtension.lowercased(), m = (mime ?? "").lowercased()
        switch true {
        case ext == "pdf" || m.contains("pdf"): return "doc.richtext.fill"
        case ["zip", "rar", "7z", "tar", "gz"].contains(ext): return "doc.zipper"
        case ["ipa", "apk"].contains(ext): return "app.badge.fill"
        case m.hasPrefix("audio") || ["mp3", "m4a", "wav", "aac"].contains(ext): return "music.note"
        case m.hasPrefix("video"): return "film.fill"
        case m.hasPrefix("image"): return "photo.fill"
        case ["doc", "docx", "txt", "rtf", "pages"].contains(ext): return "doc.text.fill"
        case ["xls", "xlsx", "csv", "numbers"].contains(ext): return "tablecells.fill"
        case ["ppt", "pptx", "key"].contains(ext): return "rectangle.on.rectangle.angled.fill"
        default: return "doc.fill"
        }
    }
}


/// 2.10.16: Liquid Glass transfer button: interactive glass circle, the progress arc on its edge (white, round caps)
struct UploadRing: View {
    var progress: Double? = nil        // nil = no arc (retry / play buttons share the look)
    var icon: String = "xmark"
    var size: CGFloat = 54
    var body: some View {
        ZStack {
            if let p = progress {
                Circle().inset(by: 2.5).stroke(.white.opacity(0.25), lineWidth: 3)
                Circle().inset(by: 2.5).trim(from: 0, to: max(0.03, p))
                    .stroke(.white, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                    .rotationEffect(.degrees(-90)).animation(.linear(duration: 0.2), value: p)
            }
            Image(systemName: icon).font(.system(size: size * 0.3, weight: .bold)).foregroundStyle(.white)
        }
        .frame(width: size, height: size)
        .glassEffect(.regular.interactive(), in: .circle)
    }
}
