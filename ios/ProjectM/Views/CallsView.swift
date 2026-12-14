// Copyright © 2026 za7ef
import SwiftUI

/// «المكالمات» tab: call history and quick redial.
struct CallsView: View {
    @Environment(AppModel.self) private var model
    @State private var missedOnly = false
    @State private var showNewCall = false

    var records: [CallRecord] { missedOnly ? model.callLog.filter { $0.outcome == .missed } : model.callLog }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(records) { r in
                        HStack(spacing: 12) {
                            PeerAvatar(peer: r.peer, size: 44)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(model.displayName(r.peer)).font(Theme.plex("SemiBold", 16))
                                    .foregroundStyle(r.outcome == .missed ? .red : .primary)
                                HStack(spacing: 4) {
                                    Image(systemName: r.video ? "video.fill" : (r.outgoing ? "phone.arrow.up.right" : "phone.arrow.down.left"))
                                    Text(r.outcome == .completed ? CallView.duration(r.duration) : r.outcome.label)
                                }
                                .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary)
                            }
                            Spacer()
                            Text(r.date.formatted(.relative(presentation: .named))).font(Theme.plex("Regular", 12)).foregroundStyle(.secondary)
                            Button { model.startCall(to: r.peer, video: r.video) } label: { Image(systemName: r.video ? "video.fill" : "phone.fill") }
                                .buttonStyle(.glass)
                                .buttonBorderShape(.circle)
                                .disabled(model.call != nil || !model.isContact(r.peer))
                                .accessibilityLabel("اتصال بـ \(r.peer)")
                        }
                        .swipeActions { Button("حذف", role: .destructive) { model.deleteCall(r.id) } }
                    }
                } footer: {
                    Text("المكالمات مشفّرة من طرف لطرف. تصل المكالمات الواردة فقط أثناء فتح التطبيق، لعدم وجود إشعارات فورية.")
                }
            }
            .overlay {
                if records.isEmpty {
                    ContentUnavailableView("لا توجد مكالمات", systemImage: "phone",
                                           description: Text("اتصل بجهة اتصال من محادثتها أو من هنا. تصل المكالمات الواردة فقط أثناء فتح التطبيق."))
                }
            }
            .navigationTitle("المكالمات")
            .sheet(isPresented: $showNewCall) {
                NewCallSheet { peer, video in showNewCall = false; model.startCall(to: peer, video: video) }
                    .presentationDetents([.large])
            }
            .onAppear { model.markCallsSeen() }
            .toolbar {
                ToolbarItem(placement: .principal) {
                    Picker("", selection: $missedOnly) {
                        Text("الكل").tag(false)
                        Text("الفائتة").tag(true)
                    }
                    .pickerStyle(.segmented).frame(width: 180)
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showNewCall = true } label: { Image(systemName: "phone.badge.plus") }
                        .accessibilityLabel("مكالمة جديدة")
                    .disabled(model.call != nil || model.contacts.contacts.isEmpty)
                }
                if !model.callLog.isEmpty {
                    ToolbarItem(placement: .topBarLeading) { Button("مسح", role: .destructive) { model.clearCallLog() } }
                }
            }
        }
    }
}


/// «+» in Calls: a sheet with a searchable contact list; each row has voice and video call buttons (like WhatsApp).
struct NewCallSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let onCall: (String, Bool) -> Void
    @State private var query = ""

    var people: [String] {
        let q = query.trimmingCharacters(in: .whitespaces)
        return model.contacts.contacts
            .filter { q.isEmpty || $0.localizedCaseInsensitiveContains(q) || model.displayName($0).localizedCaseInsensitiveContains(q) }
            .sorted { model.displayName($0).localizedLowercase < model.displayName($1).localizedLowercase }
    }

    var body: some View {
        NavigationStack {
            List {
                if people.isEmpty { Text("لا نتائج").foregroundStyle(.secondary) }
                ForEach(people, id: \.self) { u in
                    HStack(spacing: 12) {
                        PeerAvatar(peer: u, size: 40)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(model.displayName(u)).font(Theme.plex("SemiBold", 16)).lineLimit(1)
                            Text("@" + u).font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).lineLimit(1)
                        }
                        Spacer()
                        Button { onCall(u, false) } label: { Image(systemName: "phone.fill").font(.title3).frame(width: 40, height: 40) }
                            .buttonStyle(.borderless).accessibilityLabel("مكالمة صوتية")
                        Button { onCall(u, true) } label: { Image(systemName: "video.fill").font(.title3).frame(width: 40, height: 40) }
                            .buttonStyle(.borderless).accessibilityLabel("مكالمة فيديو")
                    }
                    .foregroundStyle(Theme.accent)
                }
            }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: String(localized: "بحث"))
            .navigationTitle("مكالمة جديدة")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("إلغاء") { dismiss() } } }
        }
    }
}
