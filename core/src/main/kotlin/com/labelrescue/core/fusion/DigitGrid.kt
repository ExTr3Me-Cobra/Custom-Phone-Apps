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

    /**
     * The grid moved onto the printed digits themselves, or null to keep [grid]. A straight grid
     * assumes one pitch along the whole line, but a label photographed at an angle or curved over a
     * package prints smaller toward the far end (20261207-103733: 22.5 px pitch at the left, 17.5 at
     * the right), and the right end lands a whole digit off. Here the ink in a band along the grid's
     * line is split into glyphs at the blank columns between them; the result is used only when it
     * finds exactly [n] glyphs, every gap between groups wider than every gap inside a group, and
     * each glyph within a pitch of its grid box. Anything else (touching or broken print, smudges,
     * a missing digit) keeps the grid.
     */
    fun refineByInk(frame: GrayImage, grid: List<IntRect>, n: Int = grid.size, why: ((String) -> Unit)? = null): List<IntRect>? {
        if (grid.size != n || n < 8) return null
        val pitch = (grid.last().centerX - grid.first().centerX) / (n - 1)
        if (pitch < 4) return null
        val h = grid.map { it.height }.sorted()[n / 2] / 1.08
        // The line's centre: y = c + k * x through the grid boxes.
        val mx = grid.map { it.centerX }.average(); val my = grid.map { it.centerY }.average()
        val sxx = grid.sumOf { (it.centerX - mx) * (it.centerX - mx) }
        val k = if (sxx > 0) grid.sumOf { (it.centerX - mx) * (it.centerY - my) } / sxx else 0.0
        val half = (0.4 * h).roundToInt().coerceAtLeast(2)
        val x0 = (grid.first().left - pitch).roundToInt().coerceAtLeast(0)
        val x1 = (grid.last().right + pitch).roundToInt().coerceAtMost(frame.width - 1)
        if (x1 - x0 < n * 2) return null
        fun yAt(x: Int) = (my + k * (x - mx)).roundToInt()
        val band = ArrayList<Int>()
        for (x in x0..x1) { val yc = yAt(x); for (y in yc - half..yc + half) if (y in 0 until frame.height) band += frame[x, y] }
        if (band.isEmpty()) return null
        val vals = band.toIntArray()
        if ((vals.maxOrNull() ?: 0) - (vals.minOrNull() ?: 0) < 40) { why?.invoke("low contrast"); return null }
        val t = com.labelrescue.core.image.Filters.otsu(vals)
        val need = maxOf(1, (0.06 * (2 * half + 1)).roundToInt())
        val ink = BooleanArray(x1 - x0 + 1) { j ->
            val x = x0 + j; val yc = yAt(x)
            var c = 0
            for (y in yc - half..yc + half) if (y in 0 until frame.height && frame[x, y] <= t) c++
            c >= need
        }
        // Runs of ink columns = glyphs.
        val runs = ArrayList<IntArray>()
        var j = 0
        while (j < ink.size) {
            if (!ink[j]) { j++; continue }
            val s = j
            while (j < ink.size && ink[j]) j++
            runs += intArrayOf(x0 + s, x0 + j - 1)
        }
        // Specks far narrower than a digit stroke run are not glyphs.
        runs.removeAll { it[1] - it[0] + 1 < maxOf(1.0, 0.08 * pitch) }
        if (runs.size != n) { why?.invoke("ink runs ${runs.size} not $n (t=$t)"); return null }
        val groupEnds = TrackingFormat.groups(n).runningFold(0) { a, b -> a + b }.drop(1).dropLast(1).map { it - 1 }.toSet()
        val gaps = (0 until n - 1).map { runs[it + 1][0] - runs[it][1] }
        val between = gaps.filterIndexed { i, _ -> i in groupEnds }
        val within = gaps.filterIndexed { i, _ -> i !in groupEnds }
        if (between.isEmpty() || within.isEmpty() || between.min() <= within.max()) { why?.invoke("group gaps unclear $gaps"); return null }
        val centers = runs.map { (it[0] + it[1]) / 2.0 }
        // The grid may drift (a label in perspective: up to ~1.5 slots at one end), but smoothly; a
        // skipped or doubled glyph shows as a jump of a whole pitch against a smooth curve.
        val off = (0 until n).map { centers[it] - grid[it].centerX }
        val q = lsq((0 until n).map { doubleArrayOf(1.0, it.toDouble(), it.toDouble() * it) }, off)
        val worst = if (q == null) Double.MAX_VALUE else (0 until n).maxOf { abs(off[it] - (q[0] + q[1] * it + q[2] * it * it)) }
        if (off.any { abs(it) > 2 * pitch } || worst > 0.25 * pitch) {
            why?.invoke("ink not a smooth shift of the grid: " + off.map { "%.0f".format(it) } + " pitch %.1f".format(pitch)); return null
        }
        return (0 until n).map { i ->
            val local = when (i) { 0 -> centers[1] - centers[0]; n - 1 -> centers[n - 1] - centers[n - 2]
                else -> if (i - 1 in groupEnds) centers[i + 1] - centers[i] else if (i in groupEnds) centers[i] - centers[i - 1] else (centers[i + 1] - centers[i - 1]) / 2 }
            val cw = 0.95 * local.coerceIn(0.6 * pitch, 1.5 * pitch)
            IntRect((centers[i] - cw / 2).roundToInt(), grid[i].top, (centers[i] + cw / 2).roundToInt(), grid[i].bottom)
        }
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
