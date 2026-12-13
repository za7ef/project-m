// Copyright © 2026 za7ef
import PhotosUI
import SwiftUI

/// Settings → edit own profile.
struct ProfileEditView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var status = ""
    @State private var photo: Data?
    @State private var pickerItem: PhotosPickerItem?
    @State private var showPicker = false
    @State private var showCamera = false
    @State private var cropping: UIImage?
    @State private var saving = false
    @State private var error: String?

    var username: String { model.secrets?.username ?? "" }
    var changed: Bool {
        let p = model.myProfile
        return name != (p.name ?? "") || status != (p.status ?? "") || photo != p.photo
    }

    var body: some View {
        Form {
            Section {
                VStack(spacing: 10) {
                    Menu {
                        Button("اختيار صورة", systemImage: "photo") { showPicker = true }
                        Button("الكاميرا", systemImage: "camera") { showCamera = true }
                            .disabled(!UIImagePickerController.isSourceTypeAvailable(.camera))
                        if photo != nil { Button("إزالة الصورة", systemImage: "trash", role: .destructive) { photo = nil } }
                    } label: {
                        Avatar(name: name.isEmpty ? username : name, size: 110, image: photo.flatMap(UIImage.init(data:)))
                            .overlay(alignment: .bottomTrailing) {
                                Image(systemName: "camera.fill").font(.system(size: 14)).foregroundStyle(.white)
                                    .frame(width: 34, height: 34).glassEffect(.regular.tint(Theme.accent), in: .circle)
                            }
                    }
                    .accessibilityLabel("تغيير صورة الملف الشخصي")
                    Text("@" + username).font(Theme.plex("Medium", 15)).foregroundStyle(.secondary)
                        .environment(\.layoutDirection, .leftToRight)
                }
                .frame(maxWidth: .infinity)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
            }

            Section {
                TextField("اللقب", text: $name)
                    .onChange(of: name) { _, v in if v.count > Profile.maxName { name = String(v.prefix(Profile.maxName)) } }
            } header: { Text("اللقب") } footer: {
                Text("\(name.count)/\(Profile.maxName). يظهر لجهات اتصالك بدل اسم المستخدم. اسم المستخدم @\(username) ثابت، وبه تتم الإضافة.")
            }

            Section {
                TextField("الحالة", text: $status, axis: .vertical)
                    .lineLimit(1...4)
                    .onChange(of: status) { _, v in if v.count > Profile.maxStatus { status = String(v.prefix(Profile.maxStatus)) } }
                StatusPresetChips(status: $status)
            } header: { Text("الحالة") } footer: { Text("\(status.count)/\(Profile.maxStatus)") }

            Section {
                Label("الاسم والحالة والصورة مشفّرة بمفتاح ملفك الشخصي، ولا يراها إلا جهات الاتصال المقبولة. الخادم يحفظ نسخة مشفّرة فقط. طلبات الإضافة تُظهر اسم المستخدم فقط.", systemImage: "lock.fill")
                    .font(Theme.plex("Regular", 13)).foregroundStyle(.secondary)
                if let error { Text(error).foregroundStyle(.red) }
            }
        }
        .navigationTitle("الملف الشخصي")
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("حفظ") {
                    saving = true
                    Task {
                        error = await model.saveProfile(Profile(name: name, status: status, photo: photo))
                        saving = false
                        if error == nil { dismiss() }
                    }
                }
                .disabled(!changed || saving)
            }
        }
        .onAppear {
            let p = model.myProfile
            name = p.name ?? ""; status = p.status ?? ""; photo = p.photo
        }
        .photosPicker(isPresented: $showPicker, selection: $pickerItem, matching: .images)
        .onChange(of: pickerItem) { _, item in
            guard let item else { return }
            Task {
                if let d = try? await item.loadTransferable(type: Data.self), let img = UIImage(data: d) { cropping = img }
                pickerItem = nil
            }
        }
        .fullScreenCover(isPresented: $showCamera) { CameraPicker { img, _ in if let img { cropping = img } }.ignoresSafeArea() }
        .fullScreenCover(item: Binding(get: { cropping.map(CropItem.init) }, set: { if $0 == nil { cropping = nil } })) { item in
            CircleCropView(image: item.image) { result in
                if let result { photo = ProfileCrypto.photoData(result) }
                cropping = nil
            }
        }
    }
}

struct CropItem: Identifiable { let image: UIImage; var id: ObjectIdentifier { ObjectIdentifier(image) } }

/// Move and pinch inside a circle, like the system contact photo crop. Produces a square image.
struct CircleCropView: View {
    let image: UIImage
    let done: (UIImage?) -> Void
    @State private var scale: CGFloat = 1
    @State private var lastScale: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var lastOffset: CGSize = .zero

    var body: some View {
        GeometryReader { geo in
            let d = min(geo.size.width, geo.size.height) - 40
            let fill = max(d / image.size.width, d / image.size.height)   // base: image covers the circle
            ZStack {
                Color.black.ignoresSafeArea()
                photo(d, fill)
                CropMask(diameter: d)
                controls(d, fill)
            }
            .frame(width: geo.size.width, height: geo.size.height)
        }
        .environment(\.layoutDirection, .leftToRight)   // offsets are screen coordinates
        .environment(\.colorScheme, .dark)
    }

    func photo(_ d: CGFloat, _ fill: CGFloat) -> some View {
        Image(uiImage: image).resizable()
            .frame(width: image.size.width * fill, height: image.size.height * fill)
            .scaleEffect(scale).offset(offset)
            .gesture(dragGesture(d, fill).simultaneously(with: pinchGesture(d, fill)))
    }

    func dragGesture(_ d: CGFloat, _ fill: CGFloat) -> some Gesture {
        DragGesture()
            .onChanged { v in
                let o = CGSize(width: lastOffset.width + v.translation.width, height: lastOffset.height + v.translation.height)
                offset = clamp(o, d, fill)
            }
            .onEnded { _ in lastOffset = offset }
    }

    func pinchGesture(_ d: CGFloat, _ fill: CGFloat) -> some Gesture {
        MagnifyGesture()
            .onChanged { v in scale = max(1, min(lastScale * v.magnification, 5)) }
            .onEnded { _ in lastScale = scale; offset = clamp(offset, d, fill); lastOffset = offset }
    }

    func controls(_ d: CGFloat, _ fill: CGFloat) -> some View {
        VStack {
            Text("حرّك الصورة وكبّرها").font(Theme.plex("Medium", 15)).foregroundStyle(.white).padding(.top, 20)
            Spacer()
            GlassEffectContainer {
                HStack(spacing: 16) {
                    Button("إلغاء") { done(nil) }.buttonStyle(.glass)
                    Button("اختيار") { done(render(d, fill)) }.buttonStyle(.glassProminent)
                }
            }
            .padding(.bottom, 30)
        }
    }

    func clamp(_ o: CGSize, _ d: CGFloat, _ fill: CGFloat) -> CGSize {
        let w = image.size.width * fill * scale, h = image.size.height * fill * scale
        let mx = max(0, (w - d) / 2), my = max(0, (h - d) / 2)
        return CGSize(width: min(mx, max(-mx, o.width)), height: min(my, max(-my, o.height)))
    }

    /// Renders exactly what is inside the circle.
    func render(_ d: CGFloat, _ fill: CGFloat) -> UIImage {
        let out: CGFloat = 512
        let k = out / d
        let w = image.size.width * fill * scale * k, h = image.size.height * fill * scale * k
        let fmt = UIGraphicsImageRendererFormat(); fmt.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: out, height: out), format: fmt).image { _ in
            image.draw(in: CGRect(x: (out - w) / 2 + offset.width * k, y: (out - h) / 2 + offset.height * k, width: w, height: h))
        }
    }
}

/// Tap the chat header: the contact's profile.
struct ContactProfileView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let peer: String
    @State private var showSafety = false
    @State private var confirmBlock = false
    @State private var confirmRemove = false
    @State private var showWallpaper = false

    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(spacing: 8) {
                        PeerAvatar(peer: peer, size: 120)
                        Text(model.displayName(peer)).font(Theme.plex("Bold", 24))
                        Text("@" + peer).font(Theme.plex("Medium", 15)).foregroundStyle(.secondary)
                            .environment(\.layoutDirection, .leftToRight)
                        if let st = model.status(peer) {
                            Text(st).font(Theme.plex("Regular", 15)).multilineTextAlignment(.center).padding(.top, 4)
                        }
                        if model.isContact(peer) {
                            GlassEffectContainer {
                                HStack(spacing: 14) {
                                    Button { dismiss(); model.startCall(to: peer) } label: {
                                        Label("اتصال", systemImage: "phone.fill").frame(minWidth: 90)
                                    }
                                    .buttonStyle(.glass).disabled(model.call != nil)
                                }
                            }
                            .padding(.top, 8)
                        }
                    }
                    .frame(maxWidth: .infinity)
                    .listRowBackground(Color.clear)
                }
                Section {
                    Button { showSafety = true } label: { Label("رقم الأمان", systemImage: "checkmark.shield") }
                    Button { showWallpaper = true } label: { Label("خلفية المحادثة", systemImage: "photo.on.rectangle.angled") }
                }
                if model.isContact(peer) {
                    Section {
                        Button(role: .destructive) { confirmRemove = true } label: { Label("إزالة من جهات الاتصال", systemImage: "person.badge.minus") }
                        Button(role: .destructive) { confirmBlock = true } label: { Label("حظر", systemImage: "hand.raised.fill") }
                    }
                }
            }
            .navigationTitle("")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("تم") { dismiss() } } }
            .sheet(isPresented: $showSafety) { SafetyNumberView(peer: peer) }
            .sheet(isPresented: $showWallpaper) { WallpaperPicker(chat: peer) }
            .confirmationDialog("إزالة @\(peer)؟", isPresented: $confirmRemove, titleVisibility: .visible) {
                Button("إزالة", role: .destructive) { Task { await model.contact(.remove, peer); dismiss() } }
            } message: { Text("لن تتمكنا من المراسلة أو الاتصال حتى تُرسل طلب إضافة جديدًا.") }
            .confirmationDialog("حظر @\(peer)؟", isPresented: $confirmBlock, titleVisibility: .visible) {
                Button("حظر", role: .destructive) { Task { await model.contact(.block, peer); dismiss() } }
            } message: { Text("لن يُبلَّغ بالحظر، ولن تصلك رسائله أو طلباته.") }
            .task { await model.fetchProfile(peer) }
        }
    }
}


/// Dims everything outside the crop circle.
struct CropMask: View {
    let diameter: CGFloat
    var body: some View {
        ZStack {
            Rectangle().fill(Color.black.opacity(0.55))
                .mask {
                    Rectangle()
                        .overlay { Circle().frame(width: diameter, height: diameter).blendMode(.destinationOut) }
                        .compositingGroup()
                }
            Circle().stroke(Color.white.opacity(0.8), lineWidth: 1).frame(width: diameter, height: diameter)
        }
        .allowsHitTesting(false)
    }
}

/// Ready-made statuses as glass chips.
struct StatusPresetChips: View {
    @Binding var status: String
    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(Profile.statusPresets, id: \.self) { preset in
                    chip(preset)
                }
            }
        }
    }

    @ViewBuilder func chip(_ preset: String) -> some View {
        if status == preset {
            Button(preset) { status = preset }.buttonStyle(.glassProminent)
        } else {
            Button(preset) { status = preset }.buttonStyle(.glass)
        }
    }
}
