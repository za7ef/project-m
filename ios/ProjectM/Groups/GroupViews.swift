// Copyright © 2026 za7ef
// 2.4: groups and broadcast lists UI, plus chat pieces shared by every chat type.
import PhotosUI
import SwiftUI

// MARK: avatars

/// Avatar for any chat: contact photo, group photo, or a list icon.
struct ChatAvatar: View {
    @Environment(AppModel.self) private var model
    let chat: String
    var size: CGFloat = 50
    var body: some View {
        if let gid = ChatID.gid(chat) {
            Avatar(name: model.chatTitle(chat), size: size, image: model.groupPhoto(gid))
                .overlay(alignment: .bottomTrailing) {
                    if model.groupPhoto(gid) == nil {
                        Image(systemName: "person.3.fill").font(.system(size: size * 0.22)).foregroundStyle(.white)
                            .padding(size * 0.06).background(Circle().fill(.black.opacity(0.25)))
                    }
                }
        } else if ChatID.listId(chat) != nil {
            Circle().fill(Theme.accent.gradient).frame(width: size, height: size)
                .overlay(Image(systemName: "megaphone.fill").font(.system(size: size * 0.4)).foregroundStyle(.white))
        } else {
            PeerAvatar(peer: chat, size: size)
        }
    }
}

// MARK: chat pieces

/// «…يكتب» bubble at the bottom of a chat.
struct TypingBubble: View {
    @Environment(AppModel.self) private var model
    @Environment(\.colorScheme) private var scheme
    let chat: String

    /// Who is typing right now (groups show the first one's avatar and the names).
    var who: [String] {
        let now = Date()
        return (model.typing[chat] ?? [:]).filter { $0.value > now }.map(\.key).sorted()
    }

    var fill: Color { model.receivedRGBA(chat)?.color ?? model.settings.receivedFill(scheme) }
    var dot: Color { (model.receivedRGBA(chat)?.textColor ?? .primary).opacity(0.55) }

    var body: some View {
        let group = ChatID.gid(chat) != nil
        HStack(alignment: .bottom, spacing: 6) {
            if group, let first = who.first { PeerAvatar(peer: first, size: 24) }
            VStack(alignment: .leading, spacing: 3) {
                if group, !who.isEmpty {
                    Text(model.typingNames(chat)).font(Theme.plex("Regular", 11)).foregroundStyle(.secondary).lineLimit(1)
                }
                // iMessage-style: a received bubble with two small "thought" circles at its tail
                TypingDots(color: dot)
                    .padding(.horizontal, 14).frame(height: 36)
                    .background(Capsule().fill(fill))
                    .background(alignment: .bottomTrailing) {
                        ZStack(alignment: .bottomTrailing) {
                            Circle().fill(fill).frame(width: 11, height: 11).offset(x: 3, y: 2)
                            Circle().fill(fill).frame(width: 6, height: 6).offset(x: 9, y: 7)
                        }
                    }
                    // drawn in screen space: the tail circles sit on the right, the received bubble's outer side
                    .environment(\.layoutDirection, .leftToRight)
            }
            Spacer(minLength: 60)
        }
        .environment(\.layoutDirection, L10n.direction)   // received side, like the bubbles
        .padding(.vertical, 4)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(group ? model.typingNames(chat) : String(localized: "يكتب"))
    }
}

/// Three dots bouncing in a staggered wave, continuously (driven by the timeline, so it never stops or jumps).
struct TypingDots: View {
    let color: Color
    var body: some View {
        TimelineView(.animation) { ctx in
            let t = ctx.date.timeIntervalSinceReferenceDate
            HStack(spacing: 5) {
                ForEach(0..<3, id: \.self) { i in
                    let phase = (t * 1.6 - Double(i) * 0.18).truncatingRemainder(dividingBy: 1)
                    // up during the first ~40% of the cycle, then rest: a smooth hop
                    let lift = phase < 0.4 ? sin(phase / 0.4 * .pi) : 0
                    Circle().fill(color).frame(width: 8, height: 8)
                        .offset(y: -4 * lift)
                        .opacity(0.55 + 0.45 * lift)
                }
            }
            .environment(\.layoutDirection, .leftToRight)
        }
    }
}

/// Shown above the composer while editing a sent message.
struct EditingBar: View {
    let message: ChatMessage
    let cancel: () -> Void
    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "pencil").foregroundStyle(Theme.accent)
            VStack(alignment: .leading, spacing: 1) {
                Text("تعديل الرسالة").font(Theme.plex("SemiBold", 13))
                Text(message.text).font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer()
            Button(action: cancel) { Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary) }
                .accessibilityLabel("إلغاء التعديل")
        }
        .padding(.horizontal, 14).padding(.vertical, 8)
        .glassEffect(.regular, in: .rect(cornerRadius: 18))
        .padding(.horizontal, 12)
    }
}

/// «حذف لدي» / «حذف لدى الجميع».
struct DeleteDialog: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var message: ChatMessage?
    let chat: String

    func body(content: Content) -> some View {
        content.confirmationDialog("حذف الرسالة؟", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } }),
                                   titleVisibility: .visible, presenting: message) { m in
            if model.canDeleteForEveryone(m, chat: chat) {
                Button("حذف لدى الجميع", role: .destructive) { Task { await model.deleteForEveryone(cid: m.id, chat: chat) } }
            }
            Button("حذف لدي", role: .destructive) { model.deleteForMe(cid: m.id, chat: chat) }
        } message: { m in
            if m.outgoing && !model.canDeleteForEveryone(m, chat: chat) && m.deleted != true {
                Text("الحذف لدى الجميع متاح خلال 48 ساعة من الإرسال.")
            }
        }
    }
}

/// Who read a message (groups and lists).
struct ReadersList: View {
    @Environment(AppModel.self) private var model
    let users: [String]
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("قرأها").font(Theme.plex("SemiBold", 14))
            ForEach(users, id: \.self) { u in
                HStack(spacing: 8) {
                    PeerAvatar(peer: u, size: 26)
                    Text(model.displayName(u)).font(Theme.plex("Regular", 14))
                }
            }
        }
        .padding()
        .frame(minWidth: 180, alignment: .leading)
    }
}

// MARK: mentions

extension AppModel {
    /// Handles that can be @mentioned in this chat (group members except us).
    func mentionables(_ chat: String) -> [String] {
        guard let gid = ChatID.gid(chat) else { return [] }
        return (groups[gid]?.members ?? []).map(\.username).filter { $0 != me }
    }
}

enum MentionText {
    /// Bolds @handles of group members (and our own handle, so mentions of us stand out).
    static func render(_ text: String, members: [String], me: String, color: Color) -> AttributedString {
        var a = AttributedString(text)
        guard !members.isEmpty, text.contains("@") else { return a }
        let names = Set(members + [me])
        var search = a.startIndex
        while let r = a[search...].range(of: "@") {
            var end = r.upperBound
            while end < a.endIndex, let ch = a.characters[end...].first, ch.isLetter || ch.isNumber || ch == "_" { end = a.characters.index(after: end) }
            let handle = String(a.characters[r.upperBound..<end]).lowercased()
            if names.contains(handle) {
                a[r.lowerBound..<end].font = Theme.plex("Bold", Theme.current.textSize)
                a[r.lowerBound..<end].underlineStyle = handle == me ? .single : nil
            }
            search = end
            if search >= a.endIndex { break }
        }
        return a
    }
}

/// Member suggestions while typing «@» in a group.
struct MentionSuggestions: View {
    @Environment(AppModel.self) private var model
    let chat: String
    @Binding var draft: String

    var query: String? {
        guard let last = draft.split(separator: " ", omittingEmptySubsequences: false).last, last.hasPrefix("@") else { return nil }
        return String(last.dropFirst()).lowercased()
    }

    var matches: [String] {
        guard let q = query else { return [] }
        return model.mentionables(chat).filter { q.isEmpty || $0.hasPrefix(q) || model.displayName($0).localizedCaseInsensitiveContains(q) }.prefix(6).map { $0 }
    }

    var body: some View {
        if !matches.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(matches, id: \.self) { u in
                        Button { insert(u) } label: {
                            HStack(spacing: 6) {
                                PeerAvatar(peer: u, size: 22)
                                Text(model.displayName(u)).font(Theme.plex("Medium", 13))
                            }
                        }
                        .buttonStyle(.glass)
                    }
                }
                .padding(.horizontal, 12)
            }
        }
    }

    func insert(_ u: String) {
        var parts = draft.split(separator: " ", omittingEmptySubsequences: false).map(String.init)
        if !parts.isEmpty { parts.removeLast() }
        parts.append("@" + u)
        draft = parts.joined(separator: " ") + " "
    }
}

// MARK: picking members

struct MemberPicker: View {
    @Environment(AppModel.self) private var model
    @Binding var selected: Set<String>
    var exclude: Set<String> = []
    var limit = GroupInfo.maxMembers - 1
    @State private var search = ""

    var candidates: [String] {
        model.contacts.contacts.filter { !exclude.contains($0) }
            .filter { search.isEmpty || $0.contains(search.lowercased()) || model.displayName($0).localizedCaseInsensitiveContains(search) }
            .sorted { model.displayName($0) < model.displayName($1) }
    }

    var body: some View {
        List {
            ForEach(candidates, id: \.self) { u in
                Button { toggle(u) } label: {
                    HStack(spacing: 12) {
                        PeerAvatar(peer: u, size: 38)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(model.displayName(u)).font(Theme.plex("SemiBold", 15)).foregroundStyle(.primary)
                            Text("@" + u).font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Image(systemName: selected.contains(u) ? "checkmark.circle.fill" : "circle")
                            .font(.system(size: 22)).foregroundStyle(selected.contains(u) ? Theme.accent : .secondary)
                    }
                }
            }
        }
        .searchable(text: $search, prompt: String(localized: "بحث"))
        .overlay {
            if model.contacts.contacts.isEmpty {
                ContentUnavailableView("لا توجد جهات اتصال", systemImage: "person.2",
                                       description: Text("يمكن إضافة جهات الاتصال المقبولة فقط."))
            }
        }
    }

    func toggle(_ u: String) {
        if selected.contains(u) { selected.remove(u) } else if selected.count < limit { selected.insert(u) }
    }
}

// MARK: new group / new list

struct NewGroupView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let onCreated: (String) -> Void
    @State private var selected: Set<String> = []
    @State private var step = 0
    @State private var name = ""
    @State private var photo: Data?
    @State private var busy = false

    var body: some View {
        NavigationStack {
            Group {
                if step == 0 {
                    MemberPicker(selected: $selected)
                } else {
                    Form {
                        // avatar alone in a clear section, so the name cell gets its own fully rounded card
                        Section {
                            HStack { Spacer(); PhotoField(photo: $photo, name: name.isEmpty ? String(localized: "م") : name); Spacer() }
                                .listRowBackground(Color.clear)
                                .listRowSeparator(.hidden)
                        }
                        Section {
                            TextField("اسم المجموعة", text: $name)
                                .onChange(of: name) { _, v in if v.count > GroupInfo.maxName { name = String(v.prefix(GroupInfo.maxName)) } }
                        } footer: { Text("الاسم والصورة مشفّران، ولا يراهما إلا الأعضاء.") }
                        Section("الأعضاء (\(selected.count))") {
                            ForEach(selected.sorted(), id: \.self) { u in Text(model.displayName(u)) }
                        }
                    }
                }
            }
            .navigationTitle(step == 0 ? String(localized: "مجموعة جديدة") : String(localized: "تفاصيل المجموعة"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(step == 0 ? String(localized: "إلغاء") : String(localized: "رجوع")) { if step == 0 { dismiss() } else { step = 0 } }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if step == 0 {
                        Button("التالي") { step = 1 }.disabled(selected.isEmpty)
                    } else if busy {
                        ProgressView()
                    } else {
                        Button("إنشاء") { create() }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
            }
        }
        .scrollEdgeEffectStyle(.soft, for: .all)
    }

    func create() {
        busy = true
        Task {
            let chat = await model.createGroup(name: name.trimmingCharacters(in: .whitespaces), photo: photo, members: selected.sorted())
            busy = false
            if let chat { onCreated(chat) }
        }
    }
}

struct NewListView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    var editing: BroadcastList? = nil
    let onDone: (String) -> Void
    @State private var selected: Set<String> = []
    @State private var name = ""

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                TextField("اسم القائمة", text: $name)
                    .padding(12).glassEffect(.regular, in: .rect(cornerRadius: 14))
                    .padding(.horizontal).padding(.top, 8)
                Text("تصل الرسالة لكل شخص في محادثته الخاصة معك، ولا يرى المستلمون بعضهم. تصل فقط لمن أضافك في جهات اتصاله.")
                    .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                    .padding(.horizontal).padding(.vertical, 6)
                MemberPicker(selected: $selected, limit: BroadcastList.maxMembers)
            }
            .navigationTitle(editing == nil ? String(localized: "رسالة جماعية جديدة") : String(localized: "تعديل القائمة"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(editing == nil ? String(localized: "إنشاء") : String(localized: "حفظ")) { save() }
                        .disabled(selected.isEmpty || name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .onAppear { if let e = editing { name = e.name; selected = Set(e.members) } }
        }
        .scrollEdgeEffectStyle(.soft, for: .all)
    }

    func save() {
        let n = name.trimmingCharacters(in: .whitespaces)
        if let e = editing { model.updateList(e.id, name: n, members: selected.sorted()); onDone(ChatID.list(e.id)) }
        else { onDone(model.createList(name: n, members: selected.sorted())) }
    }
}

/// Circle photo with pick + crop (reuses the profile cropper).
struct PhotoField: View {
    @Binding var photo: Data?
    let name: String
    @State private var showPicker = false
    @State private var item: PhotosPickerItem?
    @State private var cropping: UIImage?

    var body: some View {
        Button { showPicker = true } label: {
            Avatar(name: name, size: 96, image: photo.flatMap { UIImage(data: $0) })
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: "camera.fill").font(.system(size: 14)).foregroundStyle(.white)
                        .padding(7).background(Circle().fill(Theme.accent))
                }
        }
        .buttonStyle(.plain)
        .accessibilityLabel("صورة المجموعة")
        .photosPicker(isPresented: $showPicker, selection: $item, matching: .images)
        .onChange(of: item) { _, it in
            guard let it else { return }
            Task {
                if let d = try? await it.loadTransferable(type: Data.self), let img = UIImage(data: d) { cropping = img }
                item = nil
            }
        }
        .fullScreenCover(item: Binding(get: { cropping.map(CropItem.init) }, set: { if $0 == nil { cropping = nil } })) { c in
            CircleCropView(image: c.image) { result in
                if let result { photo = ProfileCrypto.photoData(result) }
                cropping = nil
            }
        }
    }
}

// MARK: group info

struct GroupInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let gid: String
    @State private var editing = false
    @State private var name = ""
    @State private var about = ""
    @State private var photo: Data?
    @State private var adding = false
    @State private var addSel: Set<String> = []
    @State private var confirmLeave = false
    @State private var showWallpaper = false

    var group: GroupInfo? { model.groups[gid] }
    var amAdmin: Bool { group?.isAdmin(model.me) ?? false }

    var body: some View {
        NavigationStack {
            List {
                header
                if editing { editSection }
                if amAdmin && !(group?.left ?? true) { adminSection }
                membersSection
                Section {
                    Button { showWallpaper = true } label: { Label("خلفية المحادثة", systemImage: "photo.on.rectangle.angled") }
                    // 2.10.17: this phone only, into this phone's language
                    Toggle(isOn: Binding(get: { model.chats[ChatID.group(gid)]?.autoTranslate == true },
                                         set: { model.setAutoTranslate($0, chat: ChatID.group(gid)) })) {
                        Label("ترجمة تلقائية", systemImage: "translate")
                    }
                } footer: { Text("تُترجم الرسائل الواردة بلغة أخرى إلى لغة التطبيق على جهازك فقط، ولا يُرسل شيء للطرف الآخر.") }
                if !(group?.left ?? true) {
                    Section {
                        Button("مغادرة المجموعة", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { confirmLeave = true }
                    } footer: { Text("كل الرسائل وأسماء المجموعة وصورها مشفّرة من طرف لطرف. الخادم يعرف قائمة الأعضاء فقط لتوصيل الرسائل.") }
                }
            }
            .navigationTitle("معلومات المجموعة")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("تم") { dismiss() } }
                if amAdmin && !(group?.left ?? true) {
                    ToolbarItem(placement: .confirmationAction) {
                        Button(editing ? String(localized: "حفظ") : String(localized: "تعديل")) { editing ? save() : startEdit() }
                    }
                }
            }
            .sheet(isPresented: $adding) { addSheet }
            .sheet(isPresented: $showWallpaper) { WallpaperPicker(chat: ChatID.group(gid)) }
            .confirmationDialog("مغادرة المجموعة؟", isPresented: $confirmLeave, titleVisibility: .visible) {
                Button("مغادرة", role: .destructive) { Task { await model.leaveGroup(gid); dismiss() } }
            }
        }
    }

    var header: some View {
        Section {
            VStack(spacing: 8) {
                ChatAvatar(chat: ChatID.group(gid), size: 110)
                Text(group?.name ?? "").font(Theme.plex("Bold", 22))
                Text("مجموعة · \(group?.members.count ?? 0) أعضاء").font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
                if let a = group?.about, !a.isEmpty { Text(a).font(Theme.plex("Regular", 14)).multilineTextAlignment(.center) }
            }
            .frame(maxWidth: .infinity)
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
        }
    }

    @ViewBuilder var editSection: some View {
        Section {
            HStack { Spacer(); PhotoField(photo: $photo, name: name); Spacer() }
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
        }
        Section("تعديل") {
            TextField("اسم المجموعة", text: $name)
            TextField("الوصف (اختياري)", text: $about, axis: .vertical).lineLimit(1...4)
        }
    }

    var adminSection: some View {
        Section {
            Toggle("الإرسال للمشرفين فقط", isOn: Binding(get: { group?.adminsOnly ?? false },
                                                         set: { v in Task { await model.setAdminsOnly(gid, v) } }))
            // 2.10.26: spaces on/off for the whole group (the server refuses to start one when off)
            Toggle("المجموعات الصوتية المباشرة", isOn: Binding(get: { group?.voiceOff != true }, set: { v in Task { await model.setVoiceOff(gid, !v) } }))
            Button { addSel = []; adding = true } label: { Label("إضافة أعضاء", systemImage: "person.badge.plus") }
                .disabled((group?.members.count ?? 0) >= GroupInfo.maxMembers)
        } header: { Text("المشرف") } footer: { Text("يمكن إضافة جهات الاتصال المقبولة فقط.") }
    }

    var membersSection: some View {
        Section("الأعضاء") {
            ForEach(group?.members ?? [], id: \.username) { m in
                memberRow(m)
            }
        }
    }

    @ViewBuilder func memberRow(_ m: GroupMember) -> some View {
        HStack(spacing: 12) {
            PeerAvatar(peer: m.username, size: 38)
            VStack(alignment: .leading, spacing: 1) {
                Text(m.username == model.me ? String(localized: "أنت") : model.displayName(m.username)).font(Theme.plex("SemiBold", 15))
                Text("@" + m.username).font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
            }
            Spacer()
            if m.admin {
                Text("مشرف").font(Theme.plex("Medium", 11)).foregroundStyle(Theme.accent)
                    .padding(.horizontal, 8).padding(.vertical, 3).background(Capsule().fill(Theme.accent.opacity(0.12)))
            }
        }
        .contextMenu {
            if amAdmin && m.username != model.me && !(group?.left ?? true) {
                Button(m.admin ? String(localized: "إلغاء الإشراف") : String(localized: "تعيين مشرفًا"), systemImage: "star") { Task { await model.setAdmin(gid, m.username, !m.admin) } }
                Button("إزالة من المجموعة", systemImage: "person.badge.minus", role: .destructive) { Task { await model.removeMember(gid, m.username) } }
            }
        }
    }

    var addSheet: some View {
        NavigationStack {
            MemberPicker(selected: $addSel, exclude: Set(group?.members.map(\.username) ?? []),
                         limit: GroupInfo.maxMembers - (group?.members.count ?? 0))
                .navigationTitle("إضافة أعضاء").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { adding = false } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("إضافة") { let u = addSel.sorted(); adding = false; Task { await model.addMembers(gid, u) } }.disabled(addSel.isEmpty)
                    }
                }
        }
        .scrollEdgeEffectStyle(.soft, for: .all)
    }

    func startEdit() {
        name = group?.name ?? ""; about = group?.about ?? ""; photo = group?.photo
        editing = true
    }

    func save() {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard !n.isEmpty else { return }
        let a = about.trimmingCharacters(in: .whitespacesAndNewlines)
        Task { if await model.updateGroup(gid, name: n, photo: photo, about: a.isEmpty ? nil : a) { editing = false } }
    }
}

// MARK: broadcast list info

struct ListInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let listId: String
    @State private var editing = false
    @State private var confirmDelete = false

    var list: BroadcastList? { model.lists[listId] }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(spacing: 8) {
                        ChatAvatar(chat: ChatID.list(listId), size: 90)
                        Text(list?.name ?? "").font(Theme.plex("Bold", 22))
                        Text("رسالة جماعية · \(list?.members.count ?? 0) مستلمين").font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity).listRowBackground(Color.clear).listRowSeparator(.hidden)
                }
                Section("المستلمون") {
                    ForEach(list?.members ?? [], id: \.self) { u in
                        HStack(spacing: 12) {
                            PeerAvatar(peer: u, size: 34)
                            Text(model.displayName(u))
                            if !model.isContact(u) { Spacer(); Text("لم يعد جهة اتصال").font(Theme.plex("Regular", 11)).foregroundStyle(.secondary) }
                        }
                    }
                }
                Section {
                    Button("حذف القائمة", systemImage: "trash", role: .destructive) { confirmDelete = true }
                } footer: { Text("تُرسل كل رسالة كرسالة خاصة مشفّرة لكل مستلم.") }
            }
            .navigationTitle("معلومات القائمة").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("تم") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("تعديل") { editing = true } }
            }
            .sheet(isPresented: $editing) { if let list { NewListView(editing: list) { _ in editing = false } } }
            .confirmationDialog("حذف القائمة ومحادثتها؟", isPresented: $confirmDelete, titleVisibility: .visible) {
                Button("حذف", role: .destructive) { model.deleteList(listId); dismiss() }
            }
        }
    }
}
