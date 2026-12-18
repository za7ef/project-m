// Copyright © 2026 za7ef
// 1.11: every language has every string, placeholders match, and no Kotlin file shows hard-coded Arabic text.
package io.github.za7ef.projectm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalizationTest {
    private fun root(): File = listOf(File("src/main"), File("app/src/main"), File("android/app/src/main")).first { it.isDirectory }
    private val strRe = Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
    private fun load(f: File) = strRe.findAll(f.readText()).associate { it.groupValues[1] to it.groupValues[2] }
    private fun ph(s: String) = Regex("%\\d\\$[sd]").findAll(s).map { it.value }.sorted().toList()

    @Test fun everyLocaleHasEveryKey() {
        val res = File(root(), "res")
        val base = load(File(res, "values/strings.xml"))
        val locales = res.listFiles()!!.filter { it.name.startsWith("values-") && File(it, "strings.xml").exists() }
        assertTrue("expected the 10 translated languages", locales.size >= 10)
        val problems = mutableListOf<String>()
        for (dir in locales) {
            val m = load(File(dir, "strings.xml"))
            base.keys.filter { it !in m }.forEach { problems += "${dir.name}: missing $it" }
            m.keys.filter { it !in base }.forEach { problems += "${dir.name}: extra $it" }
            base.forEach { (k, v) -> m[k]?.let { if (ph(it) != ph(v)) problems += "${dir.name}: placeholders differ in $k" } }
            if (dir.name != "values-ur") m.forEach { (k, v) -> if (v.any { it in '\u0600'..'\u06FF' }) problems += "${dir.name}: Arabic text in $k" }
            if (m["app_name"] != "Wasm Chat") problems += "${dir.name}: app_name"
        }
        if (base["app_name"] != "Wasm Chat") problems += "values: app_name"
        assertTrue(problems.take(40).joinToString("\n"), problems.isEmpty())
    }

    @Test fun noHardcodedArabicInCode() {
        // allowed: language names in the picker, the Arabic name filter word lists, Arabic punctuation sets
        val allow = setOf("L.kt", "NameFilter.kt", "LinkPreview.kt")
        val lit = Regex("\"(?:[^\"\\\\]|\\\\.)*\"")
        val bad = File(root(), "java").walkTopDown().filter { it.extension == "kt" && it.name !in allow }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> lit.findAll(l).any { m -> m.value.any { it in '\u0600'..'\u06FF' } } }
                .map { "${f.name}:${it.index + 1}" }
        }.toList()
        assertTrue("Arabic text outside string resources:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
