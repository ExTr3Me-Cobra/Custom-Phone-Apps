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
        val w = (img.width * h.toDouble() / img.height).roundToInt().coerceIn(16, WIDTH)
        val small = img.scaled(w, h)
        // Padding is 0 in normalized space (mid-gray), as in PaddleOCR's own preprocessing;
        // white padding makes the recognizer hallucinate letters at the ends.
        val nhwc = FloatArray(h * WIDTH * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val v = ((small[x, y]) / 255f - 0.5f) / 0.5f
            val o = (y * WIDTH + x) * 3
            nhwc[o] = v; nhwc[o + 1] = v; nhwc[o + 2] = v
        }
        val all = try { net.run(nhwc) } catch (e: Exception) { return OcrPage(emptyList()) }
        // Only the timesteps over the real image (the rest is padding).
        val probs = all.copyOf(minOf(all.size, kotlin.math.ceil(all.size * w.toDouble() / WIDTH).toInt() + 1)).filterNotNull().toTypedArray()
        val T = probs.size
        if (T == 0) return OcrPage(emptyList())
        // Timestep → x in the original image.
        val step = img.width.toDouble() / (all.size * w.toDouble() / WIDTH)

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
        while (t < T) {
            val k = argmax(probs[t])
            var end = t
            while (end + 1 < T && argmax(probs[end + 1]) == k) end++
            if (k != 0) {
                val c = chars[k]
                if (c == " " || c == "　") flush()
                else if (c.isNotEmpty()) {
                    // The timestep where this character is most certain carries its alternatives.
                    var peak = t
                    for (u in t..end) if (probs[u][k] > probs[peak][k]) peak = u
                    val alts = HashMap<Char, Float>()
                    var sum = 0f
                    for ((ci, ch) in altClasses) { val p = probs[peak][ci]; if (p > 0.002f) { alts[ch] = (alts[ch] ?: 0f) + p; sum += p } }
                    val x0 = (t * step).roundToInt(); val x1 = max(x0 + 1, ((end + 1) * step).roundToInt())
                    val cx = (x0 + x1) / 2
                    val half = max((x1 - x0) / 2, (img.height * 0.22).roundToInt())
                    val box = IntRect(max(0, cx - half), top, min(img.width, cx + half), bottom)
                    syms += OcrSymbol(c, probs[peak][k], box, alts.takeIf { sum > 0.05f }?.mapValues { it.value / sum })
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
        val refined = arrayOfNulls<Double>(elements.size)
        for ((ei, e) in elements.withIndex()) {
            val n = e.symbols.size
            val (l0, r0) = spans[ei]
            if (n == 0 || r0 <= l0) continue
            val pitch = (r0 - l0).toDouble() / n
            // Text rows: the longest run of rows with some ink but not solid (a ruled bar under or
            // over the number is solid ink across the line).
            val (top, bottom) = lineRows
            // Ink columns within those rows only.
            val minInk = max(1, (bottom - top + 1) / 12)
            fun inkAt(x: Int): Boolean { var c = 0; for (y in top..bottom) if (img[x, y] < thr) c++; return c >= minInk }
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
                    for (i in 0 until counts[k]) boxes += IntRect(left + (bl[0] + i * bw).roundToInt(), top, left + (bl[0] + (i + 1) * bw).roundToInt(), bottom + 1)
                }
            } else {
                val cw = span.toDouble() / n
                for (i in 0 until n) boxes += IntRect((left + i * cw).roundToInt(), top, (left + (i + 1) * cw).roundToInt(), bottom + 1)
            }
            val syms = e.symbols.mapIndexed { i, sy -> OcrSymbol(sy.text, sy.confidence, boxes[i], sy.alternatives) }
            elements[ei] = OcrElement(e.text, e.confidence, IntRect(left, top, right + 1, bottom + 1), syms)
            refined[ei] = span.toDouble() / n
        }
        // Faded words (too little ink for their edges): the clear words' character pitch, centred
        // where the recognizer read them.
        val good = refined.filterNotNull().sorted()
        if (good.isEmpty()) return
        val linePitch = good[good.size / 2]
        for ((ei, e) in elements.withIndex()) {
            val n = e.symbols.size
            val (l0, r0) = spans[ei]
            if (n == 0) continue
            val inkPitch = refined[ei]
            if (inkPitch != null && inkPitch > 0.7 * linePitch) continue
            val cx = (l0 + r0) / 2.0
            val x0 = cx - n * linePitch / 2
            val (top, bottom) = lineRows
            val syms = e.symbols.mapIndexed { i, sy -> OcrSymbol(sy.text, sy.confidence, IntRect(max(0, (x0 + i * linePitch).roundToInt()), top, min(w, (x0 + (i + 1) * linePitch).roundToInt()), bottom + 1), sy.alternatives) }
            elements[ei] = OcrElement(e.text, e.confidence, IntRect(max(0, x0.roundToInt()), top, min(w, (x0 + n * linePitch).roundToInt()), bottom + 1), syms)
        }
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

    private fun argmax(a: FloatArray): Int {
        var b = 0
        for (i in 1 until a.size) if (a[i] > a[b]) b = i
        return b
    }

    companion object {
        /** Character boxes from the ink rather than CTC spans (a switch for comparison runs). */
        @JvmStatic var REFINE_BOXES = System.getenv("LR_CTC_BOXES") == null
        const val HEIGHT = 48
        const val WIDTH = 640
    }
}
