// Copyright © 2026 za7ef
// 2.10: the app follows the language iOS picked for it (Settings → Project M → Language).
// Arabic is the source language and the fallback; Arabic and Urdu are right-to-left.
import SwiftUI

enum L10n {
    /// The localization in use, e.g. "ar", "en", "ur".
    static var language: String { Bundle.main.preferredLocalizations.first ?? "ar" }
    static var isRTL: Bool { Locale.Language(identifier: language).characterDirection == .rightToLeft }
    /// Arabic keeps the locale it always had; other languages use their own (dates, numbers).
    static var locale: Locale { language.hasPrefix("ar") ? Locale(identifier: "ar") : Locale(identifier: language) }
    /// Same, with Latin digits in Arabic (as before 2.10).
    static var latnLocale: Locale { language.hasPrefix("ar") ? Locale(identifier: "ar@numbers=latn") : Locale(identifier: language) }
    static var direction: LayoutDirection { isRTL ? .rightToLeft : .leftToRight }
}

/// 2.12: lets an optional name sit inside a localized string without a nested "" literal.
extension Optional where Wrapped == String {
    var orEmpty: String { self ?? "" }
}
