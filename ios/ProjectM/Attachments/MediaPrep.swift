// Copyright © 2026 za7ef
// Preparing media before encryption, Apple frameworks only:
// ImageIO for resizing and thumbnails, AVFoundation for video export, MapKit for location snapshots.
import AVFoundation
import CoreLocation
import ImageIO
import MapKit
import UIKit
import UniformTypeIdentifiers

enum MediaPrep {
    static let maxImageSide: CGFloat = 2048
    static let jpegQuality: CGFloat = 0.78

    /// Tiny JPEG preview sent inside the encrypted message (like Signal's thumbnails).
    static func thumbnail(_ image: CGImage, maxSide: CGFloat = 64) -> Data? {
        let scale = min(1, maxSide / CGFloat(max(image.width, image.height)))
        let size = CGSize(width: max(1, CGFloat(image.width) * scale), height: max(1, CGFloat(image.height) * scale))
        let img = UIGraphicsImageRenderer(size: size).image { _ in UIImage(cgImage: image).draw(in: CGRect(origin: .zero, size: size)) }
        return img.jpegData(compressionQuality: 0.5)
    }

    /// Image: original bytes when `original` is on, otherwise ≤2048 px JPEG with orientation applied and metadata (GPS, EXIF) stripped.
    static func image(_ data: Data, original: Bool) throws -> (Data, Attachment) {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil) else { throw PM1Error.badMessage }
        let opts: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                     kCGImageSourceCreateThumbnailWithTransform: true,
                                     kCGImageSourceThumbnailMaxPixelSize: original ? 100_000 : maxImageSide]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { throw PM1Error.badMessage }
        var a = Attachment(kind: .image)
        a.width = cg.width; a.height = cg.height; a.thumb = thumbnail(cg)
        if original {
            let type = (CGImageSourceGetType(src) as String?).flatMap { UTType($0) } ?? .jpeg
            a.mime = type.preferredMIMEType ?? "image/jpeg"
            a.size = data.count
            return (data, a)
        }
        let out = NSMutableData()
        guard let dst = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { throw PM1Error.badMessage }
        CGImageDestinationAddImage(dst, cg, [kCGImageDestinationLossyCompressionQuality: jpegQuality] as CFDictionary)
        guard CGImageDestinationFinalize(dst) else { throw PM1Error.badMessage }
        a.mime = "image/jpeg"; a.size = out.length
        return (out as Data, a)
    }

    /// Video: 720p H.264 MP4 unless `original`; metadata (location) removed on export.
    static func video(_ url: URL, original: Bool) async throws -> (URL, Attachment) {
        let asset = AVURLAsset(url: url)
        var a = Attachment(kind: .video)
        a.duration = try await asset.load(.duration).seconds
        let gen = AVAssetImageGenerator(asset: asset)
        gen.appliesPreferredTrackTransform = true
        gen.maximumSize = CGSize(width: 512, height: 512)
        if case let (cg, _)? = try? await gen.image(at: .zero) {
            a.thumb = thumbnail(cg, maxSide: 96); a.width = cg.width; a.height = cg.height
        }
        var outURL = url
        if !original {
            outURL = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".mp4")
            guard let ex = AVAssetExportSession(asset: asset, presetName: AVAssetExportPreset1280x720) else { throw PM1Error.badMessage }
            ex.shouldOptimizeForNetworkUse = true
            ex.metadataItemFilter = .forSharing()
            try await ex.export(to: outURL, as: .mp4)
        }
        a.mime = UTType(filenameExtension: outURL.pathExtension)?.preferredMIMEType ?? "video/mp4"
        a.size = (try? outURL.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        return (outURL, a)
    }

    static func file(_ url: URL) throws -> (Data, Attachment) {
        let data = try Data(contentsOf: url, options: .mappedIfSafe)
        var a = Attachment(kind: .file)
        a.name = url.lastPathComponent
        a.mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
        a.size = data.count
        if let t = UTType(filenameExtension: url.pathExtension), t.conforms(to: .image),
           let src = CGImageSourceCreateWithData(data as CFData, nil),
           let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                                                   kCGImageSourceThumbnailMaxPixelSize: 128] as CFDictionary) {
            a.thumb = thumbnail(cg)
        }
        return (data, a)
    }

    /// Map image for a location bubble (rendered on each phone, so no image is sent).
    static func mapSnapshot(lat: Double, lon: Double, size: CGSize = CGSize(width: 240, height: 150)) async -> UIImage? {
        let o = MKMapSnapshotter.Options()
        o.region = MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: lat, longitude: lon), latitudinalMeters: 600, longitudinalMeters: 600)
        o.size = size
        o.pointOfInterestFilter = .excludingAll
        guard let snap = try? await MKMapSnapshotter(options: o).start() else { return nil }
        let pin = UIImage(systemName: "mappin.circle.fill")?.withTintColor(.systemRed, renderingMode: .alwaysOriginal)
        return UIGraphicsImageRenderer(size: size).image { _ in
            snap.image.draw(at: .zero)
            let p = snap.point(for: CLLocationCoordinate2D(latitude: lat, longitude: lon))
            pin?.draw(in: CGRect(x: p.x - 14, y: p.y - 28, width: 28, height: 28))
        }
    }

    static func ext(for mime: String, name: String?) -> String {
        if let n = name, !(n as NSString).pathExtension.isEmpty { return (n as NSString).pathExtension }
        return UTType(mimeType: mime)?.preferredFilenameExtension ?? "bin"
    }
}

/// One-shot current location (When In Use).
@MainActor
final class OneShotLocation: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var cont: CheckedContinuation<CLLocation?, Never>?

    func get() async -> CLLocation? {
        await withCheckedContinuation { c in
            cont = c
            manager.delegate = self
            manager.desiredAccuracy = kCLLocationAccuracyBest
            switch manager.authorizationStatus {
            case .notDetermined: manager.requestWhenInUseAuthorization()
            case .denied, .restricted: finish(nil)
            default: manager.requestLocation()
            }
        }
    }

    private func finish(_ l: CLLocation?) { cont?.resume(returning: l); cont = nil }

    nonisolated func locationManagerDidChangeAuthorization(_ m: CLLocationManager) {
        MainActor.assumeIsolated {
            switch m.authorizationStatus {
            case .authorizedWhenInUse, .authorizedAlways: m.requestLocation()
            case .denied, .restricted: finish(nil)
            default: break
            }
        }
    }
    nonisolated func locationManager(_ m: CLLocationManager, didUpdateLocations l: [CLLocation]) { MainActor.assumeIsolated { finish(l.last) } }
    nonisolated func locationManager(_ m: CLLocationManager, didFailWithError e: Error) { MainActor.assumeIsolated { finish(nil) } }
}
