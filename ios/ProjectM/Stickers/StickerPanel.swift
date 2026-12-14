// Copyright © 2026 za7ef
// 2.8 sticker & GIF panel: recents · my stickers · built-in packs (our own art, drawn in code) · saved GIFs with tags.
// The panel stays open after sending, like WhatsApp. No third-party APIs, no GIF search services.
import AVFoundation
import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct StickerPanel: View {
    @Environment(AppModel.self) private var model
    let chat: String
    /// 2.8.3: shown in the keyboard's place under the composer (no sheet, no title bar)
    var inline = false
    enum Tab: Hashable { case recent, mine, pack, gifs }
    @State private var tab: Tab = .recent
    @State private var query = ""
    @State private var makerItem: PhotosPickerItem?
    @State private var makerData: Data?
    @State private var gifVideoItem: PhotosPickerItem?
    @State private var gifVideo: URL?
    @State private var gifItem: PhotosPickerItem?
    @State private var editingTags: SavedGif?
    @State private var sentPulse = 0

    var body: some View {
        if inline { panel } else { sheetBody }
    }

    /// Inline: tabs row with the create menu beside it, then the grid.
    var panel: some View {
        VStack(spacing: 0) {
            HStack(spacing: 8) {
                tabs
                createMenu.frame(width: 36, height: 32)
            }
            .padding(.horizontal, 16).padding(.vertical, 8)
            ScrollView { content.padding(.horizontal, 12).padding(.bottom, 20) }
        }
        .background(.bar)
        .sensoryFeedback(.impact(weight: .light), trigger: sentPulse)
        .onAppear { if model.stickerLib.recents.isEmpty { tab = .pack } }   // nothing recent yet: open the built-in pack
        .modifier(PanelPickers(makerItem: $makerItem, makerData: $makerData, gifVideoItem: $gifVideoItem, gifVideo: $gifVideo,
                               gifItem: $gifItem, editingTags: $editingTags))
    }

    var tabs: some View {
        Picker("", selection: $tab) {
            Image(systemName: "clock").tag(Tab.recent).accessibilityLabel("الأخيرة")
            Text("ملصقاتي").tag(Tab.mine)
            Text("عبارات").tag(Tab.pack)
            Text("GIF").tag(Tab.gifs)
        }
        .pickerStyle(.segmented)
    }

    var createMenu: some View {
        Menu {
            PhotosPicker(selection: $makerItem, matching: .images) { Label("ملصق من صورة", systemImage: "person.crop.square") }
            PhotosPicker(selection: $gifVideoItem, matching: .videos) { Label("GIF من فيديو", systemImage: "film") }
            PhotosPicker(selection: $gifItem, matching: .any(of: [.images])) { Label("حفظ GIF من الصور", systemImage: "square.and.arrow.down") }
        } label: { Image(systemName: "plus") }
        .accessibilityLabel("إنشاء")
    }

    var sheetBody: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Picker("", selection: $tab) {
                    Image(systemName: "clock").tag(Tab.recent).accessibilityLabel("الأخيرة")
                    Text("ملصقاتي").tag(Tab.mine)
                    Text("عبارات").tag(Tab.pack)
                    Text("GIF").tag(Tab.gifs)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16).padding(.bottom, 8)
                ScrollView {
                    content.padding(.horizontal, 12).padding(.bottom, 20)
                }
                .scrollEdgeEffectStyle(.soft, for: .all)
            }
            .navigationTitle("الملصقات")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { toolbar }
            .sensoryFeedback(.impact(weight: .light), trigger: sentPulse)
        }
        .presentationDetents([.medium, .large])
        .presentationBackgroundInteraction(.enabled(upThrough: .medium))
        .onAppear { if model.stickerLib.recents.isEmpty { tab = .pack } }
        .modifier(PanelPickers(makerItem: $makerItem, makerData: $makerData, gifVideoItem: $gifVideoItem, gifVideo: $gifVideo,
                               gifItem: $gifItem, editingTags: $editingTags))
    }

    @ToolbarContentBuilder var toolbar: some ToolbarContent {
        ToolbarItem(placement: .topBarTrailing) {
            Menu {
                PhotosPicker(selection: $makerItem, matching: .images) { Label("ملصق من صورة", systemImage: "person.crop.square") }
                PhotosPicker(selection: $gifVideoItem, matching: .videos) { Label("GIF من فيديو", systemImage: "film") }
                PhotosPicker(selection: $gifItem, matching: .any(of: [.images])) { Label("حفظ GIF من الصور", systemImage: "square.and.arrow.down") }
            } label: { Image(systemName: "plus") }
            .accessibilityLabel("إنشاء")
        }
    }

    // MARK: tabs

    @ViewBuilder var content: some View {
        switch tab {
        case .recent:
            let refs = model.stickerLib.recents
            if refs.isEmpty { empty(String(localized: "ما أرسلت ملصقات بعد"), "clock") }
            else { grid(refs, id: \.self) { ref in recentCell(ref) } }
        case .mine:
            if model.stickerLib.mine.isEmpty { empty(String(localized: "أضف ملصقًا من صورة بزر «+»، أو اضغط مطولًا على ملصق وصلك"), "face.smiling") }
            else {
                grid(model.stickerLib.mine, id: \.id) { s in
                    stickerImage(MediaStore.url(s.file))
                        .onTapGesture { sendMine(s) }
                        .contextMenu { Button("حذف", systemImage: "trash", role: .destructive) { model.removeMySticker(s.id) } }
                }
            }
        case .pack:
            grid(Array(BuiltInStickers.words.indices), id: \.self) { i in
                BuiltInStickers.view(i).frame(width: 96, height: 96)
                    .contentShape(.rect)
                    .onTapGesture { sendBuiltIn(i) }
                    .accessibilityLabel(BuiltInStickers.words[i].text)
            }
        case .gifs:
            VStack(spacing: 10) {
                TextField("بحث بالوسوم", text: $query)
                    .padding(.horizontal, 14).padding(.vertical, 9)
                    .glassEffect(.regular, in: .capsule)
                let q = query.trimmingCharacters(in: .whitespaces).lowercased()
                let gifs = model.stickerLib.gifs.filter { q.isEmpty || $0.tags.contains { $0.contains(q) } }
                if gifs.isEmpty { empty(q.isEmpty ? String(localized: "احفظ GIF من محادثة (ضغط مطوّل) أو أنشئ واحدًا من فيديو") : String(localized: "لا نتائج"), "square.stack") }
                else {
                    LazyVGrid(columns: [GridItem(.flexible(), spacing: 6), GridItem(.flexible(), spacing: 6)], spacing: 6) {
                        ForEach(gifs) { g in
                            AnimatedGifView(url: MediaStore.url(g.file))
                                .frame(height: 120).frame(maxWidth: .infinity)
                                .clipShape(.rect(cornerRadius: 12))
                                .contentShape(.rect)
                                .onTapGesture { sendSaved(g) }
                                .contextMenu {
                                    Button("الوسوم", systemImage: "tag") { editingTags = g }
                                    Button("حذف", systemImage: "trash", role: .destructive) { model.removeGif(g.id) }
                                }
                        }
                    }
                }
            }
        }
    }

    func grid<T, ID: Hashable, V: View>(_ items: [T], id: KeyPath<T, ID>, @ViewBuilder cell: @escaping (T) -> V) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4), spacing: 8) {
            ForEach(items, id: id) { cell($0) }
        }
    }

    func empty(_ text: String, _ icon: String) -> some View {
        ContentUnavailableView(text, systemImage: icon).padding(.top, 30)
    }

    func stickerImage(_ url: URL) -> some View {
        Group {
            if let img = UIImage(contentsOfFile: url.path) { Image(uiImage: img).resizable().scaledToFit() }
            else { Color.clear }
        }
        .frame(width: 80, height: 80)
        .contentShape(.rect)
    }

    @ViewBuilder func recentCell(_ ref: String) -> some View {
        if ref.hasPrefix("m:"), let s = model.stickerLib.mine.first(where: { "m:" + $0.id == ref }) {
            stickerImage(MediaStore.url(s.file)).onTapGesture { sendMine(s) }
        } else if ref.hasPrefix("b:"), let i = BuiltInStickers.index(ref) {
            BuiltInStickers.view(i).frame(width: 80, height: 80).contentShape(.rect).onTapGesture { sendBuiltIn(i) }
        } else if ref.hasPrefix("g:"), let g = model.stickerLib.gifs.first(where: { "g:" + $0.id == ref }) {
            AnimatedGifView(url: MediaStore.url(g.file)).frame(width: 80, height: 80).clipShape(.rect(cornerRadius: 10))
                .contentShape(.rect).onTapGesture { sendSaved(g) }
        }
    }

    // MARK: sending (the panel stays open)

    func sendMine(_ s: MySticker) {
        guard let d = try? Data(contentsOf: MediaStore.url(s.file)) else { return }
        sentPulse += 1
        Task { await model.sendSticker(png: d, ref: "m:" + s.id, to: chat) }
    }

    func sendBuiltIn(_ i: Int) {
        guard let d = BuiltInStickers.png(i) else { return }
        sentPulse += 1
        Task { await model.sendSticker(png: d, ref: BuiltInStickers.ref(i), to: chat) }
    }

    func sendSaved(_ g: SavedGif) {
        guard let d = try? Data(contentsOf: MediaStore.url(g.file)) else { return }
        sentPulse += 1
        Task { await model.sendGif(d, ref: "g:" + g.id, to: chat) }
    }
}

private struct MakerInput: Identifiable { let data: Data; var id: Int { data.hashValue } }
private struct GifVideoInput: Identifiable { let url: URL; var id: String { url.absoluteString } }

// MARK: built-in pack (original art, drawn in code with the system font)

enum BuiltInStickers {
    struct Word { let text: String; let colors: [Color]; let tilt: Double }
    static let pack = "words"
    static let words: [Word] = [
        Word(text: String(localized: "هلا"), colors: [.orange, .pink], tilt: -6),
        Word(text: String(localized: "تم ✓"), colors: [.green, .teal], tilt: 4),
        Word(text: String(localized: "شكرًا"), colors: [.purple, .blue], tilt: -3),
        Word(text: String(localized: "ولا يهمك"), colors: [.indigo, .purple], tilt: 5),
        Word(text: String(localized: "يا هلا والله"), colors: [.yellow, .orange], tilt: -4),
        Word(text: String(localized: "أبشر"), colors: [.teal, .blue], tilt: 3),
        Word(text: String(localized: "صباح الخير"), colors: [.yellow, .pink], tilt: -5),
        Word(text: String(localized: "مساء النور"), colors: [.blue, .indigo], tilt: 4),
        Word(text: String(localized: "ههههه"), colors: [.pink, .red], tilt: -7),
        Word(text: String(localized: "لحظة…"), colors: [.gray, .blue], tilt: 2),
        Word(text: String(localized: "تصبح على خير"), colors: [.indigo, .black], tilt: -3),
        Word(text: String(localized: "مبروك"), colors: [.red, .orange], tilt: 6),
    ]

    static func ref(_ i: Int) -> String { "b:\(pack):\(i)" }
    static func index(_ ref: String) -> Int? {
        let parts = ref.split(separator: ":")
        guard parts.count == 3, parts[1] == Substring(pack), let i = Int(parts[2]), words.indices.contains(i) else { return nil }
        return i
    }

    static func view(_ i: Int) -> some View {
        let w = words[i]
        return Text(w.text)
            .font(.system(size: 30, weight: .black, design: .rounded))
            .foregroundStyle(.white)
            .lineLimit(2).multilineTextAlignment(.center).minimumScaleFactor(0.4)
            .padding(.horizontal, 14).padding(.vertical, 10)
            .background(LinearGradient(colors: w.colors, startPoint: .topLeading, endPoint: .bottomTrailing), in: .rect(cornerRadius: 22))
            .overlay(RoundedRectangle(cornerRadius: 22).stroke(.white, lineWidth: 4))
            .shadow(color: .black.opacity(0.25), radius: 3, y: 2)
            .rotationEffect(.degrees(w.tilt))
            .padding(8)
            .environment(\.layoutDirection, L10n.direction)
    }

    /// 512×512 transparent PNG of the sticker.
    @MainActor static func png(_ i: Int) -> Data? {
        let r = ImageRenderer(content: view(i).frame(width: 170, height: 170))
        r.scale = 512.0 / 170.0
        r.isOpaque = false
        return r.uiImage?.pngData()
    }
}

// MARK: maker: sticker from a photo (Vision cut-out, optional white outline)

struct StickerMakerSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let source: Data
    @State private var outline = true
    @State private var result: Data?
    @State private var working = true

    var body: some View {
        NavigationStack {
            VStack(spacing: 20) {
                ZStack {
                    // checkerboard-free: a soft dark plate shows the transparent cut-out clearly
                    RoundedRectangle(cornerRadius: 24).fill(.quaternary)
                    if let result, let img = UIImage(data: result) {
                        Image(uiImage: img).resizable().scaledToFit().padding(16)
                    } else if working {
                        ProgressView()
                    } else {
                        Text("لم يُعثر على عنصر واضح في الصورة").foregroundStyle(.secondary)
                    }
                }
                .frame(width: 280, height: 280)
                Toggle("إطار أبيض", isOn: $outline).padding(.horizontal, 30)
                Spacer()
            }
            .padding(.top, 20)
            .navigationTitle("ملصق جديد")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("إضافة") {
                        if let result { model.addMySticker(png: result) }
                        dismiss()
                    }
                    .disabled(result == nil)
                }
            }
            .task(id: outline) {
                working = true
                result = await StickerMaker.make(from: source, outline: outline)
                working = false
            }
        }
        .presentationDetents([.large])
    }
}

// MARK: maker: GIF from a video (trim with two sliders, max 6 s)

struct GifMakerSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let video: URL
    @State private var duration: Double = 0
    @State private var start: Double = 0
    @State private var end: Double = 3
    @State private var tags = ""
    @State private var working = false
    @State private var player: AVPlayer?
    static let maxLength: Double = 6

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if let player {
                        VideoPlayerLayer(player: player).frame(height: 220).listRowInsets(EdgeInsets())
                    }
                }
                Section {
                    LabeledContent("البداية", value: String(format: "%.1f ث", start))
                    Slider(value: $start, in: 0...max(0.1, duration - 0.5), onEditingChanged: { _ in seek() })
                    LabeledContent("النهاية", value: String(format: "%.1f ث", end))
                    Slider(value: $end, in: 0...max(0.1, duration), onEditingChanged: { _ in seek() })
                } footer: { Text("المدة القصوى ٦ ثوانٍ. يُحفظ بلا صوت ويتكرر.") }
                Section("الوسوم") {
                    TextField("مثال: ضحك، تمام", text: $tags)
                }
            }
            .navigationTitle("GIF من فيديو")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if working { ProgressView() } else {
                        Button("حفظ") { make() }.disabled(end - start < 0.3)
                    }
                }
            }
            .onChange(of: start) { _, s in if end < s + 0.3 { end = min(duration, s + 0.3) }; if end - s > Self.maxLength { end = s + Self.maxLength } }
            .onChange(of: end) { _, e in if e < start + 0.3 { start = max(0, e - 0.3) }; if e - start > Self.maxLength { start = e - Self.maxLength } }
            .task {
                let asset = AVURLAsset(url: video)
                duration = (try? await asset.load(.duration)).map(CMTimeGetSeconds) ?? 0
                end = min(duration, 3)
                let p = AVPlayer(url: video)
                p.isMuted = true
                player = p
                p.play()
            }
            .onDisappear { player?.pause() }
        }
    }

    func seek() { player?.seek(to: CMTime(seconds: start, preferredTimescale: 600)) }

    func make() {
        working = true
        Task {
            defer { working = false }
            do {
                let d = try await GifTools.fromVideo(video, start: start, length: end - start)
                model.saveGif(data: d, tags: GifTools.parseTags(tags))
                dismiss()
            } catch {
                model.lastError = String(localized: "تعذّر إنشاء GIF.")
            }
        }
    }
}

struct VideoPlayerLayer: UIViewRepresentable {
    let player: AVPlayer
    final class Host: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }
    func makeUIView(context: Context) -> Host {
        let h = Host(); h.playerLayer.player = player; h.playerLayer.videoGravity = .resizeAspect; h.backgroundColor = .black
        return h
    }
    func updateUIView(_ h: Host, context: Context) { h.playerLayer.player = player }
}

// MARK: tags for a saved GIF (and «حفظ GIF» from a chat)

struct GifTagsSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let gif: SavedGif
    @State private var text = ""

    var body: some View {
        NavigationStack {
            Form {
                Section { AnimatedGifView(url: MediaStore.url(gif.file)).frame(height: 160).listRowInsets(EdgeInsets()) }
                Section { TextField("وسوم مفصولة بفاصلة", text: $text) } footer: { Text("تُستخدم للبحث في GIFs المحفوظة.") }
            }
            .navigationTitle("الوسوم")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("حفظ") { model.setGifTags(gif.id, GifTools.parseTags(text)); dismiss() }
                }
            }
            .onAppear { text = gif.tags.joined(separator: String(localized: "، ")) }
        }
        .presentationDetents([.medium])
    }
}


/// 2.8.3: the photo pickers and maker sheets, shared by the sheet and the inline panel.
private struct PanelPickers: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var makerItem: PhotosPickerItem?
    @Binding var makerData: Data?
    @Binding var gifVideoItem: PhotosPickerItem?
    @Binding var gifVideo: URL?
    @Binding var gifItem: PhotosPickerItem?
    @Binding var editingTags: SavedGif?

    func body(content: Content) -> some View {
        content
            .onChange(of: makerItem) { _, it in
            guard let it else { return }
            Task { makerData = try? await it.loadTransferable(type: Data.self); makerItem = nil }
        }
            .onChange(of: gifVideoItem) { _, it in
            guard let it else { return }
            Task { gifVideo = (try? await it.loadTransferable(type: PickedMovie.self))?.url; gifVideoItem = nil }
        }
            .onChange(of: gifItem) { _, it in
            guard let it else { return }
            Task {
                if let d = try? await it.loadTransferable(type: Data.self), GifTools.isGif(d) { model.saveGif(data: d, tags: []) }
                else { model.lastError = String(localized: "الملف المختار ليس GIF.") }
                gifItem = nil
            }
        }
            .sheet(item: Binding(get: { makerData.map { MakerInput(data: $0) } }, set: { if $0 == nil { makerData = nil } })) { m in
            StickerMakerSheet(source: m.data)
        }
            .sheet(item: Binding(get: { gifVideo.map { GifVideoInput(url: $0) } }, set: { if $0 == nil { gifVideo = nil } })) { v in
            GifMakerSheet(video: v.url)
        }
            .sheet(item: $editingTags) { g in GifTagsSheet(gif: g) }
    }
}
