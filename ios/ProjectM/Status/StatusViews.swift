// Copyright © 2026 za7ef
// 2.5 «التحديثات» tab: list, composer, full-screen viewer, privacy.
import AVKit
import PhotosUI
import SwiftUI

// MARK: tab

struct StatusTabView: View {
    @Environment(AppModel.self) private var model
    @State private var composingText = false
    @State private var pickerItem: PhotosPickerItem?
    @State private var pickedMedia = false
    @State private var viewing: String?
    @State private var showPrivacy = false
    @State private var showMuted = false
    @State private var busy = false
    @State private var showCamera = false

    var body: some View {
        NavigationStack {
            List {
                Section { myRow }
                let recent = model.statusOwners(muted: false)
                if !recent.isEmpty {
                    Section("آخر التحديثات") {
                        ForEach(recent, id: \.self) { o in ownerRow(o) }
                    }
                }
                let muted = model.statusOwners(muted: true)
                if !muted.isEmpty {
                    Section {
                        DisclosureGroup(String(localized: "مكتومة (\(String(describing: muted.count)))"), isExpanded: $showMuted) {
                            ForEach(muted, id: \.self) { o in ownerRow(o).opacity(0.6) }
                        }
                    }
                }
                Section {
                    Label("التحديثات مشفّرة من طرف لطرف وتختفي بعد 24 ساعة.", systemImage: "lock.fill")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                .listRowBackground(Color.clear)
            }
            .scrollEdgeEffectStyle(.soft, for: .all)
            .navigationTitle("التحديثات")
            .toolbar { toolbarItems }
            .overlay { if busy { ProgressView(String(localized: "جارٍ النشر…")).padding().glassEffect(in: .rect(cornerRadius: 16)) } }
            .sheet(isPresented: $composingText) { TextStatusComposer() }
            .sheet(isPresented: $showPrivacy) { StatusPrivacyView() }
            .fullScreenCover(isPresented: $showCamera) {
                CameraCaptureView(sendTitle: String(localized: "إرسال كتحديث")) { m, caption in postCaptured(m, caption: caption) }
            }
            .fullScreenCover(item: Binding(get: { viewing.map(OwnerID.init) }, set: { viewing = $0?.id })) { o in
                StatusViewer(owner: o.id)
            }
            .onChange(of: pickerItem) { _, it in if let it { postPicked(it) } }
            .onAppear { model.purgeStatuses() }
            .task { await model.fetchPendingStatuses() }
        }
    }

    @ToolbarContentBuilder
    private var toolbarItems: some ToolbarContent {
        ToolbarItem(placement: .topBarLeading) {
            Button { showPrivacy = true } label: { Image(systemName: "eye.slash") }
                .accessibilityLabel("خصوصية التحديثات")
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
            Button { composingText = true } label: { Image(systemName: "pencil") }
                .accessibilityLabel("تحديث نصي")
            // 2.7: opens the in-app camera directly (the library is one tap away inside it)
            Button { showCamera = true } label: { Image(systemName: "camera.fill") }
                .accessibilityLabel("الكاميرا")
        }
    }

    private var myRow: some View {
        let mine = model.myStatuses
        return HStack(spacing: 12) {
            StatusRing(peer: model.me, count: mine.count, unseen: false)
            VStack(alignment: .leading, spacing: 2) {
                Text("تحديثي").font(.headline)
                Text(mine.isEmpty ? String(localized: "اضغط لإضافة تحديث") : "\(mine.count) · \(Self.ago(mine.last!.created))")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            Spacer()
        }
        .contentShape(Rectangle())
        .onTapGesture { if mine.isEmpty { composingText = true } else { viewing = model.me } }
    }

    private func ownerRow(_ o: String) -> some View {
        HStack(spacing: 12) {
            StatusRing(peer: o, count: model.statusesOf(o).count, unseen: model.hasUnseen(o))
            VStack(alignment: .leading, spacing: 2) {
                Text(model.displayName(o)).font(.headline)
                Text(Self.ago(model.latest(o))).font(.subheadline).foregroundStyle(.secondary)
            }
            Spacer()
        }
        .contentShape(Rectangle())
        .onTapGesture { viewing = o }
        .contextMenu {
            Button(model.settings.statusMuted.contains(o) ? String(localized: "إلغاء الكتم") : String(localized: "كتم التحديثات"),
                   systemImage: model.settings.statusMuted.contains(o) ? "speaker.wave.2" : "speaker.slash") { model.toggleStatusMute(o) }
        }
    }

    /// From the camera screen: post the photo or video as a status, with its caption.
    func postCaptured(_ m: CapturedMedia, caption: String) {
        busy = true
        Task {
            var err: String?
            switch m {
            case .photo(let d): err = await model.postImageStatus(d, caption: caption)
            case .video(let u):
                err = await model.postVideoStatus(u, caption: caption)
                try? FileManager.default.removeItem(at: u)
            }
            if let err { model.lastError = err }
            busy = false
        }
    }

    private func postPicked(_ it: PhotosPickerItem) {
        busy = true
        Task {
            var err: String?
            if it.supportedContentTypes.contains(where: { $0.conforms(to: .movie) }) {
                if let movie = try? await it.loadTransferable(type: PickedMovie.self) {
                    err = await model.postVideoStatus(movie.url, caption: "")
                    try? FileManager.default.removeItem(at: movie.url)
                } else { err = String(localized: "تعذّر فتح المقطع.") }
            } else {
                let d = try? await it.loadTransferable(type: Data.self)
                if let d { err = await model.postImageStatus(d, caption: "") } else { err = String(localized: "تعذّر فتح الصورة.") }
            }
            if let err { model.lastError = err }
            busy = false
            pickerItem = nil
        }
    }

    static func ago(_ d: Date) -> String {
        let f = RelativeDateTimeFormatter()
        f.locale = L10n.locale
        f.unitsStyle = .short
        return f.localizedString(for: d, relativeTo: Date())
    }
}

private struct OwnerID: Identifiable { let id: String }

/// Avatar with a segmented ring: tinted while unseen, grey once seen.
struct StatusRing: View {
    let peer: String
    let count: Int
    let unseen: Bool
    var size: CGFloat = 52

    var body: some View {
        ZStack {
            PeerAvatar(peer: peer, size: size - 8)
            if count > 0 {
                let n = max(count, 1)
                let gap = n > 1 ? 0.025 : 0
                ForEach(0..<n, id: \.self) { i in
                    Circle()
                        .trim(from: Double(i) / Double(n) + gap, to: Double(i + 1) / Double(n) - gap)
                        .stroke(unseen ? Color.accentColor : Color.secondary.opacity(0.5), style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                }
            } else {
                Image(systemName: "plus.circle.fill")
                    .font(.system(size: 18)).symbolRenderingMode(.multicolor)
                    .background(Circle().fill(.background))
                    .offset(x: size * 0.34, y: size * 0.34)
            }
        }
        .frame(width: size, height: size)
    }
}

// MARK: composer

struct TextStatusComposer: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var bg = 0
    @State private var sending = false
    @FocusState private var focused: Bool

    var body: some View {
        let color = StatusItem.backgrounds[bg].color
        ZStack {
            color.ignoresSafeArea()
            TextField("اكتب تحديثًا", text: $text, axis: .vertical)
                .font(.system(size: 30, weight: .semibold))
                .multilineTextAlignment(.center)
                .foregroundStyle(.white)
                .tint(.white)
                .focused($focused)
                .padding(32)
                .onChange(of: text) { _, t in if t.count > StatusItem.maxText { text = String(t.prefix(StatusItem.maxText)) } }
        }
        .overlay(alignment: .top) {
            HStack {
                Button { dismiss() } label: { Image(systemName: "xmark").font(.title3.bold()).frame(width: 44, height: 44) }
                    .accessibilityLabel("إغلاق")
                Spacer()
                Button { bg = (bg + 1) % StatusItem.backgrounds.count } label: {
                    Image(systemName: "paintpalette.fill").font(.title3).frame(width: 44, height: 44)
                }
                .accessibilityLabel("تغيير اللون")
            }
            .foregroundStyle(.white)
            .padding(.horizontal)
        }
        .overlay(alignment: .bottomTrailing) {
            Button { send() } label: {
                Group {
                    if sending { ProgressView() } else { Image(systemName: "paperplane.fill").font(.title2) }
                }
                .frame(width: 58, height: 58)
            }
            .buttonStyle(.glassProminent)
            .clipShape(Circle())
            .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || sending)
            .padding(24)
            .accessibilityLabel("نشر")
        }
        .onAppear { focused = true }
    }

    private func send() {
        sending = true
        Task {
            let err = await model.postTextStatus(text, bg: StatusItem.backgrounds[bg])
            sending = false
            if let err { model.lastError = err } else { dismiss() }
        }
    }
}

// MARK: viewer

struct StatusViewer: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let owner: String
    @State private var index = 0
    @State private var progress = 0.0
    @State private var paused = false
    @State private var reply = ""
    @State private var showViewers = false
    @State private var confirmDelete = false
    @State private var player: AVPlayer?
    @FocusState private var replying: Bool
    private let tick = Timer.publish(every: 0.05, on: .main, in: .common).autoconnect()

    private var items: [StatusItem] { model.statusesOf(owner) }
    private var mine: Bool { owner == model.me }
    private var current: StatusItem? { items.indices.contains(index) ? items[index] : nil }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let s = current { StatusContent(item: s, player: player) }
            tapZones
        }
        .overlay(alignment: .top) { header }
        .overlay(alignment: .bottom) { footer }
        .onAppear { start(at: items.firstIndex { $0.seen != true } ?? 0) }
        .onReceive(tick) { _ in advanceClock() }
        .onChange(of: items.count) { _, n in if n == 0 { dismiss() } else if index >= n { start(at: n - 1) } }
        .onChange(of: current?.ready) { _, r in if r == true { start(at: index) } }
        .onDisappear { player?.pause() }
        .sheet(isPresented: $showViewers, onDismiss: { paused = false }) { if let s = current { StatusViewersList(item: s) } }
        .confirmationDialog("حذف هذا التحديث؟", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("حذف", role: .destructive) {
                if let id = current?.id { Task { await model.deleteStatus(id) } }
            }
        }
        .onChange(of: confirmDelete) { _, v in paused = v }
        .statusBarHidden()
        .preferredColorScheme(.dark)
    }

    private var duration: Double {
        guard let s = current else { return 5 }
        if s.kind == .video { return max(s.duration ?? 5, 1) }
        if s.kind == .text { return min(max(Double((s.text ?? "").count) / 15, 5), 12) }
        return 6
    }

    private func start(at i: Int) {
        guard !items.isEmpty else { dismiss(); return }
        index = min(max(i, 0), items.count - 1)
        progress = 0
        player?.pause(); player = nil
        guard let s = current else { return }
        if !s.ready { Task { await model.downloadStatus(s.id, force: true) }; return }
        model.markStatusSeen(s.id)
        if s.kind == .video, let f = s.mediaFile {
            let p = AVPlayer(url: MediaStore.url(f))
            player = p
            p.play()
        }
    }

    private func advanceClock() {
        guard !paused, !replying, !showViewers, current?.ready == true else { return }
        progress += 0.05 / duration
        if progress >= 1 { next() }
    }

    private func next() { if index + 1 < items.count { start(at: index + 1) } else { dismiss() } }
    private func previous() { start(at: index - 1) }

    private var tapZones: some View {
        // RTL: the leading (right) side goes back, the trailing (left) side goes forward
        HStack(spacing: 0) {
            Color.clear.contentShape(Rectangle()).onTapGesture { previous() }
            Color.clear.contentShape(Rectangle()).onTapGesture { next() }
        }
        .simultaneousGesture(LongPressGesture(minimumDuration: 0.2).onChanged { _ in paused = true; player?.pause() }
            .onEnded { _ in paused = false; player?.play() })
        .gesture(DragGesture(minimumDistance: 40).onEnded { v in if v.translation.height > 80 { dismiss() } })
    }

    private var header: some View {
        VStack(spacing: 10) {
            HStack(spacing: 3) {
                ForEach(items.indices, id: \.self) { i in
                    GeometryReader { g in
                        Capsule().fill(.white.opacity(0.3))
                            .overlay(alignment: .leading) {
                                Capsule().fill(.white).frame(width: g.size.width * (i < index ? 1 : i == index ? progress : 0))
                            }
                    }
                    .frame(height: 2.5)
                }
            }
            HStack(spacing: 10) {
                PeerAvatar(peer: owner, size: 36)
                VStack(alignment: .leading, spacing: 0) {
                    Text(mine ? String(localized: "تحديثي") : model.displayName(owner)).font(.subheadline.bold())
                    if let s = current { Text(StatusTabView.ago(s.created)).font(.caption).opacity(0.8) }
                }
                Spacer()
                if mine {
                    Button { confirmDelete = true } label: { Image(systemName: "trash").frame(width: 40, height: 40) }
                        .accessibilityLabel("حذف")
                }
                Button { dismiss() } label: { Image(systemName: "xmark").font(.body.bold()).frame(width: 40, height: 40) }
                    .accessibilityLabel("إغلاق")
            }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12)
        .padding(.top, 8)
        .background(LinearGradient(colors: [.black.opacity(0.5), .clear], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
    }

    @ViewBuilder private var footer: some View {
        if let s = current {
            VStack(spacing: 10) {
                if s.kind != .text, let cap = s.text {
                    Text(cap).foregroundStyle(.white).multilineTextAlignment(.center).padding(.horizontal)
                }
                if mine {
                    Button { paused = true; showViewers = true } label: {
                        Label("\(s.viewers?.count ?? 0)", systemImage: "eye").font(.subheadline.bold())
                            .padding(.horizontal, 16).padding(.vertical, 8)
                    }
                    .buttonStyle(.glass)
                } else {
                    replyBar(s)
                }
            }
            .padding(.bottom, 12)
            .background(LinearGradient(colors: [.clear, .black.opacity(0.5)], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
        }
    }

    private func replyBar(_ s: StatusItem) -> some View {
        HStack(spacing: 8) {
            TextField("رد…", text: $reply, axis: .vertical)
                .lineLimit(1...4)
                .focused($replying)
                .padding(.horizontal, 14).padding(.vertical, 10)
                .glassEffect(in: .capsule)
            if !reply.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Button {
                    let t = reply
                    reply = ""
                    replying = false
                    Task { await model.replyToStatus(s, text: t) }
                } label: { Image(systemName: "paperplane.fill").frame(width: 44, height: 44) }
                .buttonStyle(.glassProminent)
                .clipShape(Circle())
                .accessibilityLabel("إرسال")
            }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12)
    }
}

/// One status, filling the screen.
struct StatusContent: View {
    let item: StatusItem
    let player: AVPlayer?

    var body: some View {
        if !item.ready {
            VStack(spacing: 12) {
                if item.failed == true {
                    Image(systemName: "exclamationmark.triangle").font(.largeTitle)
                    Text("تعذّر تحميل التحديث")
                } else {
                    ProgressView().tint(.white)
                }
            }
            .foregroundStyle(.white)
        } else {
            switch item.kind {
            case .text:
                ZStack {
                    (item.bg ?? StatusItem.backgrounds[0]).color.ignoresSafeArea()
                    Text(item.text ?? "")
                        .font(.system(size: 30, weight: .semibold))
                        .multilineTextAlignment(.center)
                        .foregroundStyle(.white)
                        .padding(32)
                }
            case .image:
                if let f = item.mediaFile, let img = UIImage(contentsOfFile: MediaStore.url(f).path) {
                    Image(uiImage: img).resizable().scaledToFit()
                }
            case .video:
                if let player { VideoPlayer(player: player).disabled(true) }
            case nil:
                EmptyView()
            }
        }
    }
}

struct StatusViewersList: View {
    @Environment(AppModel.self) private var model
    let item: StatusItem

    var body: some View {
        NavigationStack {
            let v = (item.viewers ?? [:]).sorted { $0.value > $1.value }
            List {
                if v.isEmpty {
                    Text("لا أحد بعد. من أوقف إيصالات القراءة لا يظهر هنا.").foregroundStyle(.secondary)
                }
                ForEach(v, id: \.key) { e in
                    HStack(spacing: 12) {
                        PeerAvatar(peer: e.key, size: 36)
                        Text(model.displayName(e.key))
                        Spacer()
                        Text(e.value, style: .time).font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            .scrollEdgeEffectStyle(.soft, for: .all)
            .navigationTitle("شاهده \(v.count)")
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.medium, .large])
    }
}

// MARK: privacy

struct StatusPrivacyView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(model.contacts.contacts, id: \.self) { c in
                        let hidden = model.settings.statusExcept.contains(c)
                        Button {
                            if hidden { model.settings.statusExcept.removeAll { $0 == c } } else { model.settings.statusExcept.append(c) }
                        } label: {
                            HStack(spacing: 12) {
                                PeerAvatar(peer: c, size: 36)
                                Text(model.displayName(c)).foregroundStyle(Color.primary)
                                Spacer()
                                Image(systemName: hidden ? "eye.slash.fill" : "eye")
                                    .foregroundStyle(hidden ? Color.red : Color.secondary)
                            }
                        }
                    }
                } header: {
                    Text("من يشاهد تحديثاتي")
                } footer: {
                    Text("جهات الاتصال المخفية لن ترى تحديثاتك الجديدة. التغيير لا يشمل ما نُشر سابقًا.")
                }
            }
            .scrollEdgeEffectStyle(.soft, for: .all)
            .navigationTitle("خصوصية التحديثات")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("تم") { dismiss() } } }
        }
    }
}

/// «رد على تحديث» strip at the top of a reply bubble.
struct StatusQuote: View {
    let label: String
    let color: Color
    var body: some View {
        HStack(spacing: 6) {
            Capsule().fill(color.opacity(0.8)).frame(width: 3)
            VStack(alignment: .leading, spacing: 1) {
                Text("رد على تحديث").font(.caption.bold())
                Text(label).font(.caption).lineLimit(2)
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(color)
        .padding(6)
        .background(color.opacity(0.12), in: .rect(cornerRadius: 8))
        .fixedSize(horizontal: false, vertical: true)
    }
}
