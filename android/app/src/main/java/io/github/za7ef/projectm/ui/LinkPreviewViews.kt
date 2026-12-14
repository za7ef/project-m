// Copyright © 2026 za7ef
// 1.9.2: the link preview card in a bubble (WhatsApp style), the card above the composer, and tappable links.
package io.github.za7ef.projectm.ui

import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L
import io.github.za7ef.projectm.core.LinkPreview

/** 1.9.5: link blue readable on the bubble — light blue on dark bubbles (white text), deep blue on light ones. */
fun linkBlue(ink: Color): Color = if (ink.luminance() > 0.5f) Color(0xFF8FD3FF) else Color(0xFF0A5FD0)

/** The text with every http(s) URL tappable (opens the app that handles it, or the browser), blue and underlined. */
fun linkified(text: String, color: Color): AnnotatedString {
    val ranges = LinkPreview.urls(text)
    if (ranges.isEmpty()) return AnnotatedString(text)
    val style = TextLinkStyles(SpanStyle(color = linkBlue(color), textDecoration = TextDecoration.Underline))
    return buildAnnotatedString {
        var at = 0
        for (r in ranges) {
            append(text.substring(at, r.first))
            pushLink(LinkAnnotation.Url(text.substring(r), style)); append(text.substring(r)); pop()
            at = r.last + 1
        }
        append(text.substring(at))
    }
}

private fun openUrl(ctx: android.content.Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun dur(s: Int) = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)

@Composable
private fun rememberThumb(lp: LinkPreview) = remember(lp.url, lp.image?.size) {
    lp.image?.let { b -> runCatching { BitmapFactory.decodeByteArray(b, 0, b.size) }.getOrNull() }
}

/** In the bubble: wide image on top (▶ + length for videos), or a small square for icons; title, 2 lines, domain. */
@Composable
fun LinkPreviewCard(lp: LinkPreview, ink: Color, flush: Boolean = false) {
    val ctx = LocalContext.current
    val bmp = rememberThumb(lp)
    val wide = bmp != null && (lp.video || (bmp.width >= 200 && bmp.width.toFloat() / bmp.height >= 1.3f))
    // 1.9.5: flush = edge to edge at the top of the bubble (no inset, no rounded card), like WhatsApp
    Column((if (flush) Modifier.width(262.dp).background(ink.copy(alpha = 0.1f)) else Modifier.padding(bottom = 6.dp).width(250.dp).clip(RoundedCornerShape(10.dp)).background(ink.copy(alpha = 0.08f)))
        .clickable { openUrl(ctx, lp.url) }) {
        if (wide) Box {
            Image(bmp.asImageBitmap(), null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio((bmp.width.toFloat() / bmp.height).coerceIn(1.3f, 2f)))
            if (lp.video) {
                Box(Modifier.align(Alignment.Center).size(46.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    Glyph(PMIcon.play, Color.White, Modifier.size(22.dp))
                }
                lp.duration?.let { d ->
                    Text(dur(d), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.7f)).padding(horizontal = 5.dp, vertical = 1.dp))
                }
            }
        }
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!wide && bmp != null) Image(bmp.asImageBitmap(), null, contentScale = ContentScale.Crop,
                modifier = Modifier.padding(end = 8.dp).size(56.dp).clip(RoundedCornerShape(6.dp)))
            Column(Modifier.weight(1f)) {
                if (lp.title.isNotEmpty()) Text(lp.title, color = ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (lp.desc.isNotEmpty()) Text(lp.desc, color = ink.copy(alpha = 0.8f), fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(lp.site.ifEmpty { lp.domain }.let { if (lp.site.isNotEmpty() && lp.site != lp.domain) it + " · " + lp.domain else it },
                    color = ink.copy(alpha = 0.6f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Above the composer while typing; × drops it for this URL. */
@Composable
fun ComposerLinkPreview(lp: LinkPreview, onRemove: () -> Unit) {
    val bmp = rememberThumb(lp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp).glass(RoundedCornerShape(14.dp)).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (bmp != null) Box(Modifier.padding(end = 10.dp)) {
            Image(bmp.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
            if (lp.video) Glyph(PMIcon.play, Color.White, Modifier.align(Alignment.Center).size(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(lp.title.ifEmpty { lp.domain }, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (lp.desc.isNotEmpty()) Text(lp.desc, color = PM.secondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(lp.domain, color = PM.secondary, fontSize = 11.sp, maxLines = 1)
        }
        val label = L.s(R.string.a0105)
        Box(Modifier.padding(start = 6.dp).size(30.dp).clip(CircleShape).clickable(onClick = onRemove).semantics { contentDescription = label },
            contentAlignment = Alignment.Center) { Glyph(PMIcon.close, PM.secondary, Modifier.size(14.dp)) }
    }
}
