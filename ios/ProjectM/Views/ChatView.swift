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
    static let lockDistance: CGFloat = 60
    @State private var pressStart: Date?      // 2.8: touch-down time; a release within 0.25 s means «tap» → locked
    @AppStorage("sendOriginalMedia") private var sendOriginal = false
    // 2.4
    @State private var editing: ChatMessage?
    // 2.10.4: link preview for the first https URL in the draft (sender-side fetch, 600 ms after typing stops)
    @State private var linkPreview: LinkPreview?
    @State private var linkDismissed: String?
    @State private var deleting: ChatMessage?
    @State private var showGroupInfo = false
    @State private var showListInfo = false
    @State private var showGames = false      // 2.7
    @State private var showStickers = false   // 2.8
    @State private var keyboardHeight: CGFloat = 300   // 2.8.3
    @State private var pinnedOnce = false     // 2.7 open-at-bottom
    @State private var scrollPos = ScrollPosition(edge: .bottom)
    @State private var settling = true
    @State private var atBottom = true
    @State private var editingPick: EditorItem?   // 2.7: a single picked photo/video opens the editor
    // 2.8 in-chat search (from the contact info page)
    @State private var searching = false
    @State private var query = ""
    @State private var hitIndex = 0
    // 2.8 iMessage-style send: the new row flies up from the composer field
    @State private var fieldTop: CGFloat = 0
    @State private var fieldFrame: CGRect = .zero
    @State private var flyingID: String?
    @State private var flyingText = false
    @State private var ghost: SendGhost?          // 2.8 iMessage-exact text send
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var gid: String? { ChatID.gid(peer) }
    var listId: String? { ChatID.listId(peer) }
    var isDirect: Bool { ChatID.isDirect(peer) }

    static let reactions = ["❤️", "👍", "👎", "😂", "‼️", "❓"]

    var conversation: Conversation { model.chats[peer] ?? Conversation(peer: peer) }

    var body: some View {
        messageScroller
            .safeAreaInset(edge: .bottom) { bottomBar }
            .overlay { ghostLayer }
            .navigationBarTitleDisplayMode(.inline)
            // the chat owns the bottom edge (input bar): hide the tab bar for chats opened from any tab
            .toolbar(.hidden, for: .tabBar)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) { callButton }
                ToolbarItem(placement: .principal) { headerButton }
            }
            .sheet(isPresented: $showSafety) {
                ContactInfoView(peer: peer, onSearch: { showSafety = false; startSearch() })
                    .scrollEdgeEffectStyle(.soft, for: .all)
            }
            .safeAreaInset(edge: .top) { if searching { searchBar } }
            .onReceive(NotificationCenter.default.publisher(for: UIApplication.userDidTakeScreenshotNotification)) { _ in
                model.reportScreenshot(chat: peer)
            }
            .sheet(isPresented: $showGroupInfo) { if let gid { GroupInfoView(gid: gid).scrollEdgeEffectStyle(.soft, for: .all) } }
            .sheet(isPresented: $showListInfo) { if let listId { ListInfoView(listId: listId).scrollEdgeEffectStyle(.soft, for: .all) } }
            .sheet(isPresented: $showGames) { GamePickerSheet(chat: peer) }
            .fullScreenCover(item: $editingPick) { item in
                MediaEditor(media: item.media, sendTitle: String(localized: "إرسال"), onRetake: { editingPick = nil }) { result, caption in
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
            .onDisappear {
                if model.activePeer == peer { model.activePeer = nil; model.watchPresence(nil) }
            }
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
        // 2.8: the first date capsule starts below the header's blur instead of under it
        .contentMargins(.top, 18, for: .scrollContent)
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
        .task { await recorder.prewarm() }   // 2.8: mic permission + a prepared recorder before the first press
        .task {
            // empty chat: nothing to pin, just show it
            try? await Task.sleep(for: .milliseconds(400))
            if conversation.messages.isEmpty { pinnedOnce = true; settling = false }
        }
        .onChange(of: conversation.messages.count) { old, new in
            guard new > old, pinnedOnce else { return }
            let mine = conversation.messages.last?.outgoing ?? false
            if let g = ghost, conversation.messages.last?.id == g.id {
                jumpToBottom()       // the ghost needs a still target: the list jumps, the ghost does the motion
                return
            }
            if mine, let last = conversation.messages.last, last.status == .sending || last.status == .queued, last.system != true {
                flyingText = last.attachment == nil
                flyingID = last.id
                let id = last.id
                // safety for every kind: nothing stays offset or scaled
                Task { try? await Task.sleep(for: .milliseconds(900)); if flyingID == id { flyingID = nil } }
            }
            if settling { jumpToBottom() }
            else if atBottom || mine { withAnimation(.smooth) { scrollPos.scrollTo(edge: .bottom) } }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillChangeFrameNotification)) { n in
            // remember the keyboard height so the sticker panel opens at the same size
            if let r = n.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? CGRect, r.height > 100 {
                keyboardHeight = r.height - 34   // minus the home indicator inset the bar already sits above
            }
        }
        .onChange(of: focused) { _, f in
            guard f else { return }
            if showStickers { showStickers = false }   // tapping the field brings the keyboard back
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
            if model.isTyping(peer) {
                TypingBubble(chat: peer)
                    .id("typing")
                    .transition(.scale(scale: 0.6, anchor: .bottomTrailing).combined(with: .opacity))
            }
        }
        .animation(.spring(duration: 0.35, bounce: 0.25), value: model.isTyping(peer))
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
                      highlight: searching ? query : "", current: searching && currentHit == m.id,
                      onEdit: { editing = $0; draft = $0.text; focused = true }, onDelete: { deleting = $0 },
                      onBubbleFrame: ghost?.id == m.id ? { r in ghostTarget(r) } : nil)
                .opacity(ghost?.id == m.id ? 0 : 1)       // the real row shows once the ghost lands on it
                // 2.8.1: text rows are animated by the ghost only (b11 also offset the row, so the ghost's target moved = landing jump)
                .modifier(SendFlight(active: flyingID == m.id && !flyingText, fromY: fieldTop, text: flyingText) {
                    if flyingID == m.id { flyingID = nil }
                })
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

    // MARK: 2.8 send ghost

    /// The new row reports its bubble frame (every layout pass until the ghost lands): fly the ghost there.
    func ghostTarget(_ r: CGRect) {
        guard var g = ghost, r.width > 0 else { return }
        let first = g.to == nil
        g.to = r
        if first {
            ghost = g
            // one smooth spring, no bounce (no overshoot past the landing spot)
            withAnimation(.spring(duration: 0.38, bounce: 0)) { ghost?.landed = true }
            let id = g.id
            Task {
                try? await Task.sleep(for: .milliseconds(420))
                var t = Transaction(); t.disablesAnimations = true
                withTransaction(t) { if ghost?.id == id { ghost = nil } }
            }
        } else if g.to != ghost?.to {
            // later layout passes (keyboard, scroll pin) retarget inside the same flight without a second spring
            withAnimation(.spring(duration: 0.38, bounce: 0)) { ghost?.to = r }
        }
    }

    @ViewBuilder var ghostLayer: some View {
        if let g = ghost {
            GeometryReader { proxy in
                let origin = proxy.frame(in: .global).origin
                let r = (g.landed ? (g.to ?? g.from) : g.from).offsetBy(dx: -origin.x, dy: -origin.y)
                SendGhostView(text: g.text, landed: g.landed, fill: model.sentRGBA(peer).color,
                              textColor: model.sentRGBA(peer).textColor, textSize: model.settings.textSize)
                    .frame(width: r.width, height: r.height)
                    .position(x: r.midX, y: r.midY)
            }
            // 2.8.1: global frames are physical; in the RTL environment .position mirrored x (ghost went right, then
            // the real row appeared on the left = jump). The overlay runs in LTR so x maps 1:1 to the screen.
            .environment(\.layoutDirection, .leftToRight)
            .allowsHitTesting(false)
        }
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
                if model.canSend(in: peer) {
                    if let lp = linkPreview, lp.url == previewURL {
                        ComposerLinkPreview(preview: lp) { linkDismissed = lp.url; linkPreview = nil }
                            .padding(.horizontal, 12)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                    inputBar
                        .task(id: (previewURL ?? "") + "|" + (linkDismissed ?? "")) {
                            guard let u = previewURL, u != linkDismissed else { linkPreview = nil; return }
                            if linkPreview?.url == u { return }
                            linkPreview = nil
                            try? await Task.sleep(for: .milliseconds(600))
                            guard !Task.isCancelled else { return }
                            let lp = await LinkPreviewFetcher.fetch(u)
                            guard !Task.isCancelled, previewURL == u else { return }
                            withAnimation(.spring(duration: 0.3)) { linkPreview = lp }
                        }
                } else { groupLockedBar }
                // 2.8.3: the sticker panel takes the keyboard's place (iMessage/WhatsApp), same height
                if showStickers {
                    StickerPanel(chat: peer, inline: true)
                        .frame(height: max(keyboardHeight, 260))
                }
            }
        } else {
            notContactBar
        }
    }

    var groupLockedBar: some View {
        let left = gid.flatMap { model.groups[$0] }?.left ?? true
        return Label(left ? String(localized: "لم تعد عضوًا في هذه المجموعة.") : String(localized: "الإرسال في هذه المجموعة للمشرفين فقط."), systemImage: left ? "person.crop.circle.badge.xmark" : "megaphone")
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
            HStack(spacing: 2) {
                // 2.8: video call next to the voice call, like WhatsApp
                Button { model.startCall(to: peer, video: true) } label: { Image(systemName: "video.fill") }
                    .accessibilityLabel("مكالمة فيديو")
                Button { model.startCall(to: peer) } label: { Image(systemName: "phone.fill") }
                    .accessibilityLabel("اتصال صوتي")
            }
            .disabled(model.call != nil || !model.connected)
        }
    }

    var headerButton: some View {
        Button { openInfo() } label: {
            HStack(spacing: 8) {
                ChatAvatar(chat: peer, size: 30)
                VStack(alignment: .leading, spacing: 0) {
                    Text(model.chatTitle(peer)).font(Theme.plex("SemiBold", 14)).foregroundStyle(.primary).lineLimit(1)
                    let sub = model.chatSubtitle(peer)
                    if !sub.isEmpty {
                        Text(sub).font(Theme.plex("Regular", 11)).foregroundStyle(subtitleColor).lineLimit(1)
                            .contentTransition(.opacity)
                    }
                }
            }
            .accessibilityLabel("معلومات \(model.chatTitle(peer))")
        }
    }

    /// «يكتب…» in the accent color, «متصل الآن» green, last seen gray.
    var subtitleColor: Color {
        if model.isTyping(peer) { return Theme.accent }
        if isDirect && model.presence[peer]?.online == true && !model.settings.presenceHidden { return Color(red: 0.2, green: 0.78, blue: 0.35) }
        return Color.secondary
    }

    // MARK: 2.8 search

    /// Messages that contain the query, oldest first.
    var hits: [String] {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return [] }
        return conversation.messages.filter { $0.system != true && $0.deleted != true && $0.text.localizedCaseInsensitiveContains(q) }.map(\.id)
    }
    var currentHit: String? {
        let h = hits
        guard !h.isEmpty else { return nil }
        return h[min(max(0, hitIndex), h.count - 1)]
    }

    func startSearch() {
        query = ""
        hitIndex = 0
        withAnimation(.smooth) { searching = true }
    }

    func jump(to id: String?) {
        guard let id else { return }
        withAnimation(.smooth) { scrollPos.scrollTo(id: id, anchor: .center) }
    }

    var searchBar: some View {
        let h = hits
        return HStack(spacing: 8) {
            HStack(spacing: 6) {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                TextField("بحث في المحادثة", text: $query)
                    .submitLabel(.search)
                    .onSubmit { jump(to: currentHit) }
                if !query.isEmpty {
                    Text(h.isEmpty ? String(localized: "لا نتائج") : String(localized: "\(String(describing: h.count - hitIndex)) من \(String(describing: h.count))"))
                        .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).monospacedDigit().fixedSize()
                }
            }
            .padding(.horizontal, 12).frame(height: 40)
            .glassEffect(.regular, in: .capsule)
            Button { hitIndex = max(0, hitIndex - 1); jump(to: currentHit) } label: { Image(systemName: "chevron.up") }
                .frame(width: 40, height: 40).glassEffect(.regular.interactive(), in: .circle)
                .disabled(h.isEmpty || hitIndex == 0).accessibilityLabel("النتيجة الأقدم")
            Button { hitIndex = min(h.count - 1, hitIndex + 1); jump(to: currentHit) } label: { Image(systemName: "chevron.down") }
                .frame(width: 40, height: 40).glassEffect(.regular.interactive(), in: .circle)
                .disabled(h.isEmpty || hitIndex >= h.count - 1).accessibilityLabel("النتيجة الأحدث")
            Button("تم") { withAnimation(.smooth) { searching = false; query = "" } }
                .font(Theme.plex("Medium", 15))
        }
        .padding(.horizontal, 12).padding(.bottom, 6)
        // newest match first, like WhatsApp
        .onChange(of: query) { _, _ in
            hitIndex = max(0, hits.count - 1)
            jump(to: currentHit)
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
            .environment(\.layoutDirection, L10n.direction)   // the menu itself stays Arabic RTL

            HStack(alignment: .bottom, spacing: 8) {
                // 2.7: the field always stays in the hierarchy (and keeps focus, so the keyboard stays up like WhatsApp);
                // while recording it is only hidden and the strip is laid over it, inside the same bar
                composerField
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .environment(\.layoutDirection, L10n.direction)   // Arabic text stays right-aligned inside the field
                    .padding(.horizontal, 16).padding(.vertical, 11)
                    .padding(.leading, 22)          // room for the sticker button (physical left, the field's trailing end in Arabic)
                    .overlay(alignment: .bottomLeading) {
                        if !recorder.recording && editing == nil {
                            Button {
                                // 2.8.3: toggle like the emoji key: hide the keyboard and show the panel in its place
                                if showStickers { showStickers = false; focused = true }
                                else {
                                    // resign first responder BEFORE the panel appears, so it never sits behind the keyboard
                                    focused = false
                                    UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
                                    showStickers = true   // instant swap like WhatsApp, the composer does not move
                                }
                            } label: {
                                Image(systemName: showStickers ? "keyboard" : "face.smiling").font(.system(size: 20)).foregroundStyle(.secondary)
                                    .frame(width: 36, height: 44).contentShape(.rect)
                            }
                            .buttonStyle(.plain)
                            .padding(.leading, 6)
                            .accessibilityLabel("الملصقات وGIF")
                        }
                    }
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
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { fieldFrame = $0; fieldTop = $0.minY }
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
                                    LockHintArrow()
                                }
                                .foregroundStyle(.secondary)
                                .padding(.top, 16).padding(.bottom, 52)
                                .frame(width: 52)
                                .glassEffect(.regular, in: .capsule)
                                .offset(y: -44 + max(dragUp, -Self.lockDistance) * 0.4)
                                .allowsHitTesting(false)
                            }
                        }
                        .gesture(DragGesture(minimumDistance: 0)
                            .onChanged { v in
                                // 2.8: touch-down → haptic + recording UI (and the lock pill) in this same frame;
                                // the audio session and record() come up off the main thread
                                if pressStart == nil {
                                    pressStart = Date()
                                    UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                                    if !recorder.startNow() { pressStart = nil; model.lastError = String(localized: "اسمح للتطبيق باستخدام المايكروفون من الإعدادات.") }
                                }
                                guard !lockedRecording, recorder.recording else { return }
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
                                let quick = pressStart.map { Date().timeIntervalSince($0) < 0.25 } ?? false
                                pressStart = nil
                                guard recorder.recording else { resetDrag(); return }
                                if lockedRecording { return }                     // hands-free: keeps recording
                                if quick && !cancelRecording {
                                    // single tap = hands-free recording (locked bar: bin · pause · send)
                                    UINotificationFeedbackGenerator().notificationOccurred(.success)
                                    withAnimation(.smooth(duration: 0.2)) { lockedRecording = true; dragX = 0; dragUp = 0 }
                                    return
                                }
                                if cancelRecording { trashRecording() } else { finishRecording(); resetDrag() }
                            })
                        .accessibilityLabel("اضغط للتسجيل، أو اضغط مطولًا للتسجيل أثناء الضغط")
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

    /// 2.8.1 iMessage start: a bubble already sized to the text, sitting on the field (bottom-aligned to its text line),
    /// with its LEFT edge where sent bubbles land (list inset 12). The flight is then almost purely vertical.
    func ghostStart(_ text: String) -> CGRect {
        let size = model.settings.textSize
        let screenW = fieldFrame.maxX + 70            // field ends ~70 pt before the right edge (mic button)
        let maxBubble = screenW - 24 - 60             // list insets + the row's minimum spacer
        let textMax = maxBubble - 28 - BubbleShape.tailWidth
        let font = UIFont.systemFont(ofSize: size)
        let b = (text as NSString).boundingRect(with: CGSize(width: textMax, height: 10_000),
                                                options: [.usesLineFragmentOrigin, .usesFontLeading],
                                                attributes: [.font: font], context: nil)
        let w = min(maxBubble, ceil(b.width) + 28 + BubbleShape.tailWidth)
        let h = ceil(b.height) + 18
        return CGRect(x: 12, y: fieldFrame.maxY - h, width: w, height: h)
    }

    /// 2.10.4: the URL to preview, or nil (editing, setting off, restricted chat, no https link).
    var previewURL: String? {
        guard editing == nil, model.settings.linkPreviews, model.chats[peer]?.restricted != true else { return nil }
        return LinkPreview.firstURL(in: draft)
    }

    func submit() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        let link = linkPreview.flatMap { $0.url == previewURL ? $0 : nil }
        draft = ""
        linkPreview = nil; linkDismissed = nil
        if let e = editing {
            editing = nil
            Task { await model.edit(cid: e.id, chat: peer, text: text) }
        } else {
            let cid = UUID().uuidString
            if !reduceMotion && fieldFrame.width > 0 {
                var t = Transaction(); t.disablesAnimations = true
                withTransaction(t) { ghost = SendGhost(id: cid, text: text, from: ghostStart(text)) }
                // safety: never leave a ghost (and a hidden row) behind
                Task { try? await Task.sleep(for: .milliseconds(900)); if ghost?.id == cid { ghost = nil } }
            }
            Task { await model.send(text, to: peer, cid: cid, link: link) }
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
            model.lastError = String(localized: "تعذّر حفظ الرسالة الصوتية.")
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
                // 2.8: a GIF goes byte-for-byte (the editor would flatten it to a still JPEG)
                if item.supportedContentTypes.contains(where: { $0.conforms(to: .gif) }),
                   let d = try? await item.loadTransferable(type: Data.self), GifTools.isGif(d) {
                    await model.sendGif(d, ref: nil, to: peer)
                    return
                }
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
                        if GifTools.isGif(d) { await model.sendGif(d, ref: nil, to: peer); continue }
                        let (data, meta) = try MediaPrep.image(d, original: original)
                        await model.sendAttachment(data, meta, caption: caption, to: peer)
                    }
                    caption = ""   // caption goes on the first item only
                } catch {
                    model.lastError = String(localized: "تعذّر تجهيز أحد الملفات.")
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
        if url.pathExtension.lowercased() == "gif", let d = try? Data(contentsOf: url), GifTools.isGif(d) {
            Task { await model.sendGif(d, ref: nil, to: peer) }
            return
        }
        guard case let (data, meta)? = try? MediaPrep.file(url) else { model.lastError = String(localized: "تعذّر قراءة الملف."); return }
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
                Button { recorder.togglePause() } label: {
                    Image(systemName: recorder.paused ? "mic.fill" : "pause.fill")
                        .font(.system(size: 17, weight: .semibold)).foregroundStyle(.red)
                        .frame(width: 32, height: 32).contentShape(.rect)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(recorder.paused ? String(localized: "متابعة التسجيل") : String(localized: "إيقاف مؤقت"))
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
                    Text(cancelling ? String(localized: "أفلِت للإلغاء") : String(localized: "اسحب للإلغاء"))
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
    var highlight = ""            // 2.8 in-chat search
    var current = false
    var onEdit: (ChatMessage) -> Void = { _ in }
    var onDelete: (ChatMessage) -> Void = { _ in }
    var onBubbleFrame: ((CGRect) -> Void)? = nil       // 2.8 send ghost target
    @State private var bubbleFrame: CGRect = .zero     // 2.8.1 long-press menu
    @State private var showMenu = false
    @State private var showInfo = false
    @State private var showSafetyNote = false   // 2.8.4
    @Environment(\.layoutDirection) private var direction
    @Environment(\.colorScheme) private var scheme

    // 2.8: «سمة الدردشة» overrides the app colors for this chat
    var fill: Color {
        if message.outgoing { return model.sentRGBA(peer).color }
        return model.receivedRGBA(peer)?.color ?? model.settings.receivedFill(scheme)
    }
    var textColor: Color {
        if message.outgoing { return model.sentRGBA(peer).textColor }
        return model.receivedRGBA(peer)?.textColor ?? .primary
    }

    /// Search matches get a yellow mark; the current one stronger.
    var bodyText: AttributedString {
        var a = MentionText.render(message.text, members: model.mentionables(peer), me: model.me, color: textColor)
        // 2.10.4: tappable links (the system opens the app that handles them, or Safari)
        var at = a.startIndex
        for u in LinkPreview.urls(in: message.text) {
            guard let url = URL(string: u), let r = a[at...].range(of: u) else { continue }
            a[r].link = url; a[r].foregroundColor = textColor
            at = r.upperBound
        }
        let q = highlight.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return a }
        var from = a.startIndex
        while from < a.endIndex, let r = a[from...].range(of: q, options: [.caseInsensitive, .diacriticInsensitive]) {
            a[r].backgroundColor = Color.yellow.opacity(current ? 0.9 : 0.45)
            a[r].foregroundColor = Color.black
            from = r.upperBound
        }
        return a
    }

    /// Screen side of the tail: the bubble's outer edge. In RTL sent bubbles sit on the left, received on the right.
    /// 2.8 fix: the bubble row is always laid out right-to-left (see `bubble`), so this no longer reads the outer
    /// layout direction (the scroller can run LTR, which put the tail and the media inset on opposite sides).
    var tailOnRight: Bool { !message.outgoing }
    var isSticker: Bool { message.attachment?.kind == .sticker && message.deleted != true }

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
                // uniform 3 pt border around photos, videos and maps (the tail has its own extra inset)
                AttachmentContent(message: message, peer: peer).padding(isSticker ? 0 : 3)
            } else {
                // 2.10.4: the sender's link preview (never shown in a restricted chat)
                if let lp = message.link, model.chats[peer]?.restricted != true {
                    LinkPreviewCard(preview: lp, color: textColor).padding(.horizontal, 6).padding(.top, showSender ? 2 : 6)
                }
                Text(bodyText)
                    .font(Theme.plex("Regular", model.settings.textSize))
                    .foregroundStyle(textColor)
                    .padding(.horizontal, 14).padding(.top, showSender ? 0 : 9).padding(.bottom, message.edited == true ? 2 : 9)
            }
            if (message.edited == true || message.starred == true) && message.deleted != true {
                HStack(spacing: 4) {
                    if message.starred == true { Image(systemName: "star.fill").font(.system(size: 10)) }
                    if message.edited == true { Text("مُعدّلة").font(Theme.plex("Regular", 11)) }
                }
                .foregroundStyle(textColor.opacity(0.7))
                .padding(.horizontal, 14).padding(.bottom, 7)
            }
        }
    }

    var body: some View {
        if message.system == true {
            (message.keyNote == true ? Text(Image(systemName: "lock.rotation")) + Text(" " + message.text) : Text(message.text))
                .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).multilineTextAlignment(.center)
                .padding(.horizontal, 12).padding(.vertical, 5)
                .glassEffect(.regular, in: .capsule)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 6)
                .contentShape(.rect)
                .onTapGesture { if message.keyNote == true { showSafetyNote = true } }
                .sheet(isPresented: $showSafetyNote) { NavigationStack { EncryptionView(peer: peer) } }
        } else {
            bubble
        }
    }

    /// The drawn bubble alone (no gestures/overlays). Laid out in LTR so every edge is PHYSICAL; the text inside stays RTL.
    /// 2.8.1: b11 put the tail inset and the shape on the inner side because the RTL environment flipped `.leading`.
    /// Physical table: sent → left of screen, tail bottom-LEFT; received → right, tail bottom-RIGHT.
    var styledBubble: some View {
        content
            .environment(\.layoutDirection, L10n.direction)
            .padding(tailOnRight ? .trailing : .leading, isSticker ? 0 : BubbleShape.tailWidth)
            .background {
                if !isSticker {
                    BubbleShape(tail: tail, tailOnRight: tailOnRight)
                        .fill(message.outgoing ? AnyShapeStyle(fill.gradient) : AnyShapeStyle(fill))
                }
            }
            // nothing inside (map snapshots, photos) can ever draw past the bubble's outline
            .mask { if isSticker { Rectangle() } else { BubbleShape(tail: tail, tailOnRight: tailOnRight) } }
            .environment(\.layoutDirection, .leftToRight)
    }

    var bubble: some View {
        HStack(spacing: 0) {
            // physical LTR row: sent on the left, received on the right (Arabic iMessage layout)
            if !message.outgoing { Spacer(minLength: 60) }
            styledBubble
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { f in
                    bubbleFrame = f
                    onBubbleFrame?(f)
                }
                .overlay {
                    if current {
                        BubbleShape(tail: tail, tailOnRight: tailOnRight).stroke(Color.yellow, lineWidth: 2)
                    }
                }
                .overlay(alignment: message.outgoing ? .topTrailing : .topLeading) {   // the inner top corner
                    if let r = message.reaction {
                        Text(r).font(.system(size: 14)).padding(5)
                            .glassEffect(.regular, in: .circle)
                            .offset(y: -14)
                            .transition(.scale)
                    }
                }
                .opacity(showMenu ? 0 : (message.status == .sending || message.status == .queued ? 0.7 : 1))
                .contentShape(.rect)
                // 2.8.1: own iMessage-style menu (reaction capsule + lifted preview + actions) instead of .contextMenu
                .simultaneousGesture(LongPressGesture(minimumDuration: 0.35).onEnded { _ in openMenu() })
                .sensoryFeedback(.impact(weight: .medium), trigger: showMenu) { _, on in on }
            if message.outgoing { Spacer(minLength: 60) }
        }
        .environment(\.layoutDirection, .leftToRight)
        .padding(.top, message.reaction == nil ? 0 : 12)
        .padding(.bottom, tail ? 6 : 0)
        .fullScreenCover(isPresented: $showMenu) {
            MessageMenuOverlay(frame: bubbleFrame, outgoing: message.outgoing, current: message.reaction,
                               showReactions: message.deleted != true && message.system != true && message.status != .failed,
                               onReact: { e in Task { await model.react(message.reaction == e ? nil : e, to: message.id, peer: peer) } },
                               close: { closeMenu() }) {
                styledBubble
            } actions: {
                if message.deleted != true { menu } else { deleteOnly }
            }
            .presentationBackground(.clear)
        }
        .alert("معلومات الرسالة", isPresented: $showInfo) { Button("حسنًا", role: .cancel) {} } message: { Text(infoText) }
    }

    func openMenu() {
        guard message.system != true else { return }
        var t = Transaction(); t.disablesAnimations = true
        withTransaction(t) { showMenu = true }
    }

    func closeMenu() {
        var t = Transaction(); t.disablesAnimations = true
        withTransaction(t) { showMenu = false }
    }

    var infoText: String {
        let f = DateFormatter(); f.locale = L10n.locale; f.dateStyle = .medium; f.timeStyle = .short
        var lines = [(message.outgoing ? String(localized: "أُرسلت: ") : String(localized: "وصلت: ")) + f.string(from: message.date)]
        if message.outgoing {
            switch message.status {
            case .read: lines.append(String(localized: "الحالة: تمت القراءة"))
            case .failed: lines.append(String(localized: "الحالة: فشل الإرسال"))
            case .sending, .queued: lines.append(String(localized: "الحالة: قيد الإرسال"))
            default: lines.append(String(localized: "الحالة: تم الإرسال"))
            }
        }
        if let n = message.readBy?.count, n > 0 { lines.append(String(localized: "قرأها \(String(describing: n))")) }
        if let a = message.attachment { lines.append(String(localized: "الحجم: ") + ByteCountFormatter.string(fromByteCount: Int64(a.size), countStyle: .file)) }
        if message.edited == true { lines.append(String(localized: "مُعدّلة")) }
        return lines.joined(separator: "\n")
    }

    @ViewBuilder var deleteOnly: some View {
        Button("حذف", systemImage: "trash", role: .destructive) { onDelete(message) }
    }

    @ViewBuilder var menu: some View {
        if !message.text.isEmpty, message.game == nil {
            Button("نسخ", systemImage: "doc.on.doc") { UIPasteboard.general.string = message.text }
        }
        if model.canExport(peer), let u = model.localURL(message.attachment) { ShareLink(String(localized: "مشاركة"), item: u) }
        if message.attachment?.kind == .sticker, model.canExport(peer), model.localURL(message.attachment) != nil {
            Button("إضافة إلى ملصقاتي", systemImage: "face.smiling") { _ = model.addStickerFromMessage(message) }
        }
        if message.attachment?.kind == .gif, model.canExport(peer), model.localURL(message.attachment) != nil {
            Button("حفظ GIF", systemImage: "square.and.arrow.down") { _ = model.saveGifFromMessage(message, tags: []) }
        }
        if message.system != true {
            Button(message.starred == true ? String(localized: "إلغاء التمييز بنجمة") : String(localized: "تمييز بنجمة"), systemImage: message.starred == true ? "star.slash" : "star") {
                model.toggleStar(message.id, chat: peer)
            }
        }
        if message.status == .failed {
            Button("إعادة الإرسال", systemImage: "arrow.clockwise") { Task { await model.retry(cid: message.id, to: peer) } }
        }
        if model.canEdit(message) {
            Button("تعديل", systemImage: "pencil") { onEdit(message) }
        }
        if message.system != true {
            Button("معلومات", systemImage: "info.circle") { showInfo = true }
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
            let sent = String(localized: "أُرسلت إلى \(String(describing: message.sentTo ?? 0))")
            return model.settings.readReceipts && read > 0 ? sent + String(localized: " · قرأها \(String(describing: read))") : sent
        }
        if ChatID.gid(peer) != nil, message.status == .sent || message.status == .read {
            return model.settings.readReceipts && read > 0 ? String(localized: "قرأها \(String(describing: read))") : String(localized: "تم الإرسال")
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
                case .sending: Text(Image(systemName: "clock")) + Text(" جارٍ الإرسال…")   // 2.8.6: clock until sent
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
                CameraCaptureView(sendTitle: String(localized: "إرسال")) { m, caption in
                    switch m {
                    case .photo(let d): onCamera(UIImage(data: d), nil, caption)
                    case .video(let u): onCamera(nil, u, caption)
                    }
                }
            }
            // 2.8.4: UIDocumentPicker asCopy instead of fileImporter (taps did nothing on the sideloaded build)
            .sheet(isPresented: $showFiles) { DocumentPicker { u in onFile(u) }.ignoresSafeArea() }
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

/// 2.8: iMessage-style send. The new outgoing row starts where the composer field is and springs up into place
/// while the list settles; text starts slightly squashed like the field and grows into the bubble, media rises
/// and scales in. Reduce Motion: a plain fade.
struct SendFlight: ViewModifier {
    let active: Bool
    let fromY: CGFloat
    let text: Bool
    let done: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var rowY: CGFloat = 0
    @State private var landed = false

    func fly() {
        landed = false
        Task { @MainActor in
            await Task.yield()          // one frame at the composer, then fly
            withAnimation(reduceMotion ? .easeOut(duration: 0.2) : .spring(duration: 0.35, bounce: 0.18)) { landed = true }
            try? await Task.sleep(for: .milliseconds(400))
            done()
        }
    }

    func body(content: Content) -> some View {
        let flying = active && !landed
        let dy = flying && !reduceMotion && fromY > 0 && rowY > 0 ? max(0, fromY - rowY) : 0
        content
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minY } action: { rowY = $0 }
            .offset(y: dy)
            .scaleEffect(x: flying && !reduceMotion ? (text ? 1.04 : 0.6) : 1,
                         y: flying && !reduceMotion ? (text ? 0.9 : 0.6) : 1,
                         anchor: .bottomLeading)
            .opacity(flying && reduceMotion ? 0 : 1)     // 2.8.1: media is never hidden, only risen and scaled
            // 2.8.1: the row usually exists BEFORE it becomes active (the id is set in onChange after insertion),
            // so b11's onAppear-only trigger never fired and media rows stayed invisible. Trigger on both.
            .onAppear { if active { fly() } }
            .onChange(of: active) { _, on in if on { fly() } else { landed = true } }
    }
}

/// 2.8: the chevron in the lock pill nudges upward forever with a transform-only animation (no re-layout).
struct LockHintArrow: View {
    @State private var up = false
    var body: some View {
        Image(systemName: "chevron.up").font(.system(size: 16, weight: .semibold))
            .offset(y: up ? -5 : 2)
            .opacity(up ? 1 : 0.45)
            .onAppear { withAnimation(.easeInOut(duration: 0.7).repeatForever(autoreverses: true)) { up = true } }
    }
}

/// 2.8: the in-flight copy of a sent text. It starts as the composer field (glass capsule, text where the field
/// shows it, right-aligned) and its frame, shape and color animate into the real bubble, which stays hidden until then.
struct SendGhost: Equatable {
    let id: String
    let text: String
    let from: CGRect
    var to: CGRect?
    var landed = false
}

struct SendGhostView: View {
    let text: String
    let landed: Bool
    let fill: Color
    let textColor: Color
    let textSize: CGFloat

    // 2.8.1: the ghost is the final bubble from frame 0 (same font, padding, tail), so the text is visible at once
    // and there is no style swap or jump on landing. Only its frame animates.
    var body: some View {
        Text(text)
            .font(Theme.plex("Regular", textSize))
            .foregroundStyle(textColor)
            .multilineTextAlignment(.leading)
            .environment(\.layoutDirection, L10n.direction)     // Arabic text, as in the real bubble
            .padding(.horizontal, 14)
            .padding(.leading, BubbleShape.tailWidth)          // sent tail is on the physical left
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .trailing)
            .background {
                BubbleShape(tail: true, tailOnRight: false).fill(fill.gradient)
            }
            .environment(\.layoutDirection, .leftToRight)
            .clipped()
    }
}
