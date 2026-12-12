package com.labelrescue.mltools.debug

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ocr.OcrSymbol
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * UPS Digit Crops: PHOTOS = "path|1Z number|tag" lines, OUT = folder. Finds the printed 1Z line with the text reader,
 * cuts each of its 18 characters at the reader's symbol boxes (<1Z>_<pos>_<char>.png) and writes reads.csv
 * (file,pos,number char,reader char,model digit,model prob,tag) so a person can confirm each character.
 */
class UpsCropsFromPhotoTest {
    @Test fun crops() {
        val list = System.getenv("PHOTOS"); val outDir = System.getenv("OUT")?.let { File(it) }
        assumeTrue(list != null && outDir != null)
        outDir!!.mkdirs()
        val dict = File("../models/ppocr/dict.txt").readLines()
        val page = PaddlePage(OrtDetNet(File("../build/ppocr/det_static.onnx").readBytes()), PaddleLineRecognizer(OrtSequenceNet(File("../build/ppocr/rec.onnx").readBytes()), dict))
        val digits = DigitModel(RefNet.load(File("../models/digit_classifier.lrw").readBytes()).runner())
        val csv = StringBuilder("file,tracking,pos,number_char,reader_char,model_digit,model_prob,tag\n")
        val summary = StringBuilder()
        for (row in File(list!!).readLines().filter { "|" in it }) {
            val parts = row.split("|").map { it.trim() }
            val (path, ups) = parts; val tag = parts.getOrElse(2) { "" }
            val bi = ImageIO.read(File(path)); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val full = GrayImage.fromArgb(bi.width, bi.height, px)
            var best: Pair<GrayImage, List<OcrSymbol>>? = null; var bestMiss = 99
            for (f in listOf(full, full.limited(1440))) {
                for (line in page.recognize(f).lines) {
                    val syms = line.elements.flatMap { it.symbols }.filter { it.text.length == 1 && it.text[0].isLetterOrDigit() && it.box != null }
                    if (syms.size < ups.length) continue
                    for (s in 0..syms.size - ups.length) {
                        val miss = ups.indices.count { syms[s + it].text[0].uppercaseChar() != ups[it] }
                        if (miss < bestMiss) { bestMiss = miss; best = f to syms.subList(s, s + ups.length) }
                    }
                }
                if (bestMiss == 0) break
            }
            if (best == null || bestMiss > 4) { summary.append("${File(path).name} $ups: no 1Z line (best miss $bestMiss)\n"); continue }
            val (f, syms) = best!!
            val (glyphs, how) = cells(f, syms.map { it.box!! }, ups)
            val stem = File(path).nameWithoutExtension
            for ((pos, g) in glyphs.withIndex()) {
                val (cell0, glyph0) = g
                val (src, cell, glyph) = if (glyph0 == null) Triple(f, cell0, null) else cleanWindow(f, cell0, glyph0)
                val c = CharCrop.extract(src, cell, glyph)
                val o = BufferedImage(CharCrop.SIZE, CharCrop.SIZE, BufferedImage.TYPE_BYTE_GRAY)
                for (i in c.indices) { val v = 255 - (c[i] * 255).toInt().coerceIn(0, 255); o.raster.setSample(i % CharCrop.SIZE, i / CharCrop.SIZE, 0, v) }
                val name = "${ups}_${stem}_${pos}_${ups[pos]}.png"
                ImageIO.write(o, "png", File(outDir, name))
                val p = digits.classify(src, cell, glyph); val d = p.indices.maxByOrNull { p[it] }!!
                csv.append("$name,$ups,$pos,${ups[pos]},${syms[pos].text.uppercase()},$d,${"%.3f".format(p[d])},$tag\n")
            }
            summary.append("${File(path).name} $ups: cells by $how\n")
            summary.append("${File(path).name} $ups: cut ${syms.size}, reader differs at $bestMiss, frame ${f.width}\n")
        }
        File(outDir, "reads.csv").writeText(csv.toString()); File(outDir, "summary.txt").writeText(summary.toString())
    }

    private var lastLo = 0; private var lastHi = 255; private var lastCw = 10.0

    /**
     * Clean-up window around one glyph: a copy of the image near the glyph where everything outside the glyph box (+1)
     * and every long horizontal ink run (underlines, rules, bands crossing the glyph's rows) is paper white, so the
     * Character Crop holds only the character. Returns the window and the cell and glyph in its coordinates.
     */
    private fun cleanWindow(img: GrayImage, cell: IntRect, g: IntRect): Triple<GrayImage, IntRect, IntRect> {
        val gh = g.height
        val wl = minOf(cell.left, g.left - gh).coerceAtLeast(0); val wt = minOf(cell.top, g.top - gh).coerceAtLeast(0)
        val wr = maxOf(cell.right, g.right + gh).coerceAtMost(img.width); val wb = maxOf(cell.bottom, g.bottom + gh).coerceAtMost(img.height)
        val win = GrayImage(wr - wl, wb - wt)
        val hi = lastHi
        for (y in wt until wb) for (x in wl until wr) {
            val inside = x >= g.left - 1 && x <= g.right && y >= g.top - 1 && y <= g.bottom
            win[x - wl, y - wt] = if (inside) img.get(x, y) else hi
        }
        val tl = lastLo + 0.6 * (lastHi - lastLo); val minRun = 1.6 * lastCw
        val sx = (g.left - 2 * lastCw).toInt().coerceAtLeast(0); val ex = (g.right + 2 * lastCw).toInt().coerceAtMost(img.width)
        for (y in maxOf(0, g.top - 1) until minOf(img.height, g.bottom + 1)) {
            var s = -1
            for (x in sx..ex) {
                val dark = x < ex && img.get(x, y) < tl
                if (dark && s < 0) s = x
                if (!dark && s >= 0) {
                    if (x - s >= minRun) for (xx in maxOf(s, wl) until minOf(x, wr)) win[xx - wl, y - wt] = hi
                    s = -1
                }
            }
        }
        fun sh(r: IntRect) = IntRect(r.left - wl, r.top - wt, r.right - wl, r.bottom - wt)
        val gg = sh(g)
        val t2 = lastLo + 0.7 * (lastHi - lastLo)
        val x0 = (gg.left - 1).coerceAtLeast(0); val x1 = (gg.right + 1).coerceAtMost(win.width)
        val y0 = (gg.top - 1).coerceAtLeast(0); val y1 = (gg.bottom + 1).coerceAtMost(win.height)
        val w = x1 - x0; val h = y1 - y0
        if (w < 2 || h < 4) return Triple(win, sh(cell), gg)
        fun ink(x: Int, y: Int) = win[x0 + x, y0 + y] < t2
        // (b) rows beyond the core band: ink continues only under/over ink of the row before (bars and specks go).
        val pad = maxOf(1, Math.round(0.05 * gh).toInt()) + (gg.top - y0)
        val cTop = pad; val cBot = h - 1 - pad
        for (y in cBot + 1 until h) for (x in 0 until w) if (ink(x, y)) {
            val ok = (maxOf(0, x - 1)..minOf(w - 1, x + 1)).any { ink(it, y - 1) }
            if (!ok) win[x0 + x, y0 + y] = hi
        }
        for (y in cTop - 1 downTo 0) for (x in 0 until w) if (ink(x, y)) {
            val ok = (maxOf(0, x - 1)..minOf(w - 1, x + 1)).any { ink(it, y + 1) }
            if (!ok) win[x0 + x, y0 + y] = hi
        }
        // (a) components: keep the biggest and any reaching the middle 60% of the core band; drop small others.
        val lab = IntArray(w * h) { -1 }; val areas = ArrayList<Int>(); val hitsMid = ArrayList<Boolean>()
        val mTop = cTop + 0.2 * (cBot - cTop); val mBot = cBot - 0.2 * (cBot - cTop)
        val stack = IntArray(w * h)
        for (sy in 0 until h) for (sx0 in 0 until w) if (ink(sx0, sy) && lab[sy * w + sx0] < 0) {
            val id = areas.size; var sp = 0; var a = 0; var mid = false
            stack[sp++] = sy * w + sx0; lab[sy * w + sx0] = id
            while (sp > 0) {
                val p = stack[--sp]; val px = p % w; val py = p / w; a++
                if (py >= mTop && py <= mBot) mid = true
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = px + dx; val ny = py + dy
                    if (nx in 0 until w && ny in 0 until h && lab[ny * w + nx] < 0 && ink(nx, ny)) {
                        lab[ny * w + nx] = id; stack[sp++] = ny * w + nx
                    }
                }
            }
            areas += a; hitsMid += mid
        }
        if (areas.isEmpty()) return Triple(win, sh(cell), gg)
        val main = areas.indices.maxBy { areas[it] }
        val keep = BooleanArray(areas.size) { it == main || hitsMid[it] || areas[it] >= 0.12 * areas[main] }
        var bl = w; var bt = h; var br = -1; var bb = -1
        for (y in 0 until h) for (x in 0 until w) {
            val l = lab[y * w + x]; if (l < 0) continue
            if (!keep[l]) win[x0 + x, y0 + y] = hi
            else { bl = minOf(bl, x); br = maxOf(br, x); bt = minOf(bt, y); bb = maxOf(bb, y) }
        }
        val ng = if (br >= 0) IntRect(x0 + bl, y0 + bt, x0 + br + 1, y0 + bb + 1) else gg
        // Rows above/below the cleaned box are outside the character line: blank them (the crop square reaches there).
        for (y in 0 until win.height) if (y < y0 || y >= y1) for (x in 0 until win.width) win[x, y] = hi
        return Triple(win, sh(cell), ng)
    }

    /** Advance widths (Arial Bold, digit = 1): the width each character takes on the line. */
    private fun widthOf(c: Char): Double = when (c) {
        'W' -> 1.70; 'M' -> 1.50; 'O', 'Q', 'G' -> 1.40; 'A', 'B', 'C', 'D', 'H', 'K', 'N', 'R', 'U', 'V', 'X' -> 1.30
        'E', 'P', 'S', 'Y' -> 1.20; 'F', 'L', 'T', 'Z' -> 1.10; 'I' -> 0.50; else -> 1.0
    }

    /**
     * Grid fit, like the USPS Digit Cropper (DigitGrid; owner, Dec 12: ink gaps and cut costs break on white print
     * streaks, merged characters and nearby text):
     * 1. each reader box is snapped to its glyph (CharCrop.glyphAt) inside the line's ink band; these are anchors;
     * 2. character centres = a + pitch * (advance-width position) [+ gap * group, for the printed 1Z spacing], fitted
     *    by least squares over the anchors, far-off anchors dropped (up to 3 refits);
     * 3. the line's centre height is fitted linearly; the cell is 1.08 glyph heights tall, so ink above or below the
     *    line is left out; cell width = the character's advance width;
     * 4. glyph = the snapped glyph whose centre is in the cell (the cell widens to hold it, never cuts it), else the
     *    ink inside the cell (ruled rows skipped, edge slivers of neighbours dropped).
     */
    private fun cells(img: GrayImage, boxes: List<IntRect>, text: String): Pair<List<Pair<IntRect, IntRect?>>, String> {
        val n = boxes.size
        val cw = (boxes.last().centerX - boxes.first().centerX).toDouble() / (n - 1)
        val left = (boxes.first().centerX - cw * 1.5).toInt().coerceAtLeast(0)
        val right = (boxes.last().centerX + cw * 1.5).toInt().coerceAtMost(img.width - 1)
        val top0 = boxes.minOf { it.top }; val bot0 = boxes.maxOf { it.bottom }
        val span = IntRect(left, top0.coerceAtLeast(0), right, bot0.coerceAtMost(img.height - 1))
        val band = CharCrop.inkBand(img, span) ?: span
        val vals = ArrayList<Int>()
        for (y in band.top until band.bottom) for (x in left until right) vals.add(img.get(x, y))
        vals.sort()
        val lo = vals[(vals.size * 0.05).toInt()]; val hi = vals[(vals.size * 0.95).toInt().coerceAtMost(vals.size - 1)]
        val t = lo + 0.45 * (hi - lo)
        lastLo = lo; lastHi = hi; lastCw = cw
        val ink = { x: Int, y: Int -> img.get(x, y) < t }
        // Positions along the line in digit widths, and the printed group of each character (1Z 999 AA1 01 2345 6784).
        val wf = text.map { widthOf(it) }
        val u = DoubleArray(n); for (i in 1 until n) u[i] = u[i - 1] + (wf[i - 1] + wf[i]) / 2
        val grp = IntArray(n) { i -> when { i < 2 -> 0; i < 5 -> 1; i < 8 -> 2; i < 10 -> 3; i < 14 -> 4; else -> 5 } }
        val snaps = boxes.map { b -> CharCrop.glyphAt(img, IntRect(b.left, band.top, b.right, band.bottom)) }
        var idx = snaps.indices.filter { snaps[it] != null }
        if (idx.size < 6) return fallback(img, boxes, band, ink) to "centres (few anchors)"
        val gx = DoubleArray(n) { snaps[it]?.let { g -> (g.left + g.right) / 2.0 } ?: 0.0 }
        // Least squares: x = a + p*u (+ g*group). Returns (a, p, g, rms).
        fun solve(ids: List<Int>, withGap: Boolean): DoubleArray? {
            val k = if (withGap) 3 else 2
            val m = Array(k) { DoubleArray(k) }; val r = DoubleArray(k)
            for (i in ids) { val f = doubleArrayOf(1.0, u[i], grp[i].toDouble()).copyOf(k)
                for (a in 0 until k) { r[a] += f[a] * gx[i]; for (b in 0 until k) m[a][b] += f[a] * f[b] } }
            // Gauss-Jordan.
            for (c in 0 until k) {
                val p = (c until k).maxBy { kotlin.math.abs(m[it][c]) }
                if (kotlin.math.abs(m[p][c]) < 1e-9) return null
                val tm = m[c]; m[c] = m[p]; m[p] = tm; val tr = r[c]; r[c] = r[p]; r[p] = tr
                for (q in 0 until k) if (q != c) { val f = m[q][c] / m[c][c]
                    for (b in 0 until k) m[q][b] -= f * m[c][b]; r[q] -= f * r[c] }
            }
            val s = DoubleArray(k) { r[it] / m[it][it] }
            val g = if (withGap) s[2] else 0.0
            val rms = kotlin.math.sqrt(ids.sumOf { val d = gx[it] - (s[0] + s[1] * u[it] + g * grp[it]); d * d } / ids.size)
            return doubleArrayOf(s[0], s[1], g, rms)
        }
        fun best(ids: List<Int>): DoubleArray? {
            val a = solve(ids, false) ?: return null
            val b = if (ids.map { grp[it] }.distinct().size >= 3) solve(ids, true) else null
            // The gap term only when it clearly helps and is a plausible space (0..1.2 digit widths).
            return if (b != null && b[3] < 0.7 * a[3] && b[2] in 0.0..(1.2 * b[1])) b else a
        }
        var fit = best(idx) ?: return fallback(img, boxes, band, ink) to "centres (no fit)"
        repeat(3) {
            val keep = idx.filter { kotlin.math.abs(gx[it] - (fit[0] + fit[1] * u[it] + fit[2] * grp[it])) <= 0.3 * fit[1] }
            if (keep.size == idx.size || keep.size < 6) return@repeat
            idx = keep; fit = best(idx) ?: return fallback(img, boxes, band, ink) to "centres (no fit)"
        }
        val pitch = fit[1]
        if (pitch < 0.6 * cw / 1.1 || pitch > 1.6 * cw) return fallback(img, boxes, band, ink) to "centres (bad pitch)"
        lastCw = pitch
        val cx = DoubleArray(n) { fit[0] + pitch * u[it] + fit[2] * grp[it] }
        // Line height and centre line from the anchor glyphs.
        val hs = idx.map { snaps[it]!!.height.toDouble() }.sorted(); val gh = hs[hs.size / 2]
        val cys = idx.filter { kotlin.math.abs(snaps[it]!!.height - gh) < 0.2 * gh }
            .map { cx[it] to (snaps[it]!!.top + snaps[it]!!.bottom) / 2.0 }
        val my = cys.sumOf { it.second } / cys.size; val mx = cys.sumOf { it.first } / cys.size
        val sxx = cys.sumOf { (it.first - mx) * (it.first - mx) }
        val slope = if (cys.size >= 4 && sxx > 0) cys.sumOf { (it.first - mx) * (it.second - my) } / sxx else 0.0
        val half = 0.54 * gh
        // Ruled rows: inked across most of the line, not character ink.
        val x0 = cx.first().toInt().coerceAtLeast(0); val x1 = cx.last().toInt().coerceAtMost(img.width - 1)
        val ruleCache = HashMap<Int, Boolean>()
        val rule = { y: Int -> ruleCache.getOrPut(y) { (x0 until x1).count { ink(it, y) } > 0.6 * (x1 - x0) } }
        // Whole-line segmentation: column ink runs (ruled rows skipped), runs holding two cell centres split at the
        // thinnest column between them, each run given to the nearest cell centre. A glyph is never cut by a cell edge.
        val gts = IntArray(n); val gbs = IntArray(n)
        for (i in 0 until n) { val yc = my + slope * (cx[i] - mx)
            gts[i] = (yc - half).toInt().coerceAtLeast(0); gbs[i] = (yc + half).toInt().coerceAtMost(img.height - 1) }
        val near = { x: Double -> (0 until n).minBy { kotlin.math.abs(cx[it] - x) } }
        val lx = (cx.first() - pitch * wf.first()).toInt().coerceAtLeast(0)
        val rx = (cx.last() + pitch * wf.last()).toInt().coerceAtMost(img.width - 1)
        val minC = maxOf(1.0, 0.04 * gh)
        val col = IntArray(rx - lx) { c -> val x = lx + c; val k = near(x.toDouble())
            (gts[k]..gbs[k]).count { y -> !rule(y) && ink(x, y) } }
        val runs = ArrayList<IntArray>(); var st = -1
        for (c in 0..col.size) {
            val on = c < col.size && col[c] >= minC
            if (on && st < 0) st = c
            if (!on && st >= 0) { runs.add(intArrayOf(lx + st, lx + c)); st = -1 }
        }
        val pieces = ArrayList<IntArray>()
        for (r in runs) {
            val inside = (0 until n).filter { cx[it] >= r[0] && cx[it] < r[1] }
            var from = r[0]
            for (j in 0 until inside.size - 1) {
                val p = inside[j]; val q = inside[j + 1]
                val lo = (cx[p] + 0.25 * (cx[q] - cx[p])).toInt(); val hi = (cx[q] - 0.25 * (cx[q] - cx[p])).toInt()
                val cut = (lo..hi).minBy { col[it - lx] }
                pieces.add(intArrayOf(from, cut)); from = cut
            }
            pieces.add(intArrayOf(from, r[1]))
        }
        val own = Array(n) { ArrayList<IntArray>() }
        for (pc in pieces) {
            val k = near((pc[0] + pc[1]) / 2.0)
            if (kotlin.math.abs((pc[0] + pc[1]) / 2.0 - cx[k]) <= pitch * wf[k] / 2 + 0.35 * pitch) own[k].add(pc)
        }
        // USPS-style ink runs (DigitGrid.refineByInk): a narrow band (+-0.4 line height) around the fitted centre line,
        // a column is ink when >= 6% of its band rows are inked (horizontal white lines can't break it, rules above/below
        // fall outside), runs merged per centre (vertical white lines can't split a glyph), offsets must be smooth, and
        // every box gets the same line height. Characters that fail keep the piece-based box.
        val ycs = DoubleArray(n) { my + slope * (cx[it] - mx) }
        val bh = 0.4 * gh
        val col2 = IntArray(rx - lx) { c -> val x = lx + c; val k = near(x.toDouble())
            val t0 = (ycs[k] - bh).toInt().coerceAtLeast(0); val t1 = (ycs[k] + bh).toInt().coerceAtMost(img.height - 1)
            (t0..t1).count { y -> !rule(y) && ink(x, y) } }
        val need = maxOf(1.0, 0.06 * 2 * bh)
        val runs2 = ArrayList<IntArray>(); st = -1
        for (c in 0..col2.size) {
            val on = c < col2.size && col2[c] >= need
            if (on && st < 0) st = c
            if (!on && st >= 0) { if (c - st >= 0.08 * pitch) runs2.add(intArrayOf(lx + st, lx + c)); st = -1 }
        }
        val own2 = Array(n) { ArrayList<IntArray>() }
        for (r in runs2) {
            val inside = (0 until n).filter { cx[it] >= r[0] && cx[it] < r[1] }
            var from = r[0]; val parts = ArrayList<IntArray>()
            for (j in 0 until inside.size - 1) {
                val p = inside[j]; val q = inside[j + 1]
                val lo = (cx[p] + 0.25 * (cx[q] - cx[p])).toInt(); val hi = (cx[q] - 0.25 * (cx[q] - cx[p])).toInt()
                val cut = (lo..hi).minBy { col2[it - lx] }
                parts.add(intArrayOf(from, cut)); from = cut
            }
            parts.add(intArrayOf(from, r[1]))
            for (pc in parts) { val k = near((pc[0] + pc[1]) / 2.0)
                if (kotlin.math.abs((pc[0] + pc[1]) / 2.0 - cx[k]) <= pitch * wf[k] / 2 + 0.35 * pitch) own2[k].add(pc) }
        }
        val ext2 = Array(n) { i -> if (own2[i].isEmpty()) null else intArrayOf(own2[i].minOf { it[0] }, own2[i].maxOf { it[1] }) }
            .mapIndexed { i, e -> if (e != null && e[1] - e[0] <= 1.3 * pitch * wf[i]) e else null }.toMutableList()
        // Smoothness: offsets of run centres from the grid follow a quadratic in x; outliers drop to the old box.
        repeat(2) {
            val ok = (0 until n).filter { ext2[it] != null }
            if (ok.size < 6) return@repeat
            val xs = ok.map { (cx[it] - mx) / pitch }; val ys = ok.map { (ext2[it]!![0] + ext2[it]!![1]) / 2.0 - cx[it] }
            val m = Array(3) { DoubleArray(3) }; val v = DoubleArray(3)
            for (j in ok.indices) { val f = doubleArrayOf(1.0, xs[j], xs[j] * xs[j])
                for (a in 0..2) { v[a] += f[a] * ys[j]; for (b in 0..2) m[a][b] += f[a] * f[b] } }
            for (p in 0..2) { for (q in p + 1..2) { val fq = m[q][p] / m[p][p]; for (c in 0..2) m[q][c] -= fq * m[p][c]; v[q] -= fq * v[p] } }
            val s = DoubleArray(3); for (p in 2 downTo 0) s[p] = (v[p] - (p + 1..2).sumOf { m[p][it] * s[it] }) / m[p][p]
            if (s.any { it.isNaN() }) return@repeat
            for (j in ok.indices) if (kotlin.math.abs(ys[j] - (s[0] + s[1] * xs[j] + s[2] * xs[j] * xs[j])) > 0.25 * pitch) ext2[ok[j]] = null
        }
        // Line band: every UPS character has the same cap height, so measure each glyph's own ink top/bottom (walking out
        // from the centre, stopping at rows that also ink the gaps beside it = underline/overline, or at a blank stretch),
        // then fit one top and one bottom line across the number (robust: outliers from white print lines or attached junk
        // are dropped) and cut every glyph to that band. Junk above/below the band stays out whatever its shape.
        val gapMax = maxOf(2, (0.08 * gh).toInt())
        val meas = (0 until n).map { i -> val e = ext2[i] ?: return@map null
            val gaps = ArrayList<IntRange>()
            val lp = (i - 1 downTo 0).firstOrNull { ext2[it] != null }?.let { ext2[it]!![1] } ?: (e[0] - maxOf(2, (0.3 * (e[1] - e[0])).toInt()))
            val rp = (i + 1 until n).firstOrNull { ext2[it] != null }?.let { ext2[it]!![0] } ?: (e[1] + maxOf(2, (0.3 * (e[1] - e[0])).toInt()))
            if (e[0] - lp >= 1) gaps.add(maxOf(0, lp) until e[0]); if (rp - e[1] >= 1) gaps.add(e[1] until minOf(img.width, rp))
            val lineRow = { y: Int -> rule(y) || (gaps.isNotEmpty() && gaps.all { g -> g.count { ink(it, y) } > 0.5 * (g.last - g.first + 1) }) }
            val has = { y: Int -> (e[0] until e[1]).any { ink(it, y) } }
            val lo = (ycs[i] - 0.75 * gh).toInt().coerceAtLeast(0); val hi = (ycs[i] + 0.75 * gh).toInt().coerceAtMost(img.height - 1)
            val yc = ycs[i].toInt().coerceIn(lo, hi)
            fun walk(dir: Int, lim: Int): Int { var last = yc; var y = yc; var gap = 0
                while (y != lim) { y += dir; if (lineRow(y)) break; if (has(y)) { last = y; gap = 0 } else if (++gap > gapMax) break }
                return last }
            doubleArrayOf(walk(-1, lo) - ycs[i], walk(1, hi) - ycs[i]) }
        fun bandFit(k: Int): DoubleArray? {   // value = c0 + c1 * (x - mx); robust: median start, two trimmed least-squares passes
            var ok = (0 until n).filter { meas[it] != null }
            if (ok.size < 4) return null
            val med = ok.map { meas[it]!![k] }.sorted()[ok.size / 2]
            ok = ok.filter { kotlin.math.abs(meas[it]!![k] - med) <= 0.12 * gh }
            var c = doubleArrayOf(med, 0.0)
            repeat(2) {
                if (ok.size < 3) return@repeat
                val xs = ok.map { cx[it] - mx }; val ys = ok.map { meas[it]!![k] }
                val xm = xs.average(); val ym = ys.average(); val sxx = xs.sumOf { (it - xm) * (it - xm) }
                val c1 = if (sxx > 0) xs.indices.sumOf { (xs[it] - xm) * (ys[it] - ym) } / sxx else 0.0
                c = doubleArrayOf(ym - c1 * xm, c1)
                ok = ok.filter { kotlin.math.abs(meas[it]!![k] - (c[0] + c[1] * (cx[it] - mx))) <= 0.08 * gh }
            }
            return c }
        val topFit = bandFit(0); val botFit = bandFit(1)
        val bandOk = topFit != null && botFit != null && (botFit[0] - topFit[0]) in (0.6 * gh)..(1.3 * gh)
        var inkRuns = 0
        val out = (0 until n).map { i ->
            val gt = gts[i]; val gb = gbs[i]
            val e = ext2[i]
            if (e != null) {
                inkRuns++
                var t = (ycs[i] - 0.52 * gh).toInt().coerceAtLeast(0); var bt = (ycs[i] + 0.52 * gh).toInt().coerceAtMost(img.height - 1)
                if (bandOk) { val pad = 0.05 * gh; val dx = cx[i] - mx
                    t = (ycs[i] + topFit!![0] + topFit[1] * dx - pad).toInt().coerceAtLeast(0)
                    bt = kotlin.math.ceil(ycs[i] + botFit!![0] + botFit[1] * dx + pad).toInt().coerceAtMost(img.height - 1) }
                val a = minOf((cx[i] - pitch * wf[i] / 2).toInt().coerceAtLeast(0), e[0])
                val b = maxOf((cx[i] + pitch * wf[i] / 2).toInt().coerceAtMost(img.width - 1), e[1])
                return@map IntRect(a, gt, b, gb + 1) to IntRect(e[0], t, e[1], bt + 1)
            }
            var a = (cx[i] - pitch * wf[i] / 2).toInt().coerceAtLeast(0)
            var b = (cx[i] + pitch * wf[i] / 2).toInt().coerceAtMost(img.width - 1)
            val g: IntRect? = if (own[i].isEmpty()) null else {
                var l = own[i].minOf { it[0] }; var r = own[i].maxOf { it[1] }
                a = minOf(a, l); b = maxOf(b, r)
                // Local rules: rows inked across the glyph AND well past both its sides (lines under/over the number).
                val ext = maxOf(2, (0.3 * (r - l)).toInt())
                val lrule = { y: Int -> val ls = maxOf(0, l - ext); val re = minOf(img.width, r + ext)
                    (ls until l).count { ink(it, y) } > 0.7 * (l - ls) && (r until re).count { ink(it, y) } > 0.7 * (re - r) &&
                        (l until r).count { ink(it, y) } > 0.6 * (r - l) }
                // Rows: the biggest block of inked rows (gaps up to ~8% of the line height), so specks above/below go.
                fun block(lo: Int, hi: Int): IntArray? {
                    val rows = (gt..gb).filter { y -> !rule(y) && !lrule(y) && (lo until hi).count { ink(it, y) } >= 1 }
                    if (rows.isEmpty()) return null
                    val gap = maxOf(2, (0.08 * gh).toInt()); var bs = rows[0]; var be = rows[0]; var cs = rows[0]; var ce = rows[0]
                    for (y in rows.drop(1)) { if (y - ce <= gap) ce = y else { cs = y; ce = y }
                        if (ce - cs > be - bs) { bs = cs; be = ce } }
                    return intArrayOf(bs, be)
                }
                var rb = block(l, r)
                if (rb != null) {
                    // Columns: drop small separate edge pieces (a neighbour's stroke), keeping the glyph's own ink.
                    val mass = IntArray(r - l) { c -> (rb!![0]..rb!![1]).count { y -> !lrule(y) && ink(l + c, y) } }
                    val blocks = ArrayList<IntArray>(); var s0 = -1
                    for (c in 0..mass.size) { val on = c < mass.size && mass[c] > 0
                        if (on && s0 < 0) s0 = c; if (!on && s0 >= 0) { blocks.add(intArrayOf(s0, c)); s0 = -1 } }
                    val bm = blocks.map { bl -> (bl[0] until bl[1]).sumOf { mass[it] } }; val tot = bm.sum()
                    var lo = 0; var hi = blocks.size - 1
                    while (hi > lo && bm[lo] < 0.15 * tot && blocks[lo][1] - blocks[lo][0] < 0.35 * (r - l)) lo++
                    while (hi > lo && bm[hi] < 0.15 * tot && blocks[hi][1] - blocks[hi][0] < 0.35 * (r - l)) hi--
                    if (blocks.isNotEmpty()) { val nl = l + blocks[lo][0]; val nr = l + blocks[hi][1]; l = nl; r = nr; rb = block(l, r) }
                }
                if (rb == null) null else IntRect(l, rb[0], r, rb[1] + 1)
            }
            IntRect(a, gt, b, gb + 1) to g
        }
        return out to "grid fit (${idx.size} anchors${if (fit[2] != 0.0) ", gaps" else ""}, ink runs $inkRuns/$n)"
    }

    /** Cells between the midpoints of the reader's symbol centres (only when the line can't be fitted). */
    private fun fallback(img: GrayImage, boxes: List<IntRect>, band: IntRect, ink: (Int, Int) -> Boolean): List<Pair<IntRect, IntRect?>> {
        val n = boxes.size; val cs = boxes.map { it.centerX.toDouble() }; val cw = (cs.last() - cs.first()) / (n - 1)
        return cs.indices.map { p ->
            val a = if (p == 0) cs[0] - cw / 2 else (cs[p - 1] + cs[p]) / 2
            val b = if (p == n - 1) cs[p] + cw / 2 else (cs[p] + cs[p + 1]) / 2
            val x0 = a.toInt().coerceAtLeast(0); val x1 = b.toInt().coerceAtMost(img.width - 1)
            IntRect(x0, band.top, x1, band.bottom) to null
        }
    }
}
