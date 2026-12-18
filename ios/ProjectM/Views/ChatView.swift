// Copyright © 2026 za7ef
import AVFoundation
import CoreLocation
import Photos
import PhotosUI
import SwiftUI
import UIKit
import UniformTypeIdentifiers

struct ChatView: View {
    @Environment(AppModel.self) private var model
    let peer: String
    @State private var draft = ""
    @State private var showSafety = false
    @State private var showSpaceStart = false      // 2.10.26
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
    // 2.10.6: kept and prepared, so the press/release taps fire without the generator's spin-up delay
    @State private var pressHaptic = UIImpactFeedbackGenerator(style: .medium)
    @State private var releaseHaptic = UIImpactFeedbackGenerator(style: .light)
    @State private var lockedRecording = false
    @State private var trashing = false
    static let trashDistance: CGFloat = 120
    static let lockDistance: CGFloat = 60
    @State private var pressStart: Date?      // 2.8: touch-down time; a release within 0.25 s means «tap» → locked
    @AppStorage("sendOriginalMedia") private var sendOriginal = false
    // 2.4
    @State private var editing: ChatMessage?
    @State private var replying: ReplyRef?         // 2.10.17 «رد»
    @State private var forwarding: ChatMessage?    // 2.10.17 «إعادة توجيه»
    @State private var sentGuard: (text: String, at: Date)?   // 2.10.19 dictation
    @State private var memberInfo: MemberRef?       // 2.10.18 tap on a member's avatar
    @Environment(\.layoutDirection) private var chatDir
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
    // 2.10.6 fix: once the reader touches the list, the opening auto-pin stops for good (it used to jump back down)
    @State private var userScrolled = false
    @State private var composerH: CGFloat = 60
    @State private var bottomProxy: ScrollViewProxy?   // 2.10.11: scroll-down via ScrollViewReader
    @State private var dragging = false
    @State private var atBottom = true
    // 2.10.6: «N رسالة غير مقروءة» bar (fixed when the chat opens) and the scroll-to-bottom button's badge
    @State private var firstUnreadID: String?
    @State private var unreadAtOpen = 0
    @State private var newWhileUp = 0
    // 2.10.8: the scroll-down button is hidden by default; it shows only while scrolling DOWN far from the bottom
    // (or when a new message arrives up there) and hides 2 s after the scrolling stops, or at once at the bottom
    @State private var showDown = false
    @State private var downHide: Task<Void, Never>?
    @State private var editingPick: EditorItem?   // 2.7: a single picked photo/video opens the editor
    // 2.10.6 (iMessage): picked photos/videos wait in the composer; tap = editor, ✕ = remove, send = all (album when 2+)
    @State private var staged: [StagedMedia] = []
    @State private var jelly = JellyScroll()   // 2.10.6: iMessage springy rows while scrolling (own observable, the chat body never re-renders per frame)
    @State private var editingStaged: StagedMedia?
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

    /// 2.10.31: true while this group's voice room is shown docked above the composer
    var dockedRoom: Bool {
        guard let c = model.call, c.minimized else { return false }
        if let g = gid { return c.gid == g }
        return false
    }

    var body: some View {
        messageScroller
            .safeAreaInset(edge: .bottom) {
                // 2.10.6: the scroll-to-bottom button floats just above the composer
                bottomBar
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { composerH = $0 }   // 2.10.12
                    .animation(.smooth(duration: 0.3), value: dockedRoom)
            }
            // 2.10.31: the docked voice room bar came or went: stay pinned to the newest message
            .onChange(of: dockedRoom) { _, _ in if atBottom { withAnimation(.smooth(duration: 0.3)) { scrollToNewest() } } }
            .onAppear { model.visibleChat = peer }
            .onDisappear { if model.visibleChat == peer { model.visibleChat = nil } }
            // 2.10.11: the button is an overlay of the list itself (sits in the safe area, just above the composer),
            // not offset 52 pt outside the composer's inset, where the list could take the touch
            .overlay(alignment: .bottomTrailing) {
                scrollDownButton.padding(.bottom, composerH + 10).zIndex(100)   // 2.10.12: above the composer (the overlay doesn't include the inset; the keyboard it does)
                    .animation(.smooth(duration: 0.25), value: showDown && !atBottom)
            }
            .overlay { ghostLayer }
            .background(TabBarSync())   // 2.10.14: hide/show the system tab bar alongside the push/pop (swipe-back too)
            .navigationBarTitleDisplayMode(.inline)
            // 2.10.14: the tab bar is hidden by the tab that pushed the chat (ChatListView/ContactsView), in sync
            // with the transition; a modifier here re-showed it only after the pop finished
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
            .sheet(item: $forwarding) { m in ForwardSheet(message: m) }
            .sheet(item: $memberInfo) { r in ContactInfoView(peer: r.id, onSearch: {}).scrollEdgeEffectStyle(.soft, for: .all) }
            .background { TranslationRunner(chat: peer) }
            .overlay(alignment: .top) { if let t = model.toast { ToastHUD(text: t) } }
            .animation(.smooth(duration: 0.25), value: model.toast)
            .fullScreenCover(item: $editingStaged) { st in
                MediaEditor(media: st.media, sendTitle: String(localized: "تم"), onRetake: { editingStaged = nil }) { result, caption in
                    editingStaged = nil
                    if !caption.isEmpty { draft = caption }
                    if let i = staged.firstIndex(where: { $0.id == st.id }) {
                        Task { let n = await StagedMedia.make(result, id: st.id); if let i2 = staged.firstIndex(where: { $0.id == st.id }), let n { staged[i2] = n } }
                        _ = i
                    }
                }
            }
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
            .onAppear {
                // 2.10.6: remember where the unread messages start before opening marks them read
                let msgs = conversation.messages
                let unread = msgs.filter { !$0.outgoing && $0.status == .received && $0.system != true && $0.call == nil }
                if firstUnreadID == nil, let f = unread.first {
                    firstUnreadID = f.id; unreadAtOpen = unread.count
                }
                model.open(peer: peer)
            }

            .onDisappear {
                if model.activePeer == peer { model.activePeer = nil; model.watchPresence(nil) }
            }
    }

    // MARK: body parts (split up to keep the type checker fast)

    var messageScroller: some View {
        ScrollViewReader { proxy in
            ScrollView {
                messageStack
            }
            .onAppear { bottomProxy = proxy }
        }
        // short chats fill from the top (alignment only matters when the content is shorter than the screen)
        .defaultScrollAnchor(.top, for: .alignment)
        .defaultScrollAnchor(.bottom, for: .sizeChanges)
        .scrollPosition($scrollPos)
        .scrollDismissesKeyboard(.interactively)
        .scrollEdgeEffectStyle(.soft, for: .all)   // soft fade under the header and the composer
        // 2.10.16: the system's top edge effect only attaches once the push/pop has finished (it popped in at the
        // end of the transition). Our own progressive blur is part of the chat itself, so it slides in with it.
        .scrollEdgeEffectHidden(true, for: .top)
        .overlay(alignment: .top) { HeaderBlur() }
        // 2.8: the first date capsule starts below the header's blur instead of under it
        .contentMargins(.top, 18, for: .scrollContent)
        // 2.7: messages load after the view appears, so pinning waits for real content. The list stays hidden
        // until the first pin (or briefly, for an empty chat), so the chat never shows at the top first.
        .opacity(pinnedOnce ? 1 : 0)
        // 2.10.8: scroll direction for the scroll-down button (state is written only when it changes)
        .onScrollGeometryChange(for: DownProbe.self) { g in
            DownProbe(y: (g.contentOffset.y / 4).rounded() * 4,
                      // 2.10.8: "far" = about 1.5 screens up (at least 900 pt); the 300 pt at-bottom/auto-follow threshold is separate
                      far: g.contentSize.height + g.contentInsets.bottom - (g.contentOffset.y + g.containerSize.height) > max(900, 1.5 * g.containerSize.height))
        } action: { old, new in
            guard pinnedOnce else { return }
            if !new.far { hideDown() }
            else if new.y > old.y { flashDown() }                  // moving toward the newest messages
            else if new.y < old.y, showDown, newWhileUp == 0 { hideDown() }   // back toward older ones
        }
        .onScrollGeometryChange(for: ScrollMetrics.self) { g in
            ScrollMetrics(content: g.contentSize.height, container: g.containerSize.height,
                                                    // 2.10.7: real distance from the bottom (bottom inset included); the button needs > 300 pt
                          nearBottom: g.contentSize.height + g.contentInsets.bottom - (g.contentOffset.y + g.containerSize.height) < 300)
        } action: { _, m in
            atBottom = m.nearBottom
            if atBottom { hideDown() }
            if atBottom && newWhileUp > 0 { newWhileUp = 0 }
            guard !conversation.messages.isEmpty, m.content > 0 else { return }
            // until settled (and later while the reader is at the bottom), any height change re-pins instantly:
            // LazyVStack estimates, images, map snapshots and voice bubbles all change heights after layout
            if !dragging && ((!userScrolled && (settling || !pinnedOnce)) || (atBottom && pinnedOnce)) { jumpToBottom() }
            if !pinnedOnce && !userScrolled {
                Task { @MainActor in
                    await Task.yield()
                    if userScrolled { pinnedOnce = true; settling = false; return }
                    jumpToBottom()
                    // 2.10.6: open at the first unread message (its bar at the top) instead of the very bottom
                    if let id = firstUnreadID, unreadAtOpen > 0 {
                        settling = false
                        scrollPos.scrollTo(id: id, anchor: .top)
                        pinnedOnce = true
                        try? await Task.sleep(for: .milliseconds(150))
                        if !userScrolled { scrollPos.scrollTo(id: id, anchor: .top) }   // again once the lazy rows have real heights
                        return
                    }
                    pinnedOnce = true
                    try? await Task.sleep(for: .milliseconds(1200))
                    settling = false
                }
            }
        }
        .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y } action: { old, new in
            if !reduceMotion && pinnedOnce { jelly.push(new - old) }
        }
        .onScrollPhaseChange { _, phase in
            // a finger on the list cancels every pending opening pin; only new messages at the bottom follow after this
            dragging = phase == .interacting || phase == .tracking
            if dragging { userScrolled = true; settling = false; if !pinnedOnce { pinnedOnce = true } }
        }
        .task { pressHaptic.prepare(); releaseHaptic.prepare(); await recorder.prewarm() }   // 2.8: mic permission + a prepared recorder before the first press
        .task {
            // empty chat: nothing to pin, just show it
            try? await Task.sleep(for: .milliseconds(400))
            if conversation.messages.isEmpty { pinnedOnce = true; settling = false }
        }
        .onChange(of: conversation.messages.count) { old, new in
            guard new > old, pinnedOnce else { return }
            let mine = conversation.messages.last?.outgoing ?? false
            if !atBottom && !mine && !settling { newWhileUp += new - old; flashDown() }   // 2.10.6: badge on the scroll-down button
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
            if settling && !userScrolled { jumpToBottom() }
            else if atBottom || mine { withAnimation(.smooth) { scrollToNewest() } }
        }
        // 2.10.6: animated backgrounds get a push when the keyboard shows/hides (up on show), a soft one on open
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in BackgroundMotion.shared.kick(1, push: 0.10) }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in BackgroundMotion.shared.kick(0.8, push: -0.07) }
        .onAppear { BackgroundMotion.shared.kick(0.6) }
        .onChange(of: conversation.messages.count) { o, n in if n > o { BackgroundMotion.shared.kick(0.35) } }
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
                if atBottom { withAnimation(.smooth) { scrollToNewest() } }
            }
        }
    }

    /// Instant, no animation. `scrollTo(edge:)` uses the real content end, so it works with lazy rows
    /// (scrollTo(id:) landed short on estimated heights). A short chat has nowhere to scroll, so it stays at the top.
    func jumpToBottom() {
        var t = Transaction()
        t.disablesAnimations = true
        withTransaction(t) { scrollPos.scrollTo(edge: .bottom) }   // pinning keeps the proven edge path
    }

    static let bottomAnchorID = "bottom-anchor"

    /// 2.10.11: the concrete cause of the dead button: `ScrollPosition.scrollTo(id:)` only resolves views inside a
    /// `.scrollTargetLayout()`, which this list doesn't have, so the 2.10.10 id path was a no-op; and once the user
    /// had scrolled by hand, `scrollTo(edge: .bottom)` wrote the value it already held. ScrollViewReader's proxy
    /// works with any `.id` in the tree, including an unrealized lazy row, so the button goes through it now.
    func scrollToNewest() {
        if let p = bottomProxy { p.scrollTo(Self.bottomAnchorID, anchor: .bottom) }
        else { scrollPos.scrollTo(edge: .bottom) }
    }

    var messageStack: some View {
        let messages = conversation.messages
        let lastOutgoing = messages.lastIndex(where: { $0.outgoing && $0.call == nil })
        return LazyVStack(spacing: 4) {
            // only in a new/empty chat; gone once the first message is sent or received
            if messages.isEmpty { encryptionCapsule }
            if conversation.keyChanged && isDirect { KeyChangedCard(peer: peer) }
            ForEach(Array(messages.enumerated()), id: \.element.id) { i, m in
                messageRow(i, m, messages: messages, lastOutgoing: lastOutgoing)
                    .modifier(JellyRow(jelly: jelly))
            }
            if model.isTyping(peer) {
                TypingBubble(chat: peer)
                    .id("typing")
                    .transition(.scale(scale: 0.6, anchor: .bottomTrailing).combined(with: .opacity))
            }
            // 2.10.11: a fixed bottom anchor (last child, outside every group) for the scroll-down button
            Color.clear.frame(height: 1).id(Self.bottomAnchorID)
        }
        .animation(.spring(duration: 0.35, bounce: 0.25), value: model.isTyping(peer))
        .padding(.horizontal, 12)
        .animation(.smooth(duration: 0.3), value: messages.count)
    }

    /// 2.10.6: nil = not part of an album; [] = a later member (drawn by the first); [..] = the whole run (2+).
    func albumRun(_ i: Int, _ messages: [ChatMessage]) -> [ChatMessage]? {
        func key(_ m: ChatMessage) -> String? {
            guard m.deleted != true, let a = m.attachment, a.kind == .image || a.kind == .video, let al = a.album else { return nil }
            return al + (m.outgoing ? "o" : "i") + (m.sender ?? "")
        }
        guard let k = key(messages[i]) else { return nil }
        if i > 0, key(messages[i - 1]) == k { return [] }
        var run = [messages[i]]
        var j = i + 1
        while j < messages.count, key(messages[j]) == k { run.append(messages[j]); j += 1 }
        return run.count > 1 ? run : nil
    }

    @ViewBuilder
    func messageRow(_ i: Int, _ m: ChatMessage, messages: [ChatMessage], lastOutgoing: Int?) -> some View {
        // exactly ONE view per message: a LazyVStack row whose child count changes (date header, status line
        // moving to the new last message on send) crashes the lazy layout on iOS 26
        let prev: ChatMessage? = i > 0 && i - 1 < messages.count ? messages[i - 1] : nil
        let next: ChatMessage? = i + 1 < messages.count ? messages[i + 1] : nil
        // 2.10.7: a group also ends before a date header, a call bubble or a system line (the tail went missing there)
        let last = next == nil || next?.outgoing != m.outgoing || next?.sender != m.sender || next?.system == true || next?.call != nil
            || (next.map { $0.date.timeIntervalSince(m.date) > 3600 } ?? false)
        let first = prev == nil || prev?.outgoing != m.outgoing || prev?.sender != m.sender || prev?.system == true || prev?.call != nil
        VStack(spacing: 4) {
            if m.id == firstUnreadID && unreadAtOpen > 0 {
                UnreadBar(count: unreadAtOpen)
            }
            if prev == nil || m.date.timeIntervalSince(prev?.date ?? m.date) > 3600 {
                Text(m.date.formatted(date: .abbreviated, time: .shortened))
                    .font(Theme.plex("Medium", 12)).foregroundStyle(.secondary).padding(.top, 10)
            }
            if let run = albumRun(i, messages) {
                // 2.10.6: photos sent together = one iMessage-style stack on the first row; the others are empty rows
                if run.isEmpty { Color.clear.frame(height: 0) }
                else {
                    // 2.10.18: group avatar lane (avatar only when the next message is from someone else)
                    let nx: ChatMessage? = i + run.count < messages.count ? messages[i + run.count] : nil
                    GroupAvatarLane(member: gid != nil && !m.outgoing ? m.sender : nil,
                                    show: nx == nil || nx?.outgoing == true || nx?.sender != m.sender || nx?.system == true,
                                    dir: chatDir, onTap: { memberInfo = MemberRef(id: $0) }) {
                        PhotoStackRow(items: run, peer: peer)
                    }
                }
            } else {
            GroupAvatarLane(member: gid != nil && !m.outgoing && m.system != true && m.call == nil ? m.sender : nil, show: last, dir: chatDir,
                            onTap: { memberInfo = MemberRef(id: $0) }) {
            BubbleRow(message: m, tail: last, peer: peer, showSender: gid != nil && first && !m.outgoing,
                      highlight: searching ? query : "", current: searching && currentHit == m.id,
                      onEdit: { editing = $0; replying = nil; draft = $0.text; focused = true }, onDelete: { deleting = $0 },
                      onReply: { replying = model.replyRef(for: $0, chat: peer); editing = nil; focused = true },
                      onForward: { forwarding = $0 },
                      onBubbleFrame: ghost?.id == m.id ? { r in ghostTarget(r) } : nil)
            }
                .opacity(ghost?.id == m.id ? 0 : 1)       // the real row shows once the ghost lands on it
                // 2.8.1: text rows are animated by the ghost only (b11 also offset the row, so the ghost's target moved = landing jump)
                .modifier(SendFlight(active: flyingID == m.id && !flyingText, fromY: fieldTop, text: flyingText) {
                    if flyingID == m.id { flyingID = nil }
                })
            }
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
        } else if let old = ghost?.to, abs(old.minX - r.minX) > 1 || abs(old.minY - r.minY) > 1 || abs(old.width - r.width) > 1 {
            // 2.10.6: ignore sub-point layout jitter; each retarget restarted the spring and caused a visible hitch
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
                if editing == nil, let r = replying { ReplyBar(ref: r) { replying = nil } }
                if gid != nil { MentionSuggestions(chat: peer, draft: $draft) }
                // 2.10.31: this group's voice room sits docked right above the composer (part of the inset, so the
                // last message stays above both); it leaves with a smooth collapse when the room ends
                if let c = model.call, let g = gid, c.gid == g, c.minimized {
                    SpaceMiniBar(call: c, docked: true)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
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
        if isDirect, let c = model.call, c.gid == nil, !c.multi, c.peer == peer, !c.isIncoming {
            // 2.10.34: in a call with this person: the pill turns yellow (voice) / green (video) and blinks; tap returns
            InCallPill(video: CallFloat.showsVideo(c)) { withAnimation(.smooth) { c.minimized = false } }
        } else if isDirect && model.isContact(peer) {
            HStack(spacing: 2) {
                // 2.8: video call next to the voice call, like WhatsApp
                Button { model.startCall(to: peer, video: true) } label: { Image(systemName: "video.fill") }
                    .accessibilityLabel("مكالمة فيديو")
                Button { model.startCall(to: peer) } label: { Image(systemName: "phone.fill") }
                    .accessibilityLabel("اتصال صوتي")
            }
            .disabled(model.call != nil || !model.connected)
        } else if let gid = ChatID.gid(peer), let g = model.groups[gid], !g.left, g.voiceOff != true {
            // 2.10.26: start or join the group's space
            let live = model.voiceChats[gid]?.live == true
            if live && model.call?.gid != gid {
                // 2.10.32: a live voice group we're not in: a gently pulsing red «LIVE» pill; tap joins as a listener
                LivePill { model.joinVoiceChat(gid) }
                    .disabled(model.call != nil || !model.connected)
            } else {
            Button {
                if let c = model.call, c.gid == gid { c.minimized = false } else { showSpaceStart = true }
            } label: { Image(systemName: live ? "waveform.circle.fill" : "waveform") }
            .tint(live ? Color.green : nil)
            .accessibilityLabel("مجموعة صوتية مباشرة")
            .disabled((model.call != nil && model.call?.gid != gid) || !model.connected)
            .confirmationDialog(live ? "مجموعة صوتية مباشرة الآن" : "ابدأ مجموعة صوتية مباشرة في هذه المجموعة", isPresented: $showSpaceStart, titleVisibility: .visible) {
                Button(live ? "انضمام" : "بدء مجموعة صوتية مباشرة") { model.joinVoiceChat(gid) }
            } message: { Text("يدخل الأعضاء مستمعين، ويطلبون الكلام والمضيف يوافق. بدون رنين.") }
            }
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
        return conversation.messages.filter { $0.system != true && $0.call == nil && $0.deleted != true && $0.text.localizedCaseInsensitiveContains(q) }.map(\.id)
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
        let empty = draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && (staged.isEmpty || editing != nil)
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
                    .font(.system(size: 19, weight: .semibold))
                    .frame(width: 42, height: 42)   // 2.10.7: same diameter as the field (iMessage iOS 26: 42 pt)
            }
            .glassEffect(.regular.interactive(), in: .circle)
            .accessibilityLabel("إرفاق")
            .disabled(preparing || recorder.recording)
            .environment(\.layoutDirection, L10n.direction)   // the menu itself stays Arabic RTL

            HStack(alignment: .bottom, spacing: 8) {
                // 2.7: the field always stays in the hierarchy (and keeps focus, so the keyboard stays up like WhatsApp);
                // while recording it is only hidden and the strip is laid over it, inside the same bar
                VStack(alignment: .leading, spacing: 4) {
                    if !staged.isEmpty && editing == nil {
                        stagedStrip
                        // 2.10.16 (iMessage): a hairline between the media and the caption field
                        Rectangle().fill(.primary.opacity(0.18)).frame(height: 1 / UIScreen.main.scale)
                            .padding(.horizontal, 8).padding(.vertical, 4)
                    }
                    composerField
                }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    // the field and the staged strip follow the app's language direction (the phone's language unless
                    // one is chosen in the app): Arabic → strip from the right, English → from the left
                    .environment(\.layoutDirection, L10n.direction)
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .padding(.leading, 22)          // room for the sticker button (physical left, the field's trailing end in Arabic)
                    .padding(.trailing, 30)         // 2.10.6: room for the in-field mic / send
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
                                    .frame(width: 32, height: 42).contentShape(.rect)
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
                                .padding(.trailing, 36)
                                .frame(maxWidth: .infinity, minHeight: 42, maxHeight: 42)
                                .transition(.opacity)
                        }
                    }
                    .overlay(alignment: .bottomTrailing) {
                        ZStack {
                // 2.10.6 (iMessage iOS 26): mic and send live INSIDE the field at its trailing end; the mic morphs into the send circle
                        // send (when there is text)
                        Button { submit() } label: {
                            Image(systemName: editing == nil ? "arrow.up.circle.fill" : "checkmark.circle.fill")
                                .font(.system(size: 29))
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
                        Image(systemName: recorder.recording ? "mic.circle.fill" : "mic")   // idle: the app's own mic glyph, bare and subtle, no circle
                            .font(.system(size: recorder.recording ? 30 : 19, weight: .medium))
                            .foregroundStyle(recorder.recording ? (cancelRecording ? Color.secondary : Color.red) : Color.secondary.opacity(0.75))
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
                                        pressHaptic.impactOccurred()   // 2.10.6: prepared generator, no first-use delay
                                        releaseHaptic.prepare()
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
                    .frame(width: 34, height: 34)
                    .animation(.smooth(duration: 0.2), value: empty)
                        .padding(.trailing, 4).padding(.bottom, 4)
                    }
                    .frame(minHeight: 42)   // 2.10.7: measured from iMessage (128 px / 3 on a 1206 px screen)
                    .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { fieldFrame = $0; fieldTop = $0.minY }
                    .glassEffect(.regular.interactive(), in: .rect(cornerRadius: 21))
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
            TextField(fieldPlaceholder, text: $draft)
                .submitLabel(.send)
                .onSubmit { submit() }
                .focused($focused)
                .onChange(of: draft) { _, t in dictationGuard(t); if !t.isEmpty { model.userTyping(in: peer) } }
        } else {
            TextField(fieldPlaceholder, text: $draft, axis: .vertical)
                .lineLimit(1...6)
                .focused($focused)
                .onChange(of: draft) { _, t in dictationGuard(t); if !t.isEmpty { model.userTyping(in: peer) } }
        }
    }

    /// 2.10.19: keyboard dictation keeps its text as marked (provisional) text; clearing the binding on send is
    /// overwritten when dictation finalizes. On send the marked text is committed and dropped from the real text view,
    /// and for 1.5 s any write that is only (part of) the sent text is cleared again.
    func dictationGuard(_ t: String) {
        guard let s = sentGuard, Date().timeIntervalSince(s.at) < 1.5 else { return }
        let v = t.trimmingCharacters(in: .whitespacesAndNewlines)
        if !v.isEmpty, v == s.text || (v.count >= max(3, s.text.count / 2) && s.text.contains(v)) {   // never a fresh short typing
            pmToolsLog("dictation: dropped late write after send (\(v.count) chars)")
            draft = ""
            ComposerField.clear()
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
        if editing == nil && !staged.isEmpty { sendStaged(); return }
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        let link = linkPreview.flatMap { $0.url == previewURL ? $0 : nil }
        sentGuard = (text, Date())
        ComposerField.clear()          // 2.10.19: end dictation's marked text in the real field too
        draft = ""
        DispatchQueue.main.async { if draft.trimmingCharacters(in: .whitespacesAndNewlines) == text { draft = ""; ComposerField.clear() } }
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
            let r = replying; replying = nil
            Task { await model.send(text, to: peer, cid: cid, link: link, reply: r) }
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
            _ = await recorder.finish(cancel: true)
            trashing = false; cancelRecording = false; lockedRecording = false
            resetDrag()
        }
    }

    func finishRecording() {
        let cancel = cancelRecording
        cancelRecording = false
        lockedRecording = false
        guard recorder.recording else { return }
        // 2.10.6: haptic and UI first; stopping, file read and send happen off the touch path
        if !cancel { releaseHaptic.impactOccurred() }
        let chat = peer
        Task {
            guard let res = await recorder.finish(cancel: cancel) else { return }
            guard let data = res.data, !data.isEmpty else {
                model.lastError = String(localized: "تعذّر حفظ الرسالة الصوتية.")
                return
            }
            await model.sendAttachment(data, res.meta, to: chat)
        }
    }

    /// Takes the typed text as the caption, like iMessage.
    func takeCaption() -> String {
        let c = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        draft = ""
        return c
    }

    func sendPicked(_ items: [PhotosPickerItem]) {
        guard !items.isEmpty else { return }
        // 2.10.6 (iMessage): picked photos/videos go into the composer as thumbnails, not straight to the editor;
        // GIFs still go byte-for-byte right away (the editor would flatten them)
        preparing = true
        Task {
            defer { preparing = false; pickedItems = [] }
            for item in items {
                if item.supportedContentTypes.contains(where: { $0.conforms(to: .gif) }),
                   let d = try? await item.loadTransferable(type: Data.self), GifTools.isGif(d) {
                    await model.sendGif(d, ref: nil, to: peer); continue
                }
                var media: CapturedMedia?
                if item.supportedContentTypes.contains(where: { $0.conforms(to: .movie) }) {
                    if let m = try? await item.loadTransferable(type: PickedMovie.self) { media = .video(m.url) }
                } else if let d = try? await item.loadTransferable(type: Data.self) { media = .photo(d) }
                // 2.10.6: a Live Photo keeps its paired video (sent as a second encrypted blob)
                var live: URL?
                if case .photo = media, item.supportedContentTypes.contains(where: { $0.conforms(to: .livePhoto) }),
                   let lp = try? await item.loadTransferable(type: PHLivePhoto.self) {
                    live = await LivePhotoTools.pairedVideo(lp)
                }
                pmCallLog.info("send photo: loaded \(media == nil ? "nil" : "ok")")
                if let media, var s = await StagedMedia.make(media) {
                    pmCallLog.info("send photo: staged")
                    s.liveVideo = live
                    withAnimation(.spring(duration: 0.3)) { staged.append(s) }
                } else { model.lastError = String(localized: "تعذّر تجهيز أحد الملفات.") }
            }
            focused = true
            pmCallLog.info("send photo: picker done")
        }
    }

    /// 2.10.16 WhatsApp-style: every bubble appears right away (in order), the composer clears, no hourglass;
    /// preparing and uploading run after, one item at a time, each with its own ring (cancel → retry).
    func sendStaged() {
        let items = staged
        withAnimation(.spring(duration: 0.3)) { staged = [] }
        let original = sendOriginal
        var caption = takeCaption()
        let album: String? = items.count > 1 ? UUID().uuidString : nil
        var cids: [String] = []
        for it in items {
            cids.append(model.placeOutgoing(it, caption: caption, album: album, original: original, to: peer))
            caption = ""   // caption goes on the first item only
        }
        let chat = peer
        Task { for cid in cids { await model.finishOutgoing(cid: cid, to: chat) } }
    }

    /// Thumbnails above the text field, inside the same glass box (horizontal scroll); ✕ removes, tap edits.
    /// 2.10.16: with media staged the field asks for a caption (iMessage)
    var fieldPlaceholder: String {
        !staged.isEmpty && editing == nil ? String(localized: "إضافة تعليق أو إرسال") : String(localized: "رسالة مشفّرة")
    }

    var stagedStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(staged) { s in
                    ZStack(alignment: .topTrailing) {
                        Button { editingStaged = s } label: {
                            ZStack {
                                if let t = s.thumb { Image(uiImage: t).resizable().scaledToFill() } else { Rectangle().fill(.quaternary) }
                                if s.isVideo {
                                    Image(systemName: "play.fill").font(.system(size: 12)).foregroundStyle(.white)
                                        .frame(width: 28, height: 28).background(.black.opacity(0.45), in: Circle())
                                }
                            }
                            .frame(width: 88, height: 110)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(s.isVideo ? String(localized: "تعديل الفيديو") : String(localized: "تعديل الصورة"))
                        Button {
                            withAnimation(.spring(duration: 0.3)) { staged.removeAll { $0.id == s.id } }
                        } label: {
                            Image(systemName: "xmark").font(.system(size: 10, weight: .bold)).foregroundStyle(.white)
                                .frame(width: 22, height: 22).background(.black.opacity(0.6), in: Circle())
                        }
                        .buttonStyle(.plain)
                        .padding(5)
                        .accessibilityLabel(String(localized: "إزالة"))
                    }
                    .transition(.scale.combined(with: .opacity))
                }
            }
            .padding(.top, 2)
        }
        .frame(height: 112)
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
                .offset(x: progress * -36)
                .opacity(trashing ? 0.0 : 1.0 - Double(progress) * 0.5)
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
        // 2.10.6: iMessage-soft corners (continuous / squircle-like: the curve starts further out and eases in,
        // no visible joint), and the iMessage tail that grows out of the side and melts into the bottom edge
        let s = min(18 * 1.28, body.height / 2, body.width / 2)   // where each corner curve starts
        let c = s * 0.2                                           // control points close to the corner = soft, not circular
        var p = Path()
        let minX = tailOnRight ? body.minX : rect.maxX - body.maxX + rect.minX
        let maxX = minX + body.width
        let minY = body.minY, maxY = body.maxY
        func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { tailOnRight ? CGPoint(x: x, y: y) : CGPoint(x: rect.minX + rect.maxX - x, y: y) }
        func corner(_ from: CGPoint, _ k: CGPoint, _ to: CGPoint) {
            // from/to are `s` away from the corner k; controls sit `c` away from it on each edge
            let c1 = CGPoint(x: k.x + (from.x - k.x) * c / s, y: k.y + (from.y - k.y) * c / s)
            let c2 = CGPoint(x: k.x + (to.x - k.x) * c / s, y: k.y + (to.y - k.y) * c / s)
            p.addCurve(to: pt(to.x, to.y), control1: pt(c1.x, c1.y), control2: pt(c2.x, c2.y))
        }

        p.move(to: pt(minX + s, minY))
        p.addLine(to: pt(maxX - s, minY))
        corner(CGPoint(x: maxX - s, y: minY), CGPoint(x: maxX, y: minY), CGPoint(x: maxX, y: minY + s))
        if tail && body.height >= 28 {
            p.addLine(to: pt(maxX, maxY - 11))
            p.addCurve(to: pt(maxX + w, maxY), control1: pt(maxX, maxY - 1), control2: pt(maxX + w, maxY))
            p.addCurve(to: pt(maxX - 7, maxY - 4), control1: pt(maxX + w - 4, maxY + 0.5), control2: pt(maxX - 3.5, maxY - 1))
            p.addCurve(to: pt(maxX - 16, maxY), control1: pt(maxX - 11, maxY), control2: pt(maxX - 16, maxY))
        } else {
            p.addLine(to: pt(maxX, maxY - s))
            corner(CGPoint(x: maxX, y: maxY - s), CGPoint(x: maxX, y: maxY), CGPoint(x: maxX - s, y: maxY))
        }
        p.addLine(to: pt(minX + s, maxY))
        corner(CGPoint(x: minX + s, y: maxY), CGPoint(x: minX, y: maxY), CGPoint(x: minX, y: maxY - s))
        p.addLine(to: pt(minX, minY + s))
        corner(CGPoint(x: minX, y: minY + s), CGPoint(x: minX, y: minY), CGPoint(x: minX + s, y: minY))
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
    var onReply: (ChatMessage) -> Void = { _ in }      // 2.10.17
    var onForward: (ChatMessage) -> Void = { _ in }
    var onBubbleFrame: ((CGRect) -> Void)? = nil       // 2.8 send ghost target
    /// 2.10.6: the bubble's frame for the long-press menu, kept in a plain box (not @State): writing it on every
    /// scroll frame used to re-render every visible row each frame (attributed text, mentions, links), which made
    /// sending and scrolling stutter. It is only read when the menu opens.
    @State private var frameBox = BubbleFrameBox()
    var bubbleFrame: CGRect { frameBox.rect }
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
        return model.receivedRGBA(peer)?.textColor ?? (glassIncoming ? .white : .primary)
    }
    /// 2.10.6: incoming bubbles are iMessage glass (blurred, ~45 % dark-gray tint) unless a custom color is set.
    var glassIncoming: Bool { !message.outgoing && model.receivedRGBA(peer) == nil && model.settings.receivedColor == nil }

    /// 2.10.6: the preview shown in the bubble, if any (never in a restricted chat).
    var shownLink: LinkPreview? {
        guard let lp = message.link, model.chats[peer]?.restricted != true else { return nil }
        return lp
    }

    /// 2.10.6: like WhatsApp, the previewed URL is hidden from the text when its card is shown
    /// (copy and forward still use the full message text).
    var displayText: String {
        // 2.10.17: on-device translation replaces the text until «تمت الترجمة» is tapped
        if let t = message.translation, message.showOriginal != true { return t }
        guard let lp = shownLink, let r = message.text.range(of: lp.url) else { return message.text }
        var t = message.text; t.removeSubrange(r)
        return t.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// 2.10.6: links are blue and underlined — light blue on dark bubbles (white text), deep blue on light ones.
    var linkColor: Color {
        let lightText: Bool
        if message.outgoing { lightText = model.sentRGBA(peer).textColor == .white }
        else if let c = model.receivedRGBA(peer) { lightText = c.textColor == .white }
        else { lightText = scheme == .dark }
        return lightText ? Color(red: 0x8F / 255, green: 0xD3 / 255, blue: 1) : Color(red: 0x0A / 255, green: 0x5F / 255, blue: 0xD0 / 255)
    }

    /// Search matches get a yellow mark; the current one stronger.
    var bodyText: AttributedString {
        let shown = displayText
        var a = MentionText.render(shown, members: model.mentionables(peer), me: model.me, color: textColor)
        // 2.10.4: tappable links (the system opens the app that handles them, or Safari)
        var at = a.startIndex
        for u in LinkPreview.urls(in: shown) {
            guard let url = URL(string: u), let r = a[at...].range(of: u) else { continue }
            a[r].link = url; a[r].foregroundColor = linkColor; a[r].underlineStyle = .single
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
    /// 2.10.6 WhatsApp style: photos/videos and link previews fill the bubble edge to edge (the bubble shape clips them).
    var isFlushMedia: Bool {
        guard message.deleted != true, message.game == nil, message.statusRef == nil else { return false }
        if let k = message.attachment?.kind { return k == .image || k == .video }
        return shownLink != nil
    }
    var timeText: String { message.date.formatted(date: .omitted, time: .shortened) }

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
            // 2.10.17
            if message.forwarded == true, message.deleted != true {
                Label("تمت إعادة التوجيه", systemImage: "arrowshape.turn.up.right")
                    .font(Theme.plex("Regular", 11)).foregroundStyle(textColor.opacity(0.6))
                    .padding(.horizontal, 14).padding(.top, 7)
            }
            if let r = message.reply, message.deleted != true {
                ReplyQuote(ref: r, color: textColor).padding(.horizontal, 6).padding(.top, 6)
            }
            if message.translation != nil, message.deleted != true, message.attachment == nil {
                TranslatedTag(original: message.showOriginal == true, color: textColor, outgoing: message.outgoing) { model.toggleOriginal(message.id, chat: peer) }
                    .padding(.horizontal, 14).padding(.top, 7).padding(.bottom, -6)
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
                AttachmentContent(message: message, peer: peer, flush: isFlushMedia).padding(isSticker || isFlushMedia ? 0 : 3)
                if message.attachment?.kind == .voice, let t = message.transcript { TranscriptView(text: t, color: textColor) }
            } else {
                // 2.10.4: the sender's link preview (never shown in a restricted chat)
                let shown = displayText
                if let lp = shownLink {
                    // 2.10.6: the preview sits flush at the top of the bubble, like WhatsApp
                    LinkPreviewCard(preview: lp, color: textColor, flush: true).padding(.top, showSender ? 2 : 0)
                }
                if !shown.isEmpty {
                    Text(bodyText)
                        .font(Theme.plex("Regular", model.settings.textSize))
                        .foregroundStyle(textColor)
                        .padding(.horizontal, 14).padding(.top, shownLink != nil ? 7 : (showSender ? 0 : 9))
                        .padding(.bottom, shownLink != nil ? 0 : (message.edited == true ? 2 : 9))
                }
                if shownLink != nil {
                    Text(timeText).font(Theme.plex("Regular", 11)).foregroundStyle(textColor.opacity(0.65))
                        .frame(maxWidth: .infinity, alignment: .trailing)
                        .padding(.horizontal, 12).padding(.top, 2).padding(.bottom, 6)
                }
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
        if let r = message.call {
            CallLogBubble(record: r, peer: peer)
        } else if message.system == true {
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
            .padding(tailOnRight ? .trailing : .leading, isSticker ? 0 : BubbleShape.tailWidth)   // 2.10.7: flush media keeps the tail strip too
            .background {
                if !isSticker {
                    if glassIncoming {
                        // iOS 26 iMessage: the wallpaper shows through, blurred, under a soft gray tint
                        ZStack {
                            // 2.10.7: lighter and really see-through (the dark material + dark tint read as solid gray)
                            // 2.10.7: values sampled from iMessage over a dark wallpaper (bubble ≈ 0.55 × background + 30/255):
                            // a 45 % layer of gray 0.26 over a light blur, so dark areas brighten and bright ones darken,
                            // plus a faint 1 pt lighter rim
                            BubbleShape(tail: tail, tailOnRight: tailOnRight).fill(.ultraThinMaterial).opacity(0.6)
                            BubbleShape(tail: tail, tailOnRight: tailOnRight).fill(Color(white: 0.26).opacity(0.45))
                            BubbleShape(tail: tail, tailOnRight: tailOnRight).stroke(Color.white.opacity(0.1), lineWidth: 1)
                        }
                    } else {
                        BubbleShape(tail: tail, tailOnRight: tailOnRight)
                            .fill(fill)   // 2.10.7: flat solid like iMessage (no .gradient sheen, no transparency)
                    }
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
                    frameBox.rect = f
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
        // 2.10.17 (WhatsApp order): رد، إعادة توجيه، نسخ، ترجمة، تحويل إلى نص
        if message.system != true, message.deleted != true, message.game == nil, message.call == nil, model.canSend(in: peer) {
            Button("رد", systemImage: "arrowshape.turn.up.left") { onReply(message) }
        }
        if message.system != true, message.deleted != true, message.game == nil, message.call == nil,
           !message.text.isEmpty || model.localURL(message.attachment) != nil || message.attachment?.kind == .location {
            Button("إعادة توجيه", systemImage: "arrowshape.turn.up.right") { onForward(message) }
        }
        if !message.text.isEmpty, message.game == nil {
            Button("نسخ", systemImage: "doc.on.doc") { UIPasteboard.general.string = message.text }
        }
        if !message.text.isEmpty, message.game == nil, message.deleted != true, message.system != true {
            if message.translation == nil {
                if model.canTranslate(message) { Button("ترجمة", systemImage: "translate") { model.requestTranslation(message, chat: peer, manual: true) } }
            } else {
                Button(message.showOriginal == true ? String(localized: "عرض الترجمة") : String(localized: "عرض الأصل"), systemImage: "translate") {
                    model.toggleOriginal(message.id, chat: peer)
                }
            }
        }
        if message.attachment?.kind == .voice, message.deleted != true, message.transcript == nil {
            Button("تحويل إلى نص", systemImage: "text.quote") { model.transcribe(message, chat: peer) }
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
struct DownProbe: Equatable { var y: CGFloat; var far: Bool }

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
    @State private var yBox = BubbleFrameBox()

    func fly() {
        landed = false
        rowY = yBox.rect.origin.y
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
            // 2.10.6: only while this row flies (every row wrote this on every scroll frame = whole-list re-renders)
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minY } action: { y in
                yBox.rect.origin.y = y                            // always tracked, never invalidates
                if active && !landed && y != rowY { rowY = y }    // state only while flying
            }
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
                BubbleShape(tail: true, tailOnRight: false).fill(fill)
            }
            .environment(\.layoutDirection, .leftToRight)
            .clipped()
    }
}

/// 2.10.6: a non-observed holder, so frame writes never invalidate the row.
final class BubbleFrameBox { var rect: CGRect = .zero }

// MARK: 2.10.6 call bubbles, unread bar, scroll-to-bottom

extension ChatView {
    /// show the scroll-down button and (re)start its 2 s auto-hide
    func flashDown() {
        if !showDown { showDown = true }
        downHide?.cancel()
        downHide = Task { @MainActor in
            try? await Task.sleep(for: .seconds(2))
            if !Task.isCancelled { showDown = false }
        }
    }
    func hideDown() {
        downHide?.cancel(); downHide = nil
        if showDown { showDown = false }
    }

    @ViewBuilder var scrollDownButton: some View {
        if pinnedOnce && showDown && !atBottom && !searching {
            Button {
                pmCallLog.info("down tapped (proxy: \(bottomProxy != nil), atBottom: \(atBottom), dragging: \(dragging))")
                newWhileUp = 0
                hideDown()
                userScrolled = true; dragging = false      // an explicit tap always scrolls, whatever the pin guards say
                withAnimation(.smooth) { scrollToNewest() }
                // a second, instant pass once lazy rows near the end have real heights
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
                    if !atBottom { pmCallLog.info("down: second pass"); scrollToNewest() }
                }
            } label: {
                Image(systemName: "chevron.down").font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(.primary)
                    .frame(width: 40, height: 40)
                    .glassEffect(.regular.interactive(), in: .circle)
                    .contentShape(Circle())
                    .overlay(alignment: .top) {
                        if newWhileUp > 0 {
                            Text(newWhileUp > 99 ? "99+" : "\(newWhileUp)")
                                .font(Theme.plex("SemiBold", 11)).foregroundStyle(.white)
                                .padding(.horizontal, 5).frame(minWidth: 18, minHeight: 18)
                                .background(Theme.accent, in: Capsule())
                                .offset(y: -9)
                        }
                    }
            }
            .buttonStyle(.plain)
            .accessibilityLabel(String(localized: "الانتقال إلى آخر رسالة"))
            .padding(.horizontal, 12)
            .transition(.scale.combined(with: .opacity))
        }
    }
}

/// «N رسالة غير مقروءة» above the first unread message, like WhatsApp.
struct UnreadBar: View {
    let count: Int
    var body: some View {
        Text(count == 1 ? String(localized: "رسالة واحدة غير مقروءة") : String(localized: "\(count) رسالة غير مقروءة"))
            .font(Theme.plex("Medium", 12)).foregroundStyle(.secondary)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 5)
            .background(.ultraThinMaterial)
            .padding(.vertical, 6)
    }
}

/// A call in the chat: icon, «مكالمة صوتية/فيديو», the outcome or duration, the time. Tap = call back, same type.
struct CallLogBubble: View {
    let record: CallRecord
    let peer: String
    @Environment(AppModel.self) private var model

    /// Red like WhatsApp: a call to us that wasn't picked up, or any call that failed to connect.
    var missed: Bool { record.outcome == .failed || (!record.outgoing && record.outcome != .completed) }

    var subtitle: String {
        switch record.outcome {
        case .completed:
            let s = Int(record.duration.rounded())
            return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
        case .failed: return String(localized: "فشل الاتصال")
        case .busy where record.outgoing: return String(localized: "مشغول")
        default: return record.outgoing ? String(localized: "لم يتم الرد عليها") : String(localized: "لم يتم الرد")
        }
    }

    var body: some View {
        HStack {
            if !record.outgoing { Spacer(minLength: 60) }
            Button {
                model.startCall(to: peer, video: record.video)
            } label: {
                HStack(spacing: 10) {
                    ZStack(alignment: .bottomTrailing) {
                        Image(systemName: record.video ? "video.fill" : "phone.fill")
                            .font(.system(size: 15))
                            .foregroundStyle(missed ? Color.red : Theme.accent)
                            .frame(width: 34, height: 34)
                            .background((missed ? Color.red : Theme.accent).opacity(0.15), in: Circle())
                        Image(systemName: record.outgoing ? "arrow.up.right" : "arrow.down.left")
                            .font(.system(size: 9, weight: .bold))
                            .foregroundStyle(missed ? Color.red : Color.green)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(record.video ? String(localized: "مكالمة فيديو") : String(localized: "مكالمة صوتية"))
                            .font(Theme.plex("SemiBold", 14)).foregroundStyle(.primary)
                        Text(subtitle).font(Theme.plex("Regular", 12)).foregroundStyle(missed ? Color.red : Color.secondary)
                    }
                    Spacer(minLength: 12)
                    Text(record.date.formatted(date: .omitted, time: .shortened))
                        .font(Theme.plex("Regular", 11)).foregroundStyle(.secondary)
                }
                .environment(\.layoutDirection, L10n.direction)
                .padding(.horizontal, 12).padding(.vertical, 9)
                .frame(width: 240)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18))
            }
            .buttonStyle(.plain)
            .disabled(model.call != nil)
            .accessibilityHint(String(localized: "اضغط لمعاودة الاتصال"))
            if record.outgoing { Spacer(minLength: 60) }
        }
        .environment(\.layoutDirection, .leftToRight)   // physical side like the bubbles: sent left, received right
        .padding(.horizontal, 10)
        .padding(.vertical, 3)
    }
}

// MARK: 2.10.6 iMessage-style photo stack

struct PhotoStackRow: View {
    let items: [ChatMessage]
    let peer: String
    @Environment(AppModel.self) private var model
    @State private var top = 0               // 4+: which photo is on top
    @State private var drag: CGFloat = 0
    @State private var fly: (index: Int, x: CGFloat)?   // 2.12: the card being tucked behind / pulled out from behind
    @State private var gallery: Int?

    /// position in the deck: 0 = top, n-1 = very back
    func slot(_ i: Int) -> Int { (i - top + n) % n }
    /// 2.12: one card's place in the deck (kept out of the view builder so the type checker stays fast)
    func deckPose(_ i: Int, dir: CGFloat) -> (x: CGFloat, y: CGFloat, angle: Double, scale: CGFloat, z: Double) {
        let s: Int = slot(i)
        var extra: CGFloat = 0
        if i == top { extra += drag }
        if let f = fly, f.index == i { extra += f.x }
        let d: CGFloat = CGFloat(min(s, 3))
        let sign: Double = s % 2 == 0 ? -1 : 1
        let base: Double = s == 0 ? 0 : Double(d) * 4 * sign
        let angle: Double = base + Double(extra / 14)
        let x: CGFloat = d * 6 * dir + extra
        let y: CGFloat = -4 * d - abs(extra) * 0.06
        return (x, y, angle, 1 - d * 0.035, Double(n - s))
    }
    /// the cards drawn: top 4 plus whichever card is flying
    var deckIndices: [Int] { (0..<n).filter { slot($0) < 4 || $0 == fly?.index } }

    /// forward: the top card is thrown to the side, then tucks in behind the deck.
    /// back: the last card slides out from behind on the swipe side, then lands on top.
    func throwCard(forward: Bool, from x: CGFloat, side: CGFloat) {
        let i = forward ? top : (top - 1 + n) % n
        let out = side * 185
        var t = Transaction(); t.disablesAnimations = true
        withTransaction(t) { fly = (i, forward ? x : 0); drag = 0 }
        withAnimation(.interpolatingSpring(stiffness: 320, damping: 26)) { fly = (i, out) } completion: {
            // midpoint: the z-order swaps here (the card's slot changes), then everything springs into place
            withAnimation(.interpolatingSpring(stiffness: 170, damping: 21)) {
                top = forward ? (top + 1) % n : i
                fly = (i, 0)
            } completion: { fly = nil }
        }
    }

    var outgoing: Bool { items.first?.outgoing ?? false }
    var n: Int { items.count }
    var caption: String { items.first(where: { !$0.text.isEmpty })?.text ?? "" }
    /// 2.10.16: the album's combined upload progress (done items count as 1), nil when nothing is uploading
    var albumProgress: Double? {
        let ps = items.map { model.transfer[$0.id] }
        guard ps.contains(where: { $0 != nil }) else { return nil }
        return ps.reduce(0.0) { $0 + ($1 ?? (1)) } / Double(max(1, ps.count))
    }

    func image(_ m: ChatMessage) -> UIImage? {
        if m.attachment?.kind == .image, let u = model.localURL(m.attachment), let i = UIImage(contentsOfFile: u.path) { return i }
        return m.attachment?.thumb.flatMap(UIImage.init(data:))
    }

    func card(_ m: ChatMessage, w: CGFloat, h: CGFloat) -> some View {
        ZStack {
            if let img = image(m) { Image(uiImage: img).resizable().scaledToFill().tiltParallax() } else { Rectangle().fill(.quaternary) }
            if let lu = model.liveURL(m.attachment) { LiveMotionOverlay(id: m.id, url: lu) }
            if m.attachment?.kind == .video {
                Image(systemName: "play.fill").font(.system(size: 16)).foregroundStyle(.white)
                    .frame(width: 38, height: 38).background(.black.opacity(0.4), in: Circle())
            }
        }
        .frame(width: w, height: h)
        .clipShape(RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(.white.opacity(0.9), lineWidth: 1.5))
        .shadow(color: .black.opacity(0.3), radius: 6, y: 3)
        .task { if model.localURL(m.attachment) == nil { await model.downloadAttachment(cid: m.id, peer: peer) } }
    }

    /// Like iMessage: 2 = two tilted cards side by side, 3 = a fan, 4+ = a stack you flick through.
    @ViewBuilder var stack: some View {
        let dir: CGFloat = outgoing ? -1 : 1   // fan toward the screen's middle
        switch n {
        case 2:
            ZStack {
                card(items[0], w: 150, h: 195).rotationEffect(.degrees(-6)).offset(x: -42)
                card(items[1], w: 150, h: 195).rotationEffect(.degrees(6)).offset(x: 42, y: 6)
            }
            .frame(width: 250, height: 220)
            .onTapGesture { gallery = 0 }
        case 3:
            ZStack {
                card(items[0], w: 132, h: 175).rotationEffect(.degrees(-10)).offset(x: -58, y: 10)
                card(items[2], w: 132, h: 175).rotationEffect(.degrees(10)).offset(x: 58, y: 10)
                card(items[1], w: 140, h: 185)
            }
            .frame(width: 270, height: 215)
            .onTapGesture { gallery = 1 }
        default:
            // 2.12: iMessage-style physical deck. The top card follows the finger (rotation tied to offset);
            // on release it is thrown out, swaps z-order at the midpoint and springs back tucked behind the deck
            // with the deck's tilt, while the remaining cards step forward. Swiping the other way reverses it.
            ZStack {
                ForEach(deckIndices, id: \.self) { i in
                    let p = deckPose(i, dir: dir)
                    card(items[i], w: 200, h: 250)
                        .scaleEffect(p.scale)
                        .rotationEffect(.degrees(p.angle))
                        .offset(x: p.x, y: p.y)
                        .zIndex(p.z)
                }
            }
            .frame(width: 240, height: 280)
            .overlay(alignment: .topTrailing) {
                Text("\(top + 1)/\(n)").font(Theme.plex("SemiBold", 12)).foregroundStyle(.white)
                    .padding(.horizontal, 8).padding(.vertical, 3).background(.black.opacity(0.45), in: Capsule())
                    .padding(14)
            }
            .contentShape(.rect)
            .gesture(DragGesture(minimumDistance: 12)
                .onChanged { if fly == nil { drag = $0.translation.width } }
                .onEnded { v in
                    guard fly == nil else { return }
                    // velocity-based throw: distance or the predicted end (fast flick) decides
                    let flick = abs(v.translation.width) > 70 || abs(v.predictedEndTranslation.width) > 180
                    guard flick else { withAnimation(.interpolatingSpring(stiffness: 260, damping: 22)) { drag = 0 }; return }
                    throwCard(forward: v.translation.width < 0, from: drag, side: v.translation.width < 0 ? -1 : 1)
                })
            .onTapGesture { gallery = top }
        }
    }

    var body: some View {
        HStack {
            if !outgoing { Spacer(minLength: 40) }
            VStack(alignment: outgoing ? .leading : .trailing, spacing: 6) {
                stack
                    .overlay {   // 2.10.16: one combined upload ring for the album (tap = stop all); retry if any failed
                        if outgoing, let p = albumProgress {
                            Button { items.forEach { model.cancelTransfer($0.id) } } label: { UploadRing(progress: p) }.buttonStyle(.plain)
                        } else if outgoing, items.contains(where: { $0.status == .failed }) {
                            Button { Task { for m in items where m.status == .failed { await model.retry(cid: m.id, to: peer) } } } label: {
                                UploadRing(icon: "arrow.clockwise")
                            }.buttonStyle(.plain)
                        }
                    }
                if !caption.isEmpty {
                    Text(caption).font(Theme.plex("Regular", model.settings.textSize))
                        .padding(.horizontal, 14).padding(.vertical, 9)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18))
                        .environment(\.layoutDirection, L10n.direction)
                }
            }
            .contextMenu {
                if items.allSatisfy({ model.canDeleteForEveryone($0, chat: peer) }) {
                    Button("حذف الصور لدى الجميع", systemImage: "trash", role: .destructive) {
                        Task { for m in items { await model.deleteForEveryone(cid: m.id, chat: peer) } }
                    }
                }
                Button("حذف الصور لدي", systemImage: "trash", role: .destructive) { for m in items { model.deleteForMe(cid: m.id, chat: peer) } }
            }
            if outgoing { Spacer(minLength: 40) }
        }
        .environment(\.layoutDirection, .leftToRight)   // physical sides like the bubbles: sent left, received right
        .padding(.vertical, 6)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(String(localized: "\(n) صور"))
        .fullScreenCover(item: Binding(get: { gallery.map(GalleryStart.init) }, set: { gallery = $0?.index })) { g in
            PhotoGallery(items: items, peer: peer, start: g.index)
        }
    }
}

struct GalleryStart: Identifiable { let index: Int; var id: Int { index } }

/// All photos of a stack, swipe through (each page is the normal viewer with zoom, save and share).
struct PhotoGallery: View {
    let items: [ChatMessage]
    let peer: String
    @State var start: Int
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        TabView(selection: $start) {
            ForEach(Array(items.enumerated()), id: \.element.id) { i, old in
                // 2.12: the items were copied when the gallery opened; read the live message so a finished
                // download (new localFile) shows up instead of spinning forever
                let m = model.chats[peer]?.messages.first(where: { $0.id == old.id }) ?? old
                Group {
                    if let u = model.localURL(m.attachment) {
                        MediaViewer(url: u, isVideo: m.attachment?.kind == .video, allowExport: model.canExport(peer), paged: items.count > 1)
                    } else {
                        GalleryLoadingPage(m: m, peer: peer)
                    }
                }
                .tag(i)
            }
        }
        .tabViewStyle(.page(indexDisplayMode: .always))
        .background(Color.black.ignoresSafeArea())
        // 2.12: swipe-down closes on every page (also while loading); loaded pages carry the viewer's own Close/Save/Share
        .offset(y: pull)
        .simultaneousGesture(DragGesture(minimumDistance: 20)
            .onChanged { v in if v.translation.height > abs(v.translation.width) { pull = max(0, v.translation.height) } }
            .onEnded { v in
                if v.translation.height > 120 || v.predictedEndTranslation.height > 300 { dismiss() }
                else { withAnimation(.interpolatingSpring(stiffness: 300, damping: 26)) { pull = 0 } }
            })
    }
    @State private var pull: CGFloat = 0
}

/// 2.12: a gallery page whose file is not on the device yet. The download is started here (not only by the stack card),
/// restarted if paging cancelled it, gives up after 45 s with a retry button, and never blocks touches.
struct GalleryLoadingPage: View {
    let m: ChatMessage          // live copy from the model (re-passed on every update)
    let peer: String
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var timedOut = false
    @State private var attempt = 0

    var failed: Bool { timedOut || m.attachment?.failed == true }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let t = m.attachment?.thumb.flatMap(UIImage.init(data:)) { Image(uiImage: t).resizable().scaledToFit().blur(radius: 8) }
            if failed {
                VStack(spacing: 12) {
                    Image(systemName: "exclamationmark.triangle").font(.system(size: 28)).foregroundStyle(.white)
                    Text("تعذّر تحميل الصورة.").foregroundStyle(.white)
                    Button("إعادة المحاولة") {
                        timedOut = false
                        model.updateMessage(m.id, peer) { $0.attachment?.failed = nil }
                        attempt += 1
                    }
                    .buttonStyle(.borderedProminent)
                }
            } else {
                ProgressView().controlSize(.large).tint(.white).allowsHitTesting(false)
            }
        }
        // same place as the viewer's Close button, so a loading page can always be left
        .overlay(alignment: .topLeading) {
            Button { dismiss() } label: {
                Image(systemName: "xmark").font(.system(size: 16, weight: .semibold)).foregroundStyle(.white)
                    .frame(width: 36, height: 36).glassEffect(.regular.interactive(), in: Circle())
            }
            .buttonStyle(.plain).padding(.leading, 12).padding(.top, 8)
            .accessibilityLabel(String(localized: "إغلاق"))
        }

        .task(id: attempt) {
            timedOut = false
            let load = Task { await model.downloadAttachment(cid: m.id, peer: peer) }
            // re-kick every few seconds in case another download of the same file was cancelled while paging
            for _ in 0..<15 {
                try? await Task.sleep(for: .seconds(3))
                if Task.isCancelled { load.cancel(); return }
                if model.localURL(m.attachment) != nil || m.attachment?.failed == true { return }
                if !model.downloading.contains(m.id) { await model.downloadAttachment(cid: m.id, peer: peer) }
            }
            if model.localURL(m.attachment) == nil { timedOut = true }
        }
    }
}

/// 2.10.6: a photo/video waiting in the composer, with its thumbnail.
struct StagedMedia: Identifiable {
    let id: String
    let media: CapturedMedia
    let thumb: UIImage?
    var liveVideo: URL? = nil      // 2.10.6: Live Photo motion (dropped when the photo is edited)
    var isVideo: Bool { if case .video = media { return true }; return false }

    static func make(_ m: CapturedMedia, id: String = UUID().uuidString) async -> StagedMedia? {
        switch m {
        case .photo(let d):
            let t = await Task.detached { UIImage(data: d)?.preparingThumbnail(of: CGSize(width: 220, height: 280)) }.value
            return t == nil ? nil : StagedMedia(id: id, media: m, thumb: t)
        case .video(let u):
            let g = AVAssetImageGenerator(asset: AVURLAsset(url: u))
            g.appliesPreferredTrackTransform = true
            g.maximumSize = CGSize(width: 300, height: 300)
            let cg = try? await g.image(at: .zero).image
            return StagedMedia(id: id, media: m, thumb: cg.map { UIImage(cgImage: $0) })
        }
    }
}

/// 2.10.6: iMessage-style "jelly" rows. Each scroll delta kicks a damped spring (driven by a display link only while
/// moving, idle otherwise); rows are shifted against the motion by an amount that grows with their distance from the
/// middle of the screen, so the list stretches apart and squeezes back together and then settles.
/// Cost per frame: only the JellyRow modifiers of the visible rows re-evaluate (a single offset in visualEffect,
/// GPU-side); the chat body and the bubble views themselves are not rebuilt.
@Observable @MainActor
final class JellyScroll: NSObject {
    var lag: CGFloat = 0
    @ObservationIgnored private var vel: CGFloat = 0
    @ObservationIgnored private var link: CADisplayLink?
    @ObservationIgnored private var last: CFTimeInterval = 0

    func push(_ delta: CGFloat) {
        guard abs(delta) < 400 else { return }          // programmatic jumps (pin to bottom) don't wobble
        lag = max(-18, min(18, lag - delta * 0.22))
        if link == nil {
            let l = CADisplayLink(target: self, selector: #selector(step))
            l.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
            l.add(to: .main, forMode: .common)
            link = l; last = 0
        }
    }

    @objc private func step(_ l: CADisplayLink) {
        let dt = last == 0 ? 1.0 / 120 : min(1.0 / 30, l.timestamp - last)
        last = l.timestamp
        // stiffness 260, damping 22: ~0.3 s settle with a tiny overshoot
        let a = -260 * lag - 22 * vel
        vel += a * dt
        let next = lag + vel * dt
        if abs(next) < 0.05 && abs(vel) < 0.5 {
            lag = 0; vel = 0
            l.invalidate(); link = nil
        } else { lag = next }
    }
}

struct JellyRow: ViewModifier {
    let jelly: JellyScroll
    func body(content: Content) -> some View {
        let lag = jelly.lag
        content.visualEffect { c, proxy in
            let h = proxy.bounds(of: .scrollView)?.height ?? 800
            let y = proxy.frame(in: .scrollView).midY
            let k = min(1, abs(y - h / 2) / max(1, h / 2))   // far from the middle (the finger) = more lag
            return c.offset(y: lag * (0.25 + 0.75 * k))
        }
    }
}

/// 2.10.6: Live Photo helpers.
enum LivePhotoTools {
    /// Writes the paired video of a picked Live Photo to a temp file (≤ ~30 MB), nil when there is none.
    static func pairedVideo(_ lp: PHLivePhoto) async -> URL? {
        guard let res = PHAssetResource.assetResources(for: lp).first(where: { $0.type == .pairedVideo }) else { return nil }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".mov")
        let opts = PHAssetResourceRequestOptions(); opts.isNetworkAccessAllowed = true
        do {
            try await PHAssetResourceManager.default().writeData(for: res, toFile: url, options: opts)
            let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
            if size > 30_000_000 { try? FileManager.default.removeItem(at: url); return nil }
            return url
        } catch { return nil }
    }
}

/// 2.10.14: SwiftUI applies tab bar visibility only after a navigation transition commits (known bug, SO 79562576,
/// 79528760, 77153626). This drives UITabBarController directly, inside the transition's own animation; a cancelled
/// swipe-back puts it back. SwiftUI's later update then finds the bar already in the right state.
struct TabBarSync: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> Controller { Controller() }
    func updateUIViewController(_ c: Controller, context: Context) {}

    final class Controller: UIViewController {
        override func loadView() { view = UIView(); view.isUserInteractionEnabled = false }

        private func set(_ hidden: Bool) {
            guard let tbc = tabBarController ?? parent?.tabBarController ?? navigationController?.tabBarController else { return }
            guard tbc.isTabBarHidden != hidden else { return }
            let nav = navigationController ?? parent?.navigationController
            if let tc = nav?.transitionCoordinator ?? transitionCoordinator {
                tc.animate(alongsideTransition: { _ in tbc.setTabBarHidden(hidden, animated: false) },
                           completion: { ctx in if ctx.isCancelled { tbc.setTabBarHidden(!hidden, animated: false) } })
            } else {
                tbc.setTabBarHidden(hidden, animated: true)
            }
        }

        override func viewWillAppear(_ animated: Bool) { super.viewWillAppear(animated); set(true) }
        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            // only when the chat is leaving the stack (back / swipe-back), not when something is pushed over it
            let nav = navigationController ?? parent?.navigationController
            let host = nav?.viewControllers.first { vc in vc === self || self.isDescendant(of: vc) }
            if host == nil { set(false) }   // during a pop the stack no longer contains the chat
        }
        private func isDescendant(of vc: UIViewController) -> Bool {
            var p: UIViewController? = parent
            while let c = p { if c === vc { return true }; p = c.parent }
            return false
        }
    }
}


/// 2.10.16: progressive (gradient) blur under the header: a material faded out by a gradient mask, drawn under
/// the status bar and the navigation bar. Always present, never animated in.
struct HeaderBlur: View {
    var height: CGFloat = 70
    var body: some View {
        GeometryReader { g in
            let h = g.safeAreaInsets.top + height
            Rectangle().fill(.ultraThinMaterial)
                .mask(LinearGradient(stops: [.init(color: .black, location: 0), .init(color: .black, location: 0.45),
                                             .init(color: .black.opacity(0.6), location: 0.7), .init(color: .clear, location: 1)],
                                     startPoint: .top, endPoint: .bottom))
                .frame(height: h)
                .offset(y: -g.safeAreaInsets.top)
                .transaction { $0.animation = nil }
        }
        .frame(height: height)
        .allowsHitTesting(false)
    }
}
