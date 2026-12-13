// Copyright © 2026 za7ef
// 2.8: safety number as a QR code (Core Image) and an in-app scanner (AVFoundation metadata output). Apple frameworks only.
import AVFoundation
import CoreImage
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

enum SafetyQR {
    /// Both sides compute the same safety number, so the same payload: comparing payloads is comparing numbers.
    static func payload(number: String) -> String {
        "pm-safety:1:" + number.filter(\.isNumber)
    }

    /// Groups of five digits, three groups per line.
    static func grouped(_ number: String) -> String {
        let d = Array(number.filter(\.isNumber))
        var groups: [String] = []
        var i = 0
        while i < d.count { groups.append(String(d[i..<min(i + 5, d.count)])); i += 5 }
        var lines: [String] = []
        var j = 0
        while j < groups.count { lines.append(groups[j..<min(j + 3, groups.count)].joined(separator: " ")); j += 3 }
        return lines.joined(separator: "\n")
    }

    static func image(_ text: String) -> UIImage? {
        let f = CIFilter.qrCodeGenerator()
        f.message = Data(text.utf8)
        f.correctionLevel = "M"
        guard let out = f.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let cg = CIContext().createCGImage(out, from: out.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}

/// Full-screen QR scanner. Calls `onCode` once with the first QR it reads; ✕ closes with no result.
struct QRScannerView: View {
    let onCode: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var denied = false

    var body: some View {
        let inset = ScreenInsets.current
        ZStack {
            Color.black
            if denied {
                ContentUnavailableView("لا يمكن الوصول للكاميرا", systemImage: "camera.fill",
                                       description: Text("اسمح بالكاميرا من الإعدادات لمسح رمز QR."))
                    .foregroundStyle(.white)
            } else {
                QRCameraView(onCode: onCode)
                RoundedRectangle(cornerRadius: 24).stroke(.white.opacity(0.9), lineWidth: 3)
                    .frame(width: 250, height: 250)
            }
            VStack {
                HStack {
                    Spacer()
                    Button { dismiss() } label: {
                        Image(systemName: "xmark").font(.system(size: 17, weight: .semibold)).foregroundStyle(.white)
                            .frame(width: 44, height: 44)
                    }
                    .glassEffect(.regular.interactive(), in: .circle)
                    .accessibilityLabel("إغلاق")
                }
                .environment(\.layoutDirection, .leftToRight)
                .padding(.horizontal, 16).padding(.top, inset.top + 8)
                Spacer()
                Text("وجّه الكاميرا إلى رمز QR في صفحة التشفير على جهاز الطرف الآخر")
                    .font(Theme.plex("Medium", 15)).foregroundStyle(.white).multilineTextAlignment(.center)
                    .padding(.horizontal, 24).padding(.bottom, inset.bottom + 30)
            }
        }
        .ignoresSafeArea()
        .task {
            switch AVCaptureDevice.authorizationStatus(for: .video) {
            case .authorized: break
            case .notDetermined: denied = !(await AVCaptureDevice.requestAccess(for: .video))
            default: denied = true
            }
        }
    }
}

struct QRCameraView: UIViewRepresentable {
    let onCode: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onCode: onCode) }

    func makeUIView(context: Context) -> PreviewView {
        let v = PreviewView()
        let c = context.coordinator
        v.previewLayer.session = c.session
        v.previewLayer.videoGravity = .resizeAspectFill
        c.configure()
        return v
    }

    func updateUIView(_ v: PreviewView, context: Context) {}

    static func dismantleUIView(_ v: PreviewView, coordinator: Coordinator) { coordinator.stop() }

    final class PreviewView: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var previewLayer: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }

    final class Coordinator: NSObject, AVCaptureMetadataOutputObjectsDelegate {
        let session = AVCaptureSession()
        let onCode: (String) -> Void
        private var done = false
        private let queue = DispatchQueue(label: "pm.qr")

        init(onCode: @escaping (String) -> Void) { self.onCode = onCode }

        func configure() {
            queue.async { [session] in
                session.beginConfiguration()
                if let dev = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
                   let input = try? AVCaptureDeviceInput(device: dev), session.canAddInput(input) {
                    session.addInput(input)
                }
                let out = AVCaptureMetadataOutput()
                if session.canAddOutput(out) {
                    session.addOutput(out)
                    out.setMetadataObjectsDelegate(self, queue: .main)
                    if out.availableMetadataObjectTypes.contains(.qr) { out.metadataObjectTypes = [.qr] }
                }
                session.commitConfiguration()
                session.startRunning()
            }
        }

        func stop() { queue.async { [session] in session.stopRunning() } }

        func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
            guard !done, let code = (objects.first as? AVMetadataMachineReadableCodeObject)?.stringValue else { return }
            done = true
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            stop()
            onCode(code)
        }
    }
}
