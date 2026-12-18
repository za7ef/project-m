// Copyright © 2026 za7ef
import SwiftUI

/// Contacts: add by username, incoming requests (accept / reject / block), sent requests, blocked users.
/// Only accepted contacts can message each other; the server enforces it.
struct ContactsView: View {
    @Environment(AppModel.self) private var model
    @State private var search = ""
    @State private var error: String?
    @State private var sentTo: String?
    @State private var confirmBlock: String?
    private var blockTitle: String { let n = confirmBlock ?? ""; return String(localized: "حظر \(n)؟") }

    /// A leading @ is accepted: «@deathgun» and «deathgun» search the same user.
    var query: String {
        let q = search.trimmingCharacters(in: .whitespaces).lowercased()
        return q.hasPrefix("@") ? String(q.dropFirst()) : q
    }
    var queryValid: Bool { query.range(of: "^[a-z0-9_]{3,24}$", options: .regularExpression) != nil }
    @State private var showMyQR = false   // 2.10.20
    var c: ContactsState { model.contacts }

    @State private var tabBarHidden = false   // 2.10.14

    var body: some View {
        NavigationStack {
            List {
                if !query.isEmpty { addSection }

                if !c.incoming.isEmpty {
                    Section("طلبات واردة") {
                        ForEach(c.incoming, id: \.self) { u in
                            HStack(spacing: 12) {
                                // before accepting, only the @username is known
                                Avatar(name: u, size: 40)
                                Text("@" + u).font(Theme.plex("SemiBold", 16))
                                Spacer()
                                GlassEffectContainer {
                                    HStack(spacing: 8) {
                                        Button("رفض") { act(.reject, u) }.buttonStyle(.glass)
                                        Button("قبول") { act(.accept, u) }.buttonStyle(.glassProminent)
                                    }
                                }
                            }
                            .swipeActions(edge: .trailing) {
                                Button(role: .destructive) { confirmBlock = u } label: { Label("حظر", systemImage: "hand.raised.fill") }
                            }
                        }
                    }
                }

                Section("جهات الاتصال") {
                    ForEach(filtered(c.contacts), id: \.self) { u in
                        NavigationLink(value: u) {
                            HStack(spacing: 12) {
                                PeerAvatar(peer: u, size: 40)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(model.displayName(u)).font(Theme.plex("SemiBold", 16))
                                    Text("@" + u + (model.status(u).map { " · " + $0 } ?? ""))
                                        .font(Theme.plex("Regular", 12)).foregroundStyle(.secondary).lineLimit(1)
                                }
                            }
                        }
                        .swipeActions(edge: .trailing) {
                            Button(role: .destructive) { act(.remove, u) } label: { Label("إزالة", systemImage: "person.badge.minus") }
                            Button { confirmBlock = u } label: { Label("حظر", systemImage: "hand.raised.fill") }.tint(.orange)
                        }
                    }
                    if c.contacts.isEmpty {
                        Text("ابحث باسم المستخدم في الأعلى لإرسال طلب إضافة.")
                            .font(Theme.plex("Regular", 14)).foregroundStyle(.secondary)
                    }
                }

                if !c.outgoing.isEmpty {
                    Section {
                        ForEach(c.outgoing, id: \.self) { u in
                            HStack(spacing: 12) {
                                Avatar(name: u, size: 40)
                                VStack(alignment: .leading) {
                                    Text("@" + u).font(Theme.plex("SemiBold", 16))
                                    Text("بانتظار القبول").font(Theme.plex("Regular", 13)).foregroundStyle(.secondary)
                                }
                                Spacer()
                                Button("إلغاء") { act(.cancel, u) }.buttonStyle(.glass)
                            }
                        }
                    } header: { Text("طلبات مرسلة") }
                }

                if !c.blocked.isEmpty {
                    Section("المحظورون") {
                        ForEach(c.blocked, id: \.self) { u in
                            HStack {
                                Text("@" + u).font(Theme.plex("Regular", 16))
                                Spacer()
                                Button("إلغاء الحظر") { act(.unblock, u) }.buttonStyle(.glass)
                            }
                        }
                    }
                }
            }
            .animation(.smooth, value: c)
            .searchable(text: $search, prompt: String(localized: "@اسم_المستخدم"))
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .onChange(of: search) { _, v in
                let l = v.lowercased().replacingOccurrences(of: " ", with: "")
                if l != v { search = l }
                error = nil
                sentTo = nil
            }
            .refreshable { await model.refreshContacts() }
            .task { await model.refreshContacts() }
            .navigationTitle("جهات الاتصال")
            // 2.10.20: add by QR
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("رمز QR", systemImage: "qrcode.viewfinder") { showMyQR = true } } }
            .sheet(isPresented: $showMyQR) { MyQRView() }
            // 2.10.14: same tab bar pattern as the chats tab
            .toolbarVisibility(tabBarHidden ? .hidden : .visible, for: .tabBar)
            .onAppear { if tabBarHidden { withAnimation(.smooth(duration: 0.3)) { tabBarHidden = false } } }
            .navigationDestination(for: String.self) { peer in
                ChatView(peer: peer).onAppear { if !tabBarHidden { withAnimation(.smooth(duration: 0.3)) { tabBarHidden = true } } }
            }
            .confirmationDialog(blockTitle, isPresented: Binding(get: { confirmBlock != nil }, set: { if !$0 { confirmBlock = nil } }),
                                titleVisibility: .visible) {
                Button("حظر", role: .destructive) { if let u = confirmBlock { act(.block, u) } }
            } message: {
                Text("تُزال جهة الاتصال، ولن تصلك منه طلبات أو رسائل، ولن يُبلَّغ بالحظر.")
            }
        }
    }

    @ViewBuilder var addSection: some View {
        Section {
            if query == model.secrets?.username {
                Text("هذا اسم حسابك.").foregroundStyle(.secondary)
            } else if c.contacts.contains(query) {
                Label("@\(query) ضمن جهات الاتصال", systemImage: "checkmark.circle.fill").foregroundStyle(.green)
            } else if c.outgoing.contains(query) || sentTo == query {
                Label("تم إرسال الطلب إلى @\(query)", systemImage: "paperplane.fill").foregroundStyle(.secondary)
            } else if c.incoming.contains(query) {
                Button { act(.accept, query) } label: { Label("قبول طلب @\(query)", systemImage: "person.badge.plus") }
            } else if c.blocked.contains(query) {
                Text("هذا المستخدم محظور.").foregroundStyle(.secondary)
            } else if queryValid {
                Button {
                    Task {
                        let q = query
                        if let e = await model.contact(.request, q) { error = e } else { sentTo = q }
                    }
                } label: { Label("إرسال طلب إضافة إلى \(query)", systemImage: "person.badge.plus") }
            } else {
                Text("اسم المستخدم من 3 إلى 24: حروف إنجليزية صغيرة وأرقام و _").foregroundStyle(.secondary)
            }
        } footer: {
            if let error { Text(error).foregroundStyle(.red) }
        }
        .font(Theme.plex("Regular", 15))
    }

    func filtered(_ list: [String]) -> [String] { query.isEmpty ? list : list.filter { $0.contains(query) || model.displayName($0).localizedCaseInsensitiveContains(query) } }

    func act(_ a: AppModel.ContactAction, _ u: String) {
        Task { if let e = await model.contact(a, u) { error = e } }
    }
}
