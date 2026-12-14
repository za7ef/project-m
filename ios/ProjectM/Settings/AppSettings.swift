// Copyright © 2026 za7ef
// 2.4: appearance, privacy and chat settings. Stored on the device (settings.json) and inside the encrypted backup.
import SwiftUI

struct RGBA: Codable, Equatable, Hashable {
    var r: Double, g: Double, b: Double, a: Double = 1
    var color: Color { Color(.sRGB, red: r, green: g, blue: b, opacity: a) }

    init(_ r: Double, _ g: Double, _ b: Double, _ a: Double = 1) { self.r = r; self.g = g; self.b = b; self.a = a }
    init(_ c: Color) {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 1
        UIColor(c).getRed(&r, green: &g, blue: &b, alpha: &a)
        self.init(Double(r), Double(g), Double(b), Double(a))
    }

    /// WCAG relative luminance; text on top is white or black, whichever contrasts more.
    var luminance: Double {
        func ch(_ v: Double) -> Double { v <= 0.03928 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch(r) + 0.7152 * ch(g) + 0.0722 * ch(b)
    }
    var textColor: Color { luminance > 0.4 ? .black : .white }

    static let blue = RGBA(0.04, 0.52, 1.0)
    static let green = RGBA(0.20, 0.78, 0.35)
    static let purple = RGBA(0.55, 0.35, 0.95)
    static let orange = RGBA(1.0, 0.58, 0.0)
    static let pink = RGBA(1.0, 0.30, 0.55)
    static let graphite = RGBA(0.36, 0.38, 0.42)
    static let lightGray = RGBA(0.91, 0.91, 0.93)
    static let darkGray = RGBA(0.20, 0.20, 0.22)
}

struct Wallpaper: Codable, Equatable {
    enum Kind: String, Codable { case none, solid, gradient, photo, aurora, mesh }   // 2.10.6: aurora, mesh = animated
    var kind: Kind = .none
    var colors: [RGBA] = []
    var photoFile: String?        // in MediaStore
    var dim: Double = 0.2         // 0…0.8 black overlay

    static let none = Wallpaper()
    static let solids: [RGBA] = [RGBA(0.93, 0.90, 0.85), RGBA(0.80, 0.88, 0.95), RGBA(0.86, 0.93, 0.86), RGBA(0.12, 0.13, 0.16), RGBA(0.25, 0.15, 0.30)]
    static let gradients: [[RGBA]] = [
        [RGBA(0.36, 0.25, 0.85), RGBA(0.95, 0.40, 0.60)],
        [RGBA(0.05, 0.45, 0.85), RGBA(0.20, 0.85, 0.75)],
        [RGBA(1.0, 0.62, 0.25), RGBA(0.95, 0.30, 0.35)],
        [RGBA(0.10, 0.12, 0.20), RGBA(0.25, 0.30, 0.45)],
        [RGBA(0.75, 0.90, 0.70), RGBA(0.35, 0.65, 0.55)],
    ]
    /// 2.10.6: animated backgrounds. aurora: [night base, ray color 1, ray color 2]; mesh: three flowing colors.
    static let animated: [Wallpaper] = [
        Wallpaper(kind: .aurora, colors: [RGBA(0.03, 0.02, 0.10), RGBA(0.55, 0.25, 1.0), RGBA(0.30, 0.20, 0.95)], dim: 0),
        Wallpaper(kind: .aurora, colors: [RGBA(0.01, 0.05, 0.08), RGBA(0.20, 0.95, 0.60), RGBA(0.10, 0.60, 0.85)], dim: 0),
        Wallpaper(kind: .aurora, colors: [RGBA(0.06, 0.02, 0.06), RGBA(1.0, 0.35, 0.55), RGBA(0.95, 0.60, 0.25)], dim: 0),
        Wallpaper(kind: .mesh, colors: [RGBA(0.55, 0.85, 0.30), RGBA(0.98, 0.85, 0.25), RGBA(0.20, 0.60, 0.35)], dim: 0.1),
        Wallpaper(kind: .mesh, colors: [RGBA(0.10, 0.40, 0.90), RGBA(0.25, 0.85, 0.90), RGBA(0.05, 0.15, 0.45)], dim: 0.1),
        Wallpaper(kind: .mesh, colors: [RGBA(0.95, 0.45, 0.30), RGBA(0.98, 0.75, 0.40), RGBA(0.70, 0.20, 0.50)], dim: 0.1),
    ]
}

enum AutoDownload: String, Codable, CaseIterable {
    case always, wifi, never
    var title: String { switch self { case .always: String(localized: "Wi‑Fi والبيانات"); case .wifi: String(localized: "Wi‑Fi فقط"); case .never: String(localized: "أبدًا") } }
}

struct AppSettings: Codable, Equatable {
    enum ThemeMode: String, Codable, CaseIterable { case system, light, dark
        var title: String { switch self { case .system: String(localized: "تلقائي"); case .light: String(localized: "فاتح"); case .dark: String(localized: "داكن") } }
        var scheme: ColorScheme? { switch self { case .system: nil; case .light: .light; case .dark: .dark } }
    }
    enum Density: String, Codable, CaseIterable { case regular, compact
        var title: String { self == .regular ? String(localized: "عادي") : String(localized: "مضغوط") }
    }

    // المظهر
    var sentColor: RGBA = .blue
    var receivedColor: RGBA? = nil           // nil = system gray (light/dark aware)
    var accent: RGBA = .blue
    var density: Density = .regular
    var showPreview = true
    var theme: ThemeMode = .system
    var textSize: Double = 17
    var wallpaper: Wallpaper = .none
    // الخصوصية
    var readReceipts = true
    var typingIndicator = true
    var appLock = false
    var hideInSwitcher = false
    var linkPreviews = true                  // 2.10.4 «معاينة الروابط»
    // المحادثات
    var enterToSend = false
    // 2.5 التحديثات
    var statusExcept: [String] = []          // contacts who don't see my statuses
    var statusMuted: [String] = []           // contacts whose statuses go to «مكتومة»
    var autoPhoto: AutoDownload = .always
    var autoVoice: AutoDownload = .always
    var autoVideo: AutoDownload = .wifi
    var autoFile: AutoDownload = .wifi
    // 2.8
    var presenceHidden = false               // «آخر ظهور والاتصال»: لا أحد (reciprocal)
    var saveToPhotos = false                 // default for «حفظ في الصور»
    var chatSounds = true                    // «أصوات الإرسال والاستلام»

    static let presets: [(String, RGBA)] = [(String(localized: "أزرق"), .blue), (String(localized: "أخضر"), .green), (String(localized: "بنفسجي"), .purple), (String(localized: "برتقالي"), .orange), (String(localized: "وردي"), .pink), (String(localized: "جرافيت"), .graphite)]

    // decode older/partial files: every field falls back to its default
    init() {}
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let d = AppSettings()
        sentColor = (try? c.decode(RGBA.self, forKey: .sentColor)) ?? d.sentColor
        receivedColor = try? c.decodeIfPresent(RGBA.self, forKey: .receivedColor)
        accent = (try? c.decode(RGBA.self, forKey: .accent)) ?? d.accent
        density = (try? c.decode(Density.self, forKey: .density)) ?? d.density
        showPreview = (try? c.decode(Bool.self, forKey: .showPreview)) ?? d.showPreview
        theme = (try? c.decode(ThemeMode.self, forKey: .theme)) ?? d.theme
        textSize = (try? c.decode(Double.self, forKey: .textSize)) ?? d.textSize
        wallpaper = (try? c.decode(Wallpaper.self, forKey: .wallpaper)) ?? d.wallpaper
        readReceipts = (try? c.decode(Bool.self, forKey: .readReceipts)) ?? d.readReceipts
        typingIndicator = (try? c.decode(Bool.self, forKey: .typingIndicator)) ?? d.typingIndicator
        appLock = (try? c.decode(Bool.self, forKey: .appLock)) ?? d.appLock
        hideInSwitcher = (try? c.decode(Bool.self, forKey: .hideInSwitcher)) ?? d.hideInSwitcher
        enterToSend = (try? c.decode(Bool.self, forKey: .enterToSend)) ?? d.enterToSend
        statusExcept = (try? c.decode([String].self, forKey: .statusExcept)) ?? []
        statusMuted = (try? c.decode([String].self, forKey: .statusMuted)) ?? []
        autoPhoto = (try? c.decode(AutoDownload.self, forKey: .autoPhoto)) ?? d.autoPhoto
        autoVoice = (try? c.decode(AutoDownload.self, forKey: .autoVoice)) ?? d.autoVoice
        autoVideo = (try? c.decode(AutoDownload.self, forKey: .autoVideo)) ?? d.autoVideo
        autoFile = (try? c.decode(AutoDownload.self, forKey: .autoFile)) ?? d.autoFile
        presenceHidden = (try? c.decode(Bool.self, forKey: .presenceHidden)) ?? false
        saveToPhotos = (try? c.decode(Bool.self, forKey: .saveToPhotos)) ?? false
        chatSounds = (try? c.decode(Bool.self, forKey: .chatSounds)) ?? true
        linkPreviews = (try? c.decode(Bool.self, forKey: .linkPreviews)) ?? true
    }

    func receivedFill(_ scheme: ColorScheme) -> Color {
        receivedColor?.color ?? (scheme == .dark ? RGBA.darkGray.color : RGBA.lightGray.color)
    }
    func receivedText(_ scheme: ColorScheme) -> Color {
        receivedColor?.textColor ?? .primary
    }
}

extension LocalStore {
    static var settingsURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("settings.json") }
    static var groupsURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("groups.json") }
    static var stickersURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("stickers.json") }
    static var listsURL: URL { chatsURL.deletingLastPathComponent().appendingPathComponent("lists.json") }

    static func loadJSON<T: Decodable>(_ type: T.Type, _ url: URL) -> T? {
        guard let d = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(T.self, from: d)
    }
    static func saveJSON<T: Encodable>(_ v: T, _ url: URL) {
        guard let d = try? JSONEncoder().encode(v) else { return }
        var u = url
        try? d.write(to: u, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        var rv = URLResourceValues(); rv.isExcludedFromBackup = true; try? u.setResourceValues(rv)
    }
    static func wipeExtras() {
        for u in [settingsURL, groupsURL, listsURL, statusesURL, stickersURL] { try? FileManager.default.removeItem(at: u) }
    }
}
