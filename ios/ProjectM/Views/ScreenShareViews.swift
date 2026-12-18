// Copyright © 2026 za7ef
// 2.6 screen share UI: the «مشاركة الشاشة» call button and the full-screen viewer.
import AVFoundation
import ReplayKit
import SwiftUI

/// The bundle id of our broadcast extension, read at runtime: sideloaders re-sign and often rename bundle ids.
enum ScreenShareExtension {
    static var bundleId: String? {
        guard let dir = Bundle.main.builtInPlugInsURL,
              let items = try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil) else { return nil }
        for u in items where u.pathExtension == "appex" {
            guard let b = Bundle(url: u),
                  let ext = b.object(forInfoDictionaryKey: "NSExtension") as? [String: Any],
                  ext["NSExtensionPointIdentifier"] as? String == "com.apple.broadcast-services-upload" else { continue }
            return b.bundleIdentifier
        }
        return nil
    }
}

/// Apple's system picker, made invisible and laid over our own glass button: a tap on it opens the system sheet.
struct BroadcastPickerOverlay: UIViewRepresentable {
    let bundleId: String
    func makeUIView(context: Context) -> RPSystemBroadcastPickerView {
        let v = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 72, height: 72))
        v.preferredExtension = bundleId
        v.showsMicrophoneButton = false
        v.backgroundColor = .clear
        for case let b as UIButton in v.subviews {
            b.imageView?.tintColor = .clear
            b.tintColor = .clear
            b.setImage(nil, for: .normal)
        }
        return v
    }
    func updateUIView(_ v: RPSystemBroadcastPickerView, context: Context) {
        for case let b as UIButton in v.subviews { b.frame = v.bounds }
    }
}

/// «مشاركة الشاشة» in the call controls.
struct ScreenShareButton: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    @State private var askInApp = false
    private let ext = ScreenShareExtension.bundleId

    var body: some View {
        let active = call.phase == .active
        if call.sharing {
            RoundButton(icon: "rectangle.on.rectangle.slash", title: String(localized: "إيقاف المشاركة"), on: true) { model.stopScreenShare() }
        } else if let ext, active {
            RoundButton(icon: "rectangle.on.rectangle", title: String(localized: "مشاركة الشاشة")) {}
                .overlay(alignment: .top) {
                    BroadcastPickerOverlay(bundleId: ext).frame(width: 72, height: 72)
                        .accessibilityLabel("مشاركة الشاشة")
                }
        } else {
            // no extension in this build/sideload: share Project M's own screen only
            RoundButton(icon: "rectangle.on.rectangle", title: String(localized: "مشاركة الشاشة"), disabled: !active) { askInApp = true }
                .confirmationDialog("مشاركة شاشة التطبيق فقط؟", isPresented: $askInApp, titleVisibility: .visible) {
                    Button("مشاركة") { model.startInAppScreenShare() }
                } message: {
                    Text("ملحق مشاركة الشاشة غير متاح في هذا التثبيت، فتُشارَك شاشة Wasm Chat وحدها.")
                }
        }
    }
}

/// The other side's screen, full screen: pinch to zoom, double tap to reset, rotate button.
struct RemoteScreenView: View {
    @Environment(AppModel.self) private var model
    let call: ActiveCall
    let layer: AVSampleBufferDisplayLayer
    @State private var turned = false
    @State private var scale: CGFloat = 1
    @State private var base: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var dragBase: CGSize = .zero
    @State private var chrome = true

    /// CGImagePropertyOrientation from ReplayKit → degrees to turn the picture upright.
    private var sourceAngle: Double {
        switch call.remoteRotation {
        case 6: return 90      // right
        case 8: return -90     // left
        case 3: return 180     // down
        default: return 0
        }
    }

    var body: some View {
        GeometryReader { g in
            let angle = sourceAngle + (turned ? 90 : 0)
            let sideways = Int(abs(angle)) % 180 == 90
            DisplayLayerView(layer: layer)
                .frame(width: sideways ? g.size.height : g.size.width, height: sideways ? g.size.width : g.size.height)
                .rotationEffect(.degrees(angle))
                .frame(width: g.size.width, height: g.size.height)
                .scaleEffect(scale)
                .offset(offset)
                .gesture(MagnifyGesture()
                    .onChanged { v in scale = min(max(base * v.magnification, 1), 6) }
                    .onEnded { _ in base = scale; if scale == 1 { offset = .zero; dragBase = .zero } })
                .simultaneousGesture(DragGesture()
                    .onChanged { v in if scale > 1 { offset = CGSize(width: dragBase.width + v.translation.width, height: dragBase.height + v.translation.height) } }
                    .onEnded { _ in dragBase = offset })
                .onTapGesture(count: 2) { withAnimation(.smooth) { scale = 1; base = 1; offset = .zero; dragBase = .zero } }
                .onTapGesture { withAnimation(.smooth) { chrome.toggle() } }
        }
        .background(Color.black)
        .ignoresSafeArea()
        .overlay(alignment: .top) {
            if chrome {
                HStack {
                    Label("شاشة \(model.displayName(call.peer))", systemImage: "rectangle.on.rectangle")
                        .font(Theme.plex("Medium", 14)).padding(.horizontal, 14).padding(.vertical, 8)
                        .glassEffect(.regular, in: .capsule)
                    Spacer()
                    Button { withAnimation(.smooth) { turned.toggle() } } label: {
                        Image(systemName: "rotate.right").font(.title3).frame(width: 44, height: 44)
                    }
                    .glassEffect(.regular.interactive(), in: .circle)
                    .accessibilityLabel("تدوير")
                    Button { model.screenViewerHidden = true } label: {
                        Image(systemName: "chevron.down").font(.title3).frame(width: 44, height: 44)
                    }
                    .glassEffect(.regular.interactive(), in: .circle)
                    .accessibilityLabel("العودة للمكالمة")
                }
                .foregroundStyle(.white)
                .padding(.horizontal)
                .transition(.opacity)
            }
        }
        .statusBarHidden(!chrome)
        .environment(\.colorScheme, .dark)
    }
}

struct DisplayLayerView: UIViewRepresentable {
    let layer: AVSampleBufferDisplayLayer
    final class Host: UIView {
        var display: AVSampleBufferDisplayLayer? { didSet { oldValue?.removeFromSuperlayer(); if let display { layer.addSublayer(display) } } }
        private var logged = false
        override func layoutSubviews() {
            super.layoutSubviews()
            // 2.10.14: no implicit animation on the video layer's frame
            CATransaction.begin(); CATransaction.setDisableActions(true); display?.frame = bounds; CATransaction.commit()
            if !logged, bounds.width > 0, window != nil {
                logged = true
                pmCallLog.info("remote view: attached \(Int(bounds.width))×\(Int(bounds.height)), status \(display?.sampleBufferRenderer.status.rawValue ?? -1)")
            }
        }
    }
    func makeUIView(context: Context) -> Host { let h = Host(); h.backgroundColor = .black; h.display = layer; return h }
    func updateUIView(_ v: Host, context: Context) { if v.display !== layer { v.display = layer } }
}
