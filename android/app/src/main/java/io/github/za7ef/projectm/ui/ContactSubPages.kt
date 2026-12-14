// Copyright © 2026 za7ef
// 1.8: contact info sub-pages, copied from iOS ContactInfoView.swift / SafetyQR.swift:
// «مميزة بنجمة», «الإشعارات» (mute), «سمة الدردشة», «التشفير» (safety number QR + scanner).
package io.github.za7ef.projectm.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.data.attachment
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SafetyQR {
    fun payload(number: String) = "pm-safety:1:" + number.filter { it.isDigit() }
    fun grouped(number: String): String =
        number.filter { it.isDigit() }.chunked(5).chunked(3).joinToString("\n") { it.joinToString(" ") }

    /** 1.8: written in-app (core/QR.kt), byte mode, level M, like iOS Core Image. */
    fun bitmap(text: String): Bitmap? = runCatching { io.github.za7ef.projectm.core.QR.bitmap(text, scale = 10, quiet = 0) }.getOrNull()
}

private val SWATCHES = listOf(Color(0.04f, 0.52f, 1f), Color(0.20f, 0.78f, 0.35f), Color(0.55f, 0.35f, 0.95f),
    Color(1f, 0.58f, 0f), Color(1f, 0.30f, 0.55f), Color(0.36f, 0.38f, 0.42f))
private val GRAYS = listOf(Color(0.91f, 0.91f, 0.93f), Color(0.20f, 0.20f, 0.22f))

@Composable
fun StarredPage(core: Core, peer: String, back: () -> Unit) {
    val chats by core.chats.collectAsStateWithLifecycle()
    val items = (chats[peer]?.messages ?: emptyList()).filter { core.isStarred(it) }.reversed()
    val fmt = remember { SimpleDateFormat("d MMM yyyy، h:mm a", Locale.forLanguageTag("ar-u-nu-latn")) }
    Box(Modifier.fillMaxSize().background(PM.bg)) {
        if (items.isEmpty()) Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Glyph(PMIcon.star, PM.secondary, Modifier.size(44.dp))
            Text("لا توجد رسائل مميزة بنجمة", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
            Text("اضغط مطولًا على أي رسالة واختر «تمييز بنجمة».", color = PM.secondary, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        }
        else ListPage("مميزة بنجمة", back) {
            item {
                IOSCard {
                    items.forEach { m ->
                        Column(Modifier.fillMaxWidth()) {
                            Box(Modifier.padding(start = 20.dp).fillMaxWidth().height(0.5.dp).background(PM.separator))
                            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text((if (m.outgoing) "أنت" else core.displayName(peer)) + " · " + fmt.format(Date(m.date)), color = PM.secondary, fontSize = 12.sp)
                                    Text(if (m.hasAttachment) (m.attachment?.let { core.attachmentLabel(it.kind) } ?: "") else m.text, fontSize = 16.sp, maxLines = 4,
                                        style = TextStyle(textDirection = TextDirection.Content))
                                }
                                Glyph(PMIcon.star, Color(0xFFFF9F0A), Modifier.size(22.dp).clickable { core.toggleStar(peer, m.id) })
                            }
                        }
                    }
                }
                IOSFooter("اضغط على النجمة لإلغاء التمييز.")
            }
        }
        if (items.isEmpty()) SoftTopBar("مميزة بنجمة", back = back)
    }
}

@Composable
fun MutePage(core: Core, peer: String, back: () -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val until = remember(tick) { core.mutedUntil(peer) }
    val muted = (until ?: 0L) > System.currentTimeMillis()
    fun set(v: Long?) { core.setMuted(peer, v); tick++ }
    ListPage("الإشعارات", back) {
        item {
            IOSCard {
                if (muted) {
                    val always = until!! > System.currentTimeMillis() + 50L * 365 * 86_400_000L
                    IOSRow("مكتومة حتى", value = if (always) "دائمًا" else SimpleDateFormat("d MMM، h:mm a", Locale.forLanguageTag("ar-u-nu-latn")).format(Date(until)))
                    IOSRow("إلغاء الكتم", color = PM.accent) { set(null) }
                } else {
                    IOSRow("كتم 8 ساعات", color = PM.accent) { set(System.currentTimeMillis() + 8 * 3_600_000L) }
                    IOSRow("كتم أسبوع", color = PM.accent) { set(System.currentTimeMillis() + 7 * 86_400_000L) }
                    IOSRow("كتم دائمًا", color = PM.accent) { set(Long.MAX_VALUE) }
                }
            }
            IOSFooter("الكتم يوقف الإشعارات والاهتزاز لرسائل هذه المحادثة على هذا الجهاز.")
        }
    }
}

/** iOS DisappearingView: synced to both sides through «chatctl». */
@Composable
fun DisappearingPage(core: Core, peer: String, back: () -> Unit) {
    val chats by core.chats.collectAsStateWithLifecycle()
    val connected by core.connected.collectAsStateWithLifecycle()
    val cur = remember(chats) { core.disappear(peer) }
    val can = core.isContact(peer) && connected
    ListPage("الرسائل ذاتية الاختفاء", back) {
        item {
            IOSHeader("مؤقّت الرسائل")
            IOSCard {
                Core.DisappearTimer.options.forEach { s ->
                    IOSRow(Core.DisappearTimer.title(s), value = if (cur == s) "✓" else null, color = if (can) PM.text else PM.secondary) { if (can) core.setDisappear(s, peer) }
                }
            }
            IOSFooter("عند التفعيل تختفي الرسائل الجديدة ووسائطها من الجهازين بعد المدة المختارة. يتغيّر الإعداد لدى الطرفين، ويظهر تنبيه في المحادثة. يستطيع الطرف الآخر تصوير الشاشة أو نسخ الرسالة قبل اختفائها.")
        }
    }
}

/** iOS RestrictedChatView. On Android the chat screen also blocks screenshots (FLAG_SECURE) while it is on. */
@Composable
fun RestrictedPage(core: Core, peer: String, back: () -> Unit) {
    val chats by core.chats.collectAsStateWithLifecycle()
    val connected by core.connected.collectAsStateWithLifecycle()
    val on = remember(chats) { core.isRestricted(peer) }
    val can = core.isContact(peer) && connected
    ListPage("دردشة مقيّدة", back) {
        item {
            IOSCard { IOSRow("دردشة مقيّدة", toggle = on, onToggle = { if (can) core.setRestricted(it, peer) }) }
            IOSFooter("عند التفعيل يُمنع الطرفان داخل التطبيق من حفظ الوسائط في الصور ومن مشاركتها أو تصديرها، ويتوقف الحفظ التلقائي، ويُبلَّغ الطرف الآخر إذا التقط أحدكما لقطة شاشة. هذا ليس حماية مطلقة: يمكن دائمًا تصوير الشاشة بجهاز آخر أو نسخ النص.")
        }
    }
}

@Composable
fun ChatThemePage(core: Core, peer: String, onWallpaper: (() -> Unit)? = null, back: () -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val sent = remember(tick) { core.chatColor(peer, "sentColor") }
    val recv = remember(tick) { core.chatColor(peer, "receivedColor") }
    ListPage("سمة الدردشة", back) {
        item {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp))
                ) {
                ChatWallpaper(core, peer, Modifier.matchParentSize())
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                val r = recv ?: PM.inBubble; val s = sent ?: PM.outBubble
                Text("السلام عليكم 👋", color = if (r.luminance() > 0.6f) Color.Black else Color.White, fontSize = 16.sp,
                    modifier = Modifier.align(Alignment.Start).clip(RoundedCornerShape(50)).background(r).padding(horizontal = 14.dp, vertical = 9.dp))
                Spacer(Modifier.height(6.dp))
                Text("وعليكم السلام", color = if (s.luminance() > 0.6f) Color.Black else Color.White, fontSize = 16.sp,
                    modifier = Modifier.align(Alignment.End).clip(RoundedCornerShape(50)).background(s).padding(horizontal = 14.dp, vertical = 9.dp))
                }
            }
        }
        if (onWallpaper != null) item {
            IOSHeader("الخلفية")
            IOSCard(top = 0) { IOSRow("خلفية المحادثة", PMIcon.photo, chevron = true) { onWallpaper() } }
        }
        item {
            IOSHeader("لون رسائلك")
            IOSCard(top = 0) { Swatches(SWATCHES, sent) { core.setChatColor(peer, "sentColor", it); tick++ } }
        }
        item {
            IOSHeader("لون رسائل الطرف الآخر")
            IOSCard(top = 0) { Swatches(GRAYS + SWATCHES, recv) { core.setChatColor(peer, "receivedColor", it); tick++ } }
        }
        item {
            IOSCard { IOSRow("استخدام ألوان التطبيق", color = PM.accent) { core.setChatColor(peer, "sentColor", null); core.setChatColor(peer, "receivedColor", null); tick++ } }
            IOSFooter("تُطبّق هذه السمة على هذه المحادثة في جهازك فقط.")
        }
    }
}

@Composable
private fun Swatches(options: List<Color>, current: Color?, pick: (Color) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        options.forEach { c ->
            val on = current != null && kotlin.math.abs(current.red - c.red) < 0.01f && kotlin.math.abs(current.green - c.green) < 0.01f && kotlin.math.abs(current.blue - c.blue) < 0.01f
            Box(Modifier.size(36.dp).clip(CircleShape).background(c).clickable { pick(c) }, contentAlignment = Alignment.Center) {
                if (on) Glyph(PMIcon.check, if (c.luminance() > 0.6f) Color.Black else Color.White, Modifier.size(16.dp))
            }
        }
    }
}

@Composable
fun EncryptionPage(core: Core, peer: String, back: () -> Unit, onReset: () -> Unit) {
    val ctx = LocalContext.current
    val n = remember { core.safetyNumber(peer) }
    var verified by remember { mutableStateOf(core.isVerified(peer)) }
    var scanning by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val qr = remember(n) { n?.let { SafetyQR.bitmap(SafetyQR.payload(it))?.asImageBitmap() } }
    val camPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) scanning = true else result = "✗ اسمح بالكاميرا لمسح رمز QR." }
    ListPage("التشفير", back) {
        if (n != null) {
            item {
                Column(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    qr?.let { Image(it, "رمز QR", filterQuality = FilterQuality.None, modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(12.dp).size(200.dp)) }
                    Text(SafetyQR.grouped(n), fontFamily = FontFamily.Monospace, fontSize = 17.sp, textAlign = TextAlign.Center,
                        style = TextStyle(textDirection = TextDirection.Ltr), modifier = Modifier.padding(top = 16.dp))
                }
                IOSFooter("قارن هذا الرقم مع ${core.displayName(peer)} وجهًا لوجه، أو امسح رمز QR من جهازه. إذا تطابق فلا يوجد طرف وسيط في المحادثة.")
            }
            item {
                IOSCard {
                    IOSRow("مسح رمز QR", PMIcon.qr, color = PM.accent) {
                        if (ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true
                        else camPerm.launch(Manifest.permission.CAMERA)
                    }
                    IOSRow("تم التحقق", toggle = verified, onToggle = { verified = it; core.setVerified(peer, it) })
                    result?.let { Text(it, color = if (it.startsWith("✓")) PM.green else PM.danger, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) }
                }
            }
        } else item { IOSCard { Text("يظهر رقم الأمان بعد أول رسالة متبادلة.", color = PM.secondary, modifier = Modifier.padding(20.dp)) } }
        item {
            IOSCard { IOSRow("إعادة ضبط التشفير", PMIcon.refresh, color = PM.accent) { onReset() } }
            IOSFooter("يبدأ جلسة تشفير جديدة مع ${core.displayName(peer)} بمفتاحه الحالي من الخادم. استخدمه إذا تعذّر فك الرسائل أو اختلف رقم الأمان بين الجهازين.")
        }
    }
    if (scanning) FullScreen({ scanning = false }) {
        QRScanner(onCode = { code ->
            scanning = false
            val ok = n != null && code == SafetyQR.payload(n)
            result = if (ok) "✓ تطابق رقم الأمان." else if (code.startsWith("pm-safety:")) "✗ رقم الأمان لا يطابق. لا تعتمد على المحادثة حتى تتحقق." else "✗ هذا ليس رمز أمان من Project M."
            if (ok) { verified = true; core.setVerified(peer, true) }
        }, close = { scanning = false })
    }
}

/** Camera2 preview + in-app QR decode (core/QR.kt) of the luminance plane (no Play services). */
@SuppressLint("MissingPermission")
@Composable
private fun QRScanner(onCode: (String) -> Unit, close: () -> Unit) {
    val ctx = LocalContext.current
    var err by remember { mutableStateOf<String?>(null) }
    val thread = remember { HandlerThread("pm.qr").apply { start() } }
    val h = remember { Handler(thread.looper) }
    var device by remember { mutableStateOf<CameraDevice?>(null) }
    var done by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { runCatching { device?.close() }; thread.quitSafely() } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ c ->
            SurfaceView(c).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(sh: SurfaceHolder) {
                        runCatching {
                            val cm = c.getSystemService(CameraManager::class.java)
                            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: cm.cameraIdList.first()
                            val map = cm.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
                            val sz = map.getOutputSizes(ImageFormat.YUV_420_888).filter { it.width <= 1280 }.maxByOrNull { it.width * it.height }!!
                            sh.setFixedSize(sz.width, sz.height)
                            val reader = ImageReader.newInstance(sz.width, sz.height, ImageFormat.YUV_420_888, 2)
                            reader.setOnImageAvailableListener({ r ->
                                val img = r.acquireLatestImage() ?: return@setOnImageAvailableListener
                                try {
                                    if (done) return@setOnImageAvailableListener
                                    val p = img.planes[0]; val w = img.width; val hh = img.height
                                    val rowStride = p.rowStride; val buf = p.buffer
                                    val y = ByteArray(w * hh)
                                    for (row in 0 until hh) { buf.position(row * rowStride); buf.get(y, row * w, w) }
                                    val text = runCatching { io.github.za7ef.projectm.core.QR.scan(y, w, hh) }.getOrNull()
                                    if (text != null) { done = true; android.os.Handler(android.os.Looper.getMainLooper()).post { onCode(text) } }
                                } finally { img.close() }
                            }, h)
                            cm.openCamera(id, object : CameraDevice.StateCallback() {
                                override fun onOpened(d: CameraDevice) {
                                    device = d
                                    val outs = listOf(sh.surface, reader.surface)
                                    @Suppress("DEPRECATION")
                                    d.createCaptureSession(outs, object : CameraCaptureSession.StateCallback() {
                                        override fun onConfigured(s: CameraCaptureSession) {
                                            runCatching {
                                                s.setRepeatingRequest(d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                    outs.forEach { addTarget(it) }
                                                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                                }.build(), null, h)
                                            }
                                        }
                                        override fun onConfigureFailed(s: CameraCaptureSession) { err = "تعذّر تشغيل الكاميرا." }
                                    }, h)
                                }
                                override fun onDisconnected(d: CameraDevice) { d.close() }
                                override fun onError(d: CameraDevice, e: Int) { d.close(); err = "تعذّر تشغيل الكاميرا ($e)." }
                            }, h)
                        }.onFailure { err = "تعذّر تشغيل الكاميرا." }
                    }
                    override fun surfaceChanged(sh: SurfaceHolder, f: Int, w: Int, hh: Int) {}
                    override fun surfaceDestroyed(sh: SurfaceHolder) { runCatching { device?.close() } }
                })
            }
        }, Modifier.fillMaxSize())
        Box(Modifier.align(Alignment.Center).size(250.dp).border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(24.dp)))
        Text(err ?: "وجّه الكاميرا إلى رمز QR على جهاز الطرف الآخر", color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(32.dp))
        Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp)) { GlassCircleButton(PMIcon.close, "إغلاق", tint = Color.White, onClick = close) }
    }
}

/** iOS SaveMediaView. */
@Composable
fun SaveMediaPage(core: Core, peer: String, back: () -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val cur = remember(tick) { core.saveMedia(peer) }
    fun set(v: String?) { core.setSaveMedia(peer, v); tick++ }
    @Composable fun choice(t: String, on: Boolean, v: String?) =
        IOSRow(t, value = if (on) "✓" else null) { set(v) }
    ListPage("حفظ في الصور", back) {
        item {
            IOSCard {
                choice("الافتراضي (${if (core.saveToPhotos()) "تشغيل" else "إيقاف"})", cur == null, null)
                choice("دائمًا", cur == "always", "always")
                choice("أبدًا", cur == "never", "never")
            }
            IOSFooter("يحفظ الصور والفيديو الواردة في تطبيق الصور تلقائيًا بعد تنزيلها. لا يعمل في الدردشات المقيّدة.")
        }
    }
}
