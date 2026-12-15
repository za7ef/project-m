// Copyright © 2026 za7ef
// 1.9.17: «رمز QR الخاص بي» (add a contact by QR / link) and «التحقق من التشفير» (iOS ContactQR.swift).
// The contact code holds only the public @handle and a fingerprint of the PUBLIC identity key. No secrets.
package io.github.za7ef.projectm.ui

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.za7ef.projectm.core.ContactQRCodec
import io.github.za7ef.projectm.core.Core
import io.github.za7ef.projectm.core.QR
import java.io.File

private val VerifyGreen = Color(0xFF34C759)
private val WarnRed = Color(0xFFFF3B30)

/** White card: app icon on top (outside the modules, so every reader decodes it), the QR, @handle. */
private fun qrCard(ctx: android.content.Context, link: String, user: String): Bitmap? {
    val qr = runCatching { QR.bitmap(link, scale = 12, quiet = 2) }.getOrNull() ?: return null
    val pad = 60; val logo = 150; val w = qr.width + pad * 2; val h = pad + logo + 30 + qr.height + 110
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
    c.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 70f, 70f, p)
    runCatching {
        val icon = ctx.packageManager.getApplicationIcon(ctx.applicationInfo).toBitmap(logo, logo)
        val l = (w - logo) / 2f
        c.save(); val path = android.graphics.Path().apply { addRoundRect(RectF(l, pad.toFloat(), l + logo, pad + logo.toFloat()), 36f, 36f, android.graphics.Path.Direction.CW) }
        c.clipPath(path); c.drawBitmap(icon, l, pad.toFloat(), null); c.restore()
    }
    c.drawBitmap(qr, pad.toFloat(), (pad + logo + 30).toFloat(), null)
    p.color = android.graphics.Color.BLACK; p.textSize = 48f; p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true
    c.drawText("@$user", w / 2f, (pad + logo + 30 + qr.height + 70).toFloat(), p)
    return out
}

/** Reads a QR from a picked photo with the in-app reader (luminance, scaled to ≤ 1000 px). */
private fun readQR(ctx: android.content.Context, uri: android.net.Uri): String? = runCatching {
    val src = ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) } ?: return null
    val k = minOf(1f, 1000f / maxOf(src.width, src.height))
    val b = if (k < 1f) Bitmap.createScaledBitmap(src, (src.width * k).toInt(), (src.height * k).toInt(), true) else src
    val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
    val y = ByteArray(px.size) { i -> val c = px[i]; (((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8).toByte() }
    QR.scan(y, b.width, b.height)
}.getOrNull()

private fun shareBitmap(ctx: android.content.Context, b: Bitmap) {
    val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
    val f = File(dir, "projectm-qr.png"); f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
}

private fun shareText(ctx: android.content.Context, t: String) =
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), null))

private fun saveBitmap(ctx: android.content.Context, b: Bitmap): Boolean = runCatching {
    val cv = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "ProjectM-QR-${System.currentTimeMillis()}.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Project M")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return false
    ctx.contentResolver.openOutputStream(uri)?.use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    true
}.getOrDefault(false)

@Composable
private fun BigButton(label: String, icon: PMIcon, prominent: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(if (prominent) PM.accent else PM.surface)
        .clickable(onClick = onClick).padding(vertical = 14.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, if (prominent) Color.White else PM.accent, Modifier.size(20.dp))
        Text("  $label", color = if (prominent) Color.White else PM.accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SheetTop(title: String, close: () -> Unit) {
    Box(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.align(Alignment.Center))
        Box(Modifier.align(Alignment.CenterStart)) { GlassCircleButton(PMIcon.close, "إغلاق", onClick = close) }
    }
}

/** Camera permission → scanner; also used by the safety QR sheet. */
@Composable
private fun rememberScanLauncher(onDenied: () -> Unit, open: () -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) open() else onDenied() }
    return { if (ctx.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) open() else perm.launch(Manifest.permission.CAMERA) }
}

/** «رمز QR الخاص بي»: show / share / save my code, or scan someone else's (camera or a photo). */
@Composable
fun MyQRScreen(core: Core, close: () -> Unit) {
    val ctx = LocalContext.current
    val link = remember { core.myContactLink() }
    val user = core.secretsUsername()
    val card = remember(link) { link?.let { qrCard(ctx, it, user) } }
    var note by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    fun handle(code: String?) {
        val p = code?.let(ContactQRCodec::parse)
        if (p == null) note = if (code == null) "لم يُعثر على رمز في الصورة." else "هذا الرمز ليس رمز Project M."
        else core.qrAdd.value = p
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) handle(readQR(ctx, uri)) }
    val scan = rememberScanLauncher({ note = "اسمح للتطبيق باستخدام الكاميرا من الإعدادات." }) { scanning = true }
    Column(Modifier.fillMaxSize()) {
        SheetTop("رمز QR الخاص بي", close)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            card?.let { Image(it.asImageBitmap(), "QR", filterQuality = FilterQuality.None, modifier = Modifier.widthIn(max = 320.dp).fillMaxWidth()) }
            Text("يستطيع من يمسح هذا الرمز إضافتك إلى جهات اتصاله. لا يحتوي الرمز إلا على معرّفك وبصمة مفتاحك العام.",
                color = PM.secondary, fontSize = 13.sp, textAlign = TextAlign.Center)
            if (card != null && link != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) { BigButton("مشاركة", PMIcon.share, prominent = false) { shareBitmap(ctx, card) } }
                Box(Modifier.weight(1f)) { BigButton("حفظ", PMIcon.save, prominent = false) { note = if (saveBitmap(ctx, card)) "تم الحفظ في الصور." else "تعذّر الحفظ." } }
            }
            if (link != null) Text("مشاركة الرابط", color = PM.accent, fontSize = 15.sp, modifier = Modifier.clickable { shareText(ctx, link) }.padding(6.dp))
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(PM.separator))
            BigButton("مسح رمز", PMIcon.qr) { scan() }
            Text("مسح رمز من الصور", color = PM.accent, fontSize = 15.sp,
                modifier = Modifier.clickable { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }.padding(6.dp))
            note?.let { Text(it, color = PM.secondary, fontSize = 13.sp) }
        }
    }
    if (scanning) FullScreen({ scanning = false }) { QRScanner(onCode = { scanning = false; handle(it) }, close = { scanning = false }) }
}

/** Preview after scanning a code or opening a link: @handle + «إضافة». */
@Composable
fun QRAddDialog(core: Core, user: String, fp: String?, close: () -> Unit) {
    val contacts by core.contacts.collectAsStateWithLifecycle()
    var sent by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(user) { if (fp != null) core.noteQRPin(user, fp) }
    val state = when {
        core.isSelf(user) -> "هذا رمزك أنت."
        user in contacts.contacts -> "ضمن جهات الاتصال ✓"
        user in contacts.outgoing || sent -> "تم إرسال الطلب"
        else -> null
    }
    AlertDialog(onDismissRequest = close,
        icon = { Avatar(core, user, 72.dp) },
        title = { Text(core.displayName(user), textAlign = TextAlign.Center) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text("@$user", color = PM.secondary, style = TextStyle(textDirection = TextDirection.Ltr))
                if (fp != null) Text("يحتوي الرمز على بصمة المفتاح، وسيتم التحقق من التشفير تلقائيًا عند التطابق.",
                    color = PM.secondary, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 10.dp))
                state?.let { Text(it, modifier = Modifier.padding(top = 12.dp)) }
                error?.let { Text(it, color = WarnRed, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            if (state == null) TextButton({
                val action = if (user in contacts.incoming) Core.ContactAction.accept else Core.ContactAction.request
                core.contact(action, user) { e -> if (e != null) error = e else sent = true }
            }) { Text("إضافة", fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(close) { Text("إغلاق") } })
}

// MARK: «التحقق من التشفير»

@Composable
fun EncryptionPage(core: Core, peer: String, back: () -> Unit, onReset: () -> Unit) {
    val n = remember { core.safetyNumber(peer) }
    var verified by remember { mutableStateOf(core.isVerified(peer)) }
    var sheet by remember { mutableStateOf<String?>(null) }   // "qr" | "num"
    var advanced by remember { mutableStateOf(false) }
    ListPage("التحقق من التشفير", back) {
        item {
            Column(Modifier.fillMaxWidth().padding(top = 24.dp, start = 28.dp, end = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(120.dp).clip(CircleShape).background((if (verified) VerifyGreen else PM.accent).copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                    Glyph(if (verified) PMIcon.check else PMIcon.lock, if (verified) VerifyGreen else PM.accent, Modifier.size(56.dp))
                }
                Text(if (verified) "تم التحقق من التشفير" else "الرسائل والمكالمات مشفّرة تمامًا بين الطرفين",
                    fontWeight = FontWeight.SemiBold, fontSize = 17.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 14.dp))
                Text("لا يستطيع أحد خارج هذه المحادثة، ولا حتى Project M، قراءة الرسائل أو الاستماع إلى المكالمات. للتحقق امسح رمز QR الخاص بـ${core.displayName(peer)} أو قارنا العدد المكون من 60 رقمًا.",
                    color = PM.secondary, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
            }
        }
        if (n != null) {
            item {
                IOSCard {
                    IOSRow("مسح رمز QR", PMIcon.qr, color = PM.accent) { sheet = "qr" }
                    IOSRow("مقارنة العدد المكون من 60 رقمًا", PMIcon.key, color = PM.accent) { sheet = "num" }
                }
            }
            if (verified) item { IOSCard { IOSRow("إلغاء التحقق", color = WarnRed) { verified = false; core.setVerified(peer, false) } } }
        } else item { IOSCard { Text("يظهر رمز الأمان بعد أول رسالة متبادلة.", color = PM.secondary, modifier = Modifier.padding(20.dp)) } }
        // fallback only: repair is automatic since 1.9.17
        item {
            IOSCard(top = 30) {
                IOSRow("خيارات متقدمة", value = if (advanced) "▲" else "▼") { advanced = !advanced }
                if (advanced) IOSRow("إعادة ضبط التشفير", PMIcon.refresh, color = PM.accent) { onReset() }
            }
            if (advanced) IOSFooter("لا تحتاجه عادةً: يُصلح التطبيق الجلسات تلقائيًا.")
        }
    }
    if (sheet == "qr" && n != null) FullScreen({ sheet = null }) { SafetyQRSheet(core, peer, n, { sheet = null }) { verified = true } }
    if (sheet == "num" && n != null) FullScreen({ sheet = null }) {
        SafetyNumberSheet(core, peer, n, verified, { sheet = null }) { v -> verified = v; core.setVerified(peer, v) }
    }
}

@Composable
private fun VerifyBanner(ok: Boolean, name: String) {
    val c = if (ok) VerifyGreen else WarnRed
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.copy(alpha = 0.12f)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✓" else "⚠︎", color = c, fontSize = 20.sp)
        Text("  " + if (ok) "تم التحقق. الرمز يطابق رمز $name." else "الرمز لا يطابق. قد لا تكون المحادثة مع $name آمنة، أو أن أحدكما أعاد تثبيت التطبيق؛ تحقّقا مرة أخرى.",
            color = c, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

/** My safety-number QR + scan theirs: match → green ✓ and verified; mismatch → red warning. */
@Composable
private fun SafetyQRSheet(core: Core, peer: String, n: String, close: () -> Unit, onVerified: () -> Unit) {
    val qr = remember(n) { SafetyQR.bitmap(SafetyQR.payload(n))?.asImageBitmap() }
    var scanning by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Boolean?>(null) }
    var denied by remember { mutableStateOf(false) }
    val scan = rememberScanLauncher({ denied = true }) { scanning = true }
    Column(Modifier.fillMaxSize()) {
        SheetTop("مسح رمز QR", close)
        Column(Modifier.fillMaxSize().padding(24.dp).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)) {
            qr?.let { Image(it, "QR", filterQuality = FilterQuality.None, modifier = Modifier.clip(RoundedCornerShape(22.dp)).background(Color.White).padding(16.dp).size(230.dp)) }
            Text("اطلب من ${core.displayName(peer)} مسح هذا الرمز من جهازه، أو امسح رمزه أنت.", color = PM.secondary, fontSize = 13.sp, textAlign = TextAlign.Center)
            result?.let { VerifyBanner(it, core.displayName(peer)) }
            if (denied) Text("اسمح للتطبيق باستخدام الكاميرا من الإعدادات.", color = WarnRed, fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            BigButton("مسح رمز QR", PMIcon.qr) { scan() }
        }
    }
    if (scanning) FullScreen({ scanning = false }) {
        QRScanner(onCode = { code ->
            scanning = false
            val ok = code == SafetyQR.payload(n)
            result = ok
            if (ok) { core.setVerified(peer, true); onVerified() }
        }, close = { scanning = false })
    }
}

/** The 60-digit safety number: 12 groups of 5 in three columns, share, «وضع علامة كمتحقَّق منه». */
@Composable
private fun SafetyNumberSheet(core: Core, peer: String, n: String, verified: Boolean, close: () -> Unit, setVerified: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val groups = remember(n) { n.filter { it.isDigit() }.chunked(5) }
    Column(Modifier.fillMaxSize()) {
        SheetTop("العدد المكون من 60 رقمًا", close)
        Column(Modifier.fillMaxSize().padding(24.dp).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(PM.surface).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                groups.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        row.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 22.sp, fontWeight = FontWeight.Medium) }
                    }
                }
            }
            Text("قارن هذا العدد مع العدد الظاهر على جهاز ${core.displayName(peer)}. إذا تطابق فلا يوجد طرف وسيط في المحادثة.",
                color = PM.secondary, fontSize = 13.sp, textAlign = TextAlign.Center)
            Text("مشاركة", color = PM.accent, fontSize = 15.sp, modifier = Modifier.clickable { shareText(ctx, groups.joinToString(" ")) }.padding(6.dp))
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(if (verified) WarnRed else VerifyGreen)
                .clickable { setVerified(!verified) }.padding(vertical = 14.dp), horizontalArrangement = Arrangement.Center) {
                Text(if (verified) "إلغاء التحقق" else "وضع علامة كمتحقَّق منه", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
