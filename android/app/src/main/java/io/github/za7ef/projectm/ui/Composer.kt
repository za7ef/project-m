// Copyright © 2026 za7ef
// The chat composer, like iOS 2.7: physical order «+» · glass field · send/mic (left to right, as WhatsApp in Arabic).
// «+» opens the attachment menu. Hold the mic to record a voice note: slide left toward the trash to delete,
// slide up to lock (hands-free; the mic becomes a send button and a trash button appears in the strip).
package io.github.za7ef.projectm.ui

import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.github.za7ef.projectm.core.VoiceRecorder
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the «+» menu can open. */
enum class AttachAction { photos, camera, file, location, games }

private val ATTACH_ITEMS = listOf(
    Triple(L.s(R.string.s0342), PMIcon.photo, AttachAction.photos),
    Triple(L.s(R.string.s0357), PMIcon.camera, AttachAction.camera),
    Triple(L.s(R.string.s0994), PMIcon.doc, AttachAction.file),
    Triple(L.s(R.string.s0423), PMIcon.location, AttachAction.location),
)

private val TRASH_DISTANCE = 120.dp
private val LOCK_DISTANCE = 60.dp

@Composable
fun Composer(
    text: String, onText: (String) -> Unit, editing: Boolean, preparing: Boolean,
    sendOriginal: Boolean, onToggleOriginal: () -> Unit,
    recorder: VoiceRecorder,
    onAttach: (AttachAction) -> Unit, onSend: () -> Unit, onVoice: (ByteArray, io.github.za7ef.projectm.data.Attachment) -> Unit,
    sendOnEnter: Boolean = false,
    gamesAllowed: Boolean = true,
    stickersOpen: Boolean = false,
    onStickers: () -> Unit = {},
    hasStaged: Boolean = false,                          // 1.9.5: photos/videos waiting in the composer (iMessage)
    staged: (@Composable () -> Unit)? = null,
) {
    val focusMgr = androidx.compose.ui.platform.LocalFocusManager.current
    val kb = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun hideKeyboard() { kb?.hide(); focusMgr.clearFocus(force = true) }
    // 1.9.16: voice typing (Gboard) can re-commit its composing text after the field was cleared on send; for 1.5 s a
    // write that is just the sent text (or a part of it) is dropped
    val lastSent = remember { arrayOf<Pair<String, Long>?>(null) }
    val sendNow: () -> Unit = { lastSent[0] = text.trim() to System.currentTimeMillis(); onSend() }
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val trashPx = with(density) { TRASH_DISTANCE.toPx() }
    val lockPx = with(density) { LOCK_DISTANCE.toPx() }
    val recording by recorder.recording
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragUp by remember { mutableFloatStateOf(0f) }
    var cancelling by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var trashing by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }   // finger on the mic: the lock hint shows at once
    var menu by remember { mutableStateOf(false) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) recorder.prewarm() }
    val empty = text.isBlank() && !hasStaged

    fun finish(cancel: Boolean) {
        locked = false; cancelling = false; dragX = 0f; dragUp = 0f
        // 1.9.5: haptic and UI at once; the file is finalized off the main thread, then sent
        if (!cancel) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        recorder.stop(cancel) { (data, meta) -> onVoice(data, meta) }
    }
    // release over the trash (or the trash button while locked): let the mic drop into the bin, then drop the recording
    LaunchedEffect(trashing) {
        if (trashing) { delay(650); recorder.stop(true); trashing = false; cancelling = false; locked = false; dragX = 0f; dragUp = 0f }
    }
    // mic permission up front and a pre-prepared recorder, so touch-down starts capture at once (target < 50 ms)
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        else recorder.prewarm()
    }
    LaunchedEffect(recording) { if (!recording) { delay(300); if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) recorder.prewarm() } }
    DisposableEffect(Unit) { onDispose { if (recorder.recording.value) recorder.stop(true); recorder.release() } }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().then(if (stickersOpen) Modifier else Modifier.navigationBarsPadding()).padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Bottom) {
            // «+» and its menu (the menu itself stays Arabic RTL)
            Box(Modifier.alpha(if (recording) 0.4f else 1f)) {
                GlassCircleButton(if (preparing) PMIcon.hourglass else PMIcon.plus, L.s(R.string.s0122), tint = PM.outBubble, size = 42.dp)   /* 1.9.6: same as the field */ {
                    // 1.9.4: like iOS, the keyboard stays up while the «+» menu opens
                    if (!preparing && !recording) menu = true
                }
                // iOS 2.7 «+» menu: same items and order; the quality toggle sits under a break
                GlassMenu(menu, { menu = false }, alignLeft = true, focusable = false, items =
                    ATTACH_ITEMS.map { (t, icon, a) -> GlassMenuItem(t, icon) { onAttach(a) } } +
                    (if (gamesAllowed) listOf(GlassMenuItem(L.s(R.string.s0094), PMIcon.game) { onAttach(AttachAction.games) }) else emptyList()) +
                    GlassMenuItem(L.s(R.string.s0301), PMIcon.original, checked = sendOriginal, divider = true, keepOpen = true) { onToggleOriginal() })
            }
            // the field stays in place (and keeps focus) while recording; the strip is laid over it
            Box(Modifier.weight(1f).padding(start = 8.dp).heightIn(min = 42.dp).glass(RoundedCornerShape(21.dp)),
                contentAlignment = Alignment.CenterStart) {
                // the strip and the field follow the app's language direction (the phone's unless one is chosen in the app)
                CompositionLocalProvider(LocalLayoutDirection provides io.github.za7ef.projectm.core.L.dir) {
                  Column {
                    staged?.invoke()
                    BasicTextField(
                        // 1.7: «الإرسال بزر الإدخال»: a typed newline sends instead
                        value = text, onValueChange = { v ->
                            val ls = lastSent[0]
                            if (ls != null && System.currentTimeMillis() - ls.second < 1500 && v.trim().isNotEmpty() &&
                                (v.trim() == ls.first || (v.trim().length >= maxOf(3, ls.first.length / 2) && ls.first.contains(v.trim())))) {
                                android.util.Log.i("PMCompose", "dropped late IME commit after send (${v.length} chars)"); onText("")
                            }
                            else if (recording) Unit   // 1.9.4: the field stays enabled (keeps focus and the keyboard) but ignores typing while recording
                            else if (sendOnEnter && v.endsWith("\n") && v.length == text.length + 1 && v.trim().isNotEmpty()) { onText(v.dropLast(1)); lastSent[0] = v.dropLast(1).trim() to System.currentTimeMillis(); onSend() }
                            else onText(v)
                        }, maxLines = 6,
                        textStyle = TextStyle(fontSize = 17.sp, color = PM.text, textDirection = TextDirection.Content),
                        cursorBrush = SolidColor(PM.outBubble),
                        modifier = Modifier.fillMaxWidth().alpha(if (recording) 0f else 1f).padding(horizontal = 14.dp, vertical = 10.dp).absolutePadding(right = 30.dp)
                            .padding(end = if (editing) 0.dp else 22.dp)   // room for the sticker button (physical left = the field's trailing end in Arabic)
                            .onFocusChanged { if (it.isFocused && stickersOpen) onStickers() },
                        decorationBox = { inner ->
                            Box { if (text.isEmpty()) Text(if (hasStaged) "إضافة تعليق أو إرسال" else L.s(R.string.s0712), color = PM.secondary, fontSize = 17.sp); inner() }
                        },
                    )
                  }
                }
                // 1.8 (iOS 2.8.3): smiley toggles the sticker panel in the keyboard's place; keyboard icon while it is open
                if (!recording && !editing) Box(Modifier.align(Alignment.BottomStart).padding(start = 6.dp).size(32.dp, 42.dp)
                    .clickable { if (!stickersOpen) hideKeyboard(); onStickers() }.semantics { contentDescription = L.s(R.string.s0409) },
                    contentAlignment = Alignment.Center) {
                    if (stickersOpen) KeyboardGlyph(PM.secondary, Modifier.size(22.dp)) else Glyph(PMIcon.sticker, PM.secondary, Modifier.size(22.dp))
                }
                if (recording) RecordingStrip(recorder, cancelling, { (-dragX / trashPx).coerceIn(0f, 1f) }, locked, trashing,
                    onTrash = { if (!trashing) { haptics.performHapticFeedback(HapticFeedbackType.LongPress); trashing = true } },
                    modifier = Modifier.matchParentSize().padding(end = 38.dp))
                // 1.9.5 (iMessage iOS 26): mic and send live INSIDE the field at its trailing (physical right) end; the bare mic morphs into the filled send circle
                Box(Modifier.align(Alignment.BottomEnd).padding(end = 3.dp, bottom = 3.dp).size(34.dp), contentAlignment = Alignment.Center) {
                    val sendAlpha by animateFloatAsState(if (!empty) 1f else 0f, tween(200), label = "send")
                    if (!empty) Box(Modifier.size(32.dp).scale(0.6f + 0.4f * sendAlpha).alpha(sendAlpha).clip(CircleShape).background(PM.outBubble)
                        .clickable(onClick = sendNow).semantics { contentDescription = L.s(R.string.s0112) }, contentAlignment = Alignment.Center) {
                        Glyph(if (editing) PMIcon.check else PMIcon.send, Color.White, Modifier.size(18.dp))
                    }
                    if (locked && recording) Box(Modifier.size(32.dp).clip(CircleShape).background(PM.outBubble)
                        .clickable { finish(false) }.semantics { contentDescription = L.s(R.string.s0114) }, contentAlignment = Alignment.Center) {
                        Glyph(PMIcon.send, Color.White, Modifier.size(18.dp))
                    }
                    if (empty && !(locked && recording)) {
                        // slide-up-to-lock pill above the finger
                        if ((pressed || recording) && !locked && !cancelling && !trashing) LockPill({ dragUp }, lockPx)
                        val holding = recording && !locked
                        Box(Modifier
                            .offset { IntOffset(if (locked) 0 else dragX.roundToInt(), if (locked) 0 else maxOf(dragUp, -lockPx).roundToInt()) }
                            .size(34.dp).scale(if (holding) 1.25f else 1f).alpha(if (trashing) 0f else 1f)
                            .then(if (recording) Modifier.clip(CircleShape).background(if (cancelling) PM.surface2 else PM.danger) else Modifier)   // idle: bare glyph, no circle (iMessage)
                            .semantics { contentDescription = L.s(R.string.s0231) }
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    pressed = true
                                    // 1.9.4: the keyboard stays up while recording, like iOS and WhatsApp
                                    try {
                                    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                        micPermission.launch(Manifest.permission.RECORD_AUDIO); return@awaitEachGesture
                                    }
                                    if (locked || trashing) return@awaitEachGesture
                                    // capture starts on touch-down (no long-press wait); the haptic follows
                                    if (!recorder.start()) return@awaitEachGesture
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    val start = down.position
                                    val downAt = down.uptimeMillis
                                    var moved = false
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!ch.pressed) {
                                            // a quick tap (not a hold): keep recording hands-free, like the lock
                                            if (!moved && ch.uptimeMillis - downAt < 300) {
                                                locked = true; dragX = 0f; dragUp = 0f; cancelling = false
                                                return@awaitEachGesture
                                            }
                                            break
                                        }
                                        if ((ch.position - start).getDistance() > viewConfiguration.touchSlop) moved = true
                                        ch.consume()
                                        val x = (ch.position.x - start.x).coerceIn(-trashPx * 1.3f, 0f)
                                        val up = (ch.position.y - start.y).coerceAtMost(0f)
                                        // whichever way the finger goes first wins: sideways to delete, up to lock
                                        if (abs(up) > abs(x)) { dragUp = up; dragX = 0f } else { dragX = x; dragUp = 0f }
                                        val over = -dragX >= trashPx
                                        if (over != cancelling) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        cancelling = over
                                        if (-dragUp >= lockPx) {
                                            locked = true; dragX = 0f; dragUp = 0f
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            return@awaitEachGesture   // hands-free: keeps recording
                                        }
                                    }
                                    if (cancelling) { haptics.performHapticFeedback(HapticFeedbackType.LongPress); trashing = true }
                                    else finish(false)
                                    } finally { pressed = false }
                                }
                            },
                            contentAlignment = Alignment.Center) {
                            Glyph(PMIcon.mic, if (recording) Color.White else PM.secondary.copy(alpha = 0.75f), Modifier.size(if (recording) 18.dp else 21.dp))
                        }
                    }
                }
            }
        }
    }
}

/** Tall glass pill above the mic: open lock on top, a bobbing chevron below; follows the finger. GPU transforms only. */
@Composable
private fun LockPill(dragUp: () -> Float, lockPx: Float) {
    val bob = rememberInfiniteTransition(label = "bob")
    val dy by bob.animateFloat(0f, -6f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "arrow")
    val near by remember { derivedStateOf { dragUp() < -lockPx * 0.6f } }
    Column(Modifier.graphicsLayer { translationY = -81.dp.toPx() + maxOf(dragUp(), -lockPx) * 0.4f }
        .width(52.dp).glass(RoundedCornerShape(26.dp)).padding(top = 16.dp, bottom = 52.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Glyph(if (near) PMIcon.lock else PMIcon.lockOpen, PM.secondary, Modifier.size(22.dp))
        Glyph(PMIcon.chevronUp, PM.secondary, Modifier.size(16.dp).graphicsLayer { translationY = dy.dp.toPx() })
    }
}

/** Recording UI inside the field: holding → red mic, timer, «‹ اسحب للإلغاء»; locked → trash, live waveform, timer. */
@Composable
private fun RecordingStrip(recorder: VoiceRecorder, cancelling: Boolean, progress: () -> Float, locked: Boolean, trashing: Boolean,
                           onTrash: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.padding(start = 10.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        if (locked) {
            Box(Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onTrash).semantics { contentDescription = L.s(R.string.s0656) },
                contentAlignment = Alignment.Center) {
                Glyph(PMIcon.trash, if (trashing) PM.danger else PM.secondary, Modifier.size(20.dp).scale(if (trashing) 1.3f else 1f))
            }
            LiveWaveform(recorder, Modifier.weight(1f).height(22.dp).padding(horizontal = 8.dp))
            Timer(recorder)
        } else {
            MicOrBin(trashing)
            Timer(recorder)
            Spacer(Modifier.weight(1f))
            Row(Modifier.graphicsLayer { val p = progress(); translationX = -p * 36.dp.toPx(); alpha = if (trashing) 0f else 1f - p * 0.5f },
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(PMIcon.chevronBack, if (cancelling) PM.danger else PM.secondary, Modifier.size(13.dp).scale(-1f, 1f))
                Text(if (cancelling) L.s(R.string.s0093) else L.s(R.string.s0196), fontSize = 14.sp, maxLines = 1,
                    color = if (cancelling) PM.danger else PM.secondary, modifier = Modifier.padding(start = 4.dp))
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

/** Reads the recorder's levels only while drawing (the 20 Hz meter redraws this canvas, nothing else). */
@Composable
private fun LiveWaveform(recorder: VoiceRecorder, modifier: Modifier) {
    Canvas(modifier) {
        val slot = 4.5.dp.toPx()
        val bars = recorder.levels.takeLast(maxOf(1, (size.width / slot).toInt()))
        val w = 2.5.dp.toPx()
        val startX = size.width - bars.size * slot
        bars.forEachIndexed { i, v ->
            val h = maxOf(3.dp.toPx(), v.coerceIn(0f, 1f) * size.height)
            drawRoundRect(PM.secondary, Offset(startX + i * slot + (slot - w) / 2, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2, w / 2))
        }
    }
}

/** Only this text recomposes, and only when the shown second changes. */
@Composable
private fun Timer(recorder: VoiceRecorder) {
    val s by remember { derivedStateOf { recorder.elapsed.value.toInt() } }
    Text("%d:%02d".format(s / 60, s % 60), fontSize = 15.sp, fontWeight = FontWeight.Medium, color = PM.text,
        modifier = Modifier.padding(horizontal = 4.dp))
}

/** The mic stays still; on cancel a bin rises and the mic drops into it. */
@Composable
private fun MicOrBin(trashing: Boolean) {
    var binUp by remember { mutableStateOf(false) }
    var dropped by remember { mutableStateOf(false) }
    LaunchedEffect(trashing) {
        if (trashing) { binUp = true; delay(200); dropped = true } else { binUp = false; dropped = false }
    }
    val binY by animateFloatAsState(if (binUp) 0f else 26f, tween(250), label = "bin")
    val micY by animateFloatAsState(if (!trashing) 0f else if (dropped) 4f else -26f, tween(300), label = "mic")
    val micScale by animateFloatAsState(if (dropped) 0.2f else 1f, tween(300), label = "micScale")
    Box(Modifier.size(26.dp, 42.dp), contentAlignment = Alignment.Center) {
        if (trashing) Glyph(PMIcon.trash, PM.danger, Modifier.offset { IntOffset(0, binY.dp.roundToPx()) }.size(20.dp))
        Glyph(PMIcon.mic, PM.danger, Modifier.offset { IntOffset(0, micY.dp.roundToPx()) }.size(if (trashing) 14.dp else 19.dp)
            .scale(micScale).alpha(if (dropped) 0f else 1f))
    }
}

/** Bars that always fit their frame (iOS WaveformShape): levels 0…1. */
@Composable
fun Waveform(levels: List<Float>, color: Color, modifier: Modifier = Modifier, alignTrailing: Boolean = false,
             progress: Float = -1f, playedColor: Color = color) {
    Canvas(modifier) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val slot = 4.5.dp.toPx()
        val maxBars = maxOf(1, (size.width / slot).toInt())
        val bars = levels.takeLast(maxBars)
        if (bars.isEmpty()) return@Canvas
        val step = if (alignTrailing) slot else size.width / bars.size
        val w = (step * 0.6f).coerceIn(1.5.dp.toPx(), 2.5.dp.toPx())
        val startX = if (alignTrailing) size.width - bars.size * step else 0f
        bars.forEachIndexed { i, v ->
            val h = maxOf(3.dp.toPx(), v.coerceIn(0f, 1f) * size.height)
            val x = startX + i * step + (step - w) / 2
            val played = progress >= 0f && (i + 0.5f) / bars.size <= progress
            drawRoundRect(if (played) playedColor else color, Offset(x, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2, w / 2))
        }
    }
}

/** A small keyboard outline (shown on the sticker button while the panel is open). */
@Composable
private fun KeyboardGlyph(color: Color, modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val s = size.width / 24f
        drawRoundRect(color, androidx.compose.ui.geometry.Offset(2f * s, 5.5f * s), androidx.compose.ui.geometry.Size(20f * s, 13f * s),
            androidx.compose.ui.geometry.CornerRadius(2.5f * s), style = androidx.compose.ui.graphics.drawscope.Stroke(1.8f * s))
        for (r in 0..1) for (c in 0..4) drawCircle(color, 0.95f * s, androidx.compose.ui.geometry.Offset((5.6f + c * 3.2f) * s, (9f + r * 3f) * s))
        drawLine(color, androidx.compose.ui.geometry.Offset(8f * s, 15.2f * s), androidx.compose.ui.geometry.Offset(16f * s, 15.2f * s), 1.8f * s,
            androidx.compose.ui.graphics.StrokeCap.Round)
    }
}
