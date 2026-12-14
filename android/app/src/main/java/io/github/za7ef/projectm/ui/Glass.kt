// Copyright © 2026 za7ef
// "Liquid Glass" for Android, drawn by the app itself (no libraries):
//  • the screen content behind is recorded into a GraphicsLayer (the backdrop),
//  • each glass element redraws the part of the backdrop under it, blurred (RenderEffect, API 31+),
//  • on API 33+ an AGSL shader bends the backdrop near the edges (lensing), like the iOS material,
//  • a translucent tint and a specular rim (bright top edge, faint bottom edge) are drawn on top.
// API 29–30 (no RenderEffect): a translucent tint and the rim only.
package io.github.za7ef.projectm.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/** The recorded content behind glass, and where it sits on screen. */
class GlassBackdrop(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

internal fun android.view.View.screenOffset(): Offset {
    val a = IntArray(2); getLocationOnScreen(a); return Offset(a[0].toFloat(), a[1].toFloat())
}

val LocalGlassBackdrop = staticCompositionLocalOf<GlassBackdrop?> { null }

/**
 * Wraps a screen: [content] is the scrolling content that glass blurs; [overlay] holds the glass
 * elements (bars, buttons) drawn above it. The overlay is not part of the backdrop, so glass never blurs glass.
 */
@Composable
fun GlassScaffold(modifier: Modifier = Modifier, content: @Composable () -> Unit, overlay: @Composable () -> Unit) {
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { GlassBackdrop(layer) }
    val view = androidx.compose.ui.platform.LocalView.current
    Box(modifier) {
        Box(Modifier.fillMaxSize()
            .onGloballyPositioned { backdrop.origin = it.positionInRoot() + view.screenOffset() }
            .drawWithContent {
                layer.record(size = IntSize(size.width.toInt(), size.height.toInt())) { this@drawWithContent.drawContent() }
                drawLayer(layer)
            }) { content() }
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop) { overlay() }
    }
}


private const val LENS_SKSL = """
uniform shader content;
uniform float2 size;
uniform float radius;
half4 main(float2 p) {
    float2 c = size * 0.5;
    float2 q = abs(p - c) - (c - radius);
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;   // < 0 inside the rounded rect
    float band = max(radius, 1.0);
    float edge = clamp(1.0 + d / band, 0.0, 1.0);                       // 0 in the middle, 1 at the rim
    float2 dir = (p - c) / max(length(p - c), 0.001);
    float2 sp = p - dir * edge * edge * band * 0.45;                     // pull the backdrop inwards at the rim
    return content.eval(sp);
}
"""

/**
 * Glass material. [tint] is the translucent fill; [blur] the backdrop blur radius.
 * Clickable glass gets a slight press darkening from [pressed].
 */
fun Modifier.glass(shape: Shape, tint: Color = Color.White.copy(alpha = 0.08f), blur: Dp = 18.dp, rim: Boolean = true): Modifier = composed {
    val backdrop = LocalGlassBackdrop.current
    var pos by remember { mutableStateOf(Offset.Zero) }
    val local = rememberGraphicsLayer()
    val view = androidx.compose.ui.platform.LocalView.current
    this
        // screen coordinates, so glass in a popup or dialog window still lines up with the screen behind it
        .onGloballyPositioned { pos = it.positionInRoot() + view.screenOffset() }
        .drawBehind {
            val outline = shape.createOutline(size, layoutDirection, this)
            // 1.8: live blur only where the device profile says it is cheap enough; a flat fill otherwise
            if (backdrop != null && Build.VERSION.SDK_INT >= 31 && io.github.za7ef.projectm.core.DeviceProfile.get(view.context).richGlass) {
                // the backdrop is a live RenderNode reference: when the content behind redraws, this glass updates with it
                val off = pos - backdrop.origin
                local.record(size = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))) {
                    translate(-off.x, -off.y) { drawLayer(backdrop.layer) }
                }
                val r = blur.toPx()
                val blurFx = android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP)
                local.renderEffect = if (Build.VERSION.SDK_INT >= 33) {
                    val sh = RuntimeShader(LENS_SKSL)
                    sh.setFloatUniform("size", size.width, size.height)
                    sh.setFloatUniform("radius", minOf(size.width, size.height) / 2f)
                    android.graphics.RenderEffect.createChainEffect(
                        android.graphics.RenderEffect.createRuntimeShaderEffect(sh, "content"), blurFx).asComposeRenderEffect()
                } else BlurEffect(r, r, TileMode.Clamp)
                clipOutline(outline) { drawLayer(local) }
            }
            drawOutline(outline, if (backdrop != null && !io.github.za7ef.projectm.core.DeviceProfile.get(view.context).richGlass) tint.copy(alpha = minOf(1f, tint.alpha + 0.1f)) else tint)
            if (rim) {
                // specular rim: bright along the top-left, fading, faint again at the bottom
                drawOutline(outline, Brush.linearGradient(
                    0f to Color.White.copy(alpha = 0.32f), 0.35f to Color.White.copy(alpha = 0.06f),
                    0.7f to Color.White.copy(alpha = 0.03f), 1f to Color.White.copy(alpha = 0.16f),
                    start = Offset.Zero, end = Offset(size.width * 0.4f, size.height)), style = Stroke(width = 1.dp.toPx()))
            }
        }
        .clip(shape)
}

private inline fun androidx.compose.ui.graphics.drawscope.DrawScope.clipOutline(
    outline: androidx.compose.ui.graphics.Outline, block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) {
    val path = androidx.compose.ui.graphics.Path().apply { addOutline(outline) }
    drawContext.canvas.save()
    drawContext.canvas.clipPath(path)
    block()
    drawContext.canvas.restore()
}

/** 44 dp glass circle with a glyph, like the iOS toolbar buttons. */
@Composable
fun GlassCircleButton(icon: PMIcon, description: String, tint: Color = PM.text, size: Dp = 44.dp, onClick: () -> Unit) {
    Box(Modifier.size(size).glass(CircleShape)
        .clickable(remember { MutableInteractionSource() }, indication = androidx.compose.material3.ripple(), onClick = onClick)
        .semantics { contentDescription = description },
        contentAlignment = Alignment.Center) {
        Glyph(icon, tint, Modifier.size(size * 0.5f))
    }
}

/** iOS toolbar group: several icons in one glass capsule (e.g. camera + pencil on «التحديثات»). */
@Composable
fun GlassCapsule(vararg buttons: Triple<PMIcon, String, () -> Unit>, tint: Color = PM.accent, height: Dp = 44.dp) {
    Row(Modifier.height(height).glass(RoundedCornerShape(50)).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        buttons.forEach { (icon, desc, click) ->
            Box(Modifier.size(height - 4.dp, height).clip(RoundedCornerShape(50))
                .clickable(remember { MutableInteractionSource() }, indication = androidx.compose.material3.ripple(), onClick = click)
                .semantics { contentDescription = desc }, contentAlignment = Alignment.Center) {
                Glyph(icon, tint, Modifier.size(height * 0.5f))
            }
        }
    }
}
