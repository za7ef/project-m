// Copyright © 2026 za7ef
// 1.7.6: «ملصق من صورة» subject cut-out, fully on-device and in-house (no ML Kit / Play services, no libraries).
// iOS uses Vision; here: colour models of the border (background) and centre (subject), refined 3 times,
// largest region through the centre, holes filled, edges smoothed and feathered. Returns null when no clear subject.
package io.github.za7ef.projectm.core

import android.graphics.*
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object Cutout {
    private const val WORK = 256

    /** Alpha mask (0..255) at the work size, or null. */
    fun mask(src: Bitmap): Pair<ByteArray, IntArray>? {
        val k = WORK.toFloat() / max(src.width, src.height)
        val w = max(8, (src.width * k).toInt()); val h = max(8, (src.height * k).toInt())
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        val n = w * h
        val r = FloatArray(n); val g = FloatArray(n); val b = FloatArray(n)
        for (i in 0 until n) { val c = px[i]; r[i] = ((c shr 16) and 255).toFloat(); g[i] = ((c shr 8) and 255).toFloat(); b[i] = (c and 255).toFloat() }
        // transparent PNG input: keep its own alpha
        if (src.hasAlpha()) {
            var t = 0; for (c in px) if ((c ushr 24) < 128) t++
            if (t > n / 10) return ByteArray(n) { i -> if ((px[i] ushr 24) >= 128) -1 else 0 }.let { it to intArrayOf(w, h) }
        }
        val label = BooleanArray(n)   // true = subject
        val cx = w / 2f; val cy = h / 2f
        val border = max(2, min(w, h) / 25)
        for (y in 0 until h) for (x in 0 until w) {
            val dx = (x - cx) / (w * 0.30f); val dy = (y - cy) / (h * 0.34f)
            label[y * w + x] = dx * dx + dy * dy <= 1f
        }
        fun isBorder(x: Int, y: Int) = x < border || y < border || x >= w - border || y >= h - border
        val prob = FloatArray(n)
        repeat(3) { iter ->
            val fg = ArrayList<Int>(); val bg = ArrayList<Int>()
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                if (isBorder(x, y)) bg += i else if (label[i]) fg += i else if (iter > 0) bg += i
            }
            if (fg.size < 20 || bg.size < 20) return null
            val fc = kmeans(fg, r, g, b, 6); val bc = kmeans(bg, r, g, b, 8)
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                val df = nearest(fc, r[i], g[i], b[i]); val db = nearest(bc, r[i], g[i], b[i])
                // centre prior: subjects are usually in the middle
                val dx = (x - cx) / w; val dy = (y - cy) / h
                val prior = 1f - min(1f, sqrt(dx * dx + dy * dy) * 1.6f)
                val p = (db + 1f) / (db + df + 2f)
                prob[i] = 0.8f * p + 0.2f * prior
                label[i] = prob[i] > 0.5f && !isBorder(x, y)
            }
            smooth(label, w, h)
        }
        keepCentre(label, w, h)
        fillHoles(label, w, h)
        val count = label.count { it }
        if (count < n * 0.03 || count > n * 0.92) return null
        // feather: 3×3 blur twice
        var a = FloatArray(n) { if (label[it]) 1f else 0f }
        repeat(2) { a = blur(a, w, h) }
        return ByteArray(n) { (min(1f, max(0f, (a[it] - 0.2f) / 0.6f)) * 255).toInt().toByte() } to intArrayOf(w, h)
    }

    /** Full sticker: cut-out (or null), cropped to the subject, optional white outline, 512×512 PNG. */
    fun sticker(src: Bitmap, outline: Boolean): ByteArray? {
        val (m, size) = mask(src) ?: return null
        val (w, h) = size[0] to size[1]
        val maskBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        maskBmp.setPixels(IntArray(w * h) { (m[it].toInt() and 255) shl 24 }, 0, w, 0, 0, w, h)
        val full = Bitmap.createScaledBitmap(maskBmp, src.width, src.height, true)
        val cut = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(cut).apply {
            drawBitmap(full, 0f, 0f, null)
            drawBitmap(src, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN); isFilterBitmap = true })
        }
        // bounding box from the small mask
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if ((m[y * w + x].toInt() and 255) > 60) { x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x); y1 = max(y1, y) }
        if (x1 < 0) return null
        val sx = src.width.toFloat() / w; val sy = src.height.toFloat() / h
        val box = Rect((x0 * sx).toInt(), (y0 * sy).toInt(), min(src.width, ((x1 + 1) * sx).toInt()), min(src.height, ((y1 + 1) * sy).toInt()))
        val side = 512; val pad = 16f
        val rim = if (outline) 12f else 0f
        val bw = box.width().toFloat(); val bh = box.height().toFloat()
        val k = min((side - 2 * pad - 2 * rim) / bw, (side - 2 * pad - 2 * rim) / bh)
        val dst = RectF((side - bw * k) / 2, (side - bh * k) / 2, (side + bw * k) / 2, (side + bh * k) / 2)
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        if (outline) {
            // white silhouette drawn at offsets around a circle = dilation (iOS morphologyMaximum)
            val sil = Paint(paint).apply { colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN) }
            for (step in 0 until 24) {
                val t = step * Math.PI * 2 / 24
                c.save(); c.translate((rim * Math.cos(t)).toFloat(), (rim * Math.sin(t)).toFloat())
                c.drawBitmap(cut, box, dst, sil); c.restore()
            }
            c.drawBitmap(cut, box, dst, sil)
        }
        c.drawBitmap(cut, box, dst, paint)
        return ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun kmeans(idx: List<Int>, r: FloatArray, g: FloatArray, b: FloatArray, k: Int): Array<FloatArray> {
        val step = max(1, idx.size / 4000)
        val s = idx.filterIndexed { j, _ -> j % step == 0 }
        val c = Array(min(k, s.size)) { j -> val i = s[j * s.size / min(k, s.size)]; floatArrayOf(r[i], g[i], b[i]) }
        repeat(6) {
            val sum = Array(c.size) { FloatArray(4) }
            for (i in s) { var bi = 0; var bd = Float.MAX_VALUE
                for (j in c.indices) { val d = sq(c[j], r[i], g[i], b[i]); if (d < bd) { bd = d; bi = j } }
                sum[bi][0] += r[i]; sum[bi][1] += g[i]; sum[bi][2] += b[i]; sum[bi][3] += 1f }
            for (j in c.indices) if (sum[j][3] > 0) { c[j][0] = sum[j][0] / sum[j][3]; c[j][1] = sum[j][1] / sum[j][3]; c[j][2] = sum[j][2] / sum[j][3] }
        }
        return c
    }

    private fun sq(c: FloatArray, r: Float, g: Float, b: Float): Float { val a = c[0] - r; val bb = c[1] - g; val cc = c[2] - b; return a * a + bb * bb + cc * cc }
    private fun nearest(cs: Array<FloatArray>, r: Float, g: Float, b: Float): Float { var d = Float.MAX_VALUE; for (c in cs) d = min(d, sq(c, r, g, b)); return sqrt(d) }

    private fun smooth(l: BooleanArray, w: Int, h: Int) {
        val c = l.copyOf()
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            var s = 0; for (dy in -1..1) for (dx in -1..1) if (c[(y + dy) * w + x + dx]) s++
            l[y * w + x] = s >= 5
        }
    }

    /** Keep the connected region nearest the centre (the biggest if several). */
    private fun keepCentre(l: BooleanArray, w: Int, h: Int) {
        val comp = IntArray(w * h) { -1 }; val sizes = ArrayList<Int>(); val dist = ArrayList<Float>()
        val q = IntArray(w * h)
        for (s in l.indices) if (l[s] && comp[s] < 0) {
            val id = sizes.size; var head = 0; var tail = 0; q[tail++] = s; comp[s] = id; var best = Float.MAX_VALUE
            while (head < tail) { val i = q[head++]; val x = i % w; val y = i / w
                val dx = x - w / 2f; val dy = y - h / 2f; best = min(best, dx * dx + dy * dy)
                for ((nx, ny) in arrayOf(x - 1 to y, x + 1 to y, x to y - 1, x to y + 1)) if (nx in 0 until w && ny in 0 until h) {
                    val j = ny * w + nx; if (l[j] && comp[j] < 0) { comp[j] = id; q[tail++] = j } } }
            sizes += tail; dist += sqrt(best)
        }
        if (sizes.isEmpty()) return
        val big = sizes.max()
        // biggest region; also keep regions that are large and touch the middle third
        val keep = sizes.indices.filter { sizes[it] == big || (sizes[it] > big / 4 && dist[it] < min(w, h) / 6f) }.toSet()
        for (i in l.indices) l[i] = comp[i] in keep
    }

    private fun fillHoles(l: BooleanArray, w: Int, h: Int) {
        val out = BooleanArray(w * h); val q = IntArray(w * h); var tail = 0
        fun push(i: Int) { if (!l[i] && !out[i]) { out[i] = true; q[tail++] = i } }
        for (x in 0 until w) { push(x); push((h - 1) * w + x) }
        for (y in 0 until h) { push(y * w); push(y * w + w - 1) }
        var head = 0
        while (head < tail) { val i = q[head++]; val x = i % w; val y = i / w
            if (x > 0) push(i - 1); if (x < w - 1) push(i + 1); if (y > 0) push(i - w); if (y < h - 1) push(i + w) }
        for (i in l.indices) if (!out[i]) l[i] = true
    }

    private fun blur(a: FloatArray, w: Int, h: Int): FloatArray {
        val o = FloatArray(a.size)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f; var c = 0
            for (dy in -1..1) for (dx in -1..1) { val xx = x + dx; val yy = y + dy; if (xx in 0 until w && yy in 0 until h) { s += a[yy * w + xx]; c++ } }
            o[y * w + x] = s / c
        }
        return o
    }
}
