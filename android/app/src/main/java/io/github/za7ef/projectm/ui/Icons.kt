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

enum class PMIcon { chats, contacts, calls, updates, settings, compose, chevronBack, chevronSmall, phone, plus, mic, send, lock,
    photo, camera, doc, location, pin, trash, lockOpen, chevronUp, play, pause, download, close, share, save, hourglass, original, check,
    cameraFill, pencil, eyeSlash, chevronDown, wifiOff, megaphone, phonePlus, arrowOut, arrowIn, eye, video, videoSlash, flipCamera }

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
        PMIcon.photo -> {
            drawRoundRect(color, Offset(3f, 5f), Size(18f, 14f), androidx.compose.ui.geometry.CornerRadius(3f, 3f), style = line)
            drawCircle(color, 1.8f, Offset(8.5f, 9.6f))
            drawPath(Path().apply { moveTo(3.6f, 17.4f); lineTo(9f, 12.6f); lineTo(12.6f, 15.6f); lineTo(15.6f, 12.4f); lineTo(20.4f, 17f) }, color, style = line)
        }
        PMIcon.camera -> {
            drawPath(Path().apply {
                moveTo(4.5f, 7.5f); lineTo(7.6f, 7.5f); lineTo(9.2f, 5f); lineTo(14.8f, 5f); lineTo(16.4f, 7.5f); lineTo(19.5f, 7.5f)
                quadraticBezierTo(21.5f, 7.5f, 21.5f, 9.5f); lineTo(21.5f, 17f); quadraticBezierTo(21.5f, 19f, 19.5f, 19f)
                lineTo(4.5f, 19f); quadraticBezierTo(2.5f, 19f, 2.5f, 17f); lineTo(2.5f, 9.5f); quadraticBezierTo(2.5f, 7.5f, 4.5f, 7.5f); close()
            }, color, style = line)
            drawCircle(color, 3.4f, Offset(12f, 13f), style = line)
        }
        PMIcon.doc -> {
            drawPath(Path().apply {
                moveTo(13.5f, 2.8f); lineTo(7f, 2.8f); quadraticBezierTo(5f, 2.8f, 5f, 4.8f); lineTo(5f, 19.2f); quadraticBezierTo(5f, 21.2f, 7f, 21.2f)
                lineTo(17f, 21.2f); quadraticBezierTo(19f, 21.2f, 19f, 19.2f); lineTo(19f, 8.3f); close()
                moveTo(13.5f, 2.8f); lineTo(13.5f, 8.3f); lineTo(19f, 8.3f)
            }, color, style = line)
        }
        PMIcon.location -> drawPath(Path().apply { moveTo(20.5f, 3.5f); lineTo(3.5f, 10.8f); lineTo(11f, 13f); lineTo(13.2f, 20.5f); close() },
            color, style = line)
        PMIcon.pin -> {
            drawPath(Path().apply {
                moveTo(12f, 21.5f); cubicTo(12f, 21.5f, 4.8f, 14.6f, 4.8f, 9.6f); cubicTo(4.8f, 5.6f, 8f, 2.5f, 12f, 2.5f)
                cubicTo(16f, 2.5f, 19.2f, 5.6f, 19.2f, 9.6f); cubicTo(19.2f, 14.6f, 12f, 21.5f, 12f, 21.5f); close()
            }, color)
            drawCircle(Color.White, 2.6f, Offset(12f, 9.6f))
        }
        PMIcon.trash -> {
            drawLine(color, Offset(3.8f, 6f), Offset(20.2f, 6f), 2.1f, StrokeCap.Round)
            drawPath(Path().apply { moveTo(9f, 6f); lineTo(9f, 3.6f); lineTo(15f, 3.6f); lineTo(15f, 6f) }, color, style = line)
            drawPath(Path().apply { moveTo(5.8f, 6f); lineTo(6.9f, 19.4f); quadraticBezierTo(7.1f, 21f, 8.7f, 21f); lineTo(15.3f, 21f)
                quadraticBezierTo(16.9f, 21f, 17.1f, 19.4f); lineTo(18.2f, 6f) }, color, style = line)
            drawLine(color, Offset(10f, 10f), Offset(10f, 17f), 1.8f, StrokeCap.Round)
            drawLine(color, Offset(14f, 10f), Offset(14f, 17f), 1.8f, StrokeCap.Round)
        }
        PMIcon.lockOpen -> {
            drawRoundRect(color, Offset(5f, 10.5f), Size(14f, 10f), androidx.compose.ui.geometry.CornerRadius(2.2f, 2.2f), style = line)
            drawPath(Path().apply { moveTo(8f, 10.5f); lineTo(8f, 7.8f); quadraticBezierTo(8f, 3.8f, 12f, 3.8f); quadraticBezierTo(15.4f, 3.8f, 15.9f, 6.8f) },
                color, style = line)
        }
        PMIcon.chevronUp -> drawPath(Path().apply { moveTo(5.5f, 15f); lineTo(12f, 8.5f); lineTo(18.5f, 15f) }, color,
            style = Stroke(width = 2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        PMIcon.play -> drawPath(Path().apply {
            moveTo(7.5f, 4.6f); lineTo(19f, 11.1f); quadraticBezierTo(20.4f, 12f, 19f, 12.9f); lineTo(7.5f, 19.4f)
            quadraticBezierTo(6f, 20.2f, 6f, 18.6f); lineTo(6f, 5.4f); quadraticBezierTo(6f, 3.8f, 7.5f, 4.6f); close()
        }, color)
        PMIcon.pause -> {
            drawRoundRect(color, Offset(6f, 4.5f), Size(4.2f, 15f), androidx.compose.ui.geometry.CornerRadius(1.2f, 1.2f))
            drawRoundRect(color, Offset(13.8f, 4.5f), Size(4.2f, 15f), androidx.compose.ui.geometry.CornerRadius(1.2f, 1.2f))
        }
        PMIcon.download -> {
            drawLine(color, Offset(12f, 4f), Offset(12f, 18f), 2.4f, StrokeCap.Round)
            drawPath(Path().apply { moveTo(6f, 12.5f); lineTo(12f, 18.5f); lineTo(18f, 12.5f) }, color,
                style = Stroke(width = 2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        PMIcon.close -> {
            drawLine(color, Offset(6f, 6f), Offset(18f, 18f), 2.4f, StrokeCap.Round)
            drawLine(color, Offset(18f, 6f), Offset(6f, 18f), 2.4f, StrokeCap.Round)
        }
        PMIcon.share -> {
            drawPath(Path().apply { moveTo(8.5f, 9f); lineTo(6.5f, 9f); quadraticBezierTo(4.5f, 9f, 4.5f, 11f); lineTo(4.5f, 19f)
                quadraticBezierTo(4.5f, 21f, 6.5f, 21f); lineTo(17.5f, 21f); quadraticBezierTo(19.5f, 21f, 19.5f, 19f); lineTo(19.5f, 11f)
                quadraticBezierTo(19.5f, 9f, 17.5f, 9f); lineTo(15.5f, 9f) }, color, style = line)
            drawLine(color, Offset(12f, 2.8f), Offset(12f, 14.5f), 2.1f, StrokeCap.Round)
            drawPath(Path().apply { moveTo(8.2f, 6.4f); lineTo(12f, 2.6f); lineTo(15.8f, 6.4f) }, color, style = line)
        }
        PMIcon.save -> {
            drawPath(Path().apply { moveTo(4.5f, 14f); lineTo(4.5f, 19f); quadraticBezierTo(4.5f, 21f, 6.5f, 21f); lineTo(17.5f, 21f)
                quadraticBezierTo(19.5f, 21f, 19.5f, 19f); lineTo(19.5f, 14f) }, color, style = line)
            drawLine(color, Offset(12f, 3f), Offset(12f, 15f), 2.1f, StrokeCap.Round)
            drawPath(Path().apply { moveTo(7.8f, 10.8f); lineTo(12f, 15f); lineTo(16.2f, 10.8f) }, color, style = line)
        }
        PMIcon.hourglass -> {
            drawPath(Path().apply { moveTo(6.5f, 3.5f); lineTo(17.5f, 3.5f); moveTo(6.5f, 20.5f); lineTo(17.5f, 20.5f)
                moveTo(7.5f, 3.5f); quadraticBezierTo(7.5f, 9f, 12f, 12f); quadraticBezierTo(16.5f, 15f, 16.5f, 20.5f)
                moveTo(16.5f, 3.5f); quadraticBezierTo(16.5f, 9f, 12f, 12f); quadraticBezierTo(7.5f, 15f, 7.5f, 20.5f) }, color, style = line)
        }
        PMIcon.original -> {
            drawRoundRect(color, Offset(3.5f, 6.5f), Size(14f, 14f), androidx.compose.ui.geometry.CornerRadius(2.5f, 2.5f), style = line)
            drawPath(Path().apply { moveTo(19.2f, 2.6f); lineTo(19.9f, 4.4f); lineTo(21.6f, 5.1f); lineTo(19.9f, 5.8f); lineTo(19.2f, 7.6f)
                lineTo(18.5f, 5.8f); lineTo(16.8f, 5.1f); lineTo(18.5f, 4.4f); close() }, color)
        }
        PMIcon.cameraFill -> {
            // SF camera.fill: solid body, lens cut out (even-odd)
            val p = Path().apply {
                fillType = PathFillType.EvenOdd
                moveTo(4.6f, 7.2f); lineTo(7.4f, 7.2f); lineTo(8.9f, 4.9f); quadraticBezierTo(9.3f, 4.4f, 9.9f, 4.4f); lineTo(14.1f, 4.4f)
                quadraticBezierTo(14.7f, 4.4f, 15.1f, 4.9f); lineTo(16.6f, 7.2f); lineTo(19.4f, 7.2f)
                quadraticBezierTo(21.8f, 7.2f, 21.8f, 9.6f); lineTo(21.8f, 17.4f); quadraticBezierTo(21.8f, 19.8f, 19.4f, 19.8f)
                lineTo(4.6f, 19.8f); quadraticBezierTo(2.2f, 19.8f, 2.2f, 17.4f); lineTo(2.2f, 9.6f); quadraticBezierTo(2.2f, 7.2f, 4.6f, 7.2f); close()
                addOval(androidx.compose.ui.geometry.Rect(Offset(8.1f, 9.4f), Size(7.8f, 7.8f)))
            }
            drawPath(p, color)
            drawCircle(color, 2.4f, Offset(12f, 13.3f))
        }
        PMIcon.pencil -> {
            // SF pencil: a slanted stroke with a pointed tip at the bottom-left
            drawLine(color, Offset(17.6f, 4.2f), Offset(6.4f, 15.4f), 2.4f, StrokeCap.Round)
            drawPath(Path().apply { moveTo(5.4f, 16.6f); lineTo(4.2f, 19.8f); lineTo(7.4f, 18.6f); close() }, color)
            drawLine(color, Offset(18.8f, 3.0f), Offset(20.4f, 4.6f), 2.0f, StrokeCap.Round)
        }
        PMIcon.eyeSlash -> {
            drawPath(Path().apply {
                moveTo(2.4f, 12f); quadraticBezierTo(6.4f, 5.6f, 12f, 5.6f); quadraticBezierTo(17.6f, 5.6f, 21.6f, 12f)
                quadraticBezierTo(17.6f, 18.4f, 12f, 18.4f); quadraticBezierTo(6.4f, 18.4f, 2.4f, 12f); close()
            }, color, style = line)
            drawCircle(color, 3.2f, Offset(12f, 12f), style = line)
            drawLine(color, Offset(4.2f, 3.6f), Offset(19.8f, 20.4f), 2.2f, StrokeCap.Round)
        }
        PMIcon.wifiOff -> {
            // wifi arcs + exclamation mark
            drawArc(color, 215f, 110f, false, Offset(3f, 6f), Size(14f, 14f), style = line)
            drawArc(color, 215f, 110f, false, Offset(6.2f, 9.2f), Size(7.6f, 7.6f), style = line)
            drawCircle(color, 1.3f, Offset(10f, 17.6f))
            drawLine(color, Offset(20f, 6f), Offset(20f, 14.5f), 2.2f, StrokeCap.Round)
            drawCircle(color, 1.3f, Offset(20f, 18.2f))
        }
        PMIcon.megaphone -> {
            drawPath(Path().apply { moveTo(4f, 9.5f); lineTo(9f, 9.5f); lineTo(17.5f, 4.5f); lineTo(17.5f, 19.5f); lineTo(9f, 14.5f); lineTo(4f, 14.5f); close() }, color, style = line)
            drawLine(color, Offset(7.5f, 14.8f), Offset(9f, 20f), 2.1f, StrokeCap.Round)
            drawLine(color, Offset(20.5f, 10f), Offset(20.5f, 14f), 2.1f, StrokeCap.Round)
        }
        PMIcon.phonePlus -> {
            scale(0.82f, 0.82f, pivot = Offset(2f, 22f)) { drawPath(Paths.handset, color) }
            drawLine(color, Offset(18f, 2.5f), Offset(18f, 9.5f), 2.2f, StrokeCap.Round)
            drawLine(color, Offset(14.5f, 6f), Offset(21.5f, 6f), 2.2f, StrokeCap.Round)
        }
        PMIcon.arrowOut, PMIcon.arrowIn -> {
            // small handset with an up-right (outgoing) or down-left (incoming) arrow
            scale(0.7f, 0.7f, pivot = Offset(2f, 22f)) { drawPath(Paths.handset, color) }
            val (a, b) = if (icon == PMIcon.arrowOut) Offset(14f, 10f) to Offset(21f, 3f) else Offset(21f, 3f) to Offset(14f, 10f)
            drawLine(color, a, b, 2f, StrokeCap.Round)
            drawPath(Path().apply { moveTo(b.x + (a.x - b.x) * 0.55f, b.y); lineTo(b.x, b.y); lineTo(b.x, b.y + (a.y - b.y) * 0.55f) }, color,
                style = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        PMIcon.video, PMIcon.videoSlash -> {
            // SF video.fill: rounded body + lens wedge
            drawRoundRect(color, Offset(2.2f, 6.2f), Size(13.6f, 11.6f), androidx.compose.ui.geometry.CornerRadius(2.8f, 2.8f))
            drawPath(Path().apply { moveTo(16.8f, 10.4f); lineTo(21.6f, 7.2f); lineTo(21.6f, 16.8f); lineTo(16.8f, 13.6f); close() }, color)
            if (icon == PMIcon.videoSlash) drawLine(color, Offset(3f, 3.4f), Offset(21f, 20.6f), 2.2f, StrokeCap.Round)
        }
        PMIcon.flipCamera -> {
            // SF arrow.triangle.2.circlepath.camera: outlined camera with two turning arrows inside
            drawPath(Path().apply {
                moveTo(4.5f, 7.5f); lineTo(7.6f, 7.5f); lineTo(9.2f, 5f); lineTo(14.8f, 5f); lineTo(16.4f, 7.5f); lineTo(19.5f, 7.5f)
                quadraticBezierTo(21.5f, 7.5f, 21.5f, 9.5f); lineTo(21.5f, 17f); quadraticBezierTo(21.5f, 19f, 19.5f, 19f)
                lineTo(4.5f, 19f); quadraticBezierTo(2.5f, 19f, 2.5f, 17f); lineTo(2.5f, 9.5f); quadraticBezierTo(2.5f, 7.5f, 4.5f, 7.5f); close()
            }, color, style = line)
            drawArc(color, 200f, 140f, false, Offset(8.6f, 9.6f), Size(6.8f, 6.8f), style = Stroke(1.7f, cap = StrokeCap.Round))
            drawArc(color, 20f, 140f, false, Offset(8.6f, 9.6f), Size(6.8f, 6.8f), style = Stroke(1.7f, cap = StrokeCap.Round))
            drawPath(Path().apply { moveTo(14.4f, 10.2f); lineTo(15.6f, 11.8f); lineTo(13.6f, 12.2f); close() }, color)
            drawPath(Path().apply { moveTo(9.6f, 15.8f); lineTo(8.4f, 14.2f); lineTo(10.4f, 13.8f); close() }, color)
        }
        PMIcon.eye -> {
            drawPath(Path().apply {
                moveTo(2.4f, 12f); quadraticBezierTo(6.4f, 5.6f, 12f, 5.6f); quadraticBezierTo(17.6f, 5.6f, 21.6f, 12f)
                quadraticBezierTo(17.6f, 18.4f, 12f, 18.4f); quadraticBezierTo(6.4f, 18.4f, 2.4f, 12f); close()
            }, color, style = line)
            drawCircle(color, 3.2f, Offset(12f, 12f))
        }
        PMIcon.chevronDown -> drawPath(Path().apply { moveTo(6f, 9.5f); lineTo(12f, 15.5f); lineTo(18f, 9.5f) }, color,
            style = Stroke(width = 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        PMIcon.check -> drawPath(Path().apply { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) }, color,
            style = Stroke(width = 2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
