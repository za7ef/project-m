// Copyright © 2026 za7ef
// 2.11: password rules and strength (same as Android PasswordPolicy.kt).
// The password never leaves the device, so the app enforces this and sends "pwPolicy": 2; the server refuses
// sign-ups and password changes without it.
import Foundation

enum PasswordPolicy {
    static let version = 2
    static let minLength = 8
    private static let common = ["password", "passw0rd", "qwerty", "123456", "abc123", "111111", "admin", "iloveyou",
                                 "welcome", "letmein", "asdf", "zxcv", "1q2w3e", "aaaa", "1234", "wasm"]

    struct Checks { let length, upper, digit, symbol, notCommon: Bool; var met: Bool { length && upper && digit && symbol } }

    private static func isUpper(_ c: Character) -> Bool { ("A"..."Z").contains(c) }
    private static func isLower(_ c: Character) -> Bool { ("a"..."z").contains(c) }
    private static func isDigit(_ c: Character) -> Bool { ("0"..."9").contains(c) }
    private static func isSymbol(_ c: Character) -> Bool { !c.isLetter && !c.isNumber && !c.isWhitespace }

    static func checks(_ p: String) -> Checks {
        Checks(length: p.count >= minLength, upper: p.contains(where: isUpper), digit: p.contains(where: isDigit),
               symbol: p.contains(where: isSymbol), notCommon: !isCommon(p))
    }

    private static func isCommon(_ p: String) -> Bool {
        if p.isEmpty { return false }
        let l = p.lowercased()
        if common.contains(where: { l.contains($0) }) { return true }
        if Set(l).count < 5 { return true }
        let u = l.unicodeScalars.map { Int($0.value) }
        if u.count >= 4 {
            for i in 0...(u.count - 4) {
                let (a, b, c, d) = (u[i], u[i + 1], u[i + 2], u[i + 3])
                if (b == a + 1 && c == b + 1 && d == c + 1) || (b == a - 1 && c == b - 1 && d == c - 1) { return true }
            }
        }
        return false
    }

    /// 0 weak (not accepted), 1 fair, 2 strong, 3 excellent.
    static func level(_ p: String) -> Int {
        let c = checks(p)
        if !c.met || !c.notCommon { return 0 }
        let lower = p.contains(where: isLower)
        let digits = p.filter(isDigit).count
        let symbols = p.filter(isSymbol).count
        if p.count >= 16 && lower && (digits >= 2 || symbols >= 2) { return 3 }
        if p.count >= 12 && lower { return 2 }
        return 1
    }

    static func acceptable(_ p: String) -> Bool { level(p) >= 1 }
}
