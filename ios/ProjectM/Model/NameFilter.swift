// Copyright © 2026 za7ef
// 2.11: offensive and reserved name filter. Same rules as server/src/names.ts (authoritative for @handles);
// nicknames and statuses are end-to-end encrypted, so they are checked here on the device.
import Foundation

enum NameFilter {
    private static let EN_SUB: [String] = ["fuck", "fuk", "fck", "fvck", "fock", "shit", "bitch", "nigger", "nigga", "faggot", "whore", "pussy", "asshole", "bastard", "porn", "penis", "vagina", "boobs", "horny", "hentai", "motherf", "dildo", "blowjob", "handjob", "cumshot", "killyourself", "hitler", "terrorist"]
    private static let EN_TOKEN: [String] = ["cunt", "slut", "dick", "cock", "xxx", "rape", "sex", "sexy", "nude", "nudes", "naked", "milf", "kys", "nazi", "isis", "anal", "tits", "twat", "wank", "rapist", "pedo", "pedophile"]
    private static let AZ_SUB: [String] = ["sharmoot", "sharmot", "sharmut", "sharmout", "manyak", "manyok", "manyook", "mnyok", "metnak", "mitnak", "mtnak", "gahba", "qahba", "ga7ba", "qa7ba", "9a7ba", "kosomak", "kosomk", "kusomak", "kusomk", "kosom", "kusom", "kosemak", "ksomk", "mo3ras", "m3ras", "m3rs", "dayooth", "dayoth", "dayou", "yakalb", "ibnalkalb", "ebnalkalb", "ibnelkalb", "yahmar", "ya7mar", "ya7ayawan", "yahayawan", "neekak", "nikomak"]
    private static let AZ_TOKEN: [String] = ["kos", "kus", "kuss", "koss", "zib", "zebi", "zby", "zbi", "teez", "tiz", "teze", "neek", "nayek", "khara", "5ara", "5ra", "khra", "3ars", "3rs", "khawal", "5awal", "loti", "louti", "lo6i", "zamel", "zaml", "gawad", "qawad", "gwad", "zg", "zig", "zeg", "nyk", "neej", "manyoj"]
    private static let RESERVED: [String] = ["admin", "administrator", "support", "helpdesk", "official", "moderator", "security", "staff", "quest", "wasm", "wasmchat", "huawei", "appgallery", "apple", "google", "android", "developer", "za7ef", "verified"]
    private static let RESERVED_EXACT: [String] = ["help", "mod", "system", "root", "team", "ios", "server", "owner", "dev", "service", "account", "info", "news", "null", "undefined", "test", "user", "anonymous"]
    private static let AR_SUB: [String] = ["شرموط", "قحبه", "منيوك", "منيوج", "متناك", "معرص", "عاهره", "دعاره", "ديوث", "كسمك", "كسامك", "كساختك", "كسختك", "اباحي", "نياك", "ياكلب", "ابنالكلب", "يلعنابوك", "يلعنامك", "يلعندينك", "ابنالحرام", "ابنالشرموطه", "ياحيوان", "ياحمار"]
    private static let AR_TOKEN: [String] = ["كس", "كسك", "زب", "زبي", "زبه", "زبك", "طيز", "طيزك", "نيك", "نيج", "انيك", "ينيك", "عرص", "خول", "لوطي", "زامل", "خرا", "خره", "زق", "قواد", "مخنث", "شاذ", "سكس", "سكسي", "قحاب", "منيج", "كلب", "حمار", "حيوان"]
    private static let AR_ONLY_AFTER_YA: [String] = ["كلب", "حمار", "حيوان"]
    private static let AR_PREFIXES: [String] = ["يال", "وال", "يا", "ال"]

    private static let LEET: [Character: Character] = ["0": "o", "1": "i", "3": "e", "4": "a", "5": "s", "7": "t", "8": "b", "9": "g", "@": "a", "$": "s", "!": "i"]
    private static let AZ: [Character: Character] = ["0": "o", "1": "i", "@": "a", "$": "s", "!": "i"]

    private static func re(_ s: String, _ p: String, _ r: String = "") -> String {
        s.replacingOccurrences(of: p, with: r, options: .regularExpression)
    }
    private static func collapse(_ s: String) -> String { re(s, "(.)\\1+", "$1") }
    private static func map(_ s: String, _ m: [Character: Character]) -> String { String(s.lowercased().map { m[$0] ?? $0 }) }
    private static func enNorm(_ s: String) -> String { collapse(re(map(s, LEET), "[^a-z]")) }
    private static func azNorm(_ s: String) -> String { collapse(re(map(s, AZ), "[^a-z0-9]")) }
    private static func arNorm(_ s: String) -> String {
        var t = re(s, "[\\u064B-\\u0652\\u0670\\u0640]")
        t = re(t, "[أإآٱ]", "ا")
        for (a, b) in [("ة", "ه"), ("ى", "ي"), ("ؤ", "و"), ("ئ", "ي"), ("ک", "ك"), ("ی", "ي")] { t = t.replacingOccurrences(of: a, with: b) }
        return collapse(re(t, "[^\\u0621-\\u064A]"))
    }
    private static func split(_ s: String, _ p: String) -> [String] {
        re(s, p, "\u{1F}").components(separatedBy: "\u{1F}").filter { !$0.isEmpty }
    }

    enum Problem { case reserved, offensive }

    /// For @handles (a-z 0-9 _).
    static func checkHandle(_ handle: String) -> Problem? {
        let h = handle.lowercased()
        let plain = re(h, "[^a-z]")
        let toks = split(h, "[_.\\-\\s]+")
        let plainToks = toks.map { re($0, "[^a-z]") }.filter { !$0.isEmpty }
        if RESERVED.contains(where: { plain == $0 || plainToks.contains($0) || plain.hasPrefix($0) }) || RESERVED_EXACT.contains(plain) { return .reserved }
        let en = enNorm(h), az = azNorm(h)
        let enToks = Set([en, collapse(plain)] + toks.map(enNorm) + plainToks.map(collapse))
        let azToks = Set([az] + toks.map(azNorm) + toks.map { azNorm(re($0, "\\d+$")) })
        if EN_SUB.contains(where: { let n = enNorm($0); return !n.isEmpty && en.contains(n) }) { return .offensive }
        if AZ_SUB.contains(where: { let n = azNorm($0); return !n.isEmpty && az.contains(n) }) { return .offensive }
        if EN_TOKEN.contains(where: { enToks.contains(enNorm($0)) }) || AZ_TOKEN.contains(where: { azToks.contains(azNorm($0)) }) { return .offensive }
        return nil
    }

    private static func latinBad(_ tok: String) -> Bool {
        let en = enNorm(tok), az = azNorm(tok)
        if en.isEmpty && az.isEmpty { return false }
        if EN_SUB.contains(where: { let n = enNorm($0); return !n.isEmpty && en.contains(n) }) { return true }
        if AZ_SUB.contains(where: { let n = azNorm($0); return !n.isEmpty && az.contains(n) }) { return true }
        if EN_TOKEN.contains(where: { enNorm($0) == en }) { return true }
        let az2 = azNorm(re(tok, "\\d+$"))
        return AZ_TOKEN.contains(where: { azNorm($0) == az || azNorm($0) == az2 })
    }

    /// true if a nickname or status contains an offensive word (Arabic or Latin).
    static func textBad(_ text: String) -> Bool {
        let raw = text.lowercased()
        for w in split(raw, "[\\s،,;:!?؟()\\[\\]{}\"'«»]+") {
            for t in split(w, "[_.\\-]+") + [w] where t.range(of: "[a-z0-9@$]", options: .regularExpression) != nil && latinBad(t) { return true }
        }
        let latinJoined = re(raw, "[^a-z0-9@$]")
        if latinJoined.count >= 4 {
            let en = enNorm(latinJoined), az = azNorm(latinJoined)
            if EN_SUB.contains(where: { en.contains(enNorm($0)) }) || AZ_SUB.contains(where: { az.contains(azNorm($0)) }) { return true }
        }
        let ar = split(raw, "[^\\u0621-\\u0652\\u0670\\u0640أإآٱکی]+").map(arNorm).filter { !$0.isEmpty }
        let joined = ar.joined()
        if AR_SUB.contains(where: { let n = arNorm($0); return n.count >= 3 && joined.contains(n) }) { return true }
        let tokSet = Set(AR_TOKEN.map(arNorm))
        for (i, t) in ar.enumerated() {
            var forms = [t]
            for p in AR_PREFIXES where t.hasPrefix(p) && t.count - p.count >= 2 { forms.append(String(t.dropFirst(p.count))) }
            if t.hasPrefix("و") && t.count >= 4 { forms.append(String(t.dropFirst())) }
            let ya = t.hasPrefix("يا") || (i > 0 && ["يا", "ابن", "بن", "ولد"].contains(ar[i - 1]))
            for f in forms where tokSet.contains(f) {
                if AR_ONLY_AFTER_YA.contains(f) && !ya { continue }
                return true
            }
        }
        return false
    }
}
