// Copyright © 2026 za7ef
// 1.8.2: «المظهر» settings, the same fields, defaults and storage meaning as iOS AppSettings:
// theme (system/light/dark), sent colour, received colour (null = automatic gray), app accent, text size 14…24,
// list density (regular/compact) and last-message preview. Everything is held in Compose state so the whole app
// recomposes as soon as a value changes, and persisted in the "pm_ui" preferences.
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.pow

enum class ThemeMode(private val titleId: Int) { system(R.string.s0583), light(R.string.s0776), dark(R.string.s0695); val title: String get() = L.s(titleId) }
enum class ListDensity(private val titleId: Int) { regular(R.string.s0755), compact(R.string.s0948); val title: String get() = L.s(titleId) }

object Appearance {
    // iOS RGBA presets
    val blue = Color(0.04f, 0.52f, 1.0f)
    val green = Color(0.20f, 0.78f, 0.35f)
    val purple = Color(0.55f, 0.35f, 0.95f)
    val orange = Color(1.0f, 0.58f, 0.0f)
    val pink = Color(1.0f, 0.30f, 0.55f)
    val graphite = Color(0.36f, 0.38f, 0.42f)
    val lightGray = Color(0.91f, 0.91f, 0.93f)
    val darkGray = Color(0.20f, 0.20f, 0.22f)
    val presets get() = listOf(L.s(R.string.s0085) to blue, L.s(R.string.s0082) to green, L.s(R.string.s0471) to purple, L.s(R.string.s0464) to orange, L.s(R.string.s1033) to pink, L.s(R.string.s0645) to graphite)

    const val DEFAULT_TEXT = 17f

    var theme by mutableStateOf(ThemeMode.system); private set
    var sentColor by mutableStateOf(blue); private set
    var receivedColor by mutableStateOf<Color?>(null); private set
    var accent by mutableStateOf(blue); private set
    var textSize by mutableFloatStateOf(DEFAULT_TEXT); private set
    var density by mutableStateOf(ListDensity.regular); private set
    var showPreview by mutableStateOf(true); private set
    /** the system's dark setting, kept current by PMTheme */
    var systemDark by mutableStateOf(true)

    val dark: Boolean get() = when (theme) { ThemeMode.light -> false; ThemeMode.dark -> true; ThemeMode.system -> systemDark }

    private var ctx: Context? = null
    private val prefs get() = ctx?.getSharedPreferences("pm_ui", Context.MODE_PRIVATE)

    fun load(context: Context) {
        ctx = context.applicationContext
        val p = prefs ?: return
        theme = runCatching { ThemeMode.valueOf(p.getString("theme", null) ?: "system") }.getOrDefault(ThemeMode.system)
        sentColor = if (p.contains("sentColor")) Color(p.getInt("sentColor", 0)) else blue
        receivedColor = if (p.contains("receivedColor")) Color(p.getInt("receivedColor", 0)) else null
        accent = if (p.contains("accent")) Color(p.getInt("accent", 0)) else blue
        textSize = p.getFloat("textSize", DEFAULT_TEXT).coerceIn(14f, 24f)
        density = runCatching { ListDensity.valueOf(p.getString("density", null) ?: "regular") }.getOrDefault(ListDensity.regular)
        showPreview = p.getBoolean("showPreview", true)
    }

    fun updateTheme(v: ThemeMode) { theme = v; prefs?.edit()?.putString("theme", v.name)?.apply() }
    fun updateSent(c: Color) { sentColor = c; prefs?.edit()?.putInt("sentColor", c.toArgb())?.apply() }
    fun updateReceived(c: Color?) { receivedColor = c; prefs?.edit()?.apply { if (c == null) remove("receivedColor") else putInt("receivedColor", c.toArgb()) }?.apply() }
    fun updateAccent(c: Color) { accent = c; prefs?.edit()?.putInt("accent", c.toArgb())?.apply() }
    fun updateTextSize(v: Float) { textSize = v.coerceIn(14f, 24f); prefs?.edit()?.putFloat("textSize", textSize)?.apply() }
    fun updateDensity(v: ListDensity) { density = v; prefs?.edit()?.putString("density", v.name)?.apply() }
    fun updateShowPreview(v: Boolean) { showPreview = v; prefs?.edit()?.putBoolean("showPreview", v)?.apply() }

    /** iOS «استعادة الافتراضي»: appearance only (privacy, chats and downloads stay); the default wallpaper too. */
    fun resetDefaults() {
        updateTheme(ThemeMode.system); updateSent(blue); updateReceived(null); updateAccent(blue)
        updateTextSize(DEFAULT_TEXT); updateDensity(ListDensity.regular); updateShowPreview(true)
    }

    /** iOS: received fill is the chosen colour, otherwise light/dark system gray */
    val receivedFill: Color get() = receivedColor ?: if (dark) darkGray else lightGray

    /** WCAG relative luminance (iOS RGBA.luminance) */
    fun luminance(c: Color): Double {
        fun ch(v: Float): Double = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
    }
    /** iOS RGBA.textColor: black on light colours, white on dark ones */
    fun textOn(c: Color): Color = if (luminance(c) > 0.4) Color.Black else Color.White
    fun close(a: Color, b: Color) = kotlin.math.abs(a.red - b.red) + kotlin.math.abs(a.green - b.green) + kotlin.math.abs(a.blue - b.blue) < 0.02f
}
