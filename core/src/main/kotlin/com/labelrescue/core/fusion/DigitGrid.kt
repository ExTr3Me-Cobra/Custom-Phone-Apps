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
        val (runs, pitch) = lineRuns(frame, grid, n, why) ?: return null
        if (runs.size != n) { why?.invoke("ink runs ${runs.size} not $n"); return null }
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

    /**
     * The learn step's Digit Crop boxes: [refineByInk] when the ink splits cleanly, else [alignByInk]
     * (the digits that do split show how the grid drifts), else [grid]; then [snapRows] puts each part
     * of the line on the printed digits' own top and bottom.
     */
    fun settle(frame: GrayImage, grid: List<IntRect>, why: ((String) -> Unit)? = null): List<IntRect> {
        val x = refineByInk(frame, grid, why = why)?.also { why?.invoke("digit grid moved onto the printed digits") }
            ?: alignByInk(frame, grid, why = why)?.also { why?.invoke("digit grid aligned on the clear printed digits") } ?: grid
        return snapRows(frame, x, why) ?: x
    }

    /**
     * The grid slid sideways, part by part, so its cuts land in the blank gaps between digits (owner, Dec 14:
     * a label with dead print-head lines came out with the second half of the line cut half a digit off).
     * The line is split into three parts (groups 1-2, 3-4, 5-6); each part tries shifts up to 0.6 of a
     * pitch and keeps the one whose box edges cross the least ink while its box centres keep the most.
     * Dead print-head columns ([dead], frame coordinates) and any blank column run narrower than a tenth of a
     * pitch with ink on both sides count as ink: they are cuts through a digit, not gaps between digits.
     * A part moves only on a clear gain; parts may differ by at most half a pitch, and positions take a
     * their part's shift. Null when nothing moved.
     */
    fun shiftByGaps(frame: GrayImage, grid: List<IntRect>, dead: List<com.labelrescue.core.image.DeadLines.Line> = emptyList(), why: ((String) -> Unit)? = null): List<IntRect>? {
        val n = grid.size
        if (n < 8) return null
        val pitch = (grid.last().centerX - grid.first().centerX) / (n - 1)
        if (pitch < 6) return null
        val ln = lineOf(grid)
        val half = (0.4 * ln.h).roundToInt().coerceAtLeast(2)
        val x0 = (grid.first().left - pitch).roundToInt().coerceAtLeast(0)
        val x1 = (grid.last().right + pitch).roundToInt().coerceAtMost(frame.width - 1)
        if (x1 - x0 < n * 4) return null
        val band = ArrayList<Int>()
        for (x in x0..x1) { val yc = ln.yAt(x); for (y in yc - half..yc + half) if (y in 0 until frame.height) band += frame[x, y] }
        val vals = band.toIntArray()
        if (vals.isEmpty() || (vals.max() - vals.min()) < 40) { why?.invoke("shift: low contrast"); return null }
        val t = com.labelrescue.core.image.Filters.otsu(vals)
        val prof = DoubleArray(x1 - x0 + 1) { j ->
            val x = x0 + j; val yc = ln.yAt(x)
            var c = 0; var a = 0
            for (y in yc - half..yc + half) if (y in 0 until frame.height) { a++; if (frame[x, y] <= t) c++ }
            if (a == 0) 0.0 else c.toDouble() / a
        }
        // Cuts through a digit: dead columns, and thin blank runs between inked columns, take their neighbours' ink.
        val fill = BooleanArray(prof.size) { j -> dead.isNotEmpty() && com.labelrescue.core.image.DeadLines.covers(dead, x0 + j, ln.yAt(x0 + j), 1.5) }
        val thin = maxOf(1, (0.1 * pitch).roundToInt())
        var j = 0
        while (j < prof.size) {
            if (prof[j] >= 0.05) { j++; continue }
            val s = j
            while (j < prof.size && prof[j] < 0.05) j++
            if (j - s <= thin && s > 0 && j < prof.size && prof[s - 1] >= 0.3 && prof[j] >= 0.3) for (k in s until j) fill[k] = true
        }
        val ink = prof.copyOf()
        for (k in ink.indices) if (fill[k]) {
            var l = k - 1; while (l >= 0 && fill[l]) l--
            var r = k + 1; while (r < ink.size && fill[r]) r++
            ink[k] = maxOf(if (l >= 0) prof[l] else 0.0, if (r < ink.size) prof[r] else 0.0)
        }
        fun mean(c: Double, w: Double): Double {
            val a = (c - w - x0).roundToInt().coerceIn(0, ink.size - 1); val b = (c + w - x0).roundToInt().coerceIn(0, ink.size - 1)
            var s = 0.0; for (k in a..b) s += ink[k]; return s / (b - a + 1)
        }
        val groupEnds = TrackingFormat.groups(n).runningFold(0) { a, b -> a + b }
        val cuts = listOf(0, groupEnds.getOrElse(2) { n / 3 }, groupEnds.getOrElse(4) { 2 * n / 3 }, n).map { it.coerceIn(0, n) }.distinct()
        val parts = cuts.zipWithNext().filter { it.second - it.first >= 2 }
        val ew = maxOf(1.0, 0.06 * pitch); val cw = maxOf(1.0, 0.15 * pitch)
        fun score(a: Int, b: Int, d: Double): Pair<Double, Double> {
            var e = 0.0; var c = 0.0
            for (i in a until b) { val g = grid[i]; e += mean(g.left + d, ew) + mean(g.right + d, ew); c += mean(g.centerX + d, cw) }
            return (e / (2 * (b - a))) to (c / (b - a))
        }
        val shifts = parts.map { (a, b) ->
            val (e0, c0) = score(a, b, 0.0)
            var best = 0.0; var bestS = c0 - 2 * e0; var bestE = e0
            var d = -0.6 * pitch
            while (d <= 0.6 * pitch) {
                val (e, c) = score(a, b, d); val sc = c - 2 * e
                if (sc > bestS) { bestS = sc; best = d; bestE = e }
                d += 0.5
            }
            if (bestS - (c0 - 2 * e0) > 0.08 && bestE < 0.7 * e0 && abs(best) >= 0.1 * pitch) best else 0.0
        }
        if (shifts.all { it == 0.0 }) return null
        if (shifts.zipWithNext().any { (p, q) -> abs(p - q) > 0.65 * pitch }) { why?.invoke("shift: parts disagree " + shifts.map { "%.0f".format(it) }); return null }
        // Parts end at group gaps, so each part moves as a block (a slip happens at a gap the fit misjudged).
        fun at(i: Int): Double = parts.indexOfFirst { (a, b) -> i in a until b }.let { k -> if (k < 0) 0.0 else shifts[k] }
        why?.invoke("digit grid slid onto the gaps between digits: " + shifts.joinToString(", ") { "%.0f px".format(it) })
        return grid.mapIndexed { i, g -> val d = at(i).roundToInt(); IntRect(g.left + d, g.top, g.right + d, g.bottom) }
    }

    /** The ink in a band along the grid's line, split into runs of inked columns (glyphs), and the grid's pitch. */
    private fun lineRuns(frame: GrayImage, grid: List<IntRect>, n: Int, why: ((String) -> Unit)?): Pair<List<IntArray>, Double>? {
        if (grid.size != n || n < 8) return null
        val pitch = (grid.last().centerX - grid.first().centerX) / (n - 1)
        if (pitch < 4) return null
        val ln = lineOf(grid)
        val half = (0.4 * ln.h).roundToInt().coerceAtLeast(2)
        val x0 = (grid.first().left - pitch).roundToInt().coerceAtLeast(0)
        val x1 = (grid.last().right + pitch).roundToInt().coerceAtMost(frame.width - 1)
        if (x1 - x0 < n * 2) return null
        val band = ArrayList<Int>()
        for (x in x0..x1) { val yc = ln.yAt(x); for (y in yc - half..yc + half) if (y in 0 until frame.height) band += frame[x, y] }
        if (band.isEmpty()) return null
        val vals = band.toIntArray()
        if ((vals.maxOrNull() ?: 0) - (vals.minOrNull() ?: 0) < 40) { why?.invoke("low contrast"); return null }
        val t = com.labelrescue.core.image.Filters.otsu(vals)
        val need = maxOf(1, (0.06 * (2 * half + 1)).roundToInt())
        val ink = BooleanArray(x1 - x0 + 1) { j ->
            val x = x0 + j; val yc = ln.yAt(x)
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
        return runs to pitch
    }

    /** The grid's line: centre y = my + k * (x - mx), digit height [h]. */
    private class Line(val mx: Double, val my: Double, val k: Double, val h: Double) {
        fun yAt(x: Int) = (my + k * (x - mx)).roundToInt()
    }

    private fun lineOf(grid: List<IntRect>): Line {
        val mx = grid.map { it.centerX }.average(); val my = grid.map { it.centerY }.average()
        val sxx = grid.sumOf { (it.centerX - mx) * (it.centerX - mx) }
        val k = if (sxx > 0) grid.sumOf { (it.centerX - mx) * (it.centerY - my) } / sxx else 0.0
        return Line(mx, my, k, grid.map { it.height }.sorted()[grid.size / 2] / 1.08)
    }

    /**
     * The grid moved onto the digits that print as clean single glyphs, when the line as a whole
     * doesn't split into exactly [n] (touching or broken print, a smudge, a missing digit): from the
     * middle of the line outward, each next glyph is looked for one grid step (scaled by the steps
     * already found, so a line shrinking toward its far end is followed) past the last one. Used only
     * when the glyphs found cover at least half the line, reach within 3 slots of both ends and sit on
     * a smooth curve; positions without a glyph take that curve. 20261211-0834: the first and last
     * digits, and those next to a group gap, were cut half a slot off on labels the clean split refused.
     */
    fun alignByInk(frame: GrayImage, grid: List<IntRect>, n: Int = grid.size, why: ((String) -> Unit)? = null): List<IntRect>? {
        val (runs, pitch) = lineRuns(frame, grid, n, why) ?: return null
        val single = runs.filter { val w = it[1] - it[0] + 1; w >= 0.15 * pitch && w <= 1.0 * pitch }.map { (it[0] + it[1]) / 2.0 }
        val need = maxOf(6, n / 2)
        if (single.size < need) { why?.invoke("align: ${single.size} single glyphs"); return null }
        val gx = grid.map { it.centerX }
        fun near(c: Double, tol: Double) = single.minByOrNull { abs(it - c) }?.takeIf { abs(it - c) <= tol }
        // The middle-most position with a glyph close to its grid box (the fit is best in the middle).
        val m = (0..3).flatMap { listOf(n / 2 + it, n / 2 - it) }.distinct().firstOrNull { near(gx[it], 0.35 * pitch) != null }
            ?: run { why?.invoke("align: no glyph near the middle"); return null }
        val start = near(gx[m], 0.35 * pitch)!!
        val hit = arrayOfNulls<Double>(n); hit[m] = start
        for (dir in intArrayOf(1, -1)) {
            var c = start; var s = 1.0; var lastHit = true; var i = m + dir
            while (i in 0 until n) {
                val step = gx[i] - gx[i - dir]
                val pred = c + s * step
                val g = near(pred, 0.3 * pitch * s)
                if (g != null) {
                    if (lastHit) s = (0.7 * s + 0.3 * ((g - c) / step)).coerceIn(0.75, 1.3)
                    hit[i] = g; c = g; lastHit = true
                } else { c = pred; lastHit = false }
                i += dir
            }
        }
        val idx = (0 until n).filter { hit[it] != null }
        if (idx.size < need || idx.first() > 3 || idx.last() < n - 4) { why?.invoke("align: glyphs at ${idx.size} positions, ${idx.first()}-${idx.last()}"); return null }
        val off = idx.map { hit[it]!! - gx[it] }
        val q = lsq(idx.map { doubleArrayOf(1.0, it.toDouble(), it.toDouble() * it) }, off) ?: return null
        fun curve(i: Int) = q[0] + q[1] * i + q[2] * i * i
        val worst = idx.indices.maxOf { abs(off[it] - curve(idx[it])) }
        if (worst > 0.25 * pitch || (0 until n).any { abs(curve(it)) > 2 * pitch }) { why?.invoke("align: glyphs not a smooth shift (worst %.1f px, pitch %.1f)".format(worst, pitch)); return null }
        val centers = (0 until n).map { hit[it] ?: (gx[it] + curve(it)) }
        val groupEnds = TrackingFormat.groups(n).runningFold(0) { a, b -> a + b }.drop(1).dropLast(1).map { it - 1 }.toSet()
        return (0 until n).map { i ->
            val local = when (i) { 0 -> centers[1] - centers[0]; n - 1 -> centers[n - 1] - centers[n - 2]
                else -> if (i - 1 in groupEnds) centers[i + 1] - centers[i] else if (i in groupEnds) centers[i] - centers[i - 1] else (centers[i + 1] - centers[i - 1]) / 2 }
            val cw = 0.95 * local.coerceIn(0.6 * pitch, 1.5 * pitch)
            IntRect((centers[i] - cw / 2).roundToInt(), grid[i].top, (centers[i] + cw / 2).roundToInt(), grid[i].bottom)
        }
    }

    /**
     * Each third of the line moved up or down onto the printed digits' own rows: the grid's height and
     * height come from the OCR boxes, which sit loose (20261211-0834: digit tops cut off on two labels).
     * In each third, the rows with ink in the digits' columns form one band around the line's centre
     * (a ruled line, inked across nearly every column, ends it); the boxes are centred on that band and
     * made tall enough for it. A band much shorter or taller than a digit keeps that third as it was.
     */
    fun snapRows(frame: GrayImage, grid: List<IntRect>, why: ((String) -> Unit)? = null): List<IntRect>? {
        val n = grid.size
        if (n < 8) return null
        val ln = lineOf(grid)
        val h = ln.h
        if (h < 6) return null
        val out = grid.toMutableList()
        var moved = 0
        for (part in 0 until 3) {
            val ids = (part * n / 3 until (part + 1) * n / 3)
            val xa = grid[ids.first].left.coerceAtLeast(0); val xb = grid[ids.last].right.coerceAtMost(frame.width - 1)
            if (xb - xa < 4) continue
            val reach = h.roundToInt()
            val vals = ArrayList<Int>()
            for (x in xa..xb step 2) for (dy in -reach..reach) { val y = ln.yAt(x) + dy; if (y in 0 until frame.height) vals += frame[x, y] }
            if (vals.size < 20) continue
            val arr = vals.toIntArray()
            if ((arr.maxOrNull() ?: 0) - (arr.minOrNull() ?: 0) < 40) continue
            val t = com.labelrescue.core.image.Filters.otsu(arr)
            val cols = (xb - xa) / 2 + 1
            val frac = DoubleArray(2 * reach + 1) { k ->
                val dy = k - reach; var c = 0
                for (x in xa..xb step 2) { val y = ln.yAt(x) + dy; if (y in 0 until frame.height && frame[x, y] <= t) c++ }
                c.toDouble() / cols
            }
            fun inBand(k: Int) = frac[k] >= 0.04 && frac[k] <= 0.85
            val c0 = (0..(0.3 * h).roundToInt()).flatMap { listOf(reach + it, reach - it) }.firstOrNull { it in frac.indices && inBand(it) } ?: continue
            var a = c0; while (a - 1 >= 0 && inBand(a - 1)) a--
            var b = c0; while (b + 1 < frac.size && inBand(b + 1)) b++
            val bh = b - a + 1
            if (bh < 0.7 * h || bh > 1.35 * h) { why?.invoke("rows: part $part band $bh px for digits %.0f px".format(h)); continue }
            val mid = (a + b) / 2.0 - reach
            val half = maxOf(bh * 1.08, 1.08 * h) / 2
            for (i in ids) {
                val cy = ln.yAt(grid[i].centerX.roundToInt()) + mid
                out[i] = IntRect(grid[i].left, (cy - half).roundToInt(), grid[i].right, (cy + half).roundToInt())
            }
            if (abs(mid) >= 0.08 * h) moved++
        }
        if (moved > 0) why?.invoke("rows: $moved third(s) moved onto the digits")
        return out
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

    /** A cell's ink contrast: grey levels between its paper (95th percentile) and its darkest ink (5th), middle 80% of its width. */
    fun inkContrast(img: GrayImage, b: IntRect): Int {
        val x0 = maxOf(0, b.left + b.width / 10); val x1 = minOf(img.width, b.right - b.width / 10)
        val y0 = maxOf(0, b.top); val y1 = minOf(img.height, b.bottom)
        if (x1 - x0 < 2 || y1 - y0 < 4) return 0
        val v = IntArray((x1 - x0) * (y1 - y0)) { img[x0 + it % (x1 - x0), y0 + it / (x1 - x0)] }
        v.sort()
        return v[(v.size * 0.95).toInt()] - v[(v.size * 0.05).toInt()]
    }

    /**
     * Grid cells with no digit left in them (owner, Dec 14: a white band or worn print erased the digit; the grid still
     * knows where it was). A cell is blank when its ink contrast is under [BLANK_SHARE] of the line's median cell and
     * under [BLANK_MAX] grey levels. Blank cells are shown crossed out, never read by the digit model, never saved.
     */
    fun blankCells(img: GrayImage, cells: List<IntRect?>): Set<Int> {
        val c = cells.map { b -> b?.let { inkContrast(img, it) } }
        val med = c.filterNotNull().sorted().let { if (it.isEmpty()) return emptySet() else it[it.size / 2] }
        return c.indices.filter { i -> c[i]?.let { it < BLANK_SHARE * med && it < BLANK_MAX } == true }.toSet()
    }
    const val BLANK_SHARE = 0.25
    const val BLANK_MAX = 30
    /** Blank cells crossed out and given no digit-model vote (LR_NO_BLANK=1 = off). */
    @JvmStatic var BLANK_CELLS = System.getenv("LR_NO_BLANK") == null
}
