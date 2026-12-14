// Copyright © 2026 za7ef
// 2.7 media editor (after capture or pick, for statuses and chats). Apple frameworks only:
// Core Image filters (swipe across the picture to change), text and emoji overlays (drag / pinch / rotate),
// PencilKit drawing with undo, crop presets and 90° rotation (photos, and videos since 2.10.4), caption.
// Everything is flattened on the phone before encryption: a new JPEG (no EXIF/location), or a re-exported video.
import AVFoundation
import AVKit
import CoreImage
import CoreImage.CIFilterBuiltins
import PencilKit
import SwiftUI

struct EditorItem: Identifiable {
    let id = UUID()
    let media: CapturedMedia
}

// MARK: filters

enum EditFilter: Int, CaseIterable {
    case none, vivid, warm, cool, mono, fade, chrome, dramatic, sepia, vignette

    var title: String {
        switch self {
        case .none: return String(localized: "بدون")
        case .vivid: return String(localized: "حيوي")
        case .warm: return String(localized: "دافئ")
        case .cool: return String(localized: "بارد")
        case .mono: return String(localized: "أبيض وأسود")
        case .fade: return String(localized: "باهت")
        case .chrome: return String(localized: "كروم")
        case .dramatic: return String(localized: "درامي")
        case .sepia: return String(localized: "بني قديم")
        case .vignette: return String(localized: "إطار معتم")
        }
    }

    /// Pure function on CIImage, used for photos, the live video preview and the video export.
    func apply(_ img: CIImage) -> CIImage {
        switch self {
        case .none: return img
        case .vivid:
            let f = CIFilter.colorControls(); f.inputImage = img; f.saturation = 1.45; f.contrast = 1.08
            return f.outputImage ?? img
        case .warm: return Self.matrix(img, r: 1.10, g: 1.02, b: 0.86)
        case .cool: return Self.matrix(img, r: 0.88, g: 1.0, b: 1.12)
        case .mono:
            let f = CIFilter.photoEffectNoir(); f.inputImage = img; return f.outputImage ?? img
        case .fade:
            let f = CIFilter.photoEffectFade(); f.inputImage = img; return f.outputImage ?? img
        case .chrome:
            let f = CIFilter.photoEffectChrome(); f.inputImage = img; return f.outputImage ?? img
        case .dramatic:
            let f = CIFilter.colorControls(); f.inputImage = img; f.contrast = 1.35; f.saturation = 0.85; f.brightness = -0.03
            let v = CIFilter.vignette(); v.inputImage = f.outputImage; v.intensity = 0.8; v.radius = 1.6
            return v.outputImage ?? img
        case .sepia:
            let f = CIFilter.sepiaTone(); f.inputImage = img; f.intensity = 0.85; return f.outputImage ?? img
        case .vignette:
            let v = CIFilter.vignette(); v.inputImage = img; v.intensity = 1.3; v.radius = 1.4
            return v.outputImage ?? img
        }
    }

    static func matrix(_ img: CIImage, r: CGFloat, g: CGFloat, b: CGFloat) -> CIImage {
        let f = CIFilter.colorMatrix()
        f.inputImage = img
        f.rVector = CIVector(x: r, y: 0, z: 0, w: 0)
        f.gVector = CIVector(x: 0, y: g, z: 0, w: 0)
        f.bVector = CIVector(x: 0, y: 0, z: b, w: 0)
        return (f.outputImage ?? img).cropped(to: img.extent)
    }
}

// MARK: overlays

struct EditOverlay: Identifiable, Equatable {
    enum Kind { case text, emoji }
    let id = UUID()
    var kind: Kind
    var text: String
    var style = 0                 // EditOverlay.styles
    var color = 0                 // EditOverlay.colors
    var highlight = false
    var center = CGPoint(x: 0.5, y: 0.45)   // relative to the canvas
    var scale: CGFloat = 1
    var angle: Angle = .zero

    static let styles = [String(localized: "عادي"), String(localized: "عريض"), String(localized: "دائري"), String(localized: "كلاسيكي")]
    static let colors: [Color] = [.white, .black, .red, .orange, .yellow, .green, .cyan, .blue, .purple, .pink]

    func font(_ base: CGFloat) -> Font {
        switch style {
        case 1: return .system(size: base, weight: .heavy)
        case 2: return .system(size: base, weight: .bold, design: .rounded)
        case 3: return .system(size: base, weight: .regular, design: .serif)
        default: return .system(size: base, weight: .medium)
        }
    }
}

/// One overlay as drawn on the canvas (shared by the editor and the final render).
struct OverlayLabel: View {
    let o: EditOverlay
    let width: CGFloat            // canvas width, so sizes scale with the picture

    var body: some View {
        let base = o.kind == .emoji ? width * 0.2 : width * 0.075
        let fg = EditOverlay.colors[o.color]
        Text(o.text)
            .font(o.font(base))
            .multilineTextAlignment(.center)
            .foregroundStyle(o.highlight && o.kind == .text ? (o.color == 0 ? Color.black : Color.white) : fg)
            .padding(.horizontal, o.highlight ? base * 0.35 : 0)
            .padding(.vertical, o.highlight ? base * 0.12 : 0)
            .background {
                if o.highlight && o.kind == .text { RoundedRectangle(cornerRadius: base * 0.3).fill(fg) }
            }
            .shadow(color: .black.opacity(o.highlight || o.kind == .emoji ? 0 : 0.45), radius: 2)
            .environment(\.layoutDirection, L10n.direction)
            .fixedSize()
            .scaleEffect(o.scale)
            .rotationEffect(o.angle)
    }
}

// MARK: PencilKit

struct DrawingCanvas: UIViewRepresentable {
    @Binding var drawing: PKDrawing
    let active: Bool
    let color: Color
    let width: CGFloat
    let canvas: PKCanvasView

    func makeUIView(context: Context) -> PKCanvasView {
        canvas.backgroundColor = .clear
        canvas.isOpaque = false
        canvas.drawingPolicy = .anyInput
        canvas.drawing = drawing
        canvas.delegate = context.coordinator
        return canvas
    }

    func updateUIView(_ v: PKCanvasView, context: Context) {
        v.isUserInteractionEnabled = active
        v.tool = PKInkingTool(.marker, color: UIColor(color), width: width)
        if v.drawing != drawing { v.drawing = drawing }
    }

    func makeCoordinator() -> Coordinator { Coordinator(self) }
    final class Coordinator: NSObject, PKCanvasViewDelegate {
        let parent: DrawingCanvas
        init(_ p: DrawingCanvas) { parent = p }
        func canvasViewDrawingDidChange(_ v: PKCanvasView) {
            let d = v.drawing
            Task { @MainActor in self.parent.drawing = d }
        }
    }
}

// MARK: editor

enum CropAspect: Int, CaseIterable {
    case original, square, portrait45, story, wide
    var title: String { [String(localized: "الأصل"), String(localized: "مربع"), "4:5", "9:16", "16:9"][rawValue] }
    var ratio: CGFloat? { [nil, 1, 4.0 / 5, 9.0 / 16, 16.0 / 9][rawValue] }
}

struct MediaEditor: View {
    let media: CapturedMedia
    let sendTitle: String
    let onRetake: () -> Void
    /// The flattened result and the caption.
    let onSend: (CapturedMedia, String) -> Void

    enum Tool { case none, draw, crop }

    @State private var source: CIImage?            // photo after crop/rotation (full resolution)
    @State private var preview: UIImage?           // filtered, downscaled, for the screen
    @State private var filter = EditFilter.none
    @State private var filterName: String?
    @State private var overlays: [EditOverlay] = []
    @State private var editingText: EditOverlay?
    @State private var showEmoji = false
    @State private var drawing = PKDrawing()
    @State private var canvas = PKCanvasView()
    @State private var brush = 2
    @State private var tool = Tool.none
    @State private var turns = 0                   // 90° rotations
    @State private var aspect = CropAspect.original
    @State private var caption = ""
    @State private var player: AVPlayer?
    @State private var videoSize: CGSize = .zero
    @State private var canvasSize: CGSize = .zero
    @State private var dragging: UUID?
    @State private var overTrash = false
    @State private var exporting = false

    static let ctx = CIContext(options: [.useSoftwareRenderer: false])

    var isVideo: Bool { if case .video = media { return true } else { return false } }

    var mediaAspect: CGFloat {
        if isVideo { let e = editedVideoSize; return e.height > 0 ? e.width / e.height : 9.0 / 16 }
        guard let s = source else { return 3.0 / 4 }
        return s.extent.width / max(1, s.extent.height)
    }

    var body: some View {
        // 2.8 fix: the root ignores the safe area on purpose and the chrome is padded with the real window insets,
        // so the toolbar never sits under the status bar / Dynamic Island, whatever presents the editor.
        let inset = ScreenInsets.current
        ZStack {
            Color.black.ignoresSafeArea()
            GeometryReader { g in
                let fit = Self.fit(mediaAspect, in: g.size)
                canvasView(size: fit)
                    .frame(width: fit.width, height: fit.height)
                    .position(x: g.size.width / 2, y: g.size.height / 2)
                    .onAppear { canvasSize = fit }
                    .onChange(of: fit) { _, s in canvasSize = s }
            }
            .padding(.top, inset.top + 60).padding(.bottom, inset.bottom + 70)
            chrome
                .padding(.top, inset.top).padding(.bottom, max(inset.bottom, 8))
            if let e = editingText { TextEditLayer(overlay: e) { done in commitText(done) } }
            if exporting { Color.black.opacity(0.4).ignoresSafeArea(); ProgressView().controlSize(.large).tint(.white) }
        }
        .ignoresSafeArea()
        .environment(\.colorScheme, .dark)
        .sheet(isPresented: $showEmoji) {
            EmojiPicker { e in
                overlays.append(EditOverlay(kind: .emoji, text: e, center: CGPoint(x: 0.5, y: 0.5)))
                showEmoji = false
            }
            .presentationDetents([.medium])
        }
        .task { await load() }
        .onDisappear { player?.pause() }
    }

    static func fit(_ aspect: CGFloat, in s: CGSize) -> CGSize {
        guard s.width > 0, s.height > 0 else { return .zero }
        return s.width / s.height > aspect ? CGSize(width: s.height * aspect, height: s.height) : CGSize(width: s.width, height: s.width / aspect)
    }

    // MARK: canvas

    func canvasView(size: CGSize) -> some View {
        ZStack {
            if isVideo {
                VideoPlayer(player: player).disabled(true)
            } else if let preview {
                Image(uiImage: preview).resizable().scaledToFill()
            }
            DrawingCanvas(drawing: $drawing, active: tool == .draw, color: EditOverlay.colors[brush], width: 8, canvas: canvas)
                .allowsHitTesting(tool == .draw)
            ForEach(overlays) { o in
                OverlayLabel(o: o, width: size.width)
                    .position(x: o.center.x * size.width, y: o.center.y * size.height)
                    .gesture(overlayGesture(o, size: size), including: tool == .none ? .all : .none)
                    .onTapGesture { if o.kind == .text && tool == .none { editingText = o } }
            }
            if let n = filterName {
                Text(n).font(Theme.plex("SemiBold", 22)).foregroundStyle(.white).shadow(radius: 4)
                    .transition(.opacity)
            }
        }
        .frame(width: size.width, height: size.height)
        .clipped()
        .contentShape(.rect)
        // Snapchat-style: swipe across the picture to change the filter
        .gesture(DragGesture(minimumDistance: 30).onEnded { v in
            guard tool == .none, dragging == nil, abs(v.translation.width) > abs(v.translation.height), abs(v.translation.width) > 50 else { return }
            // LTR canvas: swipe left → next filter
            let n = EditFilter.allCases.count
            setFilter(EditFilter(rawValue: (filter.rawValue + (v.translation.width < 0 ? 1 : n - 1)) % n) ?? .none)
        })
        .environment(\.layoutDirection, .leftToRight)
    }

    func overlayGesture(_ o: EditOverlay, size: CGSize) -> some Gesture {
        let drag = DragGesture()
            .onChanged { v in
                dragging = o.id
                update(o.id) { $0.center = CGPoint(x: min(1, max(0, v.location.x / size.width)), y: min(1, max(0, v.location.y / size.height))) }
                overTrash = v.location.y / size.height > 0.9
            }
            .onEnded { _ in
                if overTrash { overlays.removeAll { $0.id == o.id }; UINotificationFeedbackGenerator().notificationOccurred(.warning) }
                dragging = nil; overTrash = false
            }
        let base = o.scale, baseAngle = o.angle
        let pinch = MagnifyGesture().onChanged { v in update(o.id) { $0.scale = min(6, max(0.3, base * v.magnification)) } }
        let rotate = RotateGesture().onChanged { v in update(o.id) { $0.angle = baseAngle + v.rotation } }
        return drag.simultaneously(with: pinch.simultaneously(with: rotate))
    }

    /// copy → mutate → assign
    func update(_ id: UUID, _ f: (inout EditOverlay) -> Void) {
        guard let i = overlays.firstIndex(where: { $0.id == id }) else { return }
        var o = overlays[i]
        f(&o)
        overlays[i] = o
    }

    // MARK: chrome

    var chrome: some View {
        VStack {
            // like WhatsApp in Arabic: tools on the left, ✕ on the top right
            HStack(spacing: 10) {
                if tool == .draw {
                    round("arrow.uturn.backward", String(localized: "تراجع")) { canvas.undoManager?.undo() }
                    round("checkmark", String(localized: "تم")) { tool = .none }
                } else if tool == .crop {
                    round("checkmark", String(localized: "تم")) { tool = .none }
                } else {
                    round("textformat", String(localized: "نص")) { editingText = EditOverlay(kind: .text, text: "") }
                    round("face.smiling", String(localized: "ملصق")) { showEmoji = true }
                    round("scribble", String(localized: "رسم")) { tool = .draw }
                    round("crop.rotate", String(localized: "قص وتدوير")) { tool = .crop }
                }
                Spacer()
                round("xmark", String(localized: "رجوع")) { onRetake() }
            }
            .padding(.horizontal, 14).padding(.top, 8)
            .environment(\.layoutDirection, .leftToRight)

            if tool == .draw {
                colorRow(selected: brush) { brush = $0 }.padding(.top, 6)
            }
            Spacer()
            if dragging != nil {
                Image(systemName: "trash").font(.title2).foregroundStyle(overTrash ? .red : .white)
                    .frame(width: 56, height: 56).glassEffect(.regular, in: .circle)
                    .scaleEffect(overTrash ? 1.25 : 1)
                    .padding(.bottom, 8)
            } else if tool == .crop {
                cropBar
            } else {
                bottomBar
            }
        }
    }

    func round(_ icon: String, _ label: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 18, weight: .semibold)).foregroundStyle(.white).frame(width: 44, height: 44)
        }
        .glassEffect(.regular.interactive(), in: .circle)
        .accessibilityLabel(label)
    }

    func colorRow(selected: Int, _ pick: @escaping (Int) -> Void) -> some View {
        HStack(spacing: 8) {
            ForEach(EditOverlay.colors.indices, id: \.self) { i in
                Circle().fill(EditOverlay.colors[i]).frame(width: 26, height: 26)
                    .overlay(Circle().stroke(.white, lineWidth: selected == i ? 3 : 1))
                    .onTapGesture { pick(i) }
            }
        }
        .padding(8).glassEffect(.regular, in: .capsule)
        .environment(\.layoutDirection, .leftToRight)
    }

    var cropBar: some View {
        VStack(spacing: 10) {
            HStack(spacing: 8) {
                ForEach(CropAspect.allCases, id: \.rawValue) { a in
                    Button(a.title) { aspect = a; rebuildSource() }
                        .buttonStyle(.glass).foregroundStyle(aspect == a ? Theme.accent : Color.white)
                        .font(Theme.plex(aspect == a ? "SemiBold" : "Regular", 13))
                }
            }
            Button { turns = (turns + 1) % 4; rebuildSource() } label: {
                Label("تدوير", systemImage: "rotate.right")
            }
            .buttonStyle(.glass)
        }
        .padding(.bottom, 16)
    }

    var bottomBar: some View {
        HStack(spacing: 10) {
            TextField("أضف تعليقًا…", text: $caption, axis: .vertical)
                .lineLimit(1...4)
                .padding(.horizontal, 16).padding(.vertical, 12)
                .glassEffect(.regular, in: .rect(cornerRadius: 22))
            Button { Task { await finish() } } label: {
                Label(sendTitle, systemImage: "paperplane.fill").font(Theme.plex("SemiBold", 15))
                    .padding(.horizontal, 14).padding(.vertical, 12)
            }
            .buttonStyle(.glassProminent)
            .disabled(exporting)
        }
        .padding(.horizontal, 14).padding(.bottom, 6)
    }

    // MARK: actions

    func setFilter(_ f: EditFilter) {
        filter = f
        UISelectionFeedbackGenerator().selectionChanged()
        withAnimation(.easeOut(duration: 0.15)) { filterName = f.title }
        refreshPreview()
        let shown = f
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(900))
            if filter == shown { withAnimation(.easeIn(duration: 0.3)) { filterName = nil } }
        }
    }

    func commitText(_ o: EditOverlay?) {
        defer { editingText = nil }
        guard let o else { return }
        let t = o.text.trimmingCharacters(in: .whitespacesAndNewlines)
        if let i = overlays.firstIndex(where: { $0.id == o.id }) {
            if t.isEmpty { overlays.remove(at: i) } else { overlays[i] = o }
        } else if !t.isEmpty {
            overlays.append(o)
        }
    }

    func load() async {
        switch media {
        case .photo(let d):
            guard let img = CIImage(data: d, options: [.applyOrientationProperty: true]) else { return }
            original = img
            rebuildSource()
        case .video(let u):
            let asset = AVURLAsset(url: u)
            do {
                if let t = try await asset.loadTracks(withMediaType: .video).first {
                    let (n, tr) = try await t.load(.naturalSize, .preferredTransform)
                    let r = CGRect(origin: .zero, size: n).applying(tr)
                    videoSize = CGSize(width: abs(r.width), height: abs(r.height))
                }
            } catch {}
            let p = AVPlayer(url: u)
            p.actionAtItemEnd = .none
            NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: p.currentItem, queue: .main) { _ in
                p.seek(to: .zero); p.play()
            }
            player = p
            refreshPreview()
            p.play()
        }
    }

    @State private var original: CIImage?

    /// Rotation, then a centered crop to the chosen aspect.
    func rebuildSource() {
        guard let img = original else { if isVideo { refreshPreview() }; return }
        source = Self.turnAndCrop(img, turns: turns, ratio: aspect.ratio)
        refreshPreview()
    }

    /// Quarter turns clockwise, then a centred crop to `ratio` (w/h); the result starts at the origin.
    /// Shared by photos and (2.10.4) every video frame, so the preview and the export match.
    nonisolated static func turnAndCrop(_ input: CIImage, turns: Int, ratio: CGFloat?) -> CIImage {
        var img = input
        if turns > 0 {
            let o: CGImagePropertyOrientation = [.up, .right, .down, .left][turns % 4]
            img = img.oriented(o)
        }
        img = img.transformed(by: CGAffineTransform(translationX: -img.extent.minX, y: -img.extent.minY))
        if let r = ratio {
            let e = img.extent
            let w = min(e.width, e.height * r), h = w / r
            img = img.cropped(to: CGRect(x: e.midX - w / 2, y: e.midY - h / 2, width: w, height: h))
            img = img.transformed(by: CGAffineTransform(translationX: -img.extent.minX, y: -img.extent.minY))
        }
        return img
    }

    /// 2.10.4: the video's frame size after rotation and crop (even numbers, as encoders want).
    nonisolated static func editedSize(_ size: CGSize, turns: Int, ratio: CGFloat?) -> CGSize {
        var s = turns % 2 == 1 ? CGSize(width: size.height, height: size.width) : size
        if let r = ratio { let w = min(s.width, s.height * r); s = CGSize(width: w, height: w / r) }
        func even(_ v: CGFloat) -> CGFloat { max(2, (v / 2).rounded(.down) * 2) }
        return CGSize(width: even(s.width), height: even(s.height))
    }

    var editedVideoSize: CGSize { videoSize == .zero ? .zero : Self.editedSize(videoSize, turns: turns, ratio: aspect.ratio) }
    var videoGeometryEdited: Bool { turns % 4 != 0 || aspect.ratio != nil }

    func refreshPreview() {
        if isVideo {
            guard let item = player?.currentItem else { return }
            let f = filter, t = turns, ratio = aspect.ratio, size = editedVideoSize
            if f == .none && !videoGeometryEdited { item.videoComposition = nil; return }
            let asset = item.asset
            Task { @MainActor in
                do {
                    let comp = try await AVMutableVideoComposition.videoComposition(with: asset, applyingCIFiltersWithHandler: { req in
                        let src = req.sourceImage
                        let img = f.apply(src.clampedToExtent()).cropped(to: src.extent)
                        req.finish(with: Self.turnAndCrop(img, turns: t, ratio: ratio), context: nil)
                    })
                    if size != .zero { comp.renderSize = size }
                    if filter == f && turns == t && aspect.ratio == ratio { item.videoComposition = comp }
                } catch {}
            }
            return
        }
        guard let s = source else { return }
        let scale = min(1, 1600 / max(s.extent.width, s.extent.height))
        let small = s.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let out = filter.apply(small.clampedToExtent()).cropped(to: small.extent)
        if let cg = Self.ctx.createCGImage(out, from: out.extent) { preview = UIImage(cgImage: cg) }
    }

    /// Overlays + drawing as one transparent image at `pixels` size.
    func overlayImage(pixels: CGSize) -> UIImage? {
        guard canvasSize.width > 0, !(overlays.isEmpty && drawing.strokes.isEmpty) else { return nil }
        let scale = pixels.width / canvasSize.width
        let ink = drawing.image(from: CGRect(origin: .zero, size: canvasSize), scale: scale)
        let size = canvasSize
        let layer = ZStack {
            Image(uiImage: ink).resizable().frame(width: size.width, height: size.height)
            ForEach(overlays) { o in
                OverlayLabel(o: o, width: size.width).position(x: o.center.x * size.width, y: o.center.y * size.height)
            }
        }
        .frame(width: size.width, height: size.height)
        .environment(\.layoutDirection, .leftToRight)
        let r = ImageRenderer(content: layer)
        r.scale = scale
        r.isOpaque = false
        return r.uiImage
    }

    func finish() async {
        exporting = true
        defer { exporting = false }
        player?.pause()
        switch media {
        case .photo:
            guard let s = source else { return }
            var out = filter.apply(s.clampedToExtent()).cropped(to: s.extent)
            if let ov = overlayImage(pixels: s.extent.size), let cg = ov.cgImage {
                let o = CIImage(cgImage: cg).transformed(by: CGAffineTransform(scaleX: s.extent.width / CGFloat(cg.width), y: s.extent.height / CGFloat(cg.height)))
                out = o.composited(over: out)
            }
            // a brand-new JPEG from pixels: no EXIF, no GPS, nothing from the original file
            guard let cs = CGColorSpace(name: CGColorSpace.sRGB),
                  let jpeg = Self.ctx.jpegRepresentation(of: out, colorSpace: cs, options: [CIImageRepresentationOption(rawValue: kCGImageDestinationLossyCompressionQuality as String): 0.92]) else { return }
            onSend(.photo(jpeg), caption)
        case .video(let u):
            if filter == .none && overlays.isEmpty && drawing.strokes.isEmpty && !videoGeometryEdited { onSend(.video(u), caption); return }
            if let out = await exportVideo(u) { onSend(.video(out), caption) }
        }
    }

    /// Filter + flattened overlays burned into every frame (AVVideoComposition with Core Image).
    func exportVideo(_ u: URL) async -> URL? {
        let asset = AVURLAsset(url: u)
        let f = filter, t = turns, ratio = aspect.ratio
        let size = editedVideoSize
        let overlay = overlayImage(pixels: size).flatMap { $0.cgImage }.map { cg in
            CIImage(cgImage: cg).transformed(by: CGAffineTransform(scaleX: size.width / CGFloat(cg.width), y: size.height / CGFloat(cg.height)))
        }
        let comp: AVMutableVideoComposition
        do {
            comp = try await AVMutableVideoComposition.videoComposition(with: asset, applyingCIFiltersWithHandler: { req in
                let src = req.sourceImage
                var img = Self.turnAndCrop(f.apply(src.clampedToExtent()).cropped(to: src.extent), turns: t, ratio: ratio)
                if let overlay { img = overlay.composited(over: img) }
                req.finish(with: img, context: nil)
            })
        } catch { return nil }
        if size != .zero { comp.renderSize = size }
        guard let ex = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetHighestQuality) else { return nil }
        let out = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".mp4")
        ex.videoComposition = comp
        ex.shouldOptimizeForNetworkUse = true
        ex.metadataItemFilter = .forSharing()          // drops location and other metadata
        do { try await ex.export(to: out, as: .mp4) } catch { return nil }
        return out
    }
}

// MARK: text editing layer

struct TextEditLayer: View {
    @State var overlay: EditOverlay
    let done: (EditOverlay?) -> Void
    @FocusState private var focused: Bool

    var body: some View {
        ZStack {
            Color.black.opacity(0.55).ignoresSafeArea().onTapGesture { done(overlay) }
            VStack(spacing: 14) {
                HStack {
                    Button("تم") { done(overlay) }.buttonStyle(.glassProminent)
                    Spacer()
                    Button {
                        overlay.highlight.toggle()
                    } label: {
                        Image(systemName: overlay.highlight ? "character.textbox.badge.sparkles" : "character.textbox")
                            .font(.title3).frame(width: 44, height: 44)
                    }
                    .glassEffect(.regular.interactive(), in: .circle)
                    .accessibilityLabel("خلفية للنص")
                }
                .padding(.horizontal, 16)
                Spacer()
                TextField("", text: $overlay.text, axis: .vertical)
                    .font(overlay.font(30))
                    .multilineTextAlignment(.center)
                    .foregroundStyle(overlay.highlight ? (overlay.color == 0 ? Color.black : Color.white) : EditOverlay.colors[overlay.color])
                    .padding(.horizontal, 12).padding(.vertical, 6)
                    .background {
                        if overlay.highlight { RoundedRectangle(cornerRadius: 10).fill(EditOverlay.colors[overlay.color]) }
                    }
                    .focused($focused)
                    .padding(.horizontal, 24)
                Spacer()
                HStack(spacing: 8) {
                    ForEach(EditOverlay.styles.indices, id: \.self) { i in
                        Button(EditOverlay.styles[i]) { overlay.style = i }
                            .font(overlay.font(15))
                            .buttonStyle(.glass)
                            .foregroundStyle(overlay.style == i ? Theme.accent : Color.white)
                    }
                }
                HStack(spacing: 8) {
                    ForEach(EditOverlay.colors.indices, id: \.self) { i in
                        Circle().fill(EditOverlay.colors[i]).frame(width: 26, height: 26)
                            .overlay(Circle().stroke(.white, lineWidth: overlay.color == i ? 3 : 1))
                            .onTapGesture { overlay.color = i }
                    }
                }
                .environment(\.layoutDirection, .leftToRight)
                .padding(.bottom, 12)
            }
        }
        .onAppear { focused = true }
    }
}

// MARK: emoji

struct EmojiPicker: View {
    let pick: (String) -> Void
    static let emojis = Array("😀😂🥹😍🥰😎🤩🥳😜🤔😴😭😡🤯🥶😱🤝👍👎👏🙌🙏💪👀🫶❤️🧡💛💚💙💜🖤🤍💔🔥✨⭐️🌙☀️🌈⚡️❄️🎉🎂🎁🎈🏆⚽️🎮🎧📸🚗✈️🏠🌴🌹🌸🍕🍔☕️🍰🍉🐱🐶🦁🐼🦋👑💎💯✅❌❓❗️😇🤲🕋🌙").map(String.init)

    var body: some View {
        ScrollView {
            LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 7), spacing: 12) {
                ForEach(Self.emojis.indices, id: \.self) { i in
                    Text(Self.emojis[i]).font(.system(size: 34)).onTapGesture { pick(Self.emojis[i]) }
                }
            }
            .padding()
        }
    }
}

/// The key window's safe area (status bar / Dynamic Island, home indicator), readable even inside views that ignore it.
enum ScreenInsets {
    @MainActor static var current: UIEdgeInsets {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows).first(where: \.isKeyWindow)?.safeAreaInsets ?? UIEdgeInsets(top: 59, left: 0, bottom: 34, right: 0)
    }
}
