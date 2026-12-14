// Copyright © 2026 za7ef
// 2.10.4: link previews like WhatsApp. The SENDER's phone fetches the page while the message is typed and the
// result (title, description, site, a small JPEG and a video flag) travels inside the end-to-end encrypted message
// as "link". The receiver never opens the URL, so its IP address never reaches the site.
// Same rules as Android 1.9.2: https only, 5 s timeouts, 512 KB of HTML at most, up to 5 redirects, and every hop's
// host must resolve to a public address. LinkPresentation (Apple) is the fallback when the page has no usable tags.

import Foundation
import UIKit
import LinkPresentation

struct LinkPreview: Codable, Equatable, Hashable {
    var url: String
    var title: String
    var desc: String?
    var site: String?
    var image: Data?          // JPEG ≤ 30 KB, ≤ 300 px (base64 in JSON, like Android)
    var video: Bool?
    var duration: Int?

    var domain: String {
        guard let h = URL(string: url)?.host() else { return url }
        return h.hasPrefix("www.") ? String(h.dropFirst(4)) : h
    }

    /// The wire form: plain JSON types for JSONSerialization; the same keys Android stores.
    var payload: [String: Any] {
        var d: [String: Any] = ["url": url, "title": title]
        if let desc, !desc.isEmpty { d["desc"] = desc }
        if let site, !site.isEmpty { d["site"] = site }
        if let image { d["image"] = image.base64EncodedString() }
        if video == true { d["video"] = true }
        if let duration { d["duration"] = duration }
        return d
    }

    static let maxImageWire = 48 * 1024

    /// Receiver side: only well-formed, bounded fields (old or hostile senders can't bloat the chat).
    init?(payload raw: Any?) {
        guard let o = raw as? [String: Any] else { return nil }
        func str(_ k: String, _ max: Int) -> String {
            String(((o[k] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(max))
        }
        let u = str("url", 2048)
        guard u.lowercased().hasPrefix("https://") else { return nil }
        let img = (o["image"] as? String).flatMap { Data(base64Encoded: $0, options: .ignoreUnknownCharacters) }.flatMap { $0.count <= Self.maxImageWire ? $0 : nil }
        let t = str("title", 300), d = str("desc", 600)
        guard !t.isEmpty || !d.isEmpty || img != nil else { return nil }
        url = u; title = t; desc = d.isEmpty ? nil : d
        let s = str("site", 100); site = s.isEmpty ? nil : s
        image = img
        video = (o["video"] as? Bool) == true ? true : nil
        duration = (o["duration"] as? Int).flatMap { (1...864_000).contains($0) ? $0 : nil }
    }

    init(url: String, title: String, desc: String? = nil, site: String? = nil, image: Data? = nil, video: Bool? = nil, duration: Int? = nil) {
        self.url = url; self.title = title; self.desc = desc; self.site = site; self.image = image; self.video = video; self.duration = duration
    }

    // MARK: URLs in text

    private static let urlRegex = try! NSRegularExpression(pattern: #"https?://[^\s<>"'«»]+"#, options: [.caseInsensitive])
    private static let trailing: Set<Character> = [".", ",", ";", ":", "!", "?", ")", "]", "}", "،", "؛", "؟"]

    /// Every URL in `text`, trailing punctuation trimmed (also used for tappable links).
    static func urls(in text: String) -> [String] {
        let ns = text as NSString
        return urlRegex.matches(in: text, range: NSRange(location: 0, length: ns.length)).map { m in
            var s = ns.substring(with: m.range)
            while let l = s.last, trailing.contains(l), s.count > 1 { s.removeLast() }
            return s
        }
    }

    /// The first https URL (only https is fetched).
    static func firstURL(in text: String) -> String? {
        guard let s = urls(in: text).first, s.lowercased().hasPrefix("https://"), URL(string: s)?.host() != nil else { return nil }
        return s
    }
}

// MARK: fetching

enum LinkPreviewFetcher {
    static let timeout: TimeInterval = 5
    static let maxHTML = 512 * 1024
    static let maxImageIn = 3 * 1024 * 1024
    static let maxImageOut = 30 * 1024
    static let imageSide: CGFloat = 300
    // Many sites (X, Instagram, TikTok) only serve og: tags to link-preview crawlers; Signal uses the same agent.
    static let agent = "WhatsApp/2"

    static func fetch(_ url: String) async -> LinkPreview? {
        if let id = youtubeID(url) { return await youtube(url, id: id) }
        if let p = await page(url) { return p }
        return await fallback(url)
    }

    static func page(_ url: String) async -> LinkPreview? {
        guard let got = await get(url, cap: maxHTML, html: true) else { return nil }
        let (body, final, cs) = got
        let html = String(data: body, encoding: cs) ?? String(decoding: body, as: UTF8.self)
        let meta = metaTags(html)
        func m(_ keys: String...) -> String? { keys.lazy.compactMap { meta[$0].flatMap { $0.isEmpty ? nil : $0 } }.first }
        var title = m("og:title", "twitter:title") ?? ""
        if title.isEmpty, let r = html.range(of: #"<title[^>]*>([\s\S]*?)</title>"#, options: [.regularExpression, .caseInsensitive]) {
            title = decodeEntities(String(html[r]).replacingOccurrences(of: #"<[^>]+>"#, with: "", options: .regularExpression))
                .trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let desc = m("og:description", "twitter:description", "description") ?? ""
        let site = m("og:site_name", "application-name") ?? ""
        let imgRef = m("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src") ?? iconHref(html)
        let host = final.host()?.lowercased() ?? ""
        let video = (m("og:type") ?? "").hasPrefix("video") || meta["og:video"] != nil || meta["og:video:url"] != nil || isVideoHost(host, final.path())
        let dur = m("og:video:duration", "video:duration").flatMap { Int($0) } ?? meta["duration"].flatMap(isoDuration)
        var image: Data?
        if let ref = imgRef, let u = URL(string: ref.trimmingCharacters(in: .whitespaces), relativeTo: final)?.absoluteURL, u.scheme == "https" {
            image = await thumbnail(u.absoluteString)
        }
        guard !title.isEmpty || !desc.isEmpty || image != nil else { return nil }
        return LinkPreview(url: url, title: String(title.prefix(300)), desc: desc.isEmpty ? nil : String(desc.prefix(600)),
                           site: site.isEmpty ? nil : String(site.prefix(100)), image: image, video: video ? true : nil, duration: dur)
    }

    /// Apple's LinkPresentation: title, image and video (it has no public description field).
    @MainActor static func fallback(_ url: String) async -> LinkPreview? {
        guard let u = URL(string: url), await isPublicHost(u.host()) else { return nil }
        let p = LPMetadataProvider()
        p.timeout = timeout
        p.shouldFetchSubresources = true
        guard let md = try? await p.startFetchingMetadata(for: u) else { return nil }
        let title = md.title ?? ""
        var image: Data?
        if let ip = md.imageProvider ?? md.iconProvider { image = await load(ip).flatMap(jpeg) }
        guard !title.isEmpty || image != nil else { return nil }
        let video = md.videoProvider != nil || md.remoteVideoURL != nil
        return LinkPreview(url: url, title: String(title.prefix(300)), image: image, video: video ? true : nil)
    }

    private static func load(_ ip: NSItemProvider) async -> UIImage? {
        await withCheckedContinuation { c in
            guard ip.canLoadObject(ofClass: UIImage.self) else { c.resume(returning: nil); return }
            ip.loadObject(ofClass: UIImage.self) { o, _ in c.resume(returning: o as? UIImage) }
        }
    }

    static func isVideoHost(_ host: String, _ path: String) -> Bool {
        host.hasSuffix("tiktok.com")
        || (host.hasSuffix("instagram.com") && (path.hasPrefix("/reel") || path.hasPrefix("/tv/")))
        || ((host.hasSuffix("x.com") || host.hasSuffix("twitter.com")) && path.contains("/video/"))
    }

    /// YouTube: oEmbed (title, channel), the i.ytimg thumbnail, and the length when the page gives it within the cap.
    static func youtube(_ url: String, id: String) async -> LinkPreview? {
        let q = url.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? url
        var title = "", author = ""
        if let got = await get("https://www.youtube.com/oembed?format=json&url=" + q, cap: 64 * 1024, html: false),
           let o = try? JSONSerialization.jsonObject(with: got.0) as? [String: Any] {
            title = o["title"] as? String ?? ""; author = o["author_name"] as? String ?? ""
        }
        var dur: Int?
        if !title.isEmpty, let got = await get("https://www.youtube.com/watch?v=" + id, cap: maxHTML, html: true) {
            let h = String(decoding: got.0, as: UTF8.self)
            if let r = h.range(of: #""lengthSeconds":"\d+""#, options: .regularExpression) {
                dur = Int(h[r].filter(\.isNumber))
            } else if let r = h.range(of: #"itemprop="duration" content="[^"]+""#, options: .regularExpression) {
                dur = isoDuration(String(h[r].split(separator: "\"")[3]))
            }
        }
        let image = await thumbnail("https://i.ytimg.com/vi/\(id)/hqdefault.jpg")
        guard !title.isEmpty || image != nil else { return nil }
        return LinkPreview(url: url, title: String(title.prefix(300)), desc: author.isEmpty ? nil : String(author.prefix(600)),
                           site: "YouTube", image: image, video: true, duration: (dur ?? 0) > 0 ? dur : nil)
    }

    static func youtubeID(_ url: String) -> String? {
        guard let c = URLComponents(string: url), var host = c.host?.lowercased() else { return nil }
        for p in ["www.", "m.", "music."] where host.hasPrefix(p) { host.removeFirst(p.count) }
        let parts = c.path.split(separator: "/").map(String.init)
        var id: String?
        if host == "youtu.be" { id = parts.first }
        else if host == "youtube.com" && c.path == "/watch" { id = c.queryItems?.first { $0.name == "v" }?.value }
        else if host == "youtube.com", parts.count >= 2, ["shorts", "live", "embed"].contains(parts[0]) { id = parts[1] }
        guard let id, id.range(of: #"^[A-Za-z0-9_-]{6,20}$"#, options: .regularExpression) != nil else { return nil }
        return id
    }

    /// ISO-8601 duration (PT1H2M3S) in seconds.
    static func isoDuration(_ s: String) -> Int? {
        let ns = s.trimmingCharacters(in: .whitespaces)
        guard let re = try? NSRegularExpression(pattern: #"^P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$"#),
              let m = re.firstMatch(in: ns, range: NSRange(ns.startIndex..., in: ns)) else { return nil }
        func g(_ i: Int) -> Int { Range(m.range(at: i), in: ns).flatMap { Int(ns[$0]) } ?? 0 }
        let t = g(1) * 86400 + g(2) * 3600 + g(3) * 60 + g(4)
        return t > 0 ? t : nil
    }

    // MARK: image

    static func thumbnail(_ url: String) async -> Data? {
        guard let got = await get(url, cap: maxImageIn, html: false), let img = UIImage(data: got.0) else { return nil }
        return jpeg(img)
    }

    /// ≤ 300 px long side, white behind transparency, JPEG ≤ 30 KB.
    static func jpeg(_ img: UIImage) -> Data? {
        let s = img.size
        guard s.width > 0, s.height > 0 else { return nil }
        let k = min(1, imageSide / max(s.width, s.height))
        let size = CGSize(width: max(1, (s.width * k).rounded()), height: max(1, (s.height * k).rounded()))
        let f = UIGraphicsImageRendererFormat(); f.scale = 1; f.opaque = true
        let out = UIGraphicsImageRenderer(size: size, format: f).image { c in
            UIColor.white.setFill(); c.fill(CGRect(origin: .zero, size: size))
            img.draw(in: CGRect(origin: .zero, size: size))
        }
        for q in stride(from: 0.8, through: 0.35, by: -0.15) {
            if let d = out.jpegData(compressionQuality: q), d.count <= maxImageOut { return d }
        }
        return nil
    }

    // MARK: http

    /// Checks every redirect hop (https, public host, at most 5).
    final class Guard: NSObject, URLSessionTaskDelegate {
        var hops = 0
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest) async -> URLRequest? {
            hops += 1
            guard hops <= 5, let u = request.url, u.scheme == "https", await LinkPreviewFetcher.isPublicHost(u.host()) else { return nil }
            var r = request; r.setValue(LinkPreviewFetcher.agent, forHTTPHeaderField: "User-Agent")
            return r
        }
    }

    static func get(_ url: String, cap: Int, html: Bool) async -> (Data, URL, String.Encoding)? {
        guard let u = URL(string: url), u.scheme == "https", await isPublicHost(u.host()) else { return nil }
        let cfg = URLSessionConfiguration.ephemeral
        cfg.timeoutIntervalForRequest = timeout; cfg.timeoutIntervalForResource = timeout * 2
        cfg.httpCookieStorage = nil; cfg.urlCache = nil; cfg.httpShouldSetCookies = false
        let session = URLSession(configuration: cfg)
        defer { session.finishTasksAndInvalidate() }
        var req = URLRequest(url: u)
        req.setValue(agent, forHTTPHeaderField: "User-Agent")
        req.setValue(html ? "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5" : "*/*", forHTTPHeaderField: "Accept")
        req.setValue((Locale.preferredLanguages.first ?? "ar") + ",en;q=0.7", forHTTPHeaderField: "Accept-Language")
        do {
            let (bytes, resp) = try await session.bytes(for: req, delegate: Guard())
            guard let h = resp as? HTTPURLResponse, (200...299).contains(h.statusCode), let final = h.url,
                  final.scheme == "https" else { bytes.task.cancel(); return nil }
            let type = (h.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
            if html && !(type.isEmpty || type.contains("html")) { bytes.task.cancel(); return nil }
            if !html && h.expectedContentLength > Int64(cap) { bytes.task.cancel(); return nil }
            var data = Data(); data.reserveCapacity(min(cap, 64 * 1024))
            var over = false
            for try await b in bytes {
                if data.count >= cap { over = true; break }
                data.append(b)
            }
            bytes.task.cancel()
            if over && !html { return nil }          // an image over the cap is dropped, HTML is cut
            var enc = String.Encoding.utf8
            if let r = type.range(of: #"charset=[\w-]+"#, options: .regularExpression) {
                let name = String(type[r].dropFirst(8)) as CFString
                let ce = CFStringConvertIANACharSetNameToEncoding(name)
                if ce != kCFStringEncodingInvalidId { enc = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(ce)) }
            }
            return (data, final, enc)
        } catch { return nil }
    }

    /// Every address the host resolves to must be public (SSRF guard, also checked on each redirect).
    static func isPublicHost(_ host: String?) async -> Bool {
        guard var h = host?.lowercased(), !h.isEmpty else { return false }
        h = h.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        if h == "localhost" || h.hasSuffix(".localhost") || h.hasSuffix(".local") || h.hasSuffix(".internal") { return false }
        let name = h
        return await Task.detached { () -> Bool in
            var hints = addrinfo(); hints.ai_socktype = SOCK_STREAM
            var res: UnsafeMutablePointer<addrinfo>?
            guard getaddrinfo(name, nil, &hints, &res) == 0, let first = res else { return false }
            defer { freeaddrinfo(first) }
            var any = false
            for p in sequence(first: first, next: { $0.pointee.ai_next }) {
                guard let sa = p.pointee.ai_addr else { continue }
                any = true
                if sa.pointee.sa_family == sa_family_t(AF_INET) {
                    let b = sa.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { withUnsafeBytes(of: $0.pointee.sin_addr) { Array($0) } }
                    if !LinkPreviewFetcher.isPublicV4(b) { return false }
                } else if sa.pointee.sa_family == sa_family_t(AF_INET6) {
                    let b = sa.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { withUnsafeBytes(of: $0.pointee.sin6_addr) { Array($0) } }
                    if !LinkPreviewFetcher.isPublicV6(b) { return false }
                } else { return false }
            }
            return any
        }.value
    }

    static func isPublicV4(_ b: [UInt8]) -> Bool {
        guard b.count == 4 else { return false }
        let x = b[0], y = b[1]
        if x == 0 || x == 10 || x == 127 || x >= 224 { return false }      // this-net, private, loopback, multicast/reserved
        if x == 169 && y == 254 { return false }                            // link-local
        if x == 172 && (16...31).contains(y) { return false }
        if x == 192 && y == 168 { return false }
        if x == 100 && (64...127).contains(y) { return false }              // carrier-grade NAT
        if x == 192 && y == 0 && b[2] == 0 { return false }
        if x == 198 && (y == 18 || y == 19) { return false }
        return true
    }

    static func isPublicV6(_ b: [UInt8]) -> Bool {
        guard b.count == 16 else { return false }
        if b.allSatisfy({ $0 == 0 }) { return false }                       // ::
        if b[0..<15].allSatisfy({ $0 == 0 }) && b[15] == 1 { return false } // ::1
        if b[0] & 0xFE == 0xFC { return false }                             // fc00::/7
        if b[0] == 0xFE && b[1] & 0xC0 == 0x80 { return false }             // fe80::/10
        if b[0] == 0xFF { return false }                                    // multicast
        if b[0..<10].allSatisfy({ $0 == 0 }) && b[10] == 0xFF && b[11] == 0xFF { return isPublicV4(Array(b[12..<16])) }
        return true
    }

    // MARK: html

    private static let metaRe = try! NSRegularExpression(pattern: #"<meta\b[^>]*>"#, options: .caseInsensitive)
    private static let linkRe = try! NSRegularExpression(pattern: #"<link\b[^>]*>"#, options: .caseInsensitive)
    private static let attrRe = try! NSRegularExpression(pattern: #"([a-zA-Z:-]+)\s*=\s*("([^"]*)"|'([^']*)'|([^\s>]+))"#)

    private static func attrs(_ tag: String) -> [String: String] {
        let ns = tag as NSString
        var out: [String: String] = [:]
        for m in attrRe.matches(in: tag, range: NSRange(location: 0, length: ns.length)) {
            let k = ns.substring(with: m.range(at: 1)).lowercased()
            let v = [3, 4, 5].lazy.compactMap { i in m.range(at: i).location != NSNotFound ? ns.substring(with: m.range(at: i)) : nil }.first ?? ""
            if out[k] == nil { out[k] = v }
        }
        return out
    }

    private static func head(_ html: String) -> String {
        html.range(of: "</head>", options: .caseInsensitive).map { String(html[..<$0.lowerBound]) } ?? html
    }

    /// property/name/itemprop → content (first wins), keys lower-cased.
    static func metaTags(_ html: String) -> [String: String] {
        let h = head(html), ns = h as NSString
        var out: [String: String] = [:]
        for m in metaRe.matches(in: h, range: NSRange(location: 0, length: ns.length)) {
            let a = attrs(ns.substring(with: m.range))
            guard let k = (a["property"] ?? a["name"] ?? a["itemprop"])?.lowercased(), let c = a["content"], out[k] == nil else { continue }
            out[k] = decodeEntities(c).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return out
    }

    private static func iconHref(_ html: String) -> String? {
        let h = head(html), ns = h as NSString
        let links = linkRe.matches(in: h, range: NSRange(location: 0, length: ns.length)).map { attrs(ns.substring(with: $0.range)) }
        let l = links.first { ($0["rel"] ?? "").lowercased().contains("apple-touch-icon") }
            ?? links.first { ($0["rel"] ?? "").lowercased().split(separator: " ").contains("icon") }
        return l?["href"].map(decodeEntities)
    }

    static func decodeEntities(_ s: String) -> String {
        guard s.contains("&") else { return s }
        let named = ["amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'", "nbsp": " ", "hellip": "…",
                     "mdash": "—", "ndash": "–", "rsquo": "’", "lsquo": "‘", "ldquo": "“", "rdquo": "”"]
        var out = "", rest = Substring(s)
        while let amp = rest.firstIndex(of: "&") {
            out += rest[..<amp]
            let after = rest[rest.index(after: amp)...]
            if let semi = after.prefix(12).firstIndex(of: ";") {
                let e = String(after[..<semi])
                var rep: String?
                if e.hasPrefix("#x") || e.hasPrefix("#X") { rep = UInt32(e.dropFirst(2), radix: 16).flatMap { Unicode.Scalar($0) }.map { String(Character($0)) } }
                else if e.hasPrefix("#") { rep = UInt32(e.dropFirst()).flatMap { Unicode.Scalar($0) }.map { String(Character($0)) } }
                else { rep = named[e.lowercased()] }
                if let rep { out += rep; rest = after[after.index(after: semi)...]; continue }
            }
            out += "&"; rest = after
        }
        return out + rest
    }
}
