// Copyright © 2026 za7ef
// 2.11: live password strength meter + requirement checklist (same layout as Android PasswordStrength.kt).
import SwiftUI

struct PasswordStrengthView: View {
    let password: String
    static let colors: [Color] = [Color(red: 1, green: 0.231, blue: 0.188), Color(red: 1, green: 0.584, blue: 0),
                                  Color(red: 0.204, green: 0.78, blue: 0.349), Color(red: 0.188, green: 0.69, blue: 0.78)]
    private static let labels: [LocalizedStringResource] = ["ضعيف", "متوسط", "قوي", "ممتاز"]

    var body: some View {
        let c = PasswordPolicy.checks(password)
        let level = PasswordPolicy.level(password)
        let color = Self.colors[level]
        VStack(alignment: .leading, spacing: 6) {
            if !password.isEmpty {
                HStack(spacing: 8) {
                    HStack(spacing: 4) {
                        ForEach(0..<4, id: \.self) { i in
                            RoundedRectangle(cornerRadius: 2).fill(i <= level ? color : Color(.tertiaryLabel)).frame(height: 4)
                        }
                    }
                    Text(Self.labels[level]).font(.system(size: 12, weight: .semibold)).foregroundStyle(color)
                }
                .animation(.smooth, value: level)
            }
            row(c.length, "8 أحرف على الأقل")
            row(c.upper, "حرف إنجليزي كبير (A-Z)")
            row(c.digit, "رقم (0-9)")
            row(c.symbol, "رمز مثل ! @ # $")
            if !password.isEmpty && !c.notCommon { row(false, "تجنّب الكلمات الشائعة والتكرار مثل 123 أو aaa") }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func row(_ ok: Bool, _ text: LocalizedStringResource) -> some View {
        HStack(spacing: 6) {
            Image(systemName: ok ? "checkmark.circle.fill" : "circle")
                .font(.system(size: 14)).foregroundStyle(ok ? Self.colors[2] : Color.secondary)
            Text(text).font(.system(size: 12)).foregroundStyle(ok ? Color.primary : Color.secondary)
        }
    }
}
