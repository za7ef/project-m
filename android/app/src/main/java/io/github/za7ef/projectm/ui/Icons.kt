// Copyright © 2026 za7ef
// The app's own icons, drawn from scratch on a 24×24 grid to match the weight and silhouette of the iOS
// app's icons. Apple's SF Symbols are licensed for Apple platforms only, so none of them is copied here.
package io.github.za7ef.projectm.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class PMIcon { chats, contacts, calls, updates, settings, compose, chevronBack, chevronSmall, phone, plus, mic, send, lock }

private fun svg(d: String): Path = PathParser().parsePathString(d).toPath()

private object Paths {
    // speech bubble, tail low on the leading side
    val bubble = svg("M12 3.2C6.8 3.2 2.8 6.7 2.8 11c0 2.4 1.3 4.6 3.4 6-.2 1.5-.9 2.8-2 3.8 2.2.1 4.1-.7 5.4-1.9.8.2 1.6.3 2.4.3 5.2 0 9.2-3.5 9.2-8.2S17.2 3.2 12 3.2z")
    // two people: the front one larger
    val people = svg(
        "M15.2 4.4a3.4 3.4 0 1 1 0 6.8a3.4 3.4 0 1 1 0-6.8z" +
        "M8.6 20.2c-.7 0-1.1-.5-1-1.1.5-3.3 3.6-5.6 7.6-5.6s7.1 2.3 7.6 5.6c.1.6-.3 1.1-1 1.1z" +
        "M7.4 6.3a2.7 2.7 0 1 1 0 5.4a2.7 2.7 0 1 1 0-5.4z" +
        "M2.4 18.6c-.6 0-1-.4-.9-1 .4-2.6 2.8-4.3 5.8-4.3 1 0 1.9.2 2.7.5-1.6 1.2-2.6 2.9-2.9 4.8z")
    // telephone handset
    val handset = svg("M6.4 2.9c.7-.4 1.6-.3 2.1.4l2.1 2.8c.5.7.4 1.6-.2 2.2l-1.2 1.1c1 2.1 2.6 3.7 4.7 4.7l1.1-1.2c.6-.6 1.5-.7 2.2-.2l2.8 2.1c.7.5.8 1.4.4 2.1l-1.1 1.7c-.7 1.1-2 1.6-3.2 1.2C10 18.1 5.9 14 4.2 7.9c-.4-1.2.1-2.5 1.2-3.2z")
}

private val gear: Path by lazy {
    // eight rounded teeth around a ring, with a hole (even-odd)
    val p = Path().apply { fillType = PathFillType.EvenOdd }
    val c = 12f; val outer = 10.2f; val inner = 7.9f; val teeth = 8
    for (i in 0 until teeth * 4) {
        val a = (i / (teeth * 4f)) * 2 * PI - PI / 2
        val r = if (i % 4 == 0 || i % 4 == 1) outer else inner
        val x = c + r * cos(a).toFloat(); val y = c + r * sin(a).toFloat()
        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
    }
    p.close()
    p.addOval(androidx.compose.ui.geometry.Rect(Offset(c - 3.3f, c - 3.3f), Size(6.6f, 6.6f)))
    p
}

/** Draws one icon in [color], scaled from the 24-unit grid to the modifier's size. */
@Composable
fun Glyph(icon: PMIcon, color: Color, modifier: Modifier = Modifier) {
    val pathCache = remember(icon) { icon }
    Canvas(modifier) {
        val k = size.minDimension / 24f
        scale(k, k, pivot = Offset.Zero) { drawGlyph(pathCache, color) }
    }
}

private fun DrawScope.drawGlyph(icon: PMIcon, color: Color) {
    val line = Stroke(width = 2.1f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (icon) {
        PMIcon.chats -> drawPath(Paths.bubble, color)
        PMIcon.contacts -> drawPath(Paths.people, color)
        PMIcon.calls, PMIcon.phone -> drawPath(Paths.handset, color)
        PMIcon.settings -> drawPath(gear, color)
        PMIcon.updates -> {
            // dashed ring with a filled disc inside (the «التحديثات» icon)
            drawCircle(color, radius = 9.2f, center = Offset(12f, 12f),
                style = Stroke(width = 2f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.6f, 2.2f))))
            drawCircle(color, radius = 5.6f, center = Offset(12f, 12f))
        }
        PMIcon.compose -> {
            val box = Path().apply {
                moveTo(12.5f, 4.5f); lineTo(6.5f, 4.5f)
                quadraticBezierTo(4f, 4.5f, 4f, 7f); lineTo(4f, 17.5f)
                quadraticBezierTo(4f, 20f, 6.5f, 20f); lineTo(17f, 20f)
                quadraticBezierTo(19.5f, 20f, 19.5f, 17.5f); lineTo(19.5f, 11.5f)
            }
            drawPath(box, color, style = line)
            val pen = Path().apply {
                moveTo(18.6f, 3.2f); lineTo(20.8f, 5.4f); lineTo(12.6f, 13.6f); lineTo(9.6f, 14.4f); lineTo(10.4f, 11.4f); close()
            }
            drawPath(pen, color, style = Stroke(width = 1.8f, join = StrokeJoin.Round))
        }
        PMIcon.chevronBack -> drawPath(Path().apply { moveTo(9f, 4.5f); lineTo(16.5f, 12f); lineTo(9f, 19.5f) }, color,
            style = Stroke(width = 2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        PMIcon.chevronSmall -> drawPath(Path().apply { moveTo(14.5f, 6f); lineTo(8.5f, 12f); lineTo(14.5f, 18f) }, color,
            style = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        PMIcon.plus -> {
            drawLine(color, Offset(12f, 4.5f), Offset(12f, 19.5f), 2.4f, StrokeCap.Round)
            drawLine(color, Offset(4.5f, 12f), Offset(19.5f, 12f), 2.4f, StrokeCap.Round)
        }
        PMIcon.mic -> {
            drawRoundRect(color, Offset(8.6f, 2.8f), Size(6.8f, 11.6f), androidx.compose.ui.geometry.CornerRadius(3.4f, 3.4f))
            drawPath(Path().apply { moveTo(5.5f, 10.8f); quadraticBezierTo(5.5f, 17.4f, 12f, 17.4f); quadraticBezierTo(18.5f, 17.4f, 18.5f, 10.8f) },
                color, style = line)
            drawLine(color, Offset(12f, 17.4f), Offset(12f, 21f), 2.1f, StrokeCap.Round)
        }
        PMIcon.send -> {
            // arrow up
            drawLine(color, Offset(12f, 19.5f), Offset(12f, 5f), 2.6f, StrokeCap.Round)
            drawPath(Path().apply { moveTo(5.8f, 11f); lineTo(12f, 4.8f); lineTo(18.2f, 11f) }, color,
                style = Stroke(width = 2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        PMIcon.lock -> {
            drawRoundRect(color, Offset(5f, 10.5f), Size(14f, 10f), androidx.compose.ui.geometry.CornerRadius(2.2f, 2.2f))
            drawPath(Path().apply { moveTo(8f, 10.5f); lineTo(8f, 7.8f); quadraticBezierTo(8f, 3.8f, 12f, 3.8f); quadraticBezierTo(16f, 3.8f, 16f, 7.8f); lineTo(16f, 10.5f) },
                color, style = line)
        }
    }
}
