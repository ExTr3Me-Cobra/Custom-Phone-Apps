package com.labelrescue.core.ocr

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A CTC sequence model with a fixed input of [PaddleLineRecognizer.HEIGHT] × [PaddleLineRecognizer.WIDTH]
 * × 3 (NHWC, values -1..1) returning per-timestep class probabilities [T][C]. LiteRT on Android;
 * ONNX Runtime in the JVM tools.
 */
fun interface SequenceNet {
    fun run(nhwc: FloatArray): Array<FloatArray>

    /**
     * The same probabilities as one row-major [T*C] array, with C. The phone's LiteRT path overrides this so the
     * ~2 MB output is not copied into one array per timestep for every line read.
     */
    fun runFlat(nhwc: FloatArray): FlatProbs {
        val a = run(nhwc)
        val c = a.firstOrNull()?.size ?: 0
        val f = FloatArray(a.size * c)
        for (t in a.indices) System.arraycopy(a[t], 0, f, t * c, c)
        return FlatProbs(f, c)
    }
}

/** Per-timestep class probabilities, row-major: timestep t, class k at [data][t * classes + k]. */
class FlatProbs(val data: FloatArray, val classes: Int) {
    val steps: Int get() = if (classes == 0) 0 else data.size / classes
}

/**
 * PaddleOCR PP-OCRv5 mobile text-line recognizer (Apache-2.0), as a second OCR engine for the
 * printed tracking number. Unlike ML Kit it gives a probability for every character at every
 * position, so a smudged 0 that reads as 1 still carries "0: 20%". Recognizes one text line per
 * image (the app gives it crops of the number line); character x-positions come from the CTC
 * timesteps.
 */
class PaddleLineRecognizer(private val net: SequenceNet, dict: List<String>) : TextRecognizer {
    /** Class index → character (0 = CTC blank, last = space). */
    private val chars: List<String> = listOf("") + dict + " "

    /** Classes worth keeping as per-character alternatives: digits and their lookalikes. */
    private val altClasses: List<Pair<Int, Char>> = chars.withIndex()
        .filter { (_, s) -> s.length == 1 && (s[0].isDigit() || DigitConfusion.digitFor(s[0]) != null) }
        .map { (i, s) -> i to s[0] }

    override fun recognize(img: GrayImage): OcrPage {
        if (img.height < 8 || img.width < 16) return OcrPage(emptyList())
        val h = HEIGHT
        // Keep the aspect ratio; a line wider than the model input is squeezed to fit.
        val natural = (img.width * h.toDouble() / img.height).roundToInt()
        // Stretched Line Read: a long line (a tracking number line is ~9 times as wide as tall) is pulled sideways
        // until it fills the input, so each character gets more reading steps (fewer left-out digits).
        val w = (if (STRETCH && natural >= STRETCH_FROM * h) WIDTH else natural).coerceIn(16, WIDTH)
        val small = img.scaled(w, h)
        // Padding is 0 in normalized space (mid-gray), as in PaddleOCR's own preprocessing;
        // white padding makes the recognizer hallucinate letters at the ends.
        val nhwc = FloatArray(h * WIDTH * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val v = ((small[x, y]) / 255f - 0.5f) / 0.5f
            val o = (y * WIDTH + x) * 3
            nhwc[o] = v; nhwc[o + 1] = v; nhwc[o + 2] = v
        }
        val out = try { net.runFlat(nhwc) } catch (e: Exception) { return OcrPage(emptyList()) }
        val probs = out.data; val C = out.classes; val allT = out.steps
        // Only the timesteps over the real image (the rest is padding).
        val T = minOf(allT, kotlin.math.ceil(allT * w.toDouble() / WIDTH).toInt() + 1)
        if (T <= 0) return OcrPage(emptyList())
        // Timestep → x in the original image.
        val step = img.width.toDouble() / (allT * w.toDouble() / WIDTH)

        // Greedy CTC with timestep spans.
        val elements = ArrayList<OcrElement>()
        var syms = ArrayList<OcrSymbol>()
        fun flush() {
            if (syms.isEmpty()) return
            val box = syms.mapNotNull { it.box }.reduce { a, b -> a.union(b) }
            elements += OcrElement(syms.joinToString("") { it.text }, syms.map { it.confidence }.average().toFloat(), box, syms)
            syms = ArrayList()
        }
        var t = 0
        val top = (img.height * 0.12).roundToInt(); val bottom = (img.height * 0.88).roundToInt()
        val best = IntArray(T) { argmax(probs, it * C, C) }  // once per timestep (was twice)
        while (t < T) {
            val k = best[t]
            var end = t
            while (end + 1 < T && best[end + 1] == k) end++
            if (k != 0) {
                val c = chars[k]
                if (c == " " || c == "　") flush()
                else if (c.isNotEmpty()) {
                    // The timestep where this character is most certain carries its alternatives.
                    var peak = t
                    for (u in t..end) if (probs[u * C + k] > probs[peak * C + k]) peak = u
                    val alts = HashMap<Char, Float>()
                    var sum = 0f
                    for ((ci, ch) in altClasses) { val p = probs[peak * C + ci]; if (p > 0.002f) { alts[ch] = (alts[ch] ?: 0f) + p; sum += p } }
                    val x0 = (t * step).roundToInt(); val x1 = max(x0 + 1, ((end + 1) * step).roundToInt())
                    val cx = (x0 + x1) / 2
                    val half = max((x1 - x0) / 2, (img.height * 0.22).roundToInt())
                    val box = IntRect(max(0, cx - half), top, min(img.width, cx + half), bottom)
                    syms += OcrSymbol(c, probs[peak * C + k], box, alts.takeIf { sum > 0.05f }?.mapValues { it.value / sum })
                }
            }
            t = end + 1
        }
        flush()
        if (elements.isEmpty()) return OcrPage(emptyList())
        if (REFINE_BOXES) refineBoxes(img, elements)
        val text = elements.joinToString(" ") { it.text }
        return OcrPage(listOf(OcrLine(text, elements.map { it.confidence }.average().toFloat(), IntRect(0, 0, img.width, img.height), 0f, elements)))
    }

    /**
     * CTC gives where a character was recognized, not where it is: spans are offset and of
     * uneven width (a digit box often covered two digits). Each word's boxes are redone from the
     * ink: its real left/right ink edges (searched up to half a character beyond its CTC span,
     * never into the neighbouring word), split evenly among its characters (label digits are
     * printed at a fixed pitch), and the ink's top and bottom.
     */
    private fun refineBoxes(img: GrayImage, elements: MutableList<OcrElement>) {
        val w = img.width; val h = img.height
        // Ink threshold halfway between dark and light levels.
        val levels = IntArray(256); for (b in img.data) levels[b.toInt() and 0xFF]++
        fun pct(q: Double): Int { var acc = 0; val n = img.data.size * q; for (v in 0..255) { acc += levels[v]; if (acc >= n) return v }; return 255 }
        val dark = pct(0.05); val light = pct(0.9)
        if (light - dark < 40) return
        val thr = (dark + light) / 2
        val spans = elements.map { e -> (e.box?.left ?: 0) to (e.box?.right ?: 0) }
        // The line's text rows, from all its words (a faded word alone has too little ink).
        val lineRows = textRows(img, max(0, spans.minOf { it.first }), min(w - 1, spans.maxOf { it.second }), thr) ?: return
        // A tilted or curved number line (a bag label, the camera at an angle) squeezed between the
        // barcode and a ruled bar: one flat band for the whole line takes in bars and the rule (owner's
        // photo 20261204-154838: 77 px boxes for 20 px digits, every Digit Crop wrong). Then the band is
        // found in narrow digit-wide strips and a smooth curve is fitted through them: each digit is cut
        // at its own height (owner, Dec 6: account for skew).
        val pitches = elements.mapIndexedNotNull { i, e -> if (e.symbols.isEmpty() || spans[i].second <= spans[i].first) null else (spans[i].second - spans[i].first).toDouble() / e.symbols.size }.sorted()
        val linePitch = if (pitches.isEmpty()) 0.0 else pitches[pitches.size / 2]
        val curved = if (CURVED_BAND && linePitch >= 6 && lineRows.second - lineRows.first + 1 > 1.6 * linePitch)
            curvedBand(img, max(0, spans.minOf { it.first }), min(w - 1, spans.maxOf { it.second }), thr, linePitch) else null
        fun rowsAt(x: Int): Pair<Int, Int> = curved?.invoke(x) ?: lineRows
        for ((ei, e) in elements.withIndex()) {
            val n = e.symbols.size
            val (l0, r0) = spans[ei]
            if (n == 0 || r0 <= l0) continue
            val pitch = (r0 - l0).toDouble() / n
            // Text rows: the longest run of rows with some ink but not solid (a ruled bar under or
            // over the number is solid ink across the line).
            // Ink columns within those rows only (the digit's own rows on a curved line).
            fun inkAt(x: Int): Boolean { val (t, bo) = rowsAt(x); val minInk = max(1, (bo - t + 1) / 12); var c = 0; for (y in t..bo) if (img[x, y] < thr) c++; return c >= minInk }
            fun boxAt(x0: Int, x1: Int): IntRect { val (t, bo) = rowsAt((x0 + x1) / 2); return IntRect(x0, t, x1, bo + 1) }
            val loLimit = if (ei > 0) (spans[ei - 1].second + l0) / 2 else 0
            val hiLimit = if (ei + 1 < spans.size) (r0 + spans[ei + 1].first) / 2 else w
            val from = max(loLimit, (l0 - pitch / 2).roundToInt()); val to = min(hiLimit, (r0 + pitch / 2).roundToInt())
            var left = -1; var right = -1
            for (x in from until to) if (inkAt(x)) { if (left < 0) left = x; right = x }
            if (left < 0 || right - left < n * 2) continue
            val span = right - left + 1
            // Blocks of ink separated by clear gaps (groups printed with spaces that CTC merged).
            val blocks = ArrayList<IntArray>()
            var b0 = -1; var lastInk = -1
            val minGap = max(2, (pitch * 0.35).roundToInt())
            for (i in 0 until span) if (inkAt(left + i)) { if (b0 < 0) b0 = i else if (i - lastInk > minGap) { blocks += intArrayOf(b0, lastInk); b0 = i }; lastInk = i }
            if (b0 >= 0) blocks += intArrayOf(b0, lastInk)
            val counts = charsPerBlock(blocks, n)
            val boxes = ArrayList<IntRect>()
            if (counts != null) {
                for ((k, bl) in blocks.withIndex()) {
                    val bw = (bl[1] + 1 - bl[0]).toDouble() / counts[k]
                    for (i in 0 until counts[k]) boxes += boxAt(left + (bl[0] + i * bw).roundToInt(), left + (bl[0] + (i + 1) * bw).roundToInt())
                }
            } else if (span.toDouble() / n in 0.75 * pitch..1.3 * pitch) {
                // One clean block about as wide as the characters CTC read in it.
                val cw = span.toDouble() / n
                for (i in 0 until n) boxes += boxAt((left + i * cw).roundToInt(), (left + (i + 1) * cw).roundToInt())
            } else continue
            // A character takes its ink box only where that agrees with where the recognizer read
            // it (faded or broken print gives misleading ink edges: there the CTC box stays).
            val syms = e.symbols.mapIndexed { i, sy ->
                val old = sy.box; val nb = boxes[i]
                if (old != null && kotlin.math.abs(old.centerX - nb.centerX) > 0.4 * pitch) sy else OcrSymbol(sy.text, sy.confidence, nb, sy.alternatives)
            }
            elements[ei] = OcrElement(e.text, e.confidence, e.box, syms)
        }
    }

    /**
     * The text band of a tilted or curved line: in strips one character wide (half-overlapping), the
     * run of rows that holds the characters (not barcode bars: those rows repeat almost exactly a few
     * rows lower; a ruled bar is solid within a narrow strip), then a robust quadratic through the
     * strips' tops and bottoms. Null when too few strips agree.
     */
    private fun curvedBand(img: GrayImage, l: Int, r: Int, thr: Int, pitch: Double): ((Int) -> Pair<Int, Int>)? {
        val p = max(4, pitch.roundToInt()); val h = img.height
        val xs = ArrayList<Double>(); val tops = ArrayList<Double>(); val bots = ArrayList<Double>()
        var x0 = l
        while (x0 + p - 1 <= r) {
            val dark = Array(h) { y -> BooleanArray(p) { i -> img[x0 + i, y] < thr } }
            val cnt = IntArray(h) { y -> dark[y].count { it } }
            val on = BooleanArray(h) { cnt[it] >= 1 && cnt[it] <= p * 0.8 }
            var best: IntArray? = null; var s0 = -1; var gap = 0
            for (y in 0..h) {
                if (y < h && on[y]) { if (s0 < 0) s0 = y; gap = 0; continue }
                if (s0 < 0) continue
                gap++
                if (gap > 1 || y == h) {
                    val t = s0; val b = y - gap; s0 = -1; gap = 0
                    val len = b - t + 1
                    if (len < 0.6 * pitch || len > 1.8 * pitch) continue
                    var pers = 0.0; var k = 0
                    for (yy in t..b - 3) { var both = 0; for (i in 0 until p) if (dark[yy][i] && dark[yy + 3][i]) both++; pers += both.toDouble() / max(1, cnt[yy]); k++ }
                    if (k == 0 || pers / k > 0.85) continue
                    if (best == null || len > best[1] - best[0] + 1) best = intArrayOf(t, b)
                }
            }
            best?.let { xs += x0 + p / 2.0; tops += it[0].toDouble(); bots += it[1].toDouble() }
            x0 += max(2, p / 2)
        }
        if (xs.size < 6) return null
        val ft = robustQuad(xs, tops) ?: return null; val fb = robustQuad(xs, bots) ?: return null
        fun at(c: DoubleArray, x: Int) = c[0] + c[1] * x + c[2] * x.toDouble() * x
        for (x in listOf(l, (l + r) / 2, r)) { val bh = at(fb, x) - at(ft, x) + 1; if (bh < 0.5 * pitch || bh > 2.0 * pitch) return null }
        return { x -> val t = at(ft, x).roundToInt().coerceIn(0, h - 1); t to at(fb, x).roundToInt().coerceIn(t, h - 1) }
    }

    /** Least-squares y = c0 + c1 x + c2 x^2, three rounds dropping points far off (3 x median residual). */
    private fun robustQuad(xs: List<Double>, ys: List<Double>): DoubleArray? {
        var keep = BooleanArray(xs.size) { true }; var c: DoubleArray? = null
        repeat(3) {
            val m = Array(3) { DoubleArray(4) }
            for (i in xs.indices) if (keep[i]) {
                val v = doubleArrayOf(1.0, xs[i], xs[i] * xs[i])
                for (a in 0..2) { for (b in 0..2) m[a][b] += v[a] * v[b]; m[a][3] += v[a] * ys[i] }
            }
            // Gaussian elimination with partial pivoting.
            for (col in 0..2) {
                val piv = (col..2).maxByOrNull { kotlin.math.abs(m[it][col]) }!!
                if (kotlin.math.abs(m[piv][col]) < 1e-9) return c
                val tmp = m[col]; m[col] = m[piv]; m[piv] = tmp
                for (row in 0..2) if (row != col) { val f = m[row][col] / m[col][col]; for (k in col..3) m[row][k] -= f * m[col][k] }
            }
            val cc = DoubleArray(3) { m[it][3] / m[it][it] }; c = cc
            val res = xs.indices.map { kotlin.math.abs(ys[it] - (cc[0] + cc[1] * xs[it] + cc[2] * xs[it] * xs[it])) }
            val med = res.filterIndexed { i, _ -> keep[i] }.sorted().let { it[it.size / 2] } + 1.0
            keep = BooleanArray(xs.size) { res[it] < 3 * med }
            if (keep.count { it } < 6) return c
        }
        return c
    }

    private fun textRows(img: GrayImage, l: Int, r: Int, thr: Int): Pair<Int, Int>? {
        val span = r - l + 1
        if (span < 4) return null
        val h = img.height
        val on = BooleanArray(h) { y -> var c = 0; for (x in l..r) if (img[x, y] < thr) c++; c >= max(1, span / 40) && c <= span * 0.8 }
        var bestT = -1; var bestB = -2; var s0 = -1; var gap = 0
        for (y in 0..h) {
            if (y < h && on[y]) { if (s0 < 0) s0 = y; gap = 0; continue }
            if (s0 < 0) continue
            gap++
            if (gap > 1 || y == h) { val e1 = y - gap; if (e1 - s0 > bestB - bestT) { bestT = s0; bestB = e1 }; s0 = -1; gap = 0 }
        }
        return if (bestT < 0 || bestB - bestT < h / 5) null else bestT to bestB
    }

    /** How many of [n] characters each ink block holds (by width), or null to split evenly. */
    private fun charsPerBlock(blocks: List<IntArray>, n: Int): IntArray? {
        if (blocks.size !in 2..n) return null
        val widths = blocks.map { (it[1] - it[0] + 1).toDouble() }
        val unit = widths.sum() / n
        val counts = IntArray(blocks.size) { max(1, (widths[it] / unit).roundToInt()) }
        val order = blocks.indices.sortedByDescending { widths[it] / counts[it] }
        var k = 0
        while (counts.sum() != n && k < 4 * n) {
            val j = order[k % order.size]
            if (counts.sum() > n) { if (counts[j] > 1) counts[j]-- } else counts[j]++
            k++
        }
        if (counts.sum() != n) return null
        // Each block's characters must come out about the same width (faint ink breaks into
        // uneven blocks that aren't groups).
        return if (blocks.indices.all { widths[it] / counts[it] in 0.6 * unit..1.5 * unit }) counts else null
    }

    private fun argmax(a: FloatArray, from: Int, n: Int): Int {
        var b = 0
        for (i in 1 until n) if (a[from + i] > a[from + b]) b = i
        return b
    }

    companion object {
        /** Character boxes from the ink rather than CTC spans (a switch for comparison runs). */
        @JvmStatic var REFINE_BOXES = System.getenv("LR_CTC_BOXES") == null
        /** Curved digit bands on tilted lines (Dec 6): off until the Digit Cropper score on all photos shows no loss (LR_CURVED_BAND=1 turns it on). */
        @JvmStatic var CURVED_BAND = System.getenv("LR_NO_CURVED_BAND") == null  // on since Dec 7 (PC pair: failed Digit Crops 177 -> 60, no label worse)
        const val HEIGHT = 48
        /** Stretched Line Read (Dec 18, off; LR_STRETCH_LINES=1; card test OnStretchedLineRead). */
        @JvmStatic var STRETCH = System.getenv("LR_STRETCH_LINES") != null
        const val STRETCH_FROM = 6.0
        const val WIDTH = 640
    }
}
