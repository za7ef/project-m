// Copyright © 2026 za7ef
// 1.8: a small QR code writer and reader written for Project M (no third-party library, no Play services), enough for
// the safety-number code: versions 1–6 (one alignment pattern), all error-correction levels, byte mode for writing,
// numeric / alphanumeric / byte segments for reading (iOS Core Image writes the same standard symbols).
// Reading samples the grid from the three finder patterns (affine), reads the format bits (BCH, nearest of 32),
// removes the mask and parses the data codewords. Error correction is not applied when reading: the camera gives a
// new frame every few ms, only a read whose segments parse cleanly is accepted, and the result is then compared
// with the expected safety payload anyway.
package io.github.za7ef.projectm.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

object QR {
    // index: L, M, Q, H — format bits are 1, 0, 3, 2
    private val FORMAT_BITS = intArrayOf(1, 0, 3, 2)
    private val ECC = arrayOf(intArrayOf(7, 10, 15, 20, 26, 18), intArrayOf(10, 16, 26, 18, 24, 16), intArrayOf(13, 22, 18, 26, 18, 24), intArrayOf(17, 28, 22, 16, 22, 28))
    private val BLOCKS = arrayOf(intArrayOf(1, 1, 1, 1, 1, 2), intArrayOf(1, 1, 1, 2, 2, 4), intArrayOf(1, 1, 2, 2, 4, 4), intArrayOf(1, 1, 2, 4, 4, 4))
    private val RAW = intArrayOf(26, 44, 70, 100, 134, 172)
    private const val ALNUM = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"

    private fun dataCodewords(v: Int, e: Int) = RAW[v - 1] - ECC[e][v - 1] * BLOCKS[e][v - 1]
    fun size(v: Int) = 17 + 4 * v

    // MARK: function modules

    private fun functionMap(v: Int): Array<BooleanArray> {
        val n = size(v); val f = Array(n) { BooleanArray(n) }
        fun box(r0: Int, c0: Int, h: Int, w: Int) { for (r in r0 until r0 + h) for (c in c0 until c0 + w) if (r in 0 until n && c in 0 until n) f[r][c] = true }
        box(0, 0, 9, 9); box(0, n - 8, 9, 8); box(n - 8, 0, 8, 9)       // finders + separators + format areas
        for (i in 0 until n) { f[6][i] = true; f[i][6] = true }        // timing
        if (v >= 2) { val p = 4 * v + 10; box(p - 2, p - 2, 5, 5) }      // the one alignment pattern (v ≤ 6)
        return f
    }

    private fun maskBit(m: Int, r: Int, c: Int): Boolean = when (m) {
        0 -> (r + c) % 2 == 0; 1 -> r % 2 == 0; 2 -> c % 3 == 0; 3 -> (r + c) % 3 == 0
        4 -> (c / 3 + r / 2) % 2 == 0; 5 -> (r * c) % 2 + (r * c) % 3 == 0
        6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0; else -> ((r + c) % 2 + (r * c) % 3) % 2 == 0
    }

    private fun formatWord(e: Int, mask: Int): Int {
        val data = (FORMAT_BITS[e] shl 3) or mask
        var rem = data
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        return ((data shl 10) or rem) xor 0x5412
    }

    /** (row, col) of format bit i, first copy and second copy. */
    private fun formatPos(i: Int, n: Int): Pair<Pair<Int, Int>, Pair<Int, Int>> {
        val a = when { i < 6 -> i to 8; i == 6 -> 7 to 8; i == 7 -> 8 to 8; i == 8 -> 8 to 7; else -> 8 to (14 - i) }
        val b = if (i < 8) 8 to (n - 1 - i) else (n - 15 + i) to 8
        return a to b
    }

    /** Zig-zag order of the data modules. */
    private fun dataOrder(v: Int): List<Pair<Int, Int>> {
        val n = size(v); val f = functionMap(v); val out = ArrayList<Pair<Int, Int>>()
        var right = n - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until n) for (j in 0..1) {
                val c = right - j; val up = ((right + 1) and 2) == 0
                val r = if (up) n - 1 - vert else vert
                if (!f[r][c] && !(r == n - 8 && c == 8)) out.add(r to c)
            }
            right -= 2
        }
        return out
    }

    // MARK: Reed–Solomon (GF(256), 0x11D)

    private fun mul(x: Int, y: Int): Int { var z = 0; for (i in 7 downTo 0) { z = (z shl 1) xor ((z ushr 7) * 0x11D); z = z xor (((y ushr i) and 1) * x) }; return z }
    private fun rsDivisor(d: Int): IntArray {
        val r = IntArray(d); r[d - 1] = 1; var root = 1
        for (i in 0 until d) { for (j in 0 until d) { r[j] = mul(r[j], root); if (j + 1 < d) r[j] = r[j] xor r[j + 1] }; root = mul(root, 2) }
        return r
    }
    private fun rsRemainder(data: IntArray, div: IntArray): IntArray {
        val r = IntArray(div.size)
        for (b in data) { val f = b xor r[0]; System.arraycopy(r, 1, r, 0, r.size - 1); r[r.size - 1] = 0; for (i in r.indices) r[i] = r[i] xor mul(div[i], f) }
        return r
    }

    /** Block layout: for each codeword of the interleaved stream, (block, index in block, isData). */
    private fun layout(v: Int, e: Int): List<Triple<Int, Int, Boolean>> {
        val nb = BLOCKS[e][v - 1]; val ecc = ECC[e][v - 1]; val raw = RAW[v - 1]
        val numShort = nb - raw % nb; val shortLen = raw / nb
        val out = ArrayList<Triple<Int, Int, Boolean>>()
        for (i in 0..shortLen) for (j in 0 until nb) {
            val dataLen = shortLen - ecc + (if (j < numShort) 0 else 1)
            val len = dataLen + ecc
            if (i >= len) continue
            // short blocks have no codeword at index shortLen − ecc (the extra data byte of long blocks)
            if (i == shortLen - ecc && j < numShort) continue
            val idx = if (j < numShort && i > shortLen - ecc) i - 1 else i
            out.add(Triple(j, idx, idx < dataLen))
        }
        return out
    }

    // MARK: writing

    /** Byte-mode QR at error-correction level `e` (0 L, 1 M, 2 Q, 3 H); smallest version 1–6 that fits. Null if too long. */
    fun encode(text: String, e: Int = 1, forceMask: Int? = null): Array<BooleanArray>? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val v = (1..6).firstOrNull { 4 + 8 + bytes.size * 8 <= dataCodewords(it, e) * 8 } ?: return null
        val cap = dataCodewords(v, e)
        val bits = ArrayList<Boolean>()
        fun put(x: Int, len: Int) { for (i in len - 1 downTo 0) bits.add(((x ushr i) and 1) == 1) }
        put(4, 4); put(bytes.size, 8); for (b in bytes) put(b.toInt() and 0xFF, 8)
        put(0, minOf(4, cap * 8 - bits.size)); while (bits.size % 8 != 0) bits.add(false)
        val data = IntArray(cap); for (i in 0 until bits.size / 8) { var x = 0; for (k in 0 until 8) x = (x shl 1) or (if (bits[i * 8 + k]) 1 else 0); data[i] = x }
        var pad = 0xEC; for (i in bits.size / 8 until cap) { data[i] = pad; pad = pad xor 0xEC xor 0x11 }
        // split into blocks, add EC, interleave
        val nb = BLOCKS[e][v - 1]; val ecc = ECC[e][v - 1]; val raw = RAW[v - 1]
        val numShort = nb - raw % nb; val shortLen = raw / nb; val div = rsDivisor(ecc)
        val blocks = ArrayList<IntArray>(); var k = 0
        for (j in 0 until nb) {
            val dl = shortLen - ecc + (if (j < numShort) 0 else 1)
            val d = data.copyOfRange(k, k + dl); k += dl
            blocks.add(d + rsRemainder(d, div))
        }
        val stream = layout(v, e).map { (b, i, _) -> blocks[b][i] }
        val n = size(v); val f = functionMap(v)
        val base = Array(n) { BooleanArray(n) }
        // finder, timing, alignment, dark module
        fun finder(r0: Int, c0: Int) { for (r in -1..7) for (c in -1..7) { val rr = r0 + r; val cc = c0 + c; if (rr !in 0 until n || cc !in 0 until n) continue
            val d = maxOf(abs(r - 3), abs(c - 3)); base[rr][cc] = d != 2 && d != 4 } }
        finder(0, 0); finder(0, n - 7); finder(n - 7, 0)
        for (i in 8 until n - 8) { base[6][i] = i % 2 == 0; base[i][6] = i % 2 == 0 }
        if (v >= 2) { val p = 4 * v + 10; for (r in -2..2) for (c in -2..2) base[p + r][p + c] = maxOf(abs(r), abs(c)) != 1 }
        base[n - 8][8] = true
        val order = dataOrder(v)
        val dataBits = BooleanArray(order.size) { i -> i / 8 < stream.size && ((stream[i / 8] ushr (7 - i % 8)) and 1) == 1 }
        fun build(mask: Int): Array<BooleanArray> {
            val m = Array(n) { base[it].copyOf() }
            order.forEachIndexed { i, (r, c) -> m[r][c] = dataBits[i] xor maskBit(mask, r, c) }
            val fw = formatWord(e, mask)
            for (i in 0 until 15) { val bit = ((fw ushr i) and 1) == 1; val (a, b) = formatPos(i, n); m[a.first][a.second] = bit; m[b.first][b.second] = bit }
            m[n - 8][8] = true
            return m
        }
        if (forceMask != null) return build(forceMask)
        return (0..7).map { build(it) }.minBy { penalty(it) }
    }

    /** Rules 1, 2 and 4 of the standard penalty (enough to avoid ugly masks). */
    private fun penalty(m: Array<BooleanArray>): Int {
        val n = m.size; var p = 0
        for (line in 0 until n) for (dir in 0..1) {
            var run = 1
            for (i in 1 until n) {
                val a = if (dir == 0) m[line][i] else m[i][line]; val b = if (dir == 0) m[line][i - 1] else m[i - 1][line]
                if (a == b) { run++; if (run == 5) p += 3 else if (run > 5) p++ } else run = 1
            }
        }
        for (r in 0 until n - 1) for (c in 0 until n - 1) if (m[r][c] == m[r][c + 1] && m[r][c] == m[r + 1][c] && m[r][c] == m[r + 1][c + 1]) p += 3
        val dark = m.sumOf { row -> row.count { it } }
        p += (abs(dark * 20 - n * n * 10) / (n * n)) * 10
        return p
    }

    fun bitmap(text: String, scale: Int = 10, quiet: Int = 2): android.graphics.Bitmap? {
        val m = encode(text) ?: return null
        val n = m.size; val q = quiet   // quiet zone in modules
        val b = android.graphics.Bitmap.createBitmap((n + q * 2) * scale, (n + q * 2) * scale, android.graphics.Bitmap.Config.ARGB_8888)
        b.eraseColor(android.graphics.Color.WHITE)
        val px = IntArray(scale * scale) { android.graphics.Color.BLACK }
        for (r in 0 until n) for (c in 0 until n) if (m[r][c]) b.setPixels(px, 0, scale, (c + q) * scale, (r + q) * scale, scale, scale)
        return b
    }

    // MARK: reading

    /** Parses a sampled module grid; null unless the format bits and every segment read cleanly. */
    fun decodeGrid(g: Array<BooleanArray>): String? {
        val n = g.size; val v = (n - 17) / 4
        if (v !in 1..6 || size(v) != n) return null
        var best = -1; var bestD = 99
        for (copy in 0..1) {
            var w = 0
            for (i in 0 until 15) { val (a, b) = formatPos(i, n); val p = if (copy == 0) a else b; if (g[p.first][p.second]) w = w or (1 shl i) }
            for (e in 0..3) for (mk in 0..7) { val d = Integer.bitCount(w xor formatWord(e, mk)); if (d < bestD) { bestD = d; best = e * 8 + mk } }
        }
        if (bestD > 3) return null
        val e = best / 8; val mask = best % 8
        val order = dataOrder(v)
        val lay = layout(v, e)
        val nb = BLOCKS[e][v - 1]
        val blocks = Array(nb) { ArrayList<Pair<Int, Int>>() }   // (index, value) of data codewords
        lay.forEachIndexed { k, (b, idx, isData) ->
            if (!isData) return@forEachIndexed
            var x = 0
            for (t in 0 until 8) { val (r, c) = order[k * 8 + t]; x = (x shl 1) or (if (g[r][c] xor maskBit(mask, r, c)) 1 else 0) }
            blocks[b].add(idx to x)
        }
        val data = blocks.flatMap { bl -> bl.sortedBy { it.first }.map { it.second } }
        // segments
        var pos = 0; val total = data.size * 8
        fun read(len: Int): Int? { if (pos + len > total) return null; var x = 0; for (i in 0 until len) { x = (x shl 1) or ((data[(pos + i) / 8] ushr (7 - (pos + i) % 8)) and 1) }; pos += len; return x }
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            if (total - pos < 4) break
            when (read(4) ?: return null) {
                0 -> break
                1 -> { var cnt = read(10) ?: return null; while (cnt >= 3) { val x = read(10) ?: return null; if (x > 999) return null; out.write("%03d".format(x).toByteArray()); cnt -= 3 }
                    if (cnt == 2) { val x = read(7) ?: return null; if (x > 99) return null; out.write("%02d".format(x).toByteArray()) }
                    else if (cnt == 1) { val x = read(4) ?: return null; if (x > 9) return null; out.write(x.toString().toByteArray()) } }
                2 -> { var cnt = read(9) ?: return null; while (cnt >= 2) { val x = read(11) ?: return null; if (x >= 45 * 45) return null
                        out.write(ALNUM[x / 45].code); out.write(ALNUM[x % 45].code); cnt -= 2 }
                    if (cnt == 1) { val x = read(6) ?: return null; if (x >= 45) return null; out.write(ALNUM[x].code) } }
                4 -> { val cnt = read(8) ?: return null; repeat(cnt) { out.write(read(8) ?: return null) } }
                7 -> { read(8) ?: return null }   // ECI designator (UTF-8 = 26), ignored
                else -> return null
            }
        }
        val s = runCatching { String(out.toByteArray(), Charsets.UTF_8) }.getOrNull() ?: return null
        return s.takeIf { it.isNotEmpty() && '\uFFFD' !in it }
    }

    /** Finds a QR code in a luminance plane (row-major, w×h, `rowStride` bytes per row) and returns its text, or null. */
    fun scan(y: ByteArray, w: Int, h: Int, rowStride: Int = w): String? {
        // 1) downsample to ≤ 480 px on the long side and binarise against a local mean (integral image)
        val step = maxOf(1, maxOf(w, h) / 480)
        val W = w / step; val H = h / step
        val lum = IntArray(W * H) { i -> y[(i / W) * step * rowStride + (i % W) * step].toInt() and 0xFF }
        val integ = LongArray((W + 1) * (H + 1))
        for (r in 0 until H) { var s = 0L; for (c in 0 until W) { s += lum[r * W + c]; integ[(r + 1) * (W + 1) + c + 1] = integ[r * (W + 1) + c + 1] + s } }
        val rad = maxOf(8, W / 16)
        val dark = BooleanArray(W * H) { i ->
            val r = i / W; val c = i % W
            val r0 = maxOf(0, r - rad); val r1 = minOf(H, r + rad + 1); val c0 = maxOf(0, c - rad); val c1 = minOf(W, c + rad + 1)
            val sum = integ[r1 * (W + 1) + c1] - integ[r0 * (W + 1) + c1] - integ[r1 * (W + 1) + c0] + integ[r0 * (W + 1) + c0]
            lum[i].toLong() * (r1 - r0) * (c1 - c0) < sum * 0.88
        }
        fun inb(r: Int, c: Int) = r in 0 until H && c in 0 until W
        fun d(r: Int, c: Int) = inb(r, c) && dark[r * W + c]
        fun ok(s: IntArray): Boolean {
            val t = s.sum(); if (t < 7) return false
            val m = t / 7f; val tol = m * 0.6f
            return abs(s[0] - m) < tol && abs(s[1] - m) < tol && abs(s[2] - 3 * m) < 3 * tol && abs(s[3] - m) < tol && abs(s[4] - m) < tol
        }
        /** Finder check through (r, c) along (dr, dc): (offset of the centre along the axis, module size) or null. */
        fun cross(r: Int, c: Int, dr: Int, dc: Int): Pair<Float, Float>? {
            if (!d(r, c)) return null
            var lo = 0; while (d(r - (lo + 1) * dr, c - (lo + 1) * dc)) lo++
            var hi = 0; while (d(r + (hi + 1) * dr, c + (hi + 1) * dc)) hi++
            fun run(start: Int, sgn: Int, want: Boolean): Int {
                var k = 0
                while (true) { val rr = r + sgn * (start + k) * dr; val cc = c + sgn * (start + k) * dc
                    if (!inb(rr, cc) || d(rr, cc) != want) break; k++ }
                return k
            }
            val s1 = run(lo + 1, -1, false); val s0 = run(lo + 1 + s1, -1, true)
            val s3 = run(hi + 1, 1, false); val s4 = run(hi + 1 + s3, 1, true)
            val s = intArrayOf(s0, s1, lo + hi + 1, s3, s4)
            if (!ok(s)) return null
            return ((hi - lo) / 2f) to (s.sum() / 7f)
        }
        class Cand(var x: Float, var y: Float, var m: Float, var n: Int)
        val cands = ArrayList<Cand>()
        val rv = ArrayList<Boolean>(); val rl = ArrayList<Int>(); val rs = ArrayList<Int>()
        for (r in 0 until H step 2) {
            rv.clear(); rl.clear(); rs.clear()
            for (c in 0 until W) {
                val v = dark[r * W + c]
                if (rv.isNotEmpty() && rv.last() == v) rl[rl.size - 1] = rl.last() + 1 else { rv.add(v); rl.add(1); rs.add(c) }
            }
            for (i in 0 until rv.size - 4) {
                if (!rv[i]) continue
                val s = IntArray(5) { rl[i + it] }
                if (!ok(s)) continue
                val cx = rs[i + 2] + rl[i + 2] / 2f
                val vv = cross(r, cx.toInt(), 1, 0) ?: continue
                val cy = r + vv.first
                val hh = cross(cy.roundToInt(), cx.toInt(), 0, 1) ?: continue
                val px = cx.toInt() + hh.first; val m = (vv.second + hh.second + s.sum() / 7f) / 3f
                val hit = cands.firstOrNull { hypot(it.x - px, it.y - cy) < m * 3 }
                if (hit != null) { val n = hit.n; hit.x = (hit.x * n + px) / (n + 1); hit.y = (hit.y * n + cy) / (n + 1); hit.m = (hit.m * n + m) / (n + 1); hit.n++ }
                else cands.add(Cand(px, cy, m, 1))
            }
        }
        val top = cands.filter { it.n >= 2 }.sortedByDescending { it.n }.take(6)
        if (top.size < 3) return null
        fun dist(a: Cand, b: Cand) = hypot(a.x - b.x, a.y - b.y)
        // 2) try triples of similar module size; the corner opposite the longest side is the top-left finder
        for (i in top.indices) for (j in i + 1 until top.size) for (k in j + 1 until top.size) {
            val t = listOf(top[i], top[j], top[k])
            val ms = t.map { it.m }; if (ms.max() > ms.min() * 1.6f) continue
            val d01 = dist(t[0], t[1]); val d02 = dist(t[0], t[2]); val d12 = dist(t[1], t[2]); val mx = maxOf(d01, d02, d12)
            val (tl, a, b) = when (mx) { d12 -> Triple(t[0], t[1], t[2]); d02 -> Triple(t[1], t[0], t[2]); else -> Triple(t[2], t[0], t[1]) }
            val cr = (a.x - tl.x) * (b.y - tl.y) - (a.y - tl.y) * (b.x - tl.x)
            val tr = if (cr > 0) a else b; val bl = if (cr > 0) b else a
            val m = ms.sum() / 3f
            val est = ((dist(tl, tr) + dist(tl, bl)) / 2f / m).roundToInt() + 7
            val tried = HashSet<Int>()
            for (e in intArrayOf(est, est - 1, est + 1, est - 2, est + 2, est - 3, est + 3, est - 4, est + 4)) {
                val n = Math.floorDiv(e - 17 + 2, 4) * 4 + 17
                if (n < 21 || n > 41 || !tried.add(n)) continue
                val g = Array(n) { rr -> BooleanArray(n) { cc ->
                    val u = (cc + 0.5f - 3.5f) / (n - 7); val vv = (rr + 0.5f - 3.5f) / (n - 7)
                    d((tl.y + u * (tr.y - tl.y) + vv * (bl.y - tl.y)).roundToInt(), (tl.x + u * (tr.x - tl.x) + vv * (bl.x - tl.x)).roundToInt())
                } }
                runCatching { decodeGrid(g) }.getOrNull()?.let { return it }
            }
        }
        return null
    }
}
