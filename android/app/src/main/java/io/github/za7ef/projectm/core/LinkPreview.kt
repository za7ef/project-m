// Copyright © 2026 za7ef
// 1.9.2: link previews like WhatsApp. The SENDER's phone fetches the page while the message is typed and the
// result (title, description, site, a small JPEG and a video flag) travels inside the end-to-end encrypted message
// as "link". The receiver never opens the URL, so its IP address never reaches the site.
// No libraries: HttpURLConnection, https only, 5 s timeouts, 512 KB of HTML at most, up to 5 redirects,
// and every hop's host must resolve to a public address (no localhost / private / link-local ranges).
package io.github.za7ef.projectm.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset

data class LinkPreview(
    val url: String,
    val title: String,
    val desc: String = "",
    val site: String = "",
    val image: ByteArray? = null,
    val video: Boolean = false,
    val duration: Int? = null,
) {
    val domain: String get() = runCatching { URI(url).host.removePrefix("www.") }.getOrNull() ?: url

    /** Same keys on the wire and in storage; iOS decodes `image` as base64 Data (JSONEncoder's default). */
    fun toJson(): JsonObject = buildJsonObject {
        put("url", url); put("title", title)
        if (desc.isNotEmpty()) put("desc", desc)
        if (site.isNotEmpty()) put("site", site)
        image?.let { put("image", Base64.encodeToString(it, Base64.NO_WRAP)) }
        if (video) put("video", true)
        duration?.let { put("duration", it) }
    }

    companion object {
        private const val TIMEOUT_MS = 5_000
        private const val MAX_HTML = 512 * 1024
        private const val MAX_IMAGE_IN = 3 * 1024 * 1024
        private const val MAX_IMAGE_OUT = 30 * 1024
        private const val MAX_IMAGE_WIRE = 48 * 1024
        private const val IMAGE_SIDE = 300
        private const val MAX_REDIRECTS = 5
        // Many sites (X, Instagram, TikTok) only serve their og: tags to link-preview crawlers; this is the
        // agent Signal also uses for the same purpose.
        private const val AGENT = "WhatsApp/2"

        private val URL_RE = Regex("""https?://[^\s<>"'«»]+""", RegexOption.IGNORE_CASE)

        /** Every URL in [text] with trailing punctuation trimmed (used for tappable links too). */
        fun urls(text: String): List<IntRange> = URL_RE.findAll(text).map { m ->
            var end = m.range.last
            while (end > m.range.first && text[end] in ".,;:!?)]}،؛؟") end--
            m.range.first..end
        }.toList()

        /** The first https URL in [text] (only https is fetched), or null. */
        fun firstUrl(text: String): String? = urls(text).firstOrNull()?.let { text.substring(it) }
            ?.takeIf { it.startsWith("https://", ignoreCase = true) && runCatching { URI(it).host }.getOrNull() != null }

        /** Receiver side: accept only well-formed, bounded fields (old or hostile senders can't bloat the chat). */
        fun fromJson(e: JsonElement?): LinkPreview? {
            val o = e as? JsonObject ?: return null
            fun str(k: String, max: Int) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(max) ?: ""
            val url = str("url", 2048).takeIf { it.startsWith("https://", true) } ?: return null
            val img = str("image", MAX_IMAGE_WIRE * 2).takeIf { it.isNotEmpty() }
                ?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }?.takeIf { it.size <= MAX_IMAGE_WIRE }
            val title = str("title", 300)
            val desc = str("desc", 600)
            if (title.isEmpty() && desc.isEmpty() && img == null) return null
            return LinkPreview(url, title, desc, str("site", 100), img,
                (o["video"] as? JsonPrimitive)?.booleanOrNull == true,
                (o["duration"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..864_000 })
        }

        // MARK: fetching

        suspend fun fetch(url: String): LinkPreview? = withContext(Dispatchers.IO) {
            runCatching { fetchBlocking(url) }.getOrNull()
        }

        private fun fetchBlocking(url: String): LinkPreview? {
            val yt = youtubeId(url)
            if (yt != null) return youtube(url, yt)
            val page = get(url, MAX_HTML, html = true) ?: return null
            val html = page.text()
            val meta = metaTags(html)
            fun m(vararg keys: String) = keys.firstNotNullOfOrNull { k -> meta[k]?.takeIf { it.isNotBlank() } }
            val title = m("og:title", "twitter:title") ?: Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)?.let(::decodeEntities)?.trim() ?: ""
            val desc = m("og:description", "twitter:description", "description") ?: ""
            val site = m("og:site_name", "application-name") ?: ""
            val imgUrl = m("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src")
                ?: iconHref(html)
            val host = runCatching { URI(page.finalUrl).host?.lowercase() }.getOrNull() ?: ""
            val type = m("og:type") ?: ""
            val video = type.startsWith("video") || meta.containsKey("og:video") || meta.containsKey("og:video:url") ||
                isVideoHost(host, page.finalUrl)
            val dur = m("og:video:duration", "video:duration")?.toIntOrNull() ?: meta["duration"]?.let(::isoDuration)
            val image = imgUrl?.let { resolve(page.finalUrl, it) }?.let(::thumbnail)
            if (title.isEmpty() && desc.isEmpty() && image == null) return null
            return LinkPreview(url, title.take(300), desc.take(600), site.take(100), image, video, dur)
        }

        private fun isVideoHost(host: String, u: String): Boolean {
            val path = runCatching { URI(u).path ?: "" }.getOrDefault("")
            return host.endsWith("tiktok.com") ||
                (host.endsWith("instagram.com") && (path.startsWith("/reel") || path.startsWith("/tv/"))) ||
                ((host.endsWith("x.com") || host.endsWith("twitter.com")) && path.contains("/video/"))
        }

        /** YouTube: oEmbed (title, channel), the i.ytimg thumbnail, and the length when the page gives it within the cap. */
        private fun youtube(url: String, id: String): LinkPreview? {
            val oe = get("https://www.youtube.com/oembed?format=json&url=" + URLEncoder.encode(url, "UTF-8"), 64 * 1024, html = false)
                ?.let { runCatching { Json.parseToJsonElement(it.text()).jsonObject }.getOrNull() }
            val title = oe?.get("title")?.jsonPrimitive?.contentOrNull ?: ""
            val author = oe?.get("author_name")?.jsonPrimitive?.contentOrNull ?: ""
            var dur: Int? = null
            if (title.isNotEmpty()) runCatching {
                get("https://www.youtube.com/watch?v=$id", MAX_HTML, html = true)?.text()?.let { h ->
                    dur = Regex("\"lengthSeconds\":\"(\\d+)\"").find(h)?.groupValues?.get(1)?.toIntOrNull()
                        ?: Regex("itemprop=\"duration\" content=\"([^\"]+)\"").find(h)?.groupValues?.get(1)?.let(::isoDuration)
                }
            }
            val image = thumbnail("https://i.ytimg.com/vi/$id/hqdefault.jpg")
            if (title.isEmpty() && image == null) return null
            return LinkPreview(url, title.take(300), author.take(600), "YouTube", image, true, dur?.takeIf { it > 0 })
        }

        internal fun youtubeId(url: String): String? {
            val u = runCatching { URI(url) }.getOrNull() ?: return null
            val host = u.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.")?.removePrefix("music.") ?: return null
            val path = u.path ?: ""
            val id = when {
                host == "youtu.be" -> path.trim('/').substringBefore('/')
                host == "youtube.com" && path == "/watch" -> u.rawQuery?.split('&')?.firstOrNull { it.startsWith("v=") }?.removePrefix("v=")
                host == "youtube.com" && (path.startsWith("/shorts/") || path.startsWith("/live/") || path.startsWith("/embed/")) ->
                    path.split('/').getOrNull(2)
                else -> null
            }
            return id?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{6,20}")) }
        }

        /** ISO-8601 duration (PT1H2M3S) in seconds. */
        internal fun isoDuration(s: String): Int? {
            val m = Regex("^P(?:(\\d+)D)?T?(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?$").find(s.trim()) ?: return null
            val (d, h, mi, se) = m.destructured
            val t = (d.toIntOrNull() ?: 0) * 86400 + (h.toIntOrNull() ?: 0) * 3600 + (mi.toIntOrNull() ?: 0) * 60 + (se.toIntOrNull() ?: 0)
            return t.takeIf { it > 0 }
        }

        /** The og image as a small JPEG (≤ 300 px long side, ≤ 30 KB). */
        private fun thumbnail(url: String): ByteArray? {
            val r = get(url, MAX_IMAGE_IN, html = false) ?: return null
            val b = r.body
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(b, 0, b.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= IMAGE_SIDE) sample *= 2
            val src = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val k = minOf(1f, IMAGE_SIDE.toFloat() / maxOf(src.width, src.height))
            val bmp = if (k < 1f) Bitmap.createScaledBitmap(src, maxOf(1, (src.width * k).toInt()), maxOf(1, (src.height * k).toInt()), true) else src
            // transparent icons get a white background instead of turning black in JPEG
            val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888).apply {
                android.graphics.Canvas(this).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(bmp, 0f, 0f, null) }
            }
            var q = 80
            while (true) {
                val out = ByteArrayOutputStream()
                flat.compress(Bitmap.CompressFormat.JPEG, q, out)
                if (out.size() <= MAX_IMAGE_OUT) return out.toByteArray()
                if (q <= 35) return null
                q -= 15
            }
        }

        // MARK: http

        private class Page(val body: ByteArray, val finalUrl: String, val charset: Charset) {
            fun text() = String(body, charset)
        }

        private fun get(start: String, cap: Int, html: Boolean): Page? {
            var url = start
            repeat(MAX_REDIRECTS + 1) {
                val u = URL(url)
                if (!u.protocol.equals("https", true) || !isPublicHost(u.host)) return null
                val c = u.openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = TIMEOUT_MS; c.readTimeout = TIMEOUT_MS
                    c.setRequestProperty("User-Agent", AGENT)
                    c.setRequestProperty("Accept", if (html) "text/html,application/xhtml+xml;q=0.9,*/*;q=0.5" else "*/*")
                    c.setRequestProperty("Accept-Language", L.locale().toLanguageTag() + ",en;q=0.7")
                    val code = c.responseCode
                    if (code in 300..399) {
                        val loc = c.getHeaderField("Location") ?: return null
                        url = URL(u, loc).toString()
                        return@repeat
                    }
                    if (code !in 200..299) return null
                    val type = c.contentType?.lowercase() ?: ""
                    if (html && !(type.contains("html") || type.isEmpty())) return null
                    if (c.contentLengthLong > cap && !html) return null
                    val buf = ByteArrayOutputStream()
                    c.inputStream.use { ins ->
                        val chunk = ByteArray(16 * 1024)
                        while (buf.size() < cap) {
                            val n = ins.read(chunk, 0, minOf(chunk.size, cap - buf.size()))
                            if (n < 0) break
                            buf.write(chunk, 0, n)
                        }
                        if (!html && buf.size() >= cap && ins.read() >= 0) return null   // an image over the cap is dropped, HTML is cut
                    }
                    val cs = Regex("charset=([\\w-]+)").find(type)?.groupValues?.get(1)
                        ?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
                    return Page(buf.toByteArray(), url, cs)
                } finally { c.disconnect() }
            }
            return null
        }

        /** Every address the host resolves to must be public (SSRF guard, also for redirects). */
        internal fun isPublicHost(host: String?): Boolean {
            if (host.isNullOrEmpty()) return false
            val h = host.lowercase().trim('[', ']')
            if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal")) return false
            val addrs = runCatching { InetAddress.getAllByName(h) }.getOrNull() ?: return false
            return addrs.isNotEmpty() && addrs.all(::isPublic)
        }

        internal fun isPublic(a: InetAddress): Boolean {
            if (a.isAnyLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return false
            val b = a.address
            if (a is Inet4Address) {
                val x = b[0].toInt() and 0xFF; val y = b[1].toInt() and 0xFF
                if (x == 0 || x >= 240) return false                       // "this network", reserved, broadcast
                if (x == 100 && y in 64..127) return false                 // carrier-grade NAT
                if (x == 192 && y == 0 && (b[2].toInt() and 0xFF) == 0) return false
                if (x == 198 && (y == 18 || y == 19)) return false         // benchmarking
            }
            if (a is Inet6Address) {
                val x = b[0].toInt() and 0xFF
                if (x and 0xFE == 0xFC) return false                       // unique local fc00::/7
                // IPv4-mapped ::ffff:a.b.c.d
                if (b.take(10).all { it.toInt() == 0 } && b[10].toInt() and 0xFF == 0xFF && b[11].toInt() and 0xFF == 0xFF)
                    return isPublic(InetAddress.getByAddress(b.copyOfRange(12, 16)))
            }
            return true
        }

        // MARK: html

        private val META_RE = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
        private val ATTR_RE = Regex("""([a-zA-Z:-]+)\s*=\s*("([^"]*)"|'([^']*)'|([^\s>]+))""")

        /** property/name/itemprop → content (first wins), keys lower-cased. */
        internal fun metaTags(html: String): Map<String, String> {
            val head = html.substringBefore("</head>", html)
            val out = HashMap<String, String>()
            for (m in META_RE.findAll(head)) {
                val attrs = ATTR_RE.findAll(m.value).associate { a ->
                    a.groupValues[1].lowercase() to (a.groups[3]?.value ?: a.groups[4]?.value ?: a.groups[5]?.value ?: "")
                }
                val key = (attrs["property"] ?: attrs["name"] ?: attrs["itemprop"])?.lowercase() ?: continue
                val content = attrs["content"] ?: continue
                out.putIfAbsent(key, decodeEntities(content).trim())
            }
            return out
        }

        private fun iconHref(html: String): String? {
            val links = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html.substringBefore("</head>", html)).map { l ->
                ATTR_RE.findAll(l.value).associate { a -> a.groupValues[1].lowercase() to (a.groups[3]?.value ?: a.groups[4]?.value ?: a.groups[5]?.value ?: "") }
            }.toList()
            return (links.firstOrNull { it["rel"]?.lowercase()?.contains("apple-touch-icon") == true }
                ?: links.firstOrNull { it["rel"]?.lowercase()?.split(' ')?.contains("icon") == true })?.get("href")?.let(::decodeEntities)
        }

        private fun resolve(base: String, ref: String): String? = runCatching {
            URL(URL(base), ref.trim()).toString().takeIf { it.startsWith("https://", true) }
        }.getOrNull()

        internal fun decodeEntities(s: String): String {
            if ('&' !in s) return s
            return Regex("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z]+);").replace(s) { m ->
                val e = m.groupValues[1]
                when {
                    e.startsWith("#x") || e.startsWith("#X") -> e.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
                    e.startsWith("#") -> e.drop(1).toIntOrNull()?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: m.value
                    else -> when (e.lowercase()) {
                        "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
                        "hellip" -> "…"; "mdash" -> "—"; "ndash" -> "–"; "rsquo" -> "’"; "lsquo" -> "‘"; "ldquo" -> "“"; "rdquo" -> "”"
                        else -> m.value
                    }
                }
            }
        }
    }
}
