// Copyright © 2026 za7ef
// 1.9: app language. Arabic is the base and the fallback; the choice is per app (Settings → «اللغة»)
// and, on Android 13+, also synced with the system per-app language setting.
package io.github.za7ef.projectm.core

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.compose.ui.unit.LayoutDirection
import java.util.Locale

object L {
    /** Supported languages, Arabic first (base). Tags follow Android resource folders ("in" = Indonesian). */
    val languages = listOf("ar" to "العربية", "en" to "English", "ur" to "اردو", "bn" to "বাংলা", "hi" to "हिन्दी",
        "in" to "Bahasa Indonesia", "fil" to "Filipino", "tr" to "Türkçe", "fr" to "Français", "zh" to "简体中文")
    private val tags = languages.map { it.first }
    private const val PREFS = "pm_lang"

    @Volatile private var res: Resources? = null
    /** The language in use now (one of [languages]). */
    var current: String = "ar"; private set
    /** null = follow the phone */
    var chosen: String? = null; private set
    val rtl: Boolean get() = current == "ar" || current == "ur"
    val dir: LayoutDirection get() = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr

    private fun norm(tag: String?): String? {
        val l = tag?.substringBefore('-')?.substringBefore('_')?.lowercase() ?: return null
        return when (l) { "id" -> "in"; "tl" -> "fil"; else -> l }.takeIf { it in tags }
    }

    fun load(ctx: Context) {
        chosen = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lang", null)
        if (Build.VERSION.SDK_INT >= 33) {
            // the system per-app language (Settings → Apps → Project M → Language) wins if set there
            val sys = ctx.getSystemService(LocaleManager::class.java)?.applicationLocales
            if (sys != null && !sys.isEmpty) chosen = norm(sys[0].toLanguageTag()) ?: chosen
            else if (chosen != null) chosen = null.also { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("lang").apply() }
        }
        val phone = Resources.getSystem().configuration.locales
        current = chosen ?: (0 until phone.size()).firstNotNullOfOrNull { norm(phone[it].language) } ?: "ar"
        res = ctx.createConfigurationContext(Configuration(ctx.resources.configuration).apply { setLocales(LocaleList(locale())) }).resources
    }

    /** Dates and numbers: Arabic keeps Latin digits as before; other languages use their own format. */
    fun fmtLocale(): Locale = if (current == "ar") Locale.forLanguageTag("ar-u-nu-latn") else locale()
    /** Where Arabic used its own digits before: same as before in Arabic, the chosen language otherwise. */
    fun arLocale(): Locale = if (current == "ar") Locale("ar") else locale()
    fun locale(): Locale = Locale.forLanguageTag(when (current) { "in" -> "id"; "zh" -> "zh-Hans-CN"; else -> current })

    /** Wraps an Activity/Service base context so system UI pieces (dialogs, notifications) use the same language. */
    fun wrap(base: Context): Context {
        if (res == null) load(base.applicationContext ?: base)
        return base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocales(LocaleList(locale())) })
    }

    /** Sets the app language (null = phone language) and restarts the screen. */
    fun set(activity: Activity, tag: String?) {
        val t = tag?.let(::norm)
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply { if (t == null) remove("lang") else putString("lang", t) }.commit()
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java)?.applicationLocales =
                if (t == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(when (t) { "in" -> "id"; "zh" -> "zh-Hans"; else -> t })
        }
        load(activity.applicationContext)
        activity.recreate()
    }

    /** Plural form: [id] must contain one %d. */
    fun p(id: Int, n: Int): String = (res ?: io.github.za7ef.projectm.App.instance.resources).getQuantityString(id, n, n)
    fun s(id: Int): String = (res ?: io.github.za7ef.projectm.App.instance.resources).getString(id)
    fun s(id: Int, vararg args: Any?): String = (res ?: io.github.za7ef.projectm.App.instance.resources).getString(id, *args.map { it?.toString() ?: "" }.toTypedArray())
}
