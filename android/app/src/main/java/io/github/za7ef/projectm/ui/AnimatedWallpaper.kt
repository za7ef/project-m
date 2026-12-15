// Copyright © 2026 za7ef
// 1.9.5 (iOS 2.10.6): animated chat backgrounds. An "energy" kick (opening the chat, keyboard show/hide,
// a new message) makes the flow surge and then slow down smoothly; after ~10 s the frame loop stops, so a
// resting background costs nothing. AGSL RuntimeShader on Android 13+, a static gradient before that.
// The time value is read only inside the draw phase: no recomposition per frame.
package io.github.za7ef.projectm.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import kotlin.math.exp
import kotlin.math.max

object BgMotion {
    private const val TAU = 2.6
    private const val PUSH_T = 0.28
    private var kickAt = System.nanoTime()
    private var phase0 = 0.0
    private var speed = 0.0
    private var push = 0.0
    val resting = mutableStateOf(true)
    val generation = mutableIntStateOf(0)

    private fun dt(now: Long) = max(0.0, (now - kickAt) / 1e9)
    fun phase(now: Long) = phase0 + speed * TAU * (1 - exp(-dt(now) / TAU))
    fun lift(now: Long): Double { val d = dt(now) / PUSH_T; return push * d * exp(1 - d) }

    fun kick(strength: Double, push: Double = 0.0) {
        val now = System.nanoTime()
        phase0 = phase(now); speed = 0.8 + 3.2 * strength;   // 1.9.9: clearly visible surge (as iOS 2.10.7)
        this.push = push; kickAt = now
        resting.value = false; generation.intValue++
    }
    fun restDue(now: Long) = dt(now) > 4.2 * TAU
    /** 1.9.9: the last shader failure (shown under «متحركة» in the background picker) */
    val lastError = mutableStateOf<String?>(null)
    fun fail(where: String, e: Throwable) {
        android.util.Log.e("PMWallpaper", "animated background: $where", e)
        lastError.value = "$where: ${e.javaClass.simpleName}: ${e.message ?: ""}".take(300)
    }
}

private const val SKSL = """
uniform float2 size; uniform float t; uniform float lift; uniform float mode;
uniform float4 c0; uniform float4 c1; uniform float4 c2;
float hash21(float2 p) { p = fract(p * float2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float noise(float2 p) { float2 i = floor(p); float2 f = fract(p); float2 u = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash21(i), hash21(i + float2(1, 0)), u.x), mix(hash21(i + float2(0, 1)), hash21(i + float2(1, 1)), u.x), u.y); }
half4 main(float2 pos) {
  float2 uv = pos / size; float y = uv.y + lift;
  if (mode < 0.5) {
    float3 col = float3(c0.rgb);
    for (int i = 0; i < 3; i++) {
      float fi = float(i);
      float x = uv.x + 0.18 * (noise(float2(y * 2.2 + fi * 3.1, t * 0.35 + fi)) - 0.5) + 0.06 * sin(t * 0.4 + fi * 2.0);
      float center = 0.25 + 0.27 * fi + 0.08 * sin(t * 0.21 + fi * 1.7);
      float bd = (x - center) * (5.5 + fi); float band = exp(-bd * bd);
      float rays = 0.55 + 0.45 * noise(float2(x * 38.0 + fi * 11.0, t * 0.6));
      float v = smoothstep(-0.05, 0.35, y) * (1.0 - smoothstep(0.55, 1.05, y));
      float3 tint = mix(float3(c1.rgb), float3(c2.rgb), 0.5 + 0.5 * sin(fi * 2.3 + y * 2.0 + t * 0.15));
      col += tint * band * rays * v * (0.75 - 0.15 * fi);
    }
    col += float3(c1.rgb) * 0.08 * (1.0 - uv.y);
    return half4(half3(min(col, float3(1.0))), 1.0);
  }
  // mesh-like: three soft color fields drifting
  float2 p0 = float2(0.3 + 0.2 * sin(t * 0.7), 0.25 + 0.15 * cos(t * 0.6) - lift);
  float2 p1 = float2(0.75 + 0.15 * cos(t * 0.5 + 1.0), 0.55 + 0.2 * sin(t * 0.8) - lift);
  float2 p2 = float2(0.35 + 0.2 * sin(t * 0.55 + 2.0), 0.85 + 0.1 * cos(t * 0.65));
  float w0 = 1.0 / (0.02 + dot(uv - p0, uv - p0)); float w1 = 1.0 / (0.02 + dot(uv - p1, uv - p1)); float w2 = 1.0 / (0.02 + dot(uv - p2, uv - p2));
  float3 col = (float3(c0.rgb) * w0 + float3(c1.rgb) * w1 + float3(c2.rgb) * w2) / (w0 + w1 + w2);
  return half4(half3(col), 1.0);
}
"""

@Composable
fun AnimatedWallpaper(kind: String, colors: List<Color>, modifier: Modifier = Modifier, preview: Boolean = false) {
    val cs = (colors + List(max(0, 3 - colors.size)) { Color.Black }).take(3)
    // 1.9.9: a shader that can't compile on this device is logged and replaced by the moving gradient below
    val shader = remember {
        if (Build.VERSION.SDK_INT < 33) null
        else runCatching { RuntimeShader(SKSL) }.onFailure { BgMotion.fail("compile", it) }.getOrNull()
    }
    var broken by remember { mutableStateOf(false) }
    val brush = remember(shader) { shader?.let { ShaderBrush(it) } }
    // the clock: a State read only in the draw phase, so each frame redraws without recomposing
    val clock = remember { mutableLongStateOf(System.nanoTime()) }
    val start = remember { System.nanoTime() }
    val resting by BgMotion.resting
    val gen by BgMotion.generation
    // 1.9.9: the chat background starts moving by itself when it appears or changes (not only on keyboard kicks)
    LaunchedEffect(kind, cs) { if (!preview) BgMotion.kick(0.7) }
    LaunchedEffect(gen, resting, preview) {
        // swatches/preview drift while they are on screen (the effect is cancelled when the picker closes); 30 fps
        if (preview) { while (true) withFrameNanos { if (it - clock.longValue >= 33_000_000L) clock.longValue = it } }
        if (resting) return@LaunchedEffect
        while (true) {
            withFrameNanos { val t = System.nanoTime(); if (t - clock.longValue >= 33_000_000L) clock.longValue = t }   // 30 fps cap
            if (BgMotion.restDue(clock.longValue)) { BgMotion.resting.value = true; break }
        }
    }
    // 1.9.9 smoothness: the wallpaper is its own cached offscreen layer, rendered at 1/3 resolution and scaled up
    // (it is soft anyway): the per-pixel shader costs ~1/9, and while the chat scrolls over a resting background
    // the cached layer is reused instead of running the shader again every frame (the old cause of dropped frames).
    val fallbackStops = remember(kind, cs) {
        if (kind == "aurora") listOf(cs[0], cs[1].copy(alpha = 0.55f).compositeOver(cs[0]), cs[2].copy(alpha = 0.35f).compositeOver(cs[0]), cs[0]) else cs
    }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
    val k = 3f
    Box(Modifier.requiredSize(maxWidth / k, maxHeight / k).align(androidx.compose.ui.Alignment.Center)
        .graphicsLayer {
            scaleX = k; scaleY = k
            compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
        }
        .drawBehind {
        val n = clock.longValue
        val t = if (preview) ((n - start) / 1e9 * 0.6).toFloat() else BgMotion.phase(n).toFloat()
        val lift = if (preview) 0f else BgMotion.lift(n).toFloat()
        if (shader != null && brush != null && !broken) {
            try {
                shader.setFloatUniform("size", maxOf(1f, size.width), maxOf(1f, size.height))
                shader.setFloatUniform("t", t)
                shader.setFloatUniform("lift", lift)
                shader.setFloatUniform("mode", if (kind == "aurora") 0f else 1f)
                shader.setFloatUniform("c0", cs[0].red, cs[0].green, cs[0].blue, 1f)
                shader.setFloatUniform("c1", cs[1].red, cs[1].green, cs[1].blue, 1f)
                shader.setFloatUniform("c2", cs[2].red, cs[2].green, cs[2].blue, 1f)
                drawRect(brush)
                return@drawBehind
            } catch (e: Exception) { BgMotion.fail("draw", e); broken = true }
        }
        // 1.9.9: Android 12 and older (or a failed shader): a gradient whose direction and stops drift with the same clock
        val w = size.width; val h = size.height
        val a = t * 0.5f
        val sx = w * (0.5f + 0.5f * kotlin.math.sin(a)); val sy = h * (0.0f - 0.25f * lift)
        val ex = w * (0.5f - 0.5f * kotlin.math.sin(a * 0.8f)); val ey = h * (1f + 0.1f * kotlin.math.cos(a))
        drawRect(Brush.linearGradient(fallbackStops, androidx.compose.ui.geometry.Offset(sx, sy), androidx.compose.ui.geometry.Offset(ex, ey)))
    })
    }
}

private fun Color.compositeOver(bg: Color): Color = Color(
    red * alpha + bg.red * (1 - alpha), green * alpha + bg.green * (1 - alpha), blue * alpha + bg.blue * (1 - alpha), 1f)
