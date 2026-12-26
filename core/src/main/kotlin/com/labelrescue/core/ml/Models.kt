package com.labelrescue.core.ml

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Runs one input (HWC floats, h×w×channels) through a network: LiteRT on Android, [RefNet] on the JVM. */
fun interface NetRunner {
    fun run(input: FloatArray, h: Int, w: Int): FloatArray
}

/** The optional on-device models. Null = not used (missing, or dropped by the benchmark). */
data class Models(
    val digits: DigitModel? = null,
    val restore: RestoreModel? = null,
    val regions: RegionModel? = null,
) {
    val names: List<String> get() = listOfNotNull(digits?.let { "digits" }, restore?.let { "restore" }, regions?.let { "regions" })

    companion object {
        val NONE = Models()
        const val DIGITS = "digit_classifier"
        /** Digit Reader Team: the other seeds of [DIGITS], used when their files are there. */
        val DIGIT_TEAM = listOf("digit_classifier_b", "digit_classifier_c")
        const val RESTORE = "restore"
        const val REGIONS = "region_detector"
    }
}

/**
 * Character crops for the digit classifier, identical in training (mltools) and inference:
 * a square around the character, ink = 1.0, contrast stretched, [SIZE]×[SIZE].
 *
 * OCR boxes are often off by half a character or span a whole group, so the box is first
 * [refine]d to the actual glyph nearest its center (gaps between characters in the column
 * profile), and whatever of the neighbors still falls in the square is blanked: one digit per crop.
 */
object CharCrop {
    const val SIZE = 32

    fun square(box: IntRect): IntRect {
        val side = max(box.height * 1.25, box.width * 1.25).roundToInt().coerceAtLeast(4)
        val cx = box.centerX; val cy = box.centerY
        return IntRect((cx - side / 2.0).roundToInt(), (cy - side / 2.0).roundToInt(), (cx + side / 2.0).roundToInt(), (cy + side / 2.0).roundToInt())
    }

    /**
     * The glyph nearest the middle of [box]: in a strip around the box (a bit taller, two and a
     * half heights wide), dark columns form runs separated by the gaps between characters; the run
     * at (or nearest) the box's center is the character. [box] itself if nothing clear is found.
     */
    /** Box-Led Cut (Dec 19; LR_NO_BOX_LED=1 off). */
    @JvmStatic var BOX_LED = System.getenv("LR_NO_BOX_LED") == null
    /** How far (share of the box width) a fused piece must reach past the box before Box-Led Cut takes the box's sides. */
    @JvmStatic var SPLIT_SIDE = System.getenv("LR_NO_SPLIT_SIDE") == null
    /** Ruled Line Blank (Dec 22; LR_NO_RULE_BLANK=1 off). */
    @JvmStatic var RULE_BLANK = System.getenv("LR_NO_RULE_BLANK") == null
    /** Thin Ruled Line Blank (Dec 23; `LR_NO_THIN_RULE=1` off; card test OffThinRuleBlank): a faint or thin ruled line in the Digit Crop's margin counts too. */
    @JvmStatic var THIN_RULE = System.getenv("LR_NO_THIN_RULE") == null
    /**
     * Neighbour Gap Sides (Dec 24; `LR_NO_GAP_SIDE=1` off; card test OffNeighbourGapSides): on tight print the next digit stands
     * a pixel or two from this one, and the Digit Crop's small side margin (or the glyph's last column) took in a sliver of it.
     */
    @JvmStatic var GAP_SIDE = System.getenv("LR_NO_GAP_SIDE") == null
    /**
     * Damaged Digit Keeps Its Box (Dec 26; OFF until its check passes: `LR_KEEP_BOX=1` on; card test OnDamagedDigitKeepsBox). On a number line
     * whose other digits stand whole beside it, a digit that is half gone was cut wrongly twice over (owner's test label,
     * export 20261226-1058): (a) with only a scrap of ink left in its box, the nearest glyph was taken instead, and that was
     * the whole neighbour digit (the Digit Crop of a wiped 5 showed the 3 next to it, and the Digit Reader said "3" at 79%);
     * (b) a piece of a digit was blown up to fill the Digit Crop, because the "box much taller than the digits" rule took
     * the piece's own height for the line's. With a whole-height glyph next door the box is digit-sized: a glyph is only
     * taken when its middle lies inside the box, and what is left of the digit is shown at its true size and place.
     */
    @JvmStatic var KEEP_BOX = System.getenv("LR_KEEP_BOX") != null
    /**
     * The box holds ink of its own beside [g] (the scrap left of a damaged digit): at least 15% of its columns outside [g]'s
     * span are inked. A box that is merely a little off its digit holds none, and the nearest glyph is then its digit.
     */
    private fun ownInk(img: GrayImage, box: IntRect, g: IntRect?): Boolean {
        val h = box.height
        val x0 = max(0, box.left - h); val x1 = min(img.width, box.right + h)
        val y0 = max(0, box.top); val y1 = min(img.height, box.bottom)
        if (x1 - x0 < 4 || y1 - y0 < 4) return false
        val v = IntArray((x1 - x0) * (y1 - y0)) { img[x0 + it % (x1 - x0), y0 + it / (x1 - x0)] }.sortedArray()
        val lo = v[(v.size * 0.05).toInt()]; val hi = v[(v.size * 0.95).toInt()]
        if (hi - lo < 30) return false
        val t = lo + (hi - lo) * 0.45
        val need = max(2, (0.06 * h).roundToInt())
        var n = 0
        for (x in max(x0, box.left) until min(x1, box.right)) {
            if (g != null && x >= g.left - 1 && x < g.right + 1) continue
            var c = 0; for (y in y0 until y1) if (img[x, y] < t) c++
            if (c >= need) n++
        }
        return n >= 0.15 * box.width
    }

    /**
     * The nearest whole digit standing beside [box] (its middle outside the box, not overlapping [except]), when the line's
     * other glyphs agree on a height: the true top and bottom of the digits there. Null when there is none.
     */
    private fun wholeNeighbour(img: GrayImage, box: IntRect, except: IntRect?): IntRect? {
        val others = glyphs(img, box).filter { (it.centerX < box.left || it.centerX >= box.right) && (except == null || it.right <= except.left || it.left >= except.right) }
        if (others.isEmpty()) return null
        val med = others.map { it.height }.sorted()[others.size / 2]
        if (med < 0.45 * box.height || med > 1.25 * box.height) return null
        return others.filter { it.height >= 0.9 * med && it.height <= 1.1 * med }.minByOrNull { kotlin.math.abs(it.centerX - box.centerX) }
    }
    /** Box-Led Top And Bottom (Dec 22; LR_NO_BOX_TB=1 off). */
    @JvmStatic var BOX_TB = System.getenv("LR_NO_BOX_TB") == null
    @JvmStatic var BOX_LED_PAST = System.getenv("LR_BOX_LED_PAST")?.toDoubleOrNull() ?: 0.15

    fun refine(img: GrayImage, box: IntRect): IntRect = glyphAt(img, box) ?: box

    /** The glyph [refine] finds, or null if none is clear. */
    fun glyphAt(img: GrayImage, box: IntRect): IntRect? {
        val gs = glyphs(img, box)
        if (gs.isEmpty()) return null
        val c = box.centerX
        val h = box.height
        // The glyph under the center; if the center falls in a gap, the one whose middle is nearest.
        val g = gs.firstOrNull { c >= it.left && c < it.right } ?: gs.minBy { kotlin.math.abs(c - it.centerX) }
        val dist = if (c >= g.left && c < g.right) 0.0 else minOf(kotlin.math.abs(c - g.left), kotlin.math.abs(c - g.right))
        // A thin "1" is about 0.15 heights wide; wider than 0.95 means neighbors touch.
        if (dist > 0.45 * h || g.width < 0.1 * h || g.width > 0.95 * h) return null
        // Damaged Digit Keeps Its Box: a whole glyph whose middle lies outside the box is the neighbour digit.
        if (KEEP_BOX && dist > 0.0 && (g.centerX < box.left || g.centerX >= box.right) && g.height >= 0.8 * h && ownInk(img, box, g)) return null
        return g
    }

    /** Every glyph (run of inked columns, with its ink's top and bottom) in the strip around [box]. */
    fun glyphs(img: GrayImage, box: IntRect): List<IntRect> {
        val h = box.height
        if (h < 6) return emptyList()
        val cx = box.centerX
        val x0 = max(0, (cx - 1.25 * h).roundToInt()); val x1 = min(img.width, (cx + 1.25 * h).roundToInt())
        val y0 = max(0, (box.top - 0.1 * h).roundToInt()); val y1 = min(img.height, (box.bottom + 0.1 * h).roundToInt())
        val sw = x1 - x0; val sh = y1 - y0
        if (sw < 4 || sh < 4) return emptyList()
        val v = IntArray(sw * sh) { img[x0 + it % sw, y0 + it / sw] }
        val sorted = v.sortedArray()
        val lo = sorted[(v.size * 0.05).toInt()]; val hi = sorted[(v.size * 0.95).toInt()]
        if (hi - lo < 30) return emptyList()
        // Strokes are dark; the gaps between characters, even blurred, are closer to the paper.
        val t = lo + (hi - lo) * 0.45
        // A ruled line touching the digits (above or below the number on many labels) is ink in
        // every column: its rows are left out, or the whole strip reads as one glyph twice too tall.
        val rule = BooleanArray(sh) { y -> var c = 0; for (x in 0 until sw) if (v[y * sw + x] < t) c++; c > 0.7 * sw }
        // Box-Led Top And Bottom (Dec 22): on heavy bold print the feet of the digits ink a row nearly all the way across and
        // were taken for a ruled line (photo 20261218-171815: Digit Crops lost their bottom third). A run of such rows inside
        // the box with more ink right beyond it (the digits' rounded ends) is part of the digits; a ruled line has paper or the
        // strip's end beyond it.
        if (BOX_TB) {
            val rowN = IntArray(sh) { y -> var c = 0; for (x in 0 until sw) if (v[y * sw + x] < t) c++; c }
            val bt = box.top - y0; val bb = box.bottom - y0
            var y = 0
            while (y < sh) {
                if (!rule[y]) { y++; continue }
                var e = y; while (e + 1 < sh && rule[e + 1]) e++
                val lower = (y + e) / 2 >= (bt + bb) / 2
                val o = if (lower) e + 2 else y - 2
                val inside = y >= bt && e < bb
                if (inside && o in 0 until sh && rowN[o] >= 0.15 * sw) for (k in y..e) rule[k] = false
                y = e + 1
            }
        }
        val colInk = IntArray(sw)
        for (y in 0 until sh) if (!rule[y]) for (x in 0 until sw) if (v[y * sw + x] < t) colInk[x]++
        val minInk = max(1, (0.06 * sh).roundToInt())
        // Gaps narrower than a hairline (a broken stroke) don't split a glyph.
        val maxGap = (0.035 * h).toInt()
        val out = ArrayList<IntRect>()
        var x = 0
        while (x < sw) {
            if (colInk[x] < minInk) { x++; continue }
            var end = x; var gap = 0; var k = x
            while (k < sw) {
                if (colInk[k] >= minInk) { end = k; gap = 0 } else if (++gap > maxGap) break
                k++
            }
            // Touching characters (bold print, blur) form one run wider than a digit: split it into
            // digit-wide pieces (digits are about 0.6 heights wide).
            val rw = end + 1 - x
            val pieces = if (rw > 0.95 * h) max(2, (rw / (0.62 * h)).roundToInt()) else 1
            for (p in 0 until pieces) {
                val a0 = x + rw * p / pieces; val a1 = x + rw * (p + 1) / pieces
                val rowInk = BooleanArray(sh) { y -> !rule[y] && (a0 until a1).any { xx -> v[y * sw + xx] < t } }
                val (top, bottom) = mainBand(rowInk, box.top - y0, box.bottom - y0, h)
                val gh = bottom - top + 1
                // Too short for a character (an underline, a speck): skip.
                if (bottom >= 0 && gh >= 0.45 * h) {
                    val (gt, gb) = if (gh > 1.3 * h) box.top to box.bottom else (y0 + top) to (y0 + bottom + 1)
                    out += IntRect(x0 + a0, gt, x0 + a1, gb)
                }
            }
            x = end + 1
        }
        return joinSplit(out, h)
    }

    /**
     * First and last inked row of the glyph, leaving out a thin band split off above or below by
     * clear paper: a ruled line under or over the number that, on a tilted label, isn't straight
     * enough across the strip to be caught as a rule. (-1, -1 when nothing is inked.)
     */
    private fun mainBand(ink: BooleanArray, boxTop: Int = 0, boxBottom: Int = ink.size, h: Int = 0): Pair<Int, Int> {
        val bands = ArrayList<IntArray>()
        for (y in ink.indices) if (ink[y]) { if (bands.isNotEmpty() && bands.last()[1] == y - 1) bands.last()[1] = y else bands += intArrayOf(y, y) }
        if (bands.isEmpty()) return ink.size to -1
        val tall = bands.maxBy { it[1] - it[0] }
        val th = tall[1] - tall[0] + 1
        // Bands close to the tallest (a broken stroke's pieces) stay; a short band across a wide gap goes.
        val keep = bands.filter { b ->
            val bh = b[1] - b[0] + 1
            val gap = if (b[0] > tall[1]) b[0] - tall[1] - 1 else if (b[1] < tall[0]) tall[0] - b[1] - 1 else 0
            // Box-Led Top And Bottom (Dec 22): the Digit Locator's box leads top and bottom too. A band of ink parted from the digit by
            // clear paper that lies outside the box (starting within 2% of the box's edge), or runs out of the strip from the
            // box's last 8%, is the top of a heavy ruled bar on a tilted label (export 20261221-1911: Digit Crops reached down
            // to the bar, the digit came out small), never a piece of a broken stroke.
            val outside = BOX_TB && h > 0 && b !== tall && gap >= 1 && (
                (b[0] > tall[1] && (b[0] >= boxBottom - 0.02 * h || (b[1] == ink.size - 1 && b[0] >= boxBottom - 0.08 * h))) ||
                (b[1] < tall[0] && (b[1] < boxTop + 0.02 * h || (b[0] == 0 && b[1] < boxTop + 0.08 * h))))
            !outside && (b === tall || bh >= 0.35 * th || gap < 0.25 * th)
        }
        // Only a band at the top or bottom edge can be dropped: keep everything between the kept extremes.
        return keep.minOf { it[0] } to keep.maxOf { it[1] }
    }

    /**
     * A dead print-head line through a digit splits it into two runs that look like two narrow
     * characters. Rejoin neighbours across a thin gap (up to 0.13 heights) when the pieces are
     * narrower than a digit and together no wider than one (0.78 heights); two whole digits side
     * by side stay apart.
     */
    private fun joinSplit(glyphs: List<IntRect>, h: Int): List<IntRect> {
        if (glyphs.size < 2) return glyphs
        val out = ArrayList<IntRect>()
        var cur = glyphs[0]
        for (g in glyphs.drop(1)) {
            val gap = g.left - cur.right
            val joined = IntRect(cur.left, minOf(cur.top, g.top), g.right, maxOf(cur.bottom, g.bottom))
            val narrowPiece = cur.width < 0.42 * h || g.width < 0.42 * h
            if (gap <= 0.13 * h && narrowPiece && joined.width <= 0.78 * h) cur = joined else { out += cur; cur = g }
        }
        out += cur
        return out
    }

    fun extract(img: GrayImage, box: IntRect): FloatArray = extract(img, box, glyphAt(img, box))

    /**
     * [a] (a [SIZE] x [SIZE] Digit Crop) cut [k] px closer on every side and scaled back (bilinear): the digit fills
     * a little more of the input. Only for reading; saved training Digit Crops keep the normal cut.
     */
    fun closer(a: FloatArray, k: Int = 1): FloatArray {
        val n = SIZE; val s = (n - 2 * k).toDouble() / n
        return FloatArray(a.size) { i ->
            val fx = k + (i % n + 0.5) * s - 0.5; val fy = k + (i / n + 0.5) * s - 0.5
            val x0 = fx.toInt().coerceIn(0, n - 2); val y0 = fy.toInt().coerceIn(0, n - 2)
            val dx = (fx - x0).toFloat().coerceIn(0f, 1f); val dy = (fy - y0).toFloat().coerceIn(0f, 1f)
            fun v(x: Int, y: Int) = a[y * n + x]
            (v(x0, y0) * (1 - dx) + v(x0 + 1, y0) * dx) * (1 - dy) + (v(x0, y0 + 1) * (1 - dx) + v(x0 + 1, y0 + 1) * dx) * dy
        }
    }

    /**
     * [box] trimmed top and bottom to the band of ink the digits form. A text line's box often
     * runs well past the digits (a ruled line under the number, blank margin), so a digit looks
     * too short to count and the crop takes in the line. Null if no clear band is found.
     */
    fun inkBand(img: GrayImage, box: IntRect): IntRect? {
        val x0 = max(0, box.left); val x1 = min(img.width, box.right)
        val y0 = max(0, box.top); val y1 = min(img.height, box.bottom)
        val sw = x1 - x0; val sh = y1 - y0
        if (sw < 3 || sh < 8) return null
        val v = IntArray(sw * sh) { img[x0 + it % sw, y0 + it / sw] }
        val sorted = v.sortedArray()
        val lo = sorted[(v.size * 0.05).toInt()]; val hi = sorted[(v.size * 0.95).toInt()]
        if (hi - lo < 30) return null
        val t = lo + (hi - lo) * 0.45
        val ink = IntArray(sh) { y -> var c = 0; for (x in 0 until sw) if (v[y * sw + x] < t) c++; c }
        // Rows inked nearly all the way across are a ruled line, not digit strokes.
        val used = BooleanArray(sh) { y -> ink[y] >= max(1, sw / 15) && ink[y] <= 0.7 * sw }
        var best = -1 to -1; var y = 0
        while (y < sh) {
            if (!used[y]) { y++; continue }
            var end = y; var k = y; var gap = 0
            while (k < sh) { if (used[k]) { end = k; gap = 0 } else if (++gap > max(1, sh / 25)) break; k++ }
            if (end - y > best.second - best.first) best = y to end
            y = end + 1
        }
        val bh = best.second - best.first + 1
        if (best.first < 0 || bh < 0.2 * sh || bh > 0.85 * sh) return null
        return IntRect(box.left, y0 + best.first, box.right, y0 + best.second + 1)
    }

    /** As [extract], with the glyph already found ([found] null: none, crop the box as it is). */
    fun extract(img: GrayImage, box0: IntRect, found1: IntRect?): FloatArray {
        val c = cut(img, box0, found1)
        return render(img, c.box, c.found, c.fusedL, c.fusedR)
    }

    /** [box] sizes the Digit Crop, [found] is the glyph it is cut around (null: the box); a fused side was set where two touching digits meet. */
    data class Cut(val box: IntRect, val found: IntRect?, val fusedL: Boolean = false, val fusedR: Boolean = false)

    /** The box the Digit Crop is sized by and the glyph it is cut around (null = none found: the box itself is cut). */
    fun cut(img: GrayImage, box0: IntRect, found1: IntRect?): Cut {
        // No glyph in a box much taller than the digits: look again inside the digits' ink band.
        // Damaged Digit Keeps Its Box: nothing digit-like stands in the box itself (a fused or over-wide run there is the old
        // path's case) and a whole digit stands beside it: what is cut is the box between the whole digits next to it, at their
        // top and bottom (their ink reaching into the box is the neighbours', not this digit's).
        val nb = if (KEEP_BOX && found1 == null && glyphs(img, box0).none { it.centerX >= box0.left && it.centerX < box0.right } && ownInk(img, box0, null)) wholeNeighbour(img, box0, null) else null
        if (nb != null) {
            val whole = glyphs(img, box0).filter { it.height >= 0.9 * nb.height && (it.centerX < box0.left || it.centerX >= box0.right) }
            val l = max(box0.left, (whole.filter { it.centerX < box0.left }.maxOfOrNull { it.right } ?: box0.left) + 2)
            val r = min(box0.right, (whole.filter { it.centerX >= box0.right }.minOfOrNull { it.left } ?: box0.right) - 2)
            val line = IntRect(box0.left, nb.top, box0.right, nb.bottom)
            return if (r - l >= 0.3 * box0.width) Cut(line, IntRect(l, nb.top, r, nb.bottom)) else Cut(line, null)
        }
        val band = if (found1 == null) inkBand(img, box0) else null
        val box = band ?: box0
        val found0 = found1 ?: band?.let { glyphAt(img, it) }
        // Small print: neighbouring digits touch and the ink found spans two. The box (one digit's
        // cell, e.g. from the label's digit grid) then sets the glyph's sides.
        val wide = if (found0 != null && found0.width > box.width * 1.3) IntRect(maxOf(found0.left, box.left), found0.top, minOf(found0.right, box.right), found0.bottom) else found0
        // Box-Led Cut (Dec 19; LR_NO_BOX_LED=1 off): heavy print fuses neighbouring digits into one run of ink, which the glyph
        // finder splits into equal pieces that need not sit on the digits (photo 20261218-171815: the Digit Locator's 22 boxes were
        // all on their digits, the saved Digit Crops held slices of two). Such a piece touches its neighbour piece with no gap;
        // when it also reaches more than 15% of the box's width past one of the box's sides, its sides are the box's. A glyph
        // standing alone (clear paper on both sides) is never touched.
        var fl = false; var fr = false
        val found = if (!BOX_LED || wide == null || found0 == null) wide else {
            val m = (BOX_LED_PAST * box.width).roundToInt()
            val past = wide.left < box.left - m || wide.right > box.right + m
            val gs = glyphs(img, box)
            val splitL = gs.any { it.right == found0.left }; val splitR = gs.any { it.left == found0.right }
            val piece = past && (splitL || splitR)
            // Split Side Cut (Dec 20; LR_NO_SPLIT_SIDE=1 off): a side where the piece was cut from its neighbour is no edge of ink,
            // only the equal split's guess, and can run through the digit (171815: 10-15 px inside on 5 of 22 digits). That side
            // is set from the box, also when the guess lies inside the box: the column with the least ink within 15% of the
            // box's width of the box's side (fused digits still touch least where they meet).
            val l = if (SPLIT_SIDE && splitL) valley(img, box, box.left) else if (piece) maxOf(wide.left, box.left) else wide.left
            val r = if (SPLIT_SIDE && splitR) valley(img, box, box.right) else if (piece) minOf(wide.right, box.right) else wide.right
            if (r - l >= 3) { fl = SPLIT_SIDE && splitL; fr = SPLIT_SIDE && splitR; IntRect(l, wide.top, r, wide.bottom) } else wide
        }
        return Cut(box, found, fl, fr)
    }

    /** The column with the least ink within 15% of the box's width around [x] (the nearer one when two tie). */
    private fun valley(img: GrayImage, box: IntRect, x: Int): Int {
        val m = (0.15 * box.width).roundToInt()
        var best = x; var bestInk = Long.MAX_VALUE
        for (d in 0..m) for (xx in if (d == 0) listOf(x) else listOf(x - d, x + d)) {
            if (xx < 0 || xx >= img.width) continue
            var ink = 0L
            for (y in max(0, box.top) until min(img.height, box.bottom)) ink += 255 - img[xx, y]
            if (ink < bestInk) { bestInk = ink; best = xx }
        }
        return best
    }

    private fun render(img: GrayImage, box: IntRect, found: IntRect?, fusedL: Boolean, fusedR: Boolean): FloatArray {
        val g = found ?: box
        // The square follows the glyph's height (the box's if the glyph came out short, like a dash).
        // A box much taller than the digits (its text line took in a ruled line) sizes by the ink band.
        // Damaged Digit Keeps Its Box: a glyph clearly shorter than the whole digit standing beside it is a piece of a digit;
        // the Digit Crop is sized by that neighbour's top and bottom, so the piece keeps its true size and place.
        val nb = if (KEEP_BOX && found != null) wholeNeighbour(img, box, found)?.takeIf { g.height < 0.7 * it.height && g.height < 0.7 * box.height } else null
        val ref = if (nb != null) IntRect(box.left, nb.top, box.right, nb.bottom) else if (g.height < box.height * 0.8) inkBand(img, box) ?: box else box
        val sizing = if (g.height >= ref.height * 0.8) g else IntRect(g.left, ref.top, g.right, ref.bottom)
        val r = square(IntRect(g.left, sizing.top, g.right, sizing.bottom))
        val out = FloatArray(SIZE * SIZE)
        val sx = r.width.toDouble() / SIZE; val sy = r.height.toDouble() / SIZE
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val v = img.sample(r.left + (x + 0.5) * sx - 0.5, r.top + (y + 0.5) * sy - 0.5, 255)
            out[y * SIZE + x] = ((255 - v) / 255.0).toFloat()
        }
        val sorted = out.sortedArray()
        val lo = sorted[(out.size * 0.05).toInt()]; val hi = sorted[(out.size * 0.98).toInt()]
        val span = max(0.15f, hi - lo)
        for (i in out.indices) out[i] = ((out[i] - lo) / span).coerceIn(0f, 1f)
        // Ruled Line Blank (owner, Dec 22; LR_NO_RULE_BLANK=1 off): the square is a quarter taller than the digit, and a heavy
        // ruled line close under (or over) the number line fell into that margin: the Digit Crop showed the digit with a black
        // bar under it (export 20261221-1911: 49 Digit Crops on 4 labels marked Red for it; the boxes were right). In the
        // margin beyond the glyph, a row inked nearly all the way across is a ruled line: it and everything beyond it is
        // blanked, and so is the ink hanging on to it in the rows before it (a line that slopes across the Digit Crop, and the
        // line's soft edge: one row into the glyph's own rows at most).
        if (RULE_BLANK && found != null) {
            val top = ((sizing.top - r.top) / sy).toInt().coerceIn(0, SIZE); val bot = Math.ceil((sizing.bottom - r.top) / sy).toInt().coerceIn(0, SIZE)
            // Thin Ruled Line Blank (Dec 23): a thin grey line (export 20261222-1655, label ...077098: 15 Digit Crops with a
            // grey bar on the last row) never reaches half black once the square has been sampled; beyond the glyph's own
            // rows a row that is at least a quarter dark nearly all the way across is no part of a digit either.
            val dark = if (THIN_RULE) 0.25f else 0.5f
            fun full(y: Int): Boolean { var c = 0; for (x in 0 until SIZE) if (out[y * SIZE + x] > dark) c++; return c >= 0.7 * SIZE }
            val below = (bot until SIZE).firstOrNull { full(it) }
            if (below != null) {
                for (x in 0 until SIZE) { var y = below - 1; while (y >= bot - 1 && y >= 0 && out[y * SIZE + x] > 0.2f) { out[y * SIZE + x] = 0f; y-- } }
                for (y in below until SIZE) for (x in 0 until SIZE) out[y * SIZE + x] = 0f
            }
            val above = (top - 1 downTo 0).firstOrNull { full(it) }
            if (above != null) {
                for (x in 0 until SIZE) { var y = above + 1; while (y <= top && y < SIZE && out[y * SIZE + x] > 0.2f) { out[y * SIZE + x] = 0f; y++ } }
                for (y in 0..above) for (x in 0 until SIZE) out[y * SIZE + x] = 0f
            }
        }
        // Blank what's left of the neighbors: columns beyond the glyph (plus a little margin).
        if (found != null) {
            val pad = 0.06 * sizing.height
            // no margin on a fused side: right beyond it is the neighbour digit's ink
            val keepL = ((g.left - (if (fusedL) 0.0 else pad) - r.left) / sx).toInt(); val keepR = ((g.right + (if (fusedR) 0.0 else pad) - r.left) / sx).roundToInt()
            for (y in 0 until SIZE) for (xx in 0 until SIZE) if (xx < keepL || xx >= keepR) out[y * SIZE + xx] = 0f
            // Neighbour Gap Sides (Dec 24): what is kept at each side ends where the neighbour digit begins. Walking outward from
            // the glyph's side through the margin, a column with clearly more dark pixels than the lightest column passed is
            // the neighbour's ink: it and everything beyond the lightest column go. Never inside the Digit Locator's box: ink
            // there is the digit's own (a broken digit whose glyph came out narrow keeps the rest of itself).
            if (GAP_SIDE) {
                val top = ((sizing.top - r.top) / sy).toInt().coerceIn(0, SIZE); val bot = Math.ceil((sizing.bottom - r.top) / sy).toInt().coerceIn(0, SIZE)
                fun dark(x: Int): Int { var c = 0; for (y in top until bot) if (out[y * SIZE + x] > 0.35f) c++; return c }
                val need = max(3, ((bot - top) * 0.1).roundToInt())
                val gl = ((g.left - r.left) / sx).roundToInt().coerceIn(0, SIZE - 1); val gr = (((g.right - r.left) / sx).roundToInt() - 1).coerceIn(0, SIZE - 1)
                val bl = ((box.left - r.left) / sx).roundToInt(); val br = ((box.right - r.left) / sx).roundToInt() - 1
                for (dir in intArrayOf(-1, 1)) {
                    var x = if (dir < 0) gl else gr; var low = Int.MAX_VALUE; var lowX = -1; var cutAt = -1
                    while (x in 0 until SIZE && (if (dir < 0) x >= max(0, keepL) else x < min(SIZE, keepR))) {
                        val d = dark(x)
                        val inBox = x in bl..br
                        if (lowX >= 0 && d >= low + need && !inBox) { cutAt = lowX; break }
                        if (d <= low || inBox) { low = d; lowX = x }
                        x += dir
                    }
                    if (cutAt >= 0) { var xx = cutAt + dir; while (xx in 0 until SIZE) { for (y in 0 until SIZE) out[y * SIZE + xx] = 0f; xx += dir } }
                }
            }
        }
        return out
    }
}

/** Damaged-digit classifier: crop → probabilities for 0..9. */
class DigitModel(private val nets: List<NetRunner>) {
    constructor(net: NetRunner) : this(listOf(net))
    /** The models that read: the whole team, or only its first member when [TEAM] is off. */
    private val team: List<NetRunner> get() = if (ONLY_MEMBER in nets.indices) listOf(nets[ONLY_MEMBER]) else if (TEAM) nets else nets.take(1)
    val teamSize: Int get() = team.size
    companion object {
        /**
         * Digit Reader Team (Dec 22; LR_NO_DIGIT_TEAM=1 = first member only; card test OffDigitReaderTeam): the same
         * recipe trained with several seeds (models/digit_classifier.tflite, _b, _c), their readings averaged. One model
         * reads a half-erased digit as "6" or as "0" by the luck of its seed (label 20261130-172055: three retrains in a
         * row lost the Report Card on that one digit); the average says "unsure" there. Container check, recipe old,
         * 3 seeds: damaged exam 505 of 512 (singles 503 / 504 / 500), wrong at >= 90%: 1 (3 / 1 / 6); photo-exam
         * packages' Digit Crops 1,486 of 1,487 (1,483 / 1,486 / 1,480), wrong at >= 90%: 0 (1 / 1 / 1).
         */
        @JvmStatic var TEAM = System.getenv("LR_NO_DIGIT_TEAM") == null
        /** One member alone (0-based; LR_DIGIT_MEMBER=2 = the second; card tests OnDigitMember2 / OnDigitMember3; the first is
         *  OffDigitReaderTeam): for the retrain verdict, a lost scan on which a candidate's own seeds disagree is seed luck. */
        @JvmStatic var ONLY_MEMBER = (System.getenv("LR_DIGIT_MEMBER")?.toIntOrNull() ?: 0) - 1
        /**
         * With [LOOKS]: the five looks are dealt round the team (look j by member j mod team size), so a team costs
         * the five passes one model costs today. LR_DIGIT_TEAM_FULL=1: every member takes every look (team size x 5).
         */
        @JvmStatic var TEAM_SPREAD = System.getenv("LR_DIGIT_TEAM_FULL") == null
        /** Cut 1 px closer on every side before reading (owner, Dec 7; saved Digit Crops: exam 613 -> 619 right, 0 broke). */
        @JvmStatic var CLOSER = System.getenv("LR_NO_CLOSER") == null
        /**
         * Five Looks Per Digit (owner, Dec 18: spare CPU for accuracy; ON since Dec 18, owner; LR_NO_DIGIT_LOOKS=1 off;
         * Report Card: same answers, +3% time on the PC): the digit is read as cut and 1 px up / down / left / right, and the five readings are averaged.
         * Held-out Digit Crops (DigitLooksTest): same number right, but sure-wrong reads 2 -> 1 of 233 (damaged exam)
         * and 4 -> 0 of 1,130 (photo-exam packages), mean log-probability of the true digit -0.064 -> -0.047 / -0.027 -> -0.018.
         */
        @JvmStatic var LOOKS = System.getenv("LR_NO_DIGIT_LOOKS") == null
        private val SHIFTS = arrayOf(intArrayOf(0, 0), intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))

        /** [a] (SIZE x SIZE, ink = 1) moved by ([dx], [dy]) pixels; what moves in is blank. */
        fun shifted(a: FloatArray, dx: Int, dy: Int): FloatArray {
            val n = CharCrop.SIZE
            return FloatArray(n * n) { i -> val x = i % n - dx; val y = i / n - dy; if (x in 0 until n && y in 0 until n) a[y * n + x] else 0f }
        }
    }

    fun classify(img: GrayImage, box: IntRect): DoubleArray = classify(img, box, CharCrop.glyphAt(img, box))

    /** As [classify], with the glyph to read already chosen (null: the box as it is). */
    fun classify(img: GrayImage, box: IntRect, glyph: IntRect?): DoubleArray {
        val a = CharCrop.extract(img, box, glyph)
        return classify(a)
    }

    /** A cut Digit Crop ([CharCrop.SIZE] squared, ink = 1) -> probabilities for 0..9. */
    fun classify(a: FloatArray): DoubleArray {
        val t = team
        val sum = DoubleArray(10); var n = 0
        fun add(net: NetRunner, b: FloatArray) {
            val p = net.run(if (CLOSER) CharCrop.closer(b) else b, CharCrop.SIZE, CharCrop.SIZE)
            for (d in 0..9) sum[d] += p[d]; n++
        }
        if (!LOOKS) for (net in t) add(net, a)
        else for ((j, sh) in SHIFTS.withIndex()) {
            val b = if (sh[0] == 0 && sh[1] == 0) a else shifted(a, sh[0], sh[1])
            if (t.size > 1 && TEAM_SPREAD) add(t[j % t.size], b) else for (net in t) add(net, b)
        }
        for (d in 0..9) sum[d] /= n
        return sum
    }
}

/**
 * Restoration (denoise/deblur), fully convolutional, run on overlapping fixed-size tiles so the
 * same model works on any image size and on GPU delegates that want fixed shapes.
 */
class RestoreModel(private val net: NetRunner, private val tile: Int = 96, private val overlap: Int = 12) {
    fun restore(img: GrayImage): GrayImage {
        val out = GrayImage(img.width, img.height)
        val step = tile - 2 * overlap
        val inp = FloatArray(tile * tile)
        var ty = -overlap
        while (ty < img.height - overlap) {
            var tx = -overlap
            while (tx < img.width - overlap) {
                for (y in 0 until tile) for (x in 0 until tile) {
                    inp[y * tile + x] = img.getClamped(tx + x, ty + y) / 255f
                }
                val r = net.run(inp, tile, tile)
                for (y in overlap until tile - overlap) {
                    val iy = ty + y; if (iy < 0 || iy >= img.height) continue
                    for (x in overlap until tile - overlap) {
                        val ix = tx + x; if (ix < 0 || ix >= img.width) continue
                        out[ix, iy] = (r[y * tile + x] * 255f).roundToInt()
                    }
                }
                tx += step
            }
            ty += step
        }
        return out
    }
}

/** A labelled area found by the region detector, in image coordinates. */
data class DetectedRegion(val kind: Kind, val box: IntRect, val score: Double) {
    enum class Kind { BARCODE, TRACKING_TEXT, ZIP, SERVICE_BANNER }
}

/**
 * Region detector: a small fully convolutional net predicting per-cell masks (stride 8) for the
 * barcode, the tracking number text, ZIP codes and the service banner on a [INPUT]² letterboxed
 * label image; boxes are connected components of the thresholded masks.
 */
class RegionModel(private val net: NetRunner, private val threshold: Double = 0.5) {
    fun detect(img: GrayImage): List<DetectedRegion> {
        val s = min(INPUT.toDouble() / img.width, INPUT.toDouble() / img.height)
        val small = img.scaled(max(1, (img.width * s).roundToInt()), max(1, (img.height * s).roundToInt()))
        val inp = FloatArray(INPUT * INPUT) { 1f }
        for (y in 0 until small.height) for (x in 0 until small.width) inp[y * INPUT + x] = small[x, y] / 255f
        val out = net.run(inp, INPUT, INPUT)
        val g = INPUT / STRIDE
        val res = ArrayList<DetectedRegion>()
        for ((k, kind) in DetectedRegion.Kind.entries.withIndex()) {
            val mask = BooleanArray(g * g) { out[it * KINDS + k] >= threshold }
            val seen = BooleanArray(g * g)
            for (start in 0 until g * g) {
                if (!mask[start] || seen[start]) continue
                val stack = ArrayDeque<Int>().apply { add(start) }; seen[start] = true
                var l = g; var t = g; var r = -1; var b = -1; var sum = 0.0; var n = 0
                while (stack.isNotEmpty()) {
                    val p = stack.removeLast(); val x = p % g; val y = p / g
                    l = min(l, x); r = max(r, x); t = min(t, y); b = max(b, y); sum += out[p * KINDS + k]; n++
                    for ((dx, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                        val nx = x + dx; val ny = y + dy
                        if (nx in 0 until g && ny in 0 until g && mask[ny * g + nx] && !seen[ny * g + nx]) { seen[ny * g + nx] = true; stack.add(ny * g + nx) }
                    }
                }
                if (n < 2) continue
                val f = STRIDE / s
                val box = IntRect((l * f).roundToInt(), (t * f).roundToInt(), ((r + 1) * f).roundToInt(), ((b + 1) * f).roundToInt())
                    .intersect(IntRect(0, 0, img.width, img.height))
                if (!box.isEmpty) res += DetectedRegion(kind, box, sum / n)
            }
        }
        return res.sortedByDescending { it.score }
    }

    companion object {
        const val INPUT = 256
        const val STRIDE = 8
        val KINDS = DetectedRegion.Kind.entries.size
    }
}
