// Copyright © 2026 za7ef
import CoreLocation
import PhotosUI
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct ChatView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    @State private var draft = ""
    @State private var showSafety = false
    @FocusState private var focused: Bool
    @State private var showPhotos = false
    @State private var showCamera = false
    @State private var showFiles = false
    @State private var showLocationConfirm = false
    @State private var pickedItems: [PhotosPickerItem] = []
    @State private var preparing = false
    @State private var recorder = VoiceRecorder()
    @State private var cancelRecording = false
    // 2.7 WhatsApp-style hold-to-record: slide toward the trash to delete, slide up to lock
    @State private var dragX: CGFloat = 0          // ≤ 0: toward the leading end, where the trash is
    @State private var dragUp: CGFloat = 0
    @State private var lockedRecording = false
    @State private var trashing = false
    static let trashDistance: CGFloat = 120
    static let lockDistance: CGFloat = 80
    @State private var releasedEarly = false
    @State private var startingRecord = false
    @AppStorage("sendOriginalMedia") private var sendOriginal = false
    // 2.4
    @State private var editing: ChatMessage?
    @State private var deleting: ChatMessage?
    @State private var showGroupInfo = false
    @State private var showListInfo = false
    @State private var showGames = false      // 2.7
    @State private var pinnedOnce = false     // 2.7 open-at-bottom
    @State private var scrollPos = ScrollPosition(edge: .bottom)
    @State private var settling = true
    @State private var atBottom = true
    @State private var editingPick: EditorItem?   // 2.7: a single picked photo/video opens the editor
    var gid: String? { ChatID.gid(peer) }
    var listId: String? { ChatID.listId(peer) }
    var isDirect: Bool { ChatID.isDirect(peer) }

    static let reactions = ["❤️", "👍", "👎", "😂", "‼️", "❓"]

    var conversation: Conversation { model.chats[peer] ?? Conversation(peer: peer) }

    var body: some View {
        messageScroller
            .safeAreaInset(edge: .bottom) { bottomBar }
            .navigationBarTitleDisplayMode(.inline)
            // the chat owns the bottom edge (input bar): hide the tab bar for chats opened from any tab
            .toolbar(.hidden, for: .tabBar)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { callButton }
                ToolbarItem(placement: .principal) { headerButton }
            }
            .sheet(isPresented: $showSafety) { ContactProfileView(peer: peer).scrollEdgeEffectStyle(.soft, for: .all) }
            .sheet(isPresented: $showGroupInfo) { if let gid { GroupInfoView(gid: gid).scrollEdgeEffectStyle(.soft, for: .all) } }
            .sheet(isPresented: $showListInfo) { if let listId { ListInfoView(listId: listId).scrollEdgeEffectStyle(.soft, for: .all) } }
            .sheet(isPresented: $showGames) { GamePickerSheet(chat: peer) }
            .fullScreenCover(item: $editingPick) { item in
                MediaEditor(media: item.media, sendTitle: "إرسال", onRetake: { editingPick = nil }) { result, caption in
                    editingPick = nil
                    if !caption.isEmpty { draft = caption }
                    switch result {
                    case .photo(let d): sendCamera(UIImage(data: d), nil)
                    case .video(let u): sendCamera(nil, u)
                    }
                }
            }
            .modifier(GamePresenter())
            .background { ChatWallpaper(chat: peer).ignoresSafeArea() }
            .modifier(DeleteDialog(message: $deleting, chat: peer))
            .modifier(attachmentPickers)
            .onAppear { model.open(peer: peer) }
            .onDisappear { model.activePeer = nil }
    }

    // MARK: body parts (split up to keep the type checker fast)

    var messageScroller: some View {
        ScrollView {
            messageStack
        }
        // short chats fill from the top (alignment only matters when the content is shorter than the screen)
        .defaultScrollAnchor(.top, for: .alignment)
        .defaultScrollAnchor(.bottom, for: .sizeChanges)
        .scrollPosition($scrollPos)
        .scrollDismissesKeyboard(.interactively)
        .scrollEdgeEffectStyle(.soft, for: .all)   // soft fade under the header and the composer
        // 2.7: messages load after the view appears, so pinning waits for real content. The list stays hidden
        // until the first pin (or briefly, for an empty chat), so the chat never shows at the top first.
        .opacity(pinnedOnce ? 1 : 0)
        .onScrollGeometryChange(for: ScrollMetrics.self) { g in
            ScrollMetrics(content: g.contentSize.height, container: g.containerSize.height,
                          nearBottom: g.contentOffset.y + g.containerSize.height >= g.contentSize.height - 120)
        } action: { _, m in
            atBottom = m.nearBottom
            guard !conversation.messages.isEmpty, m.content > 0 else { return }
            // until settled (and later while the reader is at the bottom), any height change re-pins instantly:
            // LazyVStack estimates, images, map snapshots and voice bubbles all change heights after layout
            if settling || atBottom || !pinnedOnce { jumpToBottom() }
            if !pinnedOnce {
                Task { @MainActor in
                    await Task.yield()
                    jumpToBottom()
                    pinnedOnce = true
                    try? await Task.sleep(for: .milliseconds(1200))
                    settling = false
                }
            }
        }
        .task {
            // empty chat: nothing to pin, just show it
            try? await Task.sleep(for: .milliseconds(400))
            if conversation.messages.isEmpty { pinnedOnce = true; settling = false }
        }
        .onChange(of: conversation.messages.count) { old, new in
            guard new > old, pinnedOnce else { return }
            let mine = conversation.messages.last?.outgoing ?? false
            if settling { jumpToBottom() }
            else if atBottom || mine { withAnimation(.smooth) { scrollPos.scrollTo(edge: .bottom) } }
        }
        .onChange(of: focused) { _, f in
            guard f else { return }
            Task {
                try? await Task.sleep(for: .milliseconds(300))
                if atBottom { withAnimation(.smooth) { scrollPos.scrollTo(edge: .bottom) } }
            }
        }
    }

    /// Instant, no animation. `scrollTo(edge:)` uses the real content end, so it works with lazy rows
    /// (scrollTo(id:) landed short on estimated heights). A short chat has nowhere to scroll, so it stays at the top.
    func jumpToBottom() {
        var t = Transaction()
        t.disablesAnimations = true
        withTransaction(t) { scrollPos.scrollTo(edge: .bottom) }
    }

    var messageStack: some View {
        let messages = conversation.messages
        let lastOutgoing = messages.lastIndex(where: { $0.outgoing })
        return LazyVStack(spacing: 4) {
            // only in a new/empty chat; gone once the first message is sent or received
            if messages.isEmpty { encryptionCapsule }
            if conversation.keyChanged && isDirect { KeyChangedCard(peer: peer) }
            ForEach(Array(messages.enumerated()), id: \.element.id) { i, m in
                messageRow(i, m, messages: messages, lastOutgoing: lastOutgoing)
            }
            if model.isTyping(peer) { TypingBubble(label: gid == nil ? nil : model.typingNames(peer)).id("typing") }
        }
        .padding(.horizontal, 12)
        .animation(.smooth(duration: 0.3), value: messages.count)
    }

    @ViewBuilder
    func messageRow(_ i: Int, _ m: ChatMessage, messages: [ChatMessage], lastOutgoing: Int?) -> some View {
        // exactly ONE view per message: a LazyVStack row whose child count changes (date header, status line
        // moving to the new last message on send) crashes the lazy layout on iOS 26
        let prev: ChatMessage? = i > 0 && i - 1 < messages.count ? messages[i - 1] : nil
        let next: ChatMessage? = i + 1 < messages.count ? messages[i + 1] : nil
        let last = next == nil || next?.outgoing != m.outgoing || next?.sender != m.sender
        let first = prev == nil || prev?.outgoing != m.outgoing || prev?.sender != m.sender || prev?.system == true
        VStack(spacing: 4) {
            if prev == nil || m.date.timeIntervalSince(prev?.date ?? m.date) > 3600 {
                Text(m.date.formatted(date: .abbreviated, time: .shortened))
                    .font(Theme.plex("Medium", 12)).foregroundStyle(.secondary).padding(.top, 10)
            }
            BubbleRow(message: m, tail: last, peer: peer, showSender: gid != nil && first && !m.outgoing,
                      onEdit: { editing = $0; draft = $0.text; focused = true }, onDelete: { deleting = $0 })
            if m.outgoing && (i == lastOutgoing || listId != nil) && m.system != true {
                StatusLine(message: m, peer: peer)
            }
        }
        .frame(maxWidth: .infinity)
        .id(m.id)
        .transition(.opacity)
    }

    var encryptionCapsule: some View {
        HStack(spacing: 5) {
            Image(systemName: "lock.fill")
            Text("الرسائل مشفّرة من طرف لطرف")
        }
        .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
        .padding(.horizontal, 12).padding(.vertical, 5)
        .glassEffect(.regular, in: .capsule)
        .padding(.vertical, 12)
        .onTapGesture { openInfo() }
    }

    func openInfo() {
        if gid != nil { showGroupInfo = true } else if listId != nil { showListInfo = true } else { showSafety = true }
    }

    /// Composer for contacts. Uses the cached contacts list, so being offline never hides it.
    @ViewBuilder var bottomBar: some View {
        if !isDirect || model.isContact(peer) || !model.contactsKnown {
            VStack(spacing: 6) {
                if !model.connected { offlineBanner }
                if let editing { EditingBar(message: editing) { self.editing = nil; draft = "" } }
                if gid != nil { MentionSuggestions(chat: peer, draft: $draft) }
                if model.canSend(in: peer) { inputBar } else { groupLockedBar }
            }
        } else {
            notContactBar
        }
    }

    var groupLockedBar: some View {
        let left = gid.flatMap { model.groups[$0] }?.left ?? true
        return Label(left ? "لم تعد عضوًا في هذه المجموعة." : "الإرسال في هذه المجموعة للمشرفين فقط.", systemImage: left ? "person.crop.circle.badge.xmark" : "megaphone")
            .font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
            .padding(14)
            .glassEffect(.regular, in: .rect(cornerRadius: 20))
            .padding(.horizontal, 12).padding(.bottom, 8)
    }

    var offlineBanner: some View {
        HStack(spacing: 6) {
            ProgressView().controlSize(.mini)
            Text("غير متصل… جارٍ إعادة الاتصال")
        }
        .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
        .padding(.horizontal, 12).padding(.vertical, 5)
        .glassEffect(.regular, in: .capsule)
    }

    @ViewBuilder var callButton: some View {
        if isDirect && model.isContact(peer) {
            Button { model.startCall(to: peer) } label: { Image(systemName: "phone.fill") }
                .accessibilityLabel("اتصال صوتي")
                .disabled(model.call != nil || !model.connected)
        }
    }

    var headerButton: some View {
        Button { openInfo() } label: {
            HStack(spacing: 8) {
                ChatAvatar(chat: peer, size: 30)
                VStack(alignment: .leading, spacing: 0) {
                    Text(model.chatTitle(peer)).font(Theme.plex("SemiBold", 14)).foregroundStyle(.primary).lineLimit(1)
                    Text(model.chatSubtitle(peer)).font(Theme.plex("Regular", 11))
                        .foregroundStyle(model.isTyping(peer) ? AnyShapeStyle(Theme.accent) : AnyShapeStyle(HierarchicalShapeStyle.secondary)).lineLimit(1)
                }
            }
            .accessibilityLabel("معلومات \(model.chatTitle(peer))")
        }
    }

    var attachmentPickers: AttachmentPickers {
        AttachmentPickers(peerName: model.displayName(peer), showPhotos: $showPhotos, pickedItems: $pickedItems,
                          showCamera: $showCamera, showFiles: $showFiles, showLocationConfirm: $showLocationConfirm,
                          onPicked: sendPicked, onCamera: { img, url, caption in if !caption.isEmpty { draft = caption }; sendCamera(img, url) }, onFile: sendFile, onLocation: sendCurrentLocation)
    }

    /// The server only relays messages between accepted contacts.
    var notContactBar: some View {
        Label("المراسلة متاحة بعد قبول طلب الإضافة. أرسل الطلب من «جهات الاتصال».", systemImage: "person.crop.circle.badge.questionmark")
            .font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
            .padding(14)
            .glassEffect(.regular, in: .rect(cornerRadius: 20))
            .padding(.horizontal, 12).padding(.bottom, 8)
    }

    /// iMessage-style composer: "+" for attachments, then one glass field with send (or hold-to-record mic) inside its trailing end.
    var inputBar: some View {
        let empty = draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        return HStack(alignment: .bottom, spacing: 8) {
            Menu {
                Button("الصور والفيديو", systemImage: "photo.on.rectangle") { showPhotos = true }
                Button("الكاميرا", systemImage: "camera") { showCamera = true }
                Button("ملف", systemImage: "doc") { showFiles = true }
                Button("الموقع", systemImage: "location") { showLocationConfirm = true }
                if ChatID.listId(peer) == nil {
                    Button("ألعاب", systemImage: "gamecontroller") { showGames = true }
                }
                Divider()
                Toggle("إرسال الصور والفيديو بالجودة الأصلية", systemImage: "sparkles.rectangle.stack", isOn: $sendOriginal)
            } label: {
                Image(systemName: preparing ? "hourglass" : "plus")
                    .font(.system(size: 20, weight: .semibold))
                    .frame(width: 44, height: 44)
            }
            .glassEffect(.regular.interactive(), in: .circle)
            .accessibilityLabel("إرفاق")
            .disabled(preparing || recorder.recording)
            .environment(\.layoutDirection, .rightToLeft)   // the menu itself stays Arabic RTL

            HStack(alignment: .bottom, spacing: 8) {
                // 2.7: the field always stays in the hierarchy (and keeps focus, so the keyboard stays up like WhatsApp);
                // while recording it is only hidden and the strip is laid over it, inside the same bar
                composerField
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .environment(\.layoutDirection, .rightToLeft)   // Arabic text stays right-aligned inside the field
                    .padding(.horizontal, 16).padding(.vertical, 11)
                    .opacity(recorder.recording ? 0 : 1)
                    .allowsHitTesting(!recorder.recording)
                    .overlay(alignment: .bottom) {
                        if recorder.recording {
                            RecordingStrip(recorder: recorder, cancelling: cancelRecording, progress: min(1, -dragX / Self.trashDistance),
                                           locked: lockedRecording, trashing: trashing, onTrash: { trashRecording() })
                                .frame(maxWidth: .infinity, minHeight: 44, maxHeight: 44)
                                .transition(.opacity)
                        }
                    }
                    .frame(minHeight: 44)
                    .glassEffect(.regular.interactive(), in: .rect(cornerRadius: 22))
                // send / mic: its own round button outside the field, on the right (like WhatsApp in Arabic)
                ZStack {
                    // send (when there is text)
                    Button { submit() } label: {
                        Image(systemName: editing == nil ? "arrow.up.circle.fill" : "checkmark.circle.fill")
                            .font(.system(size: 30))
                            .symbolRenderingMode(.palette)
                            .foregroundStyle(.white, Theme.accent)
                    }
                    .buttonStyle(.plain)
                    .opacity(empty ? 0 : 1).scaleEffect(empty ? 0.6 : 1)
                    .disabled(empty)
                    .accessibilityLabel("إرسال")
                    // locked (hands-free) recording: the mic becomes «إرسال»
                    if lockedRecording && recorder.recording {
                        Button { lockedRecording = false; finishRecording() } label: {
                            Image(systemName: "arrow.up.circle.fill").font(.system(size: 30))
                                .symbolRenderingMode(.palette).foregroundStyle(.white, Theme.accent)
                        }
                        .buttonStyle(.plain)
                        .transition(.scale.combined(with: .opacity))
                        .accessibilityLabel("إرسال الرسالة الصوتية")
                    }
                    // hold to record (when empty)
                    Image(systemName: recorder.recording ? "mic.circle.fill" : "mic")
                        .font(.system(size: recorder.recording ? 30 : 20, weight: .medium))
                        .foregroundStyle(recorder.recording ? (cancelRecording ? Color.secondary : Color.red) : Color.secondary)
                        .frame(width: 34, height: 34)
                        .contentShape(.rect)
                        .scaleEffect(holding ? 1.25 : 1)
                        .offset(x: lockedRecording ? 0 : dragX, y: lockedRecording ? 0 : max(dragUp, -Self.lockDistance))
                        .opacity(empty && !lockedRecording && !trashing ? 1 : 0).scaleEffect(empty ? 1 : 0.6)
                        .allowsHitTesting(empty && model.call == nil && !lockedRecording)
                        .overlay(alignment: .bottom) {
                            // slide-up-to-lock hint above the finger
                            if recorder.recording && !lockedRecording && !cancelRecording {
                                // tall glass pill rising above the mic: open lock on top, chevron.up below
                                VStack(spacing: 16) {
                                    Image(systemName: dragUp < -Self.lockDistance * 0.6 ? "lock.fill" : "lock.open")
                                        .font(.system(size: 22, weight: .regular))
                                    Image(systemName: "chevron.up").font(.system(size: 16, weight: .semibold))
                                }
                                .foregroundStyle(.secondary)
                                .padding(.top, 16).padding(.bottom, 52)
                                .frame(width: 52)
                                .glassEffect(.regular, in: .capsule)
                                .offset(y: -44 + max(dragUp, -Self.lockDistance) * 0.4)
                                .transition(.move(edge: .bottom).combined(with: .opacity))
                                .allowsHitTesting(false)
                            }
                        }
                        .gesture(DragGesture(minimumDistance: 0)
                            .onChanged { v in
                                if !recorder.recording && !startingRecord {
                                    startingRecord = true
                                    UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                                    releasedEarly = false
                                    Task {
                                        _ = await recorder.start()
                                        startingRecord = false
                                        // finger lifted while the permission prompt / session was starting: don't leave it recording
                                        if releasedEarly { _ = recorder.stop(cancel: true); releasedEarly = false }
                                    }
                                }
                                guard !lockedRecording else { return }
                                // offsets and translations share the layout direction, so "negative" is toward the trash in LTR and RTL
                                let x = min(0, max(-Self.trashDistance * 1.3, v.translation.width))
                                let up = min(0, v.translation.height)
                                // whichever way the finger goes first wins: sideways to delete, up to lock
                                if abs(up) > abs(x) { dragUp = up; dragX = 0 } else { dragX = x; dragUp = 0 }
                                let over = -dragX >= Self.trashDistance
                                if over != cancelRecording { UIImpactFeedbackGenerator(style: .rigid).impactOccurred() }
                                cancelRecording = over
                                if -dragUp >= Self.lockDistance, recorder.recording {
                                    lockedRecording = true
                                    UINotificationFeedbackGenerator().notificationOccurred(.success)
                                    withAnimation(.smooth) { dragX = 0; dragUp = 0 }
                                }
                            }
                            .onEnded { _ in
                                if startingRecord { releasedEarly = true; resetDrag(); return }
                                if lockedRecording { return }                     // hands-free: keeps recording
                                if cancelRecording { trashRecording() } else { finishRecording(); resetDrag() }
                            })
                        .accessibilityLabel("اضغط مطولًا لتسجيل رسالة صوتية")
                }
                .frame(width: 44, height: 44)
                .glassEffect(.regular.interactive(), in: .circle)
                .animation(.smooth(duration: 0.2), value: empty)
            }
            .frame(maxWidth: .infinity)
        }
        // 2.7: physical order like WhatsApp in Arabic: «+» left · field · send/mic right. The recording strip is LTR too,
        // so its trash sits at the left end, opposite the mic, and sliding left (negative x) moves toward it.
        .environment(\.layoutDirection, .leftToRight)
        .padding(.horizontal, 12).padding(.bottom, 8)
    }

    @ViewBuilder var composerField: some View {
        if model.settings.enterToSend {
            // Settings → المحادثات → «الإرسال بزر الإدخال»: return sends
            TextField("رسالة مشفّرة", text: $draft)
                .submitLabel(.send)
                .onSubmit { submit() }
                .focused($focused)
                .onChange(of: draft) { _, t in if !t.isEmpty { model.userTyping(in: peer) } }
        } else {
            TextField("رسالة مشفّرة", text: $draft, axis: .vertical)
                .lineLimit(1...6)
                .focused($focused)
                .onChange(of: draft) { _, t in if !t.isEmpty { model.userTyping(in: peer) } }
        }
    }

    func submit() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        draft = ""
        if let e = editing {
            editing = nil
            Task { await model.edit(cid: e.id, chat: peer, text: text) }
        } else {
            Task { await model.send(text, to: peer) }
        }
        if model.settings.enterToSend { focused = true }
    }

    /// Finger on the mic, not locked.
    var holding: Bool { recorder.recording && !lockedRecording }

    func resetDrag() {
        withAnimation(.spring(duration: 0.25)) { dragX = 0; dragUp = 0 }
    }

    /// Release over the trash, or the trash button while locked: animate, then drop the recording. Nothing is sent.
    func trashRecording() {
        guard recorder.recording, !trashing else { return }
        UINotificationFeedbackGenerator().notificationOccurred(.warning)
        withAnimation(.spring(duration: 0.35)) { trashing = true }
        Task { @MainActor in
            try? await Task.sleep(for: .milliseconds(650))   // let the mic-into-bin animation play
            _ = recorder.stop(cancel: true)
            trashing = false; cancelRecording = false; lockedRecording = false
            resetDrag()
        }
    }

    func finishRecording() {
        let cancel = cancelRecording
        cancelRecording = false
        lockedRecording = false
        guard recorder.recording else { return }
        guard case let (url, meta)? = recorder.stop(cancel: cancel) else { return }
        guard let data = try? Data(contentsOf: url), !data.isEmpty else {
            try? FileManager.default.removeItem(at: url)
            model.lastError = "تعذّر حفظ الرسالة الصوتية."
            return
        }
        try? FileManager.default.removeItem(at: url)
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        let chat = peer
        Task { await model.sendAttachment(data, meta, to: chat) }
    }

    /// Takes the typed text as the caption, like iMessage.
    func takeCaption() -> String {
        let c = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        draft = ""
        return c
    }

    func sendPicked(_ items: [PhotosPickerItem]) {
        guard !items.isEmpty else { return }
        // 2.7: one item → the editor first; several → sent as they are
        if items.count == 1, let item = items.first {
            preparing = true
            Task {
                defer { preparing = false; pickedItems = [] }
                if item.supportedContentTypes.contains(where: { $0.conforms(to: .movie) }) {
                    if let m = try? await item.loadTransferable(type: PickedMovie.self) { editingPick = EditorItem(media: .video(m.url)) }
                } else if let d = try? await item.loadTransferable(type: Data.self) {
                    editingPick = EditorItem(media: .photo(d))
                }
            }
            return
        }
        let original = sendOriginal
        var caption = takeCaption()
        preparing = true
        Task {
            defer { preparing = false; pickedItems = [] }
            for item in items {
                do {
                    if item.supportedContentTypes.contains(where: { $0.conforms(to: .movie) }),
                       let movie = try await item.loadTransferable(type: PickedMovie.self) {
                        let (url, meta) = try await MediaPrep.video(movie.url, original: original)
                        let data = try Data(contentsOf: url, options: .mappedIfSafe)
                        await model.sendAttachment(data, meta, caption: caption, to: peer)
                        try? FileManager.default.removeItem(at: movie.url)
                        if url != movie.url { try? FileManager.default.removeItem(at: url) }
                    } else if let d = try await item.loadTransferable(type: Data.self) {
                        let (data, meta) = try MediaPrep.image(d, original: original)
                        await model.sendAttachment(data, meta, caption: caption, to: peer)
                    }
                    caption = ""   // caption goes on the first item only
                } catch {
                    model.lastError = "تعذّر تجهيز أحد الملفات."
                }
            }
        }
    }

    func sendCamera(_ image: UIImage?, _ movie: URL?) {
        let original = sendOriginal
        let caption = takeCaption()
        preparing = true
        Task {
            defer { preparing = false }
            if let movie, case let (url, meta)? = try? await MediaPrep.video(movie, original: original),
               let data = try? Data(contentsOf: url, options: .mappedIfSafe) {
                await model.sendAttachment(data, meta, caption: caption, to: peer)
            } else if let image, let jpeg = image.jpegData(compressionQuality: 0.95),
                      case let (data, meta)? = try? MediaPrep.image(jpeg, original: original) {
                await model.sendAttachment(data, meta, caption: caption, to: peer)
            }
        }
    }

    func sendFile(_ url: URL) {
        let caption = takeCaption()
        let ok = url.startAccessingSecurityScopedResource()
        defer { if ok { url.stopAccessingSecurityScopedResource() } }
        guard case let (data, meta)? = try? MediaPrep.file(url) else { model.lastError = "تعذّر قراءة الملف."; return }
        Task { await model.sendAttachment(data, meta, caption: caption, to: peer) }
    }

    func sendCurrentLocation(_ lat: Double, _ lon: Double, _ place: String?) {
        Task { await model.sendLocation(lat: lat, lon: lon, place: place, to: peer) }
    }
}

/// Recording UI inside the field: red dot, timer, live waveform, cancel hint.
struct RecordingStrip: View {
    let recorder: VoiceRecorder
    let cancelling: Bool
    var progress: CGFloat = 0       // 0…1 toward the cancel side
    var locked = false
    var trashing = false
    var onTrash: () -> Void = {}
    @State private var dropped = false
    @State private var binUp = false

    var body: some View {
        HStack(spacing: 8) {
            if locked {
                // hands-free: trash · waveform · timer (send is the round button on the right)
                trashButton
                WaveformShape(levels: recorder.levels.suffix(60).map { CGFloat($0) }, alignTrailing: true)
                    .fill(.secondary)
                    .frame(maxWidth: .infinity, minHeight: 22, maxHeight: 22)
                timer
            } else {
                // holding: static red mic + timer on the left, «‹ اسحب للإلغاء» toward the middle
                micOrBin.frame(width: 26, height: 40)
                timer
                Spacer(minLength: 4)
                HStack(spacing: 4) {
                    Image(systemName: "chevron.left").font(.system(size: 13, weight: .semibold))
                    Text(cancelling ? "أفلِت للإلغاء" : "اسحب للإلغاء")
                        .font(Theme.plex("Regular", 14)).lineLimit(1).fixedSize()
                }
                .foregroundStyle(cancelling ? Color.red : Color.secondary)
                .offset(x: -progress * 36)
                .opacity(trashing ? 0 : 1 - progress * 0.5)
                .animation(.smooth(duration: 0.15), value: cancelling)
                Spacer(minLength: 4)
            }
        }
        .padding(.leading, 10).padding(.trailing, 14)
        .frame(maxWidth: .infinity)
        .clipped()
        .onChange(of: trashing) { _, on in
            guard on else { dropped = false; binUp = false; return }
            withAnimation(.spring(duration: 0.25)) { binUp = true }
            withAnimation(.easeIn(duration: 0.3).delay(0.2)) { dropped = true }
        }
    }

    var timer: some View {
        Text(CallView.duration(recorder.elapsed)).font(Theme.plex("Medium", 15)).monospacedDigit().fixedSize()
    }

    /// The mic stays still; on cancel a bin rises and the mic drops into it.
    @ViewBuilder var micOrBin: some View {
        ZStack {
            if trashing {
                Image(systemName: "trash")
                    .font(.system(size: 20))
                    .foregroundStyle(.red)
                    .offset(y: binUp ? 0 : 26)
                    .rotationEffect(.degrees(binUp ? 0 : -25))
            }
            Image(systemName: "mic.fill")
                .font(.system(size: trashing ? 13 : 18))
                .foregroundStyle(.red)
                .offset(y: trashing ? (dropped ? 4 : -26) : 0)
                .scaleEffect(dropped ? 0.2 : 1)
                .opacity(dropped ? 0 : 1)
        }
    }

    var trashButton: some View {
        Button(action: onTrash) {
            Image(systemName: trashing ? "trash.fill" : "trash")
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(trashing ? Color.red : Color.secondary)
                .frame(width: 32, height: 32)
                .scaleEffect(trashing ? 1.3 : 1)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("حذف التسجيل")
    }
}

/// Video from the photo library, copied to a temporary file.
struct PickedMovie: Transferable {
    let url: URL
    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(contentType: .movie) { SentTransferredFile($0.url) } importing: { received in
            let dst = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + "." + received.file.pathExtension)
            try FileManager.default.copyItem(at: received.file, to: dst)
            return PickedMovie(url: dst)
        }
    }
}

/// iMessage-style bubble drawn as ONE continuous outline (no separate tail subpath, so no crossed "bowtie").
/// `tailOnRight` is in screen coordinates and never depends on the layout direction.
struct BubbleShape: Shape {
    var tail: Bool
    var tailOnRight: Bool
    static let tailWidth: CGFloat = 6

    func path(in rect: CGRect) -> Path {
        // the tail lives in the extra `tailWidth` on the outer side; the body is the rest
        let w = Self.tailWidth
        let body = tailOnRight ? CGRect(x: rect.minX, y: rect.minY, width: rect.width - w, height: rect.height)
                               : CGRect(x: rect.minX + w, y: rect.minY, width: rect.width - w, height: rect.height)
        let r = min(18, body.height / 2, body.width / 2)
        var p = Path()
        // draw for a right-side tail, then mirror the points for the left side
        let minX = tailOnRight ? body.minX : rect.maxX - body.maxX + rect.minX
        let maxX = minX + body.width
        let minY = body.minY, maxY = body.maxY
        func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { tailOnRight ? CGPoint(x: x, y: y) : CGPoint(x: rect.minX + rect.maxX - x, y: y) }

        p.move(to: pt(minX + r, minY))
        p.addLine(to: pt(maxX - r, minY))
        p.addQuadCurve(to: pt(maxX, minY + r), control: pt(maxX, minY))
        if tail {
            p.addLine(to: pt(maxX, maxY - 12))
            // sweep out to the tip on the outer edge, then back along the bottom
            p.addCurve(to: pt(maxX + w, maxY), control1: pt(maxX, maxY - 4), control2: pt(maxX + w * 0.5, maxY - 0.5))
            p.addCurve(to: pt(maxX - 10, maxY - 3), control1: pt(maxX + w * 0.2 - 4, maxY + 0.5), control2: pt(maxX - 5, maxY - 1))
            p.addQuadCurve(to: pt(maxX - r - 4, maxY), control: pt(maxX - 14, maxY))
        } else {
            p.addLine(to: pt(maxX, maxY - r))
            p.addQuadCurve(to: pt(maxX - r, maxY), control: pt(maxX, maxY))
        }
        p.addLine(to: pt(minX + r, maxY))
        p.addQuadCurve(to: pt(minX, maxY - r), control: pt(minX, maxY))
        p.addLine(to: pt(minX, minY + r))
        p.addQuadCurve(to: pt(minX + r, minY), control: pt(minX, minY))
        p.closeSubpath()
        return p
    }
}

struct BubbleRow: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let tail: Bool
    let peer: String
    var showSender = false
    var onEdit: (ChatMessage) -> Void = { _ in }
    var onDelete: (ChatMessage) -> Void = { _ in }
    @Environment(\.layoutDirection) private var direction
    @Environment(\.colorScheme) private var scheme

    var fill: Color { message.outgoing ? model.settings.sentColor.color : model.settings.receivedFill(scheme) }
    var textColor: Color { message.outgoing ? model.settings.sentColor.textColor : model.settings.receivedText(scheme) }

    /// Screen side of the tail: the bubble's outer edge. In RTL sent bubbles sit on the left, received on the right.
    var tailOnRight: Bool { (direction == .rightToLeft) != message.outgoing }

    @ViewBuilder var content: some View {
        VStack(alignment: .leading, spacing: 2) {
            if showSender, let s = message.sender {
                Text(model.displayName(s)).font(Theme.plex("SemiBold", 12))
                    .foregroundStyle(Theme.avatarGradients[abs(s.unicodeScalars.reduce(0) { $0 &+ Int($1.value) }) % Theme.avatarGradients.count][1])
                    .padding(.horizontal, 14).padding(.top, 7)
            }
            if let ref = message.statusRef, message.deleted != true {
                StatusQuote(label: ref, color: textColor).padding(.horizontal, 8).padding(.top, 8)
            }
            if message.deleted == true {
                Label("تم حذف هذه الرسالة", systemImage: "nosign")
                    .font(Theme.plex("Regular", model.settings.textSize - 2)).italic()
                    .foregroundStyle(textColor.opacity(0.75))
                    .padding(.horizontal, 14).padding(.vertical, 9)
            } else if let g = message.game {
                GameCard(session: g, chat: peer, color: textColor)
            } else if message.attachment != nil {
                AttachmentContent(message: message, peer: peer).padding(4)
            } else {
                Text(MentionText.render(message.text, members: model.mentionables(peer), me: model.me, color: textColor))
                    .font(Theme.plex("Regular", model.settings.textSize))
                    .foregroundStyle(textColor)
                    .padding(.horizontal, 14).padding(.top, showSender ? 0 : 9).padding(.bottom, message.edited == true ? 2 : 9)
            }
            if message.edited == true && message.deleted != true {
                Text("مُعدّلة").font(Theme.plex("Regular", 11)).foregroundStyle(textColor.opacity(0.7))
                    .padding(.horizontal, 14).padding(.bottom, 7)
            }
        }
    }

    var body: some View {
        if message.system == true {
            Text(message.text)
                .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                .padding(.horizontal, 12).padding(.vertical, 5)
                .glassEffect(.regular, in: .capsule)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 6)
        } else {
            bubble
        }
    }

    var bubble: some View {
        HStack {
            // RTL: the first child sits on the right. Sent messages go on the left, as in iOS Arabic.
            if message.outgoing { Spacer(minLength: 60) }
            content
                // room for the tail on the outer side (sent sits on the left in Arabic, received on the right)
                .padding(tailOnRight == (direction == .rightToLeft) ? .leading : .trailing, BubbleShape.tailWidth)  // padding edges follow RTL; the tail side is in screen space
                .background {
                    BubbleShape(tail: tail, tailOnRight: tailOnRight)
                        .fill(message.outgoing ? AnyShapeStyle(fill.gradient) : AnyShapeStyle(fill))
                        .flipsForRightToLeftLayoutDirection(false)
                }
                .overlay(alignment: message.outgoing ? .topLeading : .topTrailing) {
                    if let r = message.reaction {
                        Text(r).font(.system(size: 14)).padding(5)
                            .glassEffect(.regular, in: .circle)
                            .offset(y: -14)
                            .transition(.scale)
                    }
                }
                .contextMenu { if message.deleted != true { menu } else { deleteOnly } }
                .opacity(message.status == .sending || message.status == .queued ? 0.7 : 1)
            if !message.outgoing { Spacer(minLength: 60) }
        }
        .environment(\.layoutDirection, .rightToLeft)
        .padding(.top, message.reaction == nil ? 0 : 12)
        .padding(.bottom, tail ? 6 : 0)
    }

    @ViewBuilder var deleteOnly: some View {
        Button("حذف", systemImage: "trash", role: .destructive) { onDelete(message) }
    }

    @ViewBuilder var menu: some View {
        ControlGroup {
            ForEach(ChatView.reactions, id: \.self) { e in
                Button(e) { Task { await model.react(message.reaction == e ? nil : e, to: message.id, peer: peer) } }
            }
        }
        if !message.text.isEmpty, message.game == nil {
            Button("نسخ", systemImage: "doc.on.doc") { UIPasteboard.general.string = message.text }
        }
        if let u = model.localURL(message.attachment) { ShareLink("مشاركة", item: u) }
        if message.status == .failed {
            Button("إعادة الإرسال", systemImage: "arrow.clockwise") { Task { await model.retry(cid: message.id, to: peer) } }
        }
        if model.canEdit(message) {
            Button("تعديل", systemImage: "pencil") { onEdit(message) }
        }
        Button("حذف", systemImage: "trash", role: .destructive) { onDelete(message) }
    }
}

struct StatusLine: View {
    @Environment(AppModel.self) private var model
    let message: ChatMessage
    let peer: String
    @State private var showReaders = false

    /// Groups: «قرأها ٣» (tap for names). Lists: «أُرسلت إلى ٥ · قرأها ٢». Read receipts off: no «تمت القراءة».
    var multi: String? {
        let read = message.readBy?.count ?? 0
        if ChatID.listId(peer) != nil, message.status != .sending, message.status != .queued, message.status != .failed {
            let sent = "أُرسلت إلى \(message.sentTo ?? 0)"
            return model.settings.readReceipts && read > 0 ? sent + " · قرأها \(read)" : sent
        }
        if ChatID.gid(peer) != nil, message.status == .sent || message.status == .read {
            return model.settings.readReceipts && read > 0 ? "قرأها \(read)" : "تم الإرسال"
        }
        return nil
    }

    var body: some View {
        HStack {
            Group {
                if let multi {
                    Button(multi) { if (message.readBy?.count ?? 0) > 0 { showReaders = true } }.buttonStyle(.plain)
                } else if message.status == .read && !model.settings.readReceipts {
                    Text("تم الإرسال")
                } else { switch message.status {
                case .sending: Text("جارٍ الإرسال…")
                case .queued: Text("بانتظار الاتصال")
                case .sent: Text("تم الإرسال")
                case .read: Text("تمت القراءة")
                case .failed: Text("لم يتم الإرسال — اضغط مطولًا لإعادة المحاولة").foregroundStyle(.red)
                case .received: EmptyView()
                } }
            }
            .font(Theme.plex("Medium", 11)).foregroundStyle(.secondary)
            .popover(isPresented: $showReaders) { ReadersList(users: message.readBy ?? []).presentationCompactAdaptation(.popover) }
            Spacer()
        }
        .environment(\.layoutDirection, .leftToRight)
        .padding(.horizontal, 6)
    }
}

struct KeyChangedCard: View {
    @Environment(AppModel.self) private var model
    let peer: String
    var body: some View {
        VStack(spacing: 8) {
            Label("تغيّر مفتاح الأمان لهذا المستخدم", systemImage: "exclamationmark.shield.fill").font(Theme.plex("SemiBold", 15))
            Text("قد يعني ذلك إعادة تثبيت التطبيق أو جهازًا جديدًا. يُنصح بالتحقق منه قبل المتابعة.")
                .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary).multilineTextAlignment(.center)
            Button("قبول المفتاح الجديد") { model.acceptNewKey(for: peer) }.buttonStyle(.glass)
        }
        .padding()
        .glassEffect(.regular.tint(.orange.opacity(0.2)), in: .rect(cornerRadius: 22))
        .padding(.vertical, 8)
    }
}


/// The chat's pickers and dialogs, as one modifier (keeps ChatView.body small for the type checker).
struct AttachmentPickers: ViewModifier {
    let peerName: String
    @Binding var showPhotos: Bool
    @Binding var pickedItems: [PhotosPickerItem]
    @Binding var showCamera: Bool
    @Binding var showFiles: Bool
    @Binding var showLocationConfirm: Bool
    let onPicked: ([PhotosPickerItem]) -> Void
    let onCamera: (UIImage?, URL?, String) -> Void
    let onFile: (URL) -> Void
    let onLocation: (Double, Double, String?) -> Void

    func body(content: Content) -> some View {
        content
            .photosPicker(isPresented: $showPhotos, selection: $pickedItems, maxSelectionCount: 10, matching: .any(of: [.images, .videos]))
            .onChange(of: pickedItems) { _, items in onPicked(items) }
            // 2.7: the in-app camera (shared with statuses)
            .fullScreenCover(isPresented: $showCamera) {
                CameraCaptureView(sendTitle: "إرسال") { m, caption in
                    switch m {
                    case .photo(let d): onCamera(UIImage(data: d), nil, caption)
                    case .video(let u): onCamera(nil, u, caption)
                    }
                }
            }
            .fileImporter(isPresented: $showFiles, allowedContentTypes: [.item]) { r in if case .success(let u) = r { onFile(u) } }
            // 2.7: the WhatsApp-style map sheet replaces the old confirmation popover
            .fullScreenCover(isPresented: $showLocationConfirm) {
                LocationPickerSheet(peerName: peerName) { lat, lon, place in onLocation(lat, lon, place) }
            }
    }
}

/// 2.7: what the chat scroller watches to stay pinned at the newest message.
struct ScrollMetrics: Equatable {
    var content: CGFloat
    var container: CGFloat
    var nearBottom: Bool
}
