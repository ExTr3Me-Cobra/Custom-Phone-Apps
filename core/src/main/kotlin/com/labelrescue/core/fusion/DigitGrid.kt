package com.labelrescue.core.fusion

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.usps.TrackingFormat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Where every printed digit sits, from the label's own digit grid: a tracking number is printed
 * at a fixed pitch, with a fixed extra gap between groups of four, the same along the whole line
 * on a given label. The pitch, the group gap, the line's height and tilt are fitted to the digits
 * read clearly; every position's box then comes from the fit, faded or missing digits included.
 * Far steadier than each digit's own OCR box (PaddleOCR's character boxes are rough).
 */
object DigitGrid {
    /**
     * Boxes for all [n] positions, or null when there aren't enough clear digits to fit (at least
     * 5, across two groups). [boxes]: each position's OCR box (frame pixels); [anchor]: positions
     * read clearly enough to trust their box. With [frame], anchor boxes are first snapped to
     * their glyph's ink.
     */
    /**
     * The grid's usual shape, measured on labels with known numbers (17 labels, phone photos and
     * the redacted batch): the gap between groups is about half a digit pitch, and a digit's
     * pitch about 0.72 of its height (0.68-0.80 on most labels).
     */
    const val GAP_PER_PITCH = 0.5
    const val PITCH_PER_HEIGHT = 0.72

    /**
     * Boxes for all [n] positions, or null when there aren't enough clear digits. With 5 or more
     * across two groups the label's own pitch and group gap are fitted; with 2 to 4, or when that
     * fit is implausible, the gap is taken as [GAP_PER_PITCH] and the pitch must roughly agree with
     * the digits' height (loosely: a ruled line touching the digits makes them look taller). [boxes]: each position's OCR box (frame pixels); [anchor]:
     * positions read clearly enough to trust their box. With [frame], anchor boxes are first
     * snapped to their glyph's ink.
     */
    fun fit(frame: GrayImage?, n: Int, boxes: List<IntRect?>, why: ((String) -> Unit)? = null, anchor: (Int) -> Boolean): List<IntRect>? {
        if (n < 8 || boxes.size < n) { why?.invoke("${boxes.size} boxes for $n positions"); return null }
        val groupOf = IntArray(n).also { g -> var i = 0; for ((gi, len) in TrackingFormat.groups(n).withIndex()) repeat(len) { if (i < n) g[i++] = gi } }
        val snapped = (0 until n).map { i ->
            val b = boxes[i]?.takeIf { !it.isEmpty && anchor(i) } ?: return@map null
            (frame?.let { com.labelrescue.core.ml.CharCrop.glyphAt(it, b) } ?: b)
        }
        var use = (0 until n).filter { snapped[it] != null }
        if (use.size < 2) { why?.invoke("only ${use.size} clear digits with boxes"); return null }
        val free = use.size >= 5 && use.map { groupOf[it] }.distinct().size >= 2
        return solve(n, groupOf, snapped, use, free, why) ?: if (free) solve(n, groupOf, snapped, use, false, why) else null
    }

    /** One fit: the label's own pitch and gap ([free]), or the learned shape. */
    private fun solve(n: Int, groupOf: IntArray, snapped: List<IntRect?>, use0: List<Int>, free: Boolean, why: ((String) -> Unit)?): List<IntRect>? {
        var use = use0
        fun heightOf(idx: List<Int>) = idx.map { snapped[it]!!.height }.sorted().let { it[it.size / 2].toDouble() }
        var fx: DoubleArray? = null; var fy: DoubleArray? = null
        // Fit, drop the anchors far off the line (a box on the neighbour), fit again.
        repeat(3) {
            val xs = use.map { snapped[it]!!.centerX }; val ys = use.map { (snapped[it]!!.top + snapped[it]!!.bottom) / 2.0 }
            fx = if (free) {
                // Enough clear digits: this label's own pitch and gap (it varies, 0.4-0.8 of a
                // pitch: a pull toward the usual gap made the faded test labels worse).
                lsq(use.map { doubleArrayOf(1.0, it.toDouble(), groupOf[it].toDouble()) }, xs)
            } else {
                // x = a + pitch * (i + gap per pitch * group).
                lsq(use.map { doubleArrayOf(1.0, it + GAP_PER_PITCH * groupOf[it]) }, xs)?.let { doubleArrayOf(it[0], it[1], GAP_PER_PITCH * it[1]) }
            } ?: return null
            fy = if (use.size >= 3) lsq(use.map { doubleArrayOf(1.0, it.toDouble()) }, ys) else doubleArrayOf(ys.average(), 0.0)
            if (fy == null) return null
            val pitch = fx!![1]
            val keep = use.filter { i -> abs(fx!![0] + pitch * i + fx!![2] * groupOf[i] - snapped[i]!!.centerX) < 0.3 * abs(pitch) }
            if (keep.size == use.size || keep.size < (if (free) 5 else 2)) return@repeat
            use = keep
        }
        val a = fx ?: return null; val b = fy ?: return null
        val h = heightOf(use)
        val pitch = a[1]
        // A plausible print: the pitch about what the digits' height says, the group gap sane.
        val ratio = pitch / h
        if (free && (ratio < 0.3 || ratio > 1.5) || !free && (ratio < 0.35 || ratio > 1.1) || a[2] < -0.2 * pitch || a[2] > 2.5 * pitch) {
            why?.invoke("implausible fit: pitch %.1f px, height %.1f px, gap %.1f px, %d anchors%s".format(pitch, h, a[2], use.size, if (free) "" else " (learned shape)"))
            return null
        }
        val cw = 0.95 * pitch; val ch = 1.08 * h
        return (0 until n).map { i ->
            val cx = a[0] + pitch * i + a[2] * groupOf[i]; val cy = b[0] + b[1] * i
            IntRect((cx - cw / 2).roundToInt(), (cy - ch / 2).roundToInt(), (cx + cw / 2).roundToInt(), (cy + ch / 2).roundToInt())
        }
    }

    /** Least squares: coefficients for rows [a] against [y], or null if degenerate. */
    private fun lsq(a: List<DoubleArray>, y: List<Double>): DoubleArray? {
        val k = a[0].size
        val m = Array(k) { DoubleArray(k + 1) }
        for ((r, row) in a.withIndex()) for (i in 0 until k) { for (j in 0 until k) m[i][j] += row[i] * row[j]; m[i][k] += row[i] * y[r] }
        for (i in 0 until k) m[i][i] += 1e-6
        for (c in 0 until k) {
            val p = (c until k).maxBy { abs(m[it][c]) }
            if (abs(m[p][c]) < 1e-9) return null
            val t = m[c]; m[c] = m[p]; m[p] = t
            for (r in 0 until k) if (r != c) { val f = m[r][c] / m[c][c]; for (j in c..k) m[r][j] -= f * m[c][j] }
        }
        return DoubleArray(k) { m[it][k] / m[it][it] }
    }
}
