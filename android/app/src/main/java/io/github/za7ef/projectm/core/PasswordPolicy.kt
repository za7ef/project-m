// Copyright © 2026 za7ef
// 1.10: password rules and strength (same as iOS PasswordPolicy.swift).
// The password never leaves the device, so the app enforces this and sends "pwPolicy": 2; the server refuses
// sign-ups and password changes without it.
package io.github.za7ef.projectm.core

object PasswordPolicy {
    const val VERSION = 2
    const val MIN_LENGTH = 8
    private val COMMON = listOf("password", "passw0rd", "qwerty", "123456", "abc123", "111111", "admin", "iloveyou",
        "welcome", "letmein", "asdf", "zxcv", "1q2w3e", "aaaa", "1234", "wasm")

    data class Checks(val length: Boolean, val upper: Boolean, val digit: Boolean, val symbol: Boolean, val notCommon: Boolean) {
        val met get() = length && upper && digit && symbol
    }

    fun checks(p: String) = Checks(
        length = p.length >= MIN_LENGTH,
        upper = p.any { it in 'A'..'Z' },
        digit = p.any { it in '0'..'9' },
        symbol = p.any { !it.isLetterOrDigit() && !it.isWhitespace() },
        notCommon = !isCommon(p),
    )

    private fun isCommon(p: String): Boolean {
        if (p.isEmpty()) return false
        val l = p.lowercase()
        if (COMMON.any { l.contains(it) }) return true
        if (l.toSet().size < 5) return true
        // runs like abcd / 4321
        for (i in 0..l.length - 4) {
            val a = l[i].code; val b = l[i + 1].code; val c = l[i + 2].code; val d = l[i + 3].code
            if ((b == a + 1 && c == b + 1 && d == c + 1) || (b == a - 1 && c == b - 1 && d == c - 1)) return true
        }
        return false
    }

    /** 0 weak (not accepted), 1 fair, 2 strong, 3 excellent. */
    fun level(p: String): Int {
        val c = checks(p)
        if (!c.met || !c.notCommon) return 0
        val lower = p.any { it in 'a'..'z' }
        val digits = p.count { it in '0'..'9' }
        val symbols = p.count { !it.isLetterOrDigit() && !it.isWhitespace() }
        return when {
            p.length >= 16 && lower && (digits >= 2 || symbols >= 2) -> 3
            p.length >= 12 && lower -> 2
            else -> 1
        }
    }

    fun acceptable(p: String) = level(p) >= 1
}
