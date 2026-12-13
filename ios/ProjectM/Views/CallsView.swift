// Copyright © 2026 za7ef
import SwiftUI

/// «المكالمات» tab: call history and quick redial.
struct CallsView: View {
    @Environment(AppModel.self) private var model
    @State private var missedOnly = false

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
                    Menu {
                        ForEach(model.contacts.contacts, id: \.self) { c in
                            Button(model.displayName(c) + "  @" + c) { model.startCall(to: c) }
                        }
                    } label: { Image(systemName: "phone.badge.plus") }
                    .disabled(model.call != nil || model.contacts.contacts.isEmpty)
                }
                if !model.callLog.isEmpty {
                    ToolbarItem(placement: .topBarLeading) { Button("مسح", role: .destructive) { model.clearCallLog() } }
                }
            }
        }
    }
}
