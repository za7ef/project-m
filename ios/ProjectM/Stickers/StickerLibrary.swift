// Copyright © 2026 za7ef
// 2.8: stickers and GIFs. Apple frameworks only: Vision (subject lifting), Core Image (outline), ImageIO (GIF).
// Sent as normal end-to-end encrypted attachments (kind "sticker" / "gif").
import AVFoundation
import CoreImage
import CoreImage.CIFilterBuiltins
import Foundation
import ImageIO
import SwiftUI
import UIKit
import UniformTypeIdentifiers
import Vision

struct MySticker: Codable, Identifiable, Equatable {
    var id: String
    var file: String            // PNG in MediaStore
    var added = Date()
}

struct SavedGif: Codable, Identifiable, Equatable {
    var id: String
    var file: String            // GIF in MediaStore
    var tags: [String] = []
    var w: Int?
    var h: Int?
    var added = Date()
}

/// «ملصقاتي», «GIFs المحفوظة» and recents. Stored on the device (stickers.json) and in the encrypted backup.
struct StickerLibrary: Codable, Equatable {
    var mine: [MySticker] = []
    var gifs: [SavedGif] = []
    /// "m:<id>" my sticker · "b:<pack>:<n>" built-in · "g:<id>" saved GIF; newest first
    var recents: [String] = []

    static let maxBackupBytes = 12 * 1024 * 1024

    /// The files that go into the backup: every sticker, then GIFs newest first while they fit.
    func backupFiles() -> [String: Data] {
        var out: [String: Data] = [:]
        var total = 0
        for name in mine.map(\.file) + gifs.sorted(by: { $0.added > $1.added }).map(\.file) {
            guard let d = try? Data(contentsOf: MediaStore.url(name)), total + d.count <= Self.maxBackupBytes else { continue }
            out[name] = d
            total += d.count
        }
        return out
    }
}

extension AppModel {
    func saveStickers() {
        LocalStore.saveJSON(stickerLib, LocalStore.stickersURL)
        scheduleBackup()
    }

    func restoreStickers(_ lib: StickerLibrary, files: [String: Data]) {
        for (name, d) in files where !name.contains("/") {
            try? d.write(to: MediaStore.url(name), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        }
        var l = lib
        l.mine.removeAll { !FileManager.default.fileExists(atPath: MediaStore.url($0.file).path) }
        l.gifs.removeAll { !FileManager.default.fileExists(atPath: MediaStore.url($0.file).path) }
        stickerLib = l
        saveStickers()
    }

    func noteRecent(_ ref: String) {
        var l = stickerLib
        l.recents.removeAll { $0 == ref }
        l.recents.insert(ref, at: 0)
        l.recents = Array(l.recents.prefix(32))
        stickerLib = l
        saveStickers()
    }

    // MARK: my stickers

    @discardableResult
    func addMySticker(png: Data) -> Bool {
        let id = "stk-" + UUID().uuidString
        guard let name = try? MediaStore.save(png, id: id, ext: "png") else { return false }
        var l = stickerLib
        l.mine.insert(MySticker(id: id, file: name), at: 0)
        stickerLib = l
        saveStickers()
        return true
    }

    /// Long-press on a received sticker: «إضافة إلى ملصقاتي».
    func addStickerFromMessage(_ m: ChatMessage) -> Bool {
        guard let u = localURL(m.attachment), let d = try? Data(contentsOf: u) else { return false }
        return addMySticker(png: d)
    }

    func removeMySticker(_ id: String) {
        var l = stickerLib
        if let s = l.mine.first(where: { $0.id == id }) { MediaStore.delete(s.file) }
        l.mine.removeAll { $0.id == id }
        l.recents.removeAll { $0 == "m:" + id }
        stickerLib = l
        saveStickers()
    }

    // MARK: saved GIFs

    @discardableResult
    func saveGif(data: Data, tags: [String]) -> Bool {
        let id = "gif-" + UUID().uuidString
        guard let name = try? MediaStore.save(data, id: id, ext: "gif") else { return false }
        let size = GifTools.size(data)
        var l = stickerLib
        l.gifs.insert(SavedGif(id: id, file: name, tags: GifTools.cleanTags(tags), w: size.map { Int($0.width) }, h: size.map { Int($0.height) }), at: 0)
        stickerLib = l
        saveStickers()
        return true
    }

    func saveGifFromMessage(_ m: ChatMessage, tags: [String]) -> Bool {
        guard let u = localURL(m.attachment), let d = try? Data(contentsOf: u) else { return false }
        return saveGif(data: d, tags: tags)
    }

    func setGifTags(_ id: String, _ tags: [String]) {
        var l = stickerLib
        guard let i = l.gifs.firstIndex(where: { $0.id == id }) else { return }
        l.gifs[i].tags = GifTools.cleanTags(tags)
        stickerLib = l
        saveStickers()
    }

    func removeGif(_ id: String) {
        var l = stickerLib
        if let g = l.gifs.first(where: { $0.id == id }) { MediaStore.delete(g.file) }
        l.gifs.removeAll { $0.id == id }
        l.recents.removeAll { $0 == "g:" + id }
        stickerLib = l
        saveStickers()
    }

    // MARK: sending

    func sendSticker(png: Data, ref: String, to chat: String) async {
        var a = Attachment(kind: .sticker)
        a.mime = "image/png"
        a.width = 512; a.height = 512
        noteRecent(ref)
        await sendAttachment(png, a, to: chat)
    }

    func sendGif(_ data: Data, ref: String?, to chat: String) async {
        guard let meta = GifTools.attachment(for: data) else { lastError = String(localized: "تعذّر قراءة ملف GIF."); return }
        if let ref { noteRecent(ref) }
        await sendAttachment(data, meta, to: chat)
    }
}

// MARK: makers

enum StickerMaker {
    static let side: CGFloat = 512

    /// Vision subject lifting → transparent PNG, 512×512, optional white outline. Nil when no subject is found.
    static func make(from data: Data, outline: Bool) async -> Data? {
        await Task.detached(priority: .userInitiated) { () -> Data? in
            guard let src = CGImageSourceCreateWithData(data as CFData, nil),
                  let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                                                        kCGImageSourceCreateThumbnailWithTransform: true,
                                                                        kCGImageSourceThumbnailMaxPixelSize: 1600] as CFDictionary) else { return nil }
            let req = VNGenerateForegroundInstanceMaskRequest()
            let handler = VNImageRequestHandler(cgImage: cg)
            do { try handler.perform([req]) } catch { return nil }
            guard let obs = req.results?.first, !obs.allInstances.isEmpty,
                  let buf = try? obs.generateMaskedImage(ofInstances: obs.allInstances, from: handler, croppedToInstancesExtent: true)
            else { return nil }
            var subject = CIImage(cvPixelBuffer: buf)
            if outline { subject = addOutline(subject) }
            return render(subject)
        }.value
    }

    /// White border: dilate the subject, fill it white, put the subject on top.
    static func addOutline(_ img: CIImage) -> CIImage {
        let r = max(6, max(img.extent.width, img.extent.height) * 0.025)
        let padded = img.transformed(by: CGAffineTransform(translationX: r * 2 - img.extent.minX, y: r * 2 - img.extent.minY))
        let canvas = CGRect(x: 0, y: 0, width: img.extent.width + r * 4, height: img.extent.height + r * 4)
        let base = padded.composited(over: CIImage(color: .clear).cropped(to: canvas))
        let dilate = CIFilter.morphologyMaximum()
        dilate.inputImage = base
        dilate.radius = Float(r)
        let blend = CIFilter.blendWithAlphaMask()
        blend.inputImage = CIImage(color: .white).cropped(to: canvas)
        blend.backgroundImage = CIImage(color: .clear).cropped(to: canvas)
        blend.maskImage = dilate.outputImage?.cropped(to: canvas)
        guard let white = blend.outputImage else { return img }
        return base.composited(over: white).cropped(to: canvas)
    }

    static func render(_ img: CIImage) -> Data? {
        guard let cg = CIContext().createCGImage(img, from: img.extent) else { return nil }
        return fit(UIImage(cgImage: cg))
    }

    /// Centers any image in a 512×512 transparent PNG.
    static func fit(_ image: UIImage) -> Data? {
        let fmt = UIGraphicsImageRendererFormat()
        fmt.scale = 1
        fmt.opaque = false
        let w = image.size.width, h = image.size.height
        guard w > 0, h > 0 else { return nil }
        let k = min((side - 16) / w, (side - 16) / h)
        let out = UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: fmt).image { _ in
            image.draw(in: CGRect(x: (side - w * k) / 2, y: (side - h * k) / 2, width: w * k, height: h * k))
        }
        return out.pngData()
    }
}

enum GifTools {
    static func isGif(_ data: Data) -> Bool { data.starts(with: Array("GIF8".utf8)) }

    static func size(_ data: Data) -> CGSize? {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil),
              let p = CGImageSourceCopyPropertiesAtIndex(src, 0, nil) as? [CFString: Any],
              let w = p[kCGImagePropertyPixelWidth] as? Int, let h = p[kCGImagePropertyPixelHeight] as? Int else { return nil }
        return CGSize(width: w, height: h)
    }

    /// Attachment metadata for an animated GIF, sent byte-for-byte (never re-encoded to JPEG, so it keeps moving).
    static func attachment(for data: Data) -> Attachment? {
        guard isGif(data), let src = CGImageSourceCreateWithData(data as CFData, nil),
              let first = CGImageSourceCreateImageAtIndex(src, 0, nil) else { return nil }
        var a = Attachment(kind: .gif)
        a.mime = "image/gif"
        a.width = first.width; a.height = first.height
        a.thumb = MediaPrep.thumbnail(first)
        a.size = data.count
        return a
    }

    static func cleanTags(_ t: [String]) -> [String] {
        Array(Set(t.map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }.filter { !$0.isEmpty }.map { String($0.prefix(30)) })).sorted().prefix(10).map { $0 }
    }

    static func parseTags(_ s: String) -> [String] { cleanTags(s.split(whereSeparator: { $0 == "," || $0 == String(localized: "،") || $0 == " " }).map(String.init)) }

    /// «إنشاء GIF»: up to 6 s of a video → looping animated GIF, 10 fps, ≤ 360 px (ImageIO, no libraries).
    static func fromVideo(_ url: URL, start: Double, length: Double) async throws -> Data {
        let asset = AVURLAsset(url: url)
        let gen = AVAssetImageGenerator(asset: asset)
        gen.appliesPreferredTrackTransform = true
        gen.maximumSize = CGSize(width: 360, height: 360)
        gen.requestedTimeToleranceBefore = CMTime(value: 1, timescale: 30)
        gen.requestedTimeToleranceAfter = CMTime(value: 1, timescale: 30)
        let fps = 10.0
        let len = min(max(length, 0.5), 6)
        let count = Int(len * fps)
        let out = NSMutableData()
        guard let dst = CGImageDestinationCreateWithData(out, UTType.gif.identifier as CFString, count, nil) else { throw PM1Error.badMessage }
        CGImageDestinationSetProperties(dst, [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFLoopCount: 0]] as CFDictionary)
        let frameProps = [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFDelayTime: 1 / fps, kCGImagePropertyGIFUnclampedDelayTime: 1 / fps]] as CFDictionary
        var added = 0
        for i in 0..<count {
            let t = CMTime(seconds: start + Double(i) / fps, preferredTimescale: 600)
            guard case let (cg, _)? = try? await gen.image(at: t) else { continue }
            CGImageDestinationAddImage(dst, cg, frameProps)
            added += 1
        }
        guard added > 0, CGImageDestinationFinalize(dst) else { throw PM1Error.badMessage }
        return out as Data
    }
}
