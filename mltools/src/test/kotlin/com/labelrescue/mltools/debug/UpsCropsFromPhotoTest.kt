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
        return Triple(win, sh(cell), sh(g))
    }

    /** Advance widths (Arial Bold, digit = 1): the width each character takes on the line. */
    private fun widthOf(c: Char): Double = when (c) {
        'W' -> 1.70; 'M' -> 1.50; 'O', 'Q', 'G' -> 1.40; 'A', 'B', 'C', 'D', 'H', 'K', 'N', 'R', 'U', 'V', 'X' -> 1.30
        'E', 'P', 'S', 'Y' -> 1.20; 'F', 'L', 'T', 'Z' -> 1.10; 'I' -> 0.50; else -> 1.0
    }

    /**
     * Whole-line cutting (Dec 12, from the owner's red marks: wide W split, junk above/below, two characters in one cell):
     * 1. the 1Z line's ink band and column ink profile; the line runs from the ink run under the first symbol to the one
     *    under the last;
     * 2. exactly 18 cells by dynamic programming: cuts prefer columns with little ink, each cell's width follows the known
     *    character's advance width (W ~1.7x a digit, I narrow);
     * 3. the line's top and bottom are fitted across all 18 characters (tilt allowed), so ink above or below the line
     *    (other text, barcode bars, smudges) is left out; glyph = ink inside its own cell between those lines.
     */
    private fun cells(img: GrayImage, boxes: List<IntRect>, text: String): Pair<List<Pair<IntRect, IntRect?>>, String> {
        val n = boxes.size
        val cw = (boxes.last().centerX - boxes.first().centerX).toDouble() / (n - 1)
        val left = (boxes.first().centerX - cw * 1.5).toInt().coerceAtLeast(0)
        val right = (boxes.last().centerX + cw * 1.5).toInt().coerceAtMost(img.width - 1)
        val top0 = boxes.minOf { it.top }; val bot0 = boxes.maxOf { it.bottom }
        val span = IntRect(left, top0.coerceAtLeast(0), right, bot0.coerceAtMost(img.height - 1))
        val band = CharCrop.inkBand(img, span) ?: span
        val h = band.height.coerceAtLeast(1)
        val vals = ArrayList<Int>()
        for (y in band.top until band.bottom) for (x in left until right) vals.add(img.get(x, y))
        vals.sort()
        val lo = vals[(vals.size * 0.05).toInt()]; val hi = vals[(vals.size * 0.95).toInt().coerceAtMost(vals.size - 1)]
        val t = lo + 0.45 * (hi - lo)
        lastLo = lo; lastHi = hi; lastCw = cw
        val ink = { x: Int, y: Int -> img.get(x, y) < t }
        val w = right - left
        val col = IntArray(w) { i -> (band.top until band.bottom).count { y -> ink(left + i, y) } }
        val on = BooleanArray(w) { col[it] >= 0.06 * h }
        // Line ends: the inked stretch (gaps up to 0.25h bridged) around the first and last symbol centres.
        fun runAround(cx: Int, dir: Int): Int {
            var x = (cx - left).coerceIn(0, w - 1); var last = x; var gap = 0
            while (x in 0 until w) { if (on[x]) { last = x; gap = 0 } else if (++gap > 0.25 * h) break; x += dir }
            return last
        }
        // Clamped to the reader's outer boxes (+-0.35 pitch): nearby text or borders must not stretch the line.
        val pad = 0.35 * cw
        val lx = maxOf(runAround(boxes.first().centerX.toInt(), -1), (boxes.first().left - pad - left).toInt().coerceAtLeast(0))
        val rx = minOf(runAround(boxes.last().centerX.toInt(), 1) + 1, (boxes.last().right + pad - left).toInt().coerceAtMost(w))
        if (rx - lx < n * 0.3 * h) return fallback(img, boxes, band, ink) to "centres (short line)"
        // 18 cells: cut cost = smoothed column ink, width cost from each character's advance width.
        val wf = text.map { widthOf(it) }; val unit = (rx - lx) / wf.sum()
        val sm = DoubleArray(w) { i -> (maxOf(0, i - 1)..minOf(w - 1, i + 1)).sumOf { col[it] }.toDouble() / (3.0 * h) }
        val bc = boxes.map { it.centerX - left }
        val inf = Double.MAX_VALUE / 4
        val cost = Array(n + 1) { DoubleArray(w + 1) { inf } }; val from = Array(n + 1) { IntArray(w + 1) { -1 } }
        cost[0][lx] = 0.0
        for (k in 1..n) {
            val e = unit * wf[k - 1]
            val lastCut = k == n
            for (x in (lx + 1)..rx) {
                if (lastCut && x != rx) continue
                val cutC = if (lastCut) 0.0 else 4.0 * sm[x.coerceAtMost(w - 1)]
                val a = (x - 1.9 * e).toInt().coerceAtLeast(lx); val b = (x - 0.45 * e).toInt()
                var bestC = inf; var bestP = -1
                for (p in a..b) { val c0 = cost[k - 1][p]; if (c0 >= inf) continue
                    val d = (x - p - e) / e
                    // Anchor: a cell whose centre strays more than 0.35 pitch from its reader box shifts the line.
                    val off = kotlin.math.abs((x + p) / 2.0 - bc[k - 1]) / cw
                    val a2 = if (off > 0.35) 6.0 * (off - 0.35) * (off - 0.35) else 0.0
                    val c = c0 + 8.0 * d * d + cutC + a2
                    if (c < bestC) { bestC = c; bestP = p } }
                cost[k][x] = bestC; from[k][x] = bestP
            }
        }
        if (cost[n][rx] >= inf) return fallback(img, boxes, band, ink) to "centres (no fit)"
        val cuts = IntArray(n + 1); cuts[n] = rx
        for (k in n downTo 1) cuts[k - 1] = from[k][cuts[k]]
        val segs = (0 until n).map { (left + cuts[it]) to (left + cuts[it + 1]) }
        // Each cell's main vertical ink run, then the line's top and bottom fitted across the cells.
        val y0 = (band.top - 0.3 * h).toInt().coerceAtLeast(0); val y1 = (band.bottom + 0.3 * h).toInt().coerceAtMost(img.height)
        // Ruled lines and dark bands (underlines the characters sit on): rows inked across most of the line are not
        // character ink, so a character's main run stops at them.
        val rule = BooleanArray(y1 - y0) { r -> (left + lx until left + rx).count { ink(it, y0 + r) } > 0.6 * (rx - lx) }
        val inkC = { x: Int, y: Int -> !rule[y - y0] && ink(x, y) }
        val mains = segs.map { (a, b) -> mainRun(a, b, y0, y1, h, inkC) }
        val tops = mains.filterNotNull().map { it.first.toDouble() }; val bots = mains.filterNotNull().map { it.second.toDouble() }
        if (tops.size < n / 2) return fallback(img, boxes, band, ink) to "centres (no rows)"
        val tm = tops.sorted()[tops.size / 2]; val bm = bots.sorted()[bots.size / 2]; val lh = bm - tm
        val cx = segs.map { (a, b) -> (a + b) / 2.0 }
        fun fit(v: List<Double?>, m: Double): (Double) -> Double {
            val pts = v.indices.filter { v[it] != null && kotlin.math.abs(v[it]!! - m) < 0.15 * lh }.map { cx[it] to v[it]!! }
            if (pts.size < 4) return { m }
            val mx = pts.sumOf { it.first } / pts.size; val my = pts.sumOf { it.second } / pts.size
            val sxx = pts.sumOf { (it.first - mx) * (it.first - mx) }
            val s = if (sxx > 0) pts.sumOf { (it.first - mx) * (it.second - my) } / sxx else 0.0
            return { x -> my + s * (x - mx) }
        }
        val topAt = fit(mains.map { it?.first?.toDouble() }, tm); val botAt = fit(mains.map { it?.second?.toDouble() }, bm)
        val out = segs.mapIndexed { i, (a, b) ->
            val gt = (topAt(cx[i]) - 0.04 * lh).toInt().coerceAtLeast(0); val gb = (botAt(cx[i]) + 0.04 * lh).toInt().coerceAtMost(img.height - 1)
            // Column runs of ink; slivers of a neighbour (narrow runs touching the cell edge) are dropped.
            val minC = maxOf(1.0, 0.04 * lh)
            val colInk = IntArray(b - a) { i -> (gt..gb).count { y -> inkC(a + i, y) } }
            val runs = ArrayList<IntArray>() // start, end (inclusive), ink
            var s = -1
            for (i in 0..colInk.size) {
                val onC = i < colInk.size && colInk[i] >= minC
                if (onC && s < 0) s = i
                if (!onC && s >= 0) { runs.add(intArrayOf(s, i - 1, (s until i).sumOf { colInk[it] })); s = -1 }
            }
            val main = runs.maxByOrNull { it[2] }
            val kept = if (main == null) emptyList() else runs.filter { r ->
                r === main || !((r[0] <= 1 || r[1] >= b - a - 2) && (r[1] - r[0] + 1) < 0.35 * (main[1] - main[0] + 1))
            }
            val l0 = if (kept.isEmpty()) -1 else a + kept.minOf { it[0] }; val r0 = if (kept.isEmpty()) -1 else a + kept.maxOf { it[1] }
            val g = if (l0 < 0) null else IntRect(l0, gt, r0 + 1, gb + 1)
            IntRect(a, gt, b, gb + 1) to g
        }
        return out to "fit"
    }

    /** The cell's main vertical stretch of ink rows (gaps up to 0.06h bridged), the one holding the most ink. */
    private fun mainRun(a: Int, b: Int, y0: Int, y1: Int, h: Int, ink: (Int, Int) -> Boolean): Pair<Int, Int>? {
        val row = IntArray(y1 - y0) { r -> (a until b).count { ink(it, y0 + r) } }
        val minInk = maxOf(1, (b - a) / 20)
        var best: Pair<Int, Int>? = null; var bestInk = 0; var r = 0
        while (r < row.size) {
            if (row[r] < minInk) { r++; continue }
            var end = r; var k = r; var gap = 0; var sum = 0
            while (k < row.size) { if (row[k] >= minInk) { end = k; gap = 0; sum += row[k] } else if (++gap > 0.06 * h) break; k++ }
            if (sum > bestInk) { bestInk = sum; best = (y0 + r) to (y0 + end + 1) }
            r = end + 1
        }
        return best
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
