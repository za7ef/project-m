// Copyright © 2026 za7ef
// 2.11 / 1.10: offensive and reserved name filter. Same rules as server/src/names.ts (authoritative for @handles);
// nicknames and statuses are end-to-end encrypted, so they are checked here on the device.
package io.github.za7ef.projectm.core

object NameFilter {
    private val EN_SUB = listOf("fuck", "fuk", "fck", "fvck", "fock", "shit", "bitch", "nigger", "nigga", "faggot", "whore", "pussy", "asshole", "bastard", "porn", "penis", "vagina", "boobs", "horny", "hentai", "motherf", "dildo", "blowjob", "handjob", "cumshot", "killyourself", "hitler", "terrorist")
    private val EN_TOKEN = listOf("cunt", "slut", "dick", "cock", "xxx", "rape", "sex", "sexy", "nude", "nudes", "naked", "milf", "kys", "nazi", "isis", "anal", "tits", "twat", "wank", "rapist", "pedo", "pedophile")
    private val AZ_SUB = listOf("sharmoot", "sharmot", "sharmut", "sharmout", "manyak", "manyok", "manyook", "mnyok", "metnak", "mitnak", "mtnak", "gahba", "qahba", "ga7ba", "qa7ba", "9a7ba", "kosomak", "kosomk", "kusomak", "kusomk", "kosom", "kusom", "kosemak", "ksomk", "mo3ras", "m3ras", "m3rs", "dayooth", "dayoth", "dayou", "yakalb", "ibnalkalb", "ebnalkalb", "ibnelkalb", "yahmar", "ya7mar", "ya7ayawan", "yahayawan", "neekak", "nikomak")
    private val AZ_TOKEN = listOf("kos", "kus", "kuss", "koss", "zib", "zebi", "zby", "zbi", "teez", "tiz", "teze", "neek", "nayek", "khara", "5ara", "5ra", "khra", "3ars", "3rs", "khawal", "5awal", "loti", "louti", "lo6i", "zamel", "zaml", "gawad", "qawad", "gwad", "zg", "zig", "zeg", "nyk", "neej", "manyoj")
    private val RESERVED = listOf("admin", "administrator", "support", "helpdesk", "official", "moderator", "security", "staff", "quest", "wasm", "wasmchat", "huawei", "appgallery", "apple", "google", "android", "developer", "za7ef", "verified")
    private val RESERVED_EXACT = listOf("help", "mod", "system", "root", "team", "ios", "server", "owner", "dev", "service", "account", "info", "news", "null", "undefined", "test", "user", "anonymous")
    private val AR_SUB = listOf("شرموط", "قحبه", "منيوك", "منيوج", "متناك", "معرص", "عاهره", "دعاره", "ديوث", "كسمك", "كسامك", "كساختك", "كسختك", "اباحي", "نياك", "ياكلب", "ابنالكلب", "يلعنابوك", "يلعنامك", "يلعندينك", "ابنالحرام", "ابنالشرموطه", "ياحيوان", "ياحمار")
    private val AR_TOKEN = listOf("كس", "كسك", "زب", "زبي", "زبه", "زبك", "طيز", "طيزك", "نيك", "نيج", "انيك", "ينيك", "عرص", "خول", "لوطي", "زامل", "خرا", "خره", "زق", "قواد", "مخنث", "شاذ", "سكس", "سكسي", "قحاب", "منيج", "كلب", "حمار", "حيوان")
    private val AR_ONLY_AFTER_YA = listOf("كلب", "حمار", "حيوان")
    private val AR_PREFIXES = listOf("يال", "وال", "يا", "ال")

    private val LEET = mapOf('0' to 'o', '1' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '8' to 'b', '9' to 'g', '@' to 'a', '$' to 's', '!' to 'i')
    private val AZ = mapOf('0' to 'o', '1' to 'i', '@' to 'a', '$' to 's', '!' to 'i')
    private val REPEAT = Regex("(.)\\1+")
    private fun collapse(s: String) = REPEAT.replace(s, "$1")
    private fun map(s: String, m: Map<Char, Char>) = s.lowercase().map { m[it] ?: it }.joinToString("")
    private fun enNorm(s: String) = collapse(map(s, LEET).replace(Regex("[^a-z]"), ""))
    private fun azNorm(s: String) = collapse(map(s, AZ).replace(Regex("[^a-z0-9]"), ""))
    private fun arNorm(s: String) = collapse(s.replace(Regex("[\u064B-\u0652\u0670\u0640]"), "").replace(Regex("[أإآٱ]"), "ا")
        .replace('ة', 'ه').replace('ى', 'ي').replace('ؤ', 'و').replace('ئ', 'ي').replace('ک', 'ك').replace('ی', 'ي')
        .replace(Regex("[^\u0621-\u064A]"), ""))

    enum class Problem { RESERVED, OFFENSIVE }

    /** For @handles (a-z 0-9 _). */
    fun checkHandle(handle: String): Problem? {
        val h = handle.lowercase()
        val plain = h.replace(Regex("[^a-z]"), "")
        val toks = h.split(Regex("[_.\\-\\s]+")).filter { it.isNotEmpty() }
        val plainToks = toks.map { it.replace(Regex("[^a-z]"), "") }.filter { it.isNotEmpty() }
        if (RESERVED.any { plain == it || it in plainToks || plain.startsWith(it) } || plain in RESERVED_EXACT) return Problem.RESERVED
        val en = enNorm(h); val az = azNorm(h)
        val enToks = (listOf(en, collapse(plain)) + toks.map { enNorm(it) } + plainToks.map { collapse(it) }).toSet()
        val azToks = (listOf(az) + toks.map { azNorm(it) } + toks.map { azNorm(it.replace(Regex("\\d+$"), "")) }).toSet()
        if (EN_SUB.any { val n = enNorm(it); n.isNotEmpty() && en.contains(n) }) return Problem.OFFENSIVE
        if (AZ_SUB.any { val n = azNorm(it); n.isNotEmpty() && az.contains(n) }) return Problem.OFFENSIVE
        if (EN_TOKEN.any { enNorm(it) in enToks } || AZ_TOKEN.any { azNorm(it) in azToks }) return Problem.OFFENSIVE
        return null
    }

    private fun latinBad(tok: String): Boolean {
        val en = enNorm(tok); val az = azNorm(tok)
        if (en.isEmpty() && az.isEmpty()) return false
        if (EN_SUB.any { val n = enNorm(it); n.isNotEmpty() && en.contains(n) }) return true
        if (AZ_SUB.any { val n = azNorm(it); n.isNotEmpty() && az.contains(n) }) return true
        if (EN_TOKEN.any { enNorm(it) == en }) return true
        val az2 = azNorm(tok.replace(Regex("\\d+$"), ""))
        return AZ_TOKEN.any { azNorm(it) == az || azNorm(it) == az2 }
    }

    /** true if a nickname or status contains an offensive word (Arabic or Latin). */
    fun textBad(text: String): Boolean {
        val raw = text.lowercase()
        val words = raw.split(Regex("[\\s،,;:!?؟()\\[\\]{}\"'«»]+")).filter { it.isNotEmpty() }
        for (w in words) for (t in w.split(Regex("[_.\\-]+")) + w)
            if (Regex("[a-z0-9@$]").containsMatchIn(t) && latinBad(t)) return true
        val latinJoined = raw.replace(Regex("[^a-z0-9@$]"), "")
        if (latinJoined.length >= 4) {
            val en = enNorm(latinJoined); val az = azNorm(latinJoined)
            if (EN_SUB.any { en.contains(enNorm(it)) } || AZ_SUB.any { az.contains(azNorm(it)) }) return true
        }
        val ar = raw.split(Regex("[^\u0621-\u0652\u0670\u0640أإآٱکی]+")).map { arNorm(it) }.filter { it.isNotEmpty() }
        val joined = ar.joinToString("")
        if (AR_SUB.any { val n = arNorm(it); n.length >= 3 && joined.contains(n) }) return true
        val tokSet = AR_TOKEN.map { arNorm(it) }.toSet()
        for (i in ar.indices) {
            val t = ar[i]
            val forms = mutableListOf(t)
            for (p in AR_PREFIXES) if (t.startsWith(p) && t.length - p.length >= 2) forms += t.substring(p.length)
            if (t.startsWith("و") && t.length >= 4) forms += t.substring(1)
            val ya = t.startsWith("يا") || (i > 0 && ar[i - 1] in setOf("يا", "ابن", "بن", "ولد"))
            for (f in forms) {
                if (f !in tokSet) continue
                if (f in AR_ONLY_AFTER_YA && !ya) continue
                return true
            }
        }
        return false
    }
}
