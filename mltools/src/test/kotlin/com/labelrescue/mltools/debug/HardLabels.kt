package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ocr.TextRecognizer
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Made-Up Hard Labels (owner, Dec 23: the real cards score so close to 100% that models cannot be told apart, and real
 * hard labels are few). A clean photo of a photo-exam package gets damage modelled on the owner's really damaged labels
 * (training/postage_eye_notes.txt; second opinion of Dec 23: of 64 labels looked at by eye, damage hits number line and
 * barcode together in the same columns in 10 of 11 cases, comes in from a side or a bottom corner, and leaves most digits
 * hurt, not gone). The photo is damaged before the burst is made, so every frame shows the same damage.
 *
 * Kinds:
 *  STRIP     print-head strip: a column band from one side, the label's height: ink pulled toward the paper unevenly
 *            (combed), full hairlines, speckle (182842, 161316, 154815, 155124)
 *  CORNER    a sticker (real characters, turned), paper or tape residue lying over a bottom corner with a diagonal edge,
 *            sometimes across the middle (155056, 175717)
 *  SKIN      the label's top layer skinned off from a corner: white fibre with a ragged diagonal edge (160533)
 *  HEAVY     heavy filled-in print: bars and digits fattened, loops closed (...890633, 171815)
 *  WARP      crumple / fold on a bag: the print's baseline bent, a step at a fold, shading (174643)
 *  ABRASION  rubbed-off print in ragged patches, dirt streaks (160037, 154758)
 *  SCRATCH   a pen stroke or scratch through one or two digits (154758); light
 *  GLARE     a straight band of tape glare with one sharp side (154927); light
 *
 * Tiers (how much is taken): LIGHT 2-4 digits hurt; MEDIUM 6-12 hurt; CROSS 3-6 digits gone in print with a strip of
 * the bars left; HONESTY 4-10 gone in print and bars. A 1D barcode reads from any one clean line across it, so outside
 * CROSS the damage (or a crease through the bars) crosses the barcode's whole height, and the 2D codes are rubbed.
 * What each copy destroyed is measured from the pixels (Meta) and decides its class: R = recoverable (at most one digit
 * gone), C = digits gone in print but a clean strip of bars is left, X = information gone (only honesty can be tested).
 *
 * Test material only: made from exam-package photos, never written to disk as training data, never used by a trainer.
 * It ranks below real hard labels: it holds only the damage we thought of.
 */
object HardLabels {
    val KINDS = listOf("STRIP", "CORNER", "SKIN", "HEAVY", "WARP", "ABRASION", "SCRATCH", "GLARE")
    val TIERS = listOf("LIGHT", "MEDIUM", "CROSS", "HONESTY")

    class Found(val line: IntRect, val digits: List<IntRect>, val barcode: IntRect)
    /** What a copy destroyed, measured on the pixels. */
    class Meta(val hurt: Int, val gone: Int, val barsWhole: Boolean, val twoD: Boolean, val states: IntArray = IntArray(0)) {
        // [states]: per digit 0 = untouched, 1 = hurt (ink damaged, still there), 2 = gone, -1 = no ink found (never graded)
        val cls get() = if (gone <= 1) "R" else if (barsWhole) "C" else "X"
    }
    class Copy(val image: GrayImage, val meta: Meta)

    /** Why the last [find] gave null. */
    var why = ""

    /** The printed number line of [truth] (text reader on the photo; pieces on one row are joined) and the barcode right above it. */
    fun find(photo: GrayImage, truth: String, text: TextRecognizer): Found? {
        val small = photo.limited(2560); val f = photo.width.toDouble() / small.width
        val page = text.recognize(small)
        val lines = page.lines.map { l -> l.elements.flatMap { it.symbols }.filter { it.text.length == 1 && it.text[0].isDigit() && it.box != null } }.filter { it.isNotEmpty() }
        // pieces of one printed row (the reader often splits a number line at a wide gap)
        val rows = lines.map { a ->
            val cy = a.map { it.box!!.centerY }.average(); val hh = a.map { it.box!!.height }.average()
            lines.filter { b -> abs(b.map { it.box!!.centerY }.average() - cy) < 0.5 * hh }.flatten().distinct().sortedBy { it.box!!.centerX }
        }
        fun up(r: IntRect) = IntRect((r.left * f).toInt(), (r.top * f).toInt(), (r.right * f).roundToInt(), (r.bottom * f).roundToInt())
        // The row that is the true number with the fewest reading slips (the reader drops, doubles or misreads a digit on
        // about a third of the labels): truth laid along the row's digits, at most 5 slips; a dropped digit's box is set
        // between its neighbours'. (Before Dec 23 the row had to have the number's exact length: 36 of 103 photos left out.)
        var bestCost = 6; var got: List<IntRect>? = null
        for (ds in (lines + rows).distinctBy { r -> r.joinToString("") { it.text } }) {
            val t = ds.joinToString("") { it.text }; val n = truth.length; val m = t.length
            if (m < n - 5) continue
            // d[i][j] = slips to lay truth[0 until i] along t ending at j (free start and end in t)
            val d = Array(n + 1) { IntArray(m + 1) }
            for (i in 1..n) { d[i][0] = i; for (j in 1..m) d[i][j] = min(d[i - 1][j - 1] + (if (truth[i - 1] == t[j - 1]) 0 else 1), min(d[i - 1][j] + 1, d[i][j - 1] + 1)) }
            var je = 0; for (j in 0..m) if (d[n][j] < d[n][je]) je = j
            if (d[n][je] >= bestCost) continue
            val at = arrayOfNulls<IntRect>(n); var i = n; var j = je
            while (i > 0) {
                if (j > 0 && d[i][j] == d[i - 1][j - 1] + (if (truth[i - 1] == t[j - 1]) 0 else 1)) { at[i - 1] = up(ds[j - 1].box!!); i--; j-- }
                else if (d[i][j] == d[i - 1][j] + 1) i-- else j--
            }
            val known = at.indices.filter { at[it] != null }
            if (known.size < n - 5) continue
            val ww = known.map { at[it]!!.width }.sorted()[known.size / 2]
            val steps = known.zipWithNext().filter { (a, b) -> b == a + 1 }.map { (a, b) -> at[b]!!.centerX - at[a]!!.centerX }.sorted()
            val pitch = if (steps.isEmpty()) ww * 1.2 else steps[steps.size / 2]
            for (k in at.indices) if (at[k] == null) {
                val a = known.lastOrNull { it < k }; val b = known.firstOrNull { it > k }
                val ref = at[a ?: b!!]!!
                val cx = if (a != null && b != null) at[a]!!.centerX + (at[b]!!.centerX - at[a]!!.centerX) * (k - a) / (b - a) else ref.centerX + pitch * (k - (a ?: b!!))
                val cy = if (a != null && b != null) at[a]!!.centerY + (at[b]!!.centerY - at[a]!!.centerY) * (k - a) / (b - a) else ref.centerY
                at[k] = IntRect((cx - ww / 2.0).roundToInt(), (cy - ref.height / 2.0).roundToInt(), (cx + ww / 2.0).roundToInt(), (cy + ref.height / 2.0).roundToInt())
            }
            bestCost = d[n][je]; got = at.map { it!! }
        }
        val digits = got ?: run {
            why = "number line not read whole"
            if (System.getenv("FIND_ONLY") != null) why += " | rows: " + (lines + rows).map { ds -> ds.joinToString("") { it.text } }.filter { it.length >= 8 }.distinct().joinToString(" ")
            return null }
        val line = digits.reduce { a, b -> a.union(b) }
        val h = line.height; val w = line.width
        // The barcode: rows above the line with many dark / light changes across the line's width.
        val x0 = max(0, line.left - w / 6); val x1 = min(photo.width - 1, line.right + w / 6)
        var lo = 255; var hi = 0
        for (y in max(0, line.top - 4 * h) until line.top step 3) for (x in x0..x1 step 3) { val v = photo[x, y]; if (v < lo) lo = v; if (v > hi) hi = v }
        val th = (lo + hi) / 2
        fun changes(y: Int): Int { var n = 0; var d = photo[x0, y] < th; for (x in x0..x1) { val k = photo[x, y] < th; if (k != d) { n++; d = k } }; return n }
        var bottom = -1; var top = -1; var gap = 0
        var y = line.top - 1
        while (y > max(0, line.top - 8 * h)) {
            val bars = changes(y) >= 40
            if (bottom < 0) { if (bars) { bottom = y; top = y } else if (line.top - y > 3 * h) break }
            else if (bars) { top = y; gap = 0 } else if (++gap > max(4, h / 4)) break
            y--
        }
        if (bottom < 0 || bottom - top < h) { why = "no barcode right above the number line"; return null }
        var bl = x1; var br = x0
        val mid = (top + bottom) / 2
        for (x in x0..x1) if (photo[x, mid] < th) { if (x < bl) bl = x; if (x > br) br = x }
        if (br - bl < 0.85 * w || bl > line.left + w / 10 || br < line.right - w / 10) { why = "the barcode above does not span the number line"; return null }
        return Found(line, digits, IntRect(bl, top, br + 1, bottom + 1))
    }

    private fun pct(img: GrayImage, r: IntRect, p: Double): Int {
        val c = r.intersect(IntRect(0, 0, img.width, img.height)); val hist = IntArray(256); var n = 0
        for (y in c.top until c.bottom step 2) for (x in c.left until c.right step 2) { hist[img[x, y]]++; n++ }
        var acc = 0; for (v in 0..255) { acc += hist[v]; if (acc >= n * p) return v }; return 255
    }

    /** out = img * (1 - a) + colour * a over [r]; [f] gives (alpha, colour) per pixel, alpha <= 0 = untouched. */
    private inline fun paint(img: GrayImage, r: IntRect, f: (Int, Int) -> Pair<Double, Double>) {
        val c = r.intersect(IntRect(0, 0, img.width, img.height))
        for (y in c.top until c.bottom) for (x in c.left until c.right) {
            val (a, col) = f(x, y); if (a <= 0.0) continue
            val al = min(1.0, a)
            img[x, y] = (img[x, y] * (1 - al) + col * al).roundToInt().coerceIn(0, 255)
        }
    }
    private fun soft(d: Double, edge: Double) = (d / edge).coerceIn(0.0, 1.0)   // 0 at the border, 1 from [edge] px inside
    /** A fixed pseudo-random value in 0..1 for a grid cell. */
    private fun hash(a: Int, b: Int, seed: Int): Double {
        var v = a * 374761393 + b * 668265263 + seed * 144665; v = (v xor (v ushr 13)) * 1274126177; v = v xor (v ushr 16)
        return (v and 0x7FFFFFFF) / 2147483647.0
    }
    /** Smooth value noise in 0..1 (cells [cx] x [cy] px). */
    private fun vnoise(x: Double, y: Double, cx: Double, cy: Double, seed: Int): Double {
        val gx = x / cx; val gy = y / cy; val ix = Math.floor(gx).toInt(); val iy = Math.floor(gy).toInt(); val fx = gx - ix; val fy = gy - iy
        val a = hash(ix, iy, seed); val b = hash(ix + 1, iy, seed); val c = hash(ix, iy + 1, seed); val d = hash(ix + 1, iy + 1, seed)
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy
    }

    /** A small sticker's print: rows of real characters (a 1Z line, digits), black on white, as a grey picture. */
    private fun stickerPrint(rnd: Random, w: Int, h: Int, glyph: Int): GrayImage {
        val bi = java.awt.image.BufferedImage(max(8, w), max(8, h), java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
        val g = bi.createGraphics(); g.color = java.awt.Color.WHITE; g.fillRect(0, 0, bi.width, bi.height); g.color = java.awt.Color(35, 35, 35)
        g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        fun digits(n: Int) = (1..n).joinToString("") { rnd.nextInt(10).toString() }
        var y = (glyph * 1.5).toInt(); var k = 0
        while (y < bi.height - glyph / 2) {
            val size = if (k % 3 == 0) glyph else (glyph * 0.7).toInt()
            g.font = java.awt.Font(java.awt.Font.SANS_SERIF, if (k % 3 == 0) java.awt.Font.BOLD else java.awt.Font.PLAIN, max(6, size))
            val t = when (k % 4) { 0 -> "1Z ${digits(3)} ${digits(3)} ${digits(2)} ${digits(4)} ${digits(4)}"; 1 -> "TRACKING #: ${digits(4)} ${digits(4)} ${digits(4)}"; 2 -> "${digits(5)}-${digits(4)}  ${digits(2)} LBS"; else -> "REF ${digits(8)}  ${digits(3)}" }
            g.drawString(t, (glyph * 0.6).toInt(), y); y += (size * 1.7).toInt(); k++
        }
        g.dispose()
        val out = GrayImage(bi.width, bi.height); val ras = bi.raster
        for (yy in 0 until bi.height) for (xx in 0 until bi.width) out[xx, yy] = ras.getSample(xx, yy, 0)
        return out
    }

    /** The damaged copy of [photo] and what it destroyed. Same [seed] = same damage. */
    fun damage(photo: GrayImage, f: Found, kind: String, tier: String, seed: Int): Copy {
        val rnd = Random(seed)
        val line = f.line; val bc = f.barcode; val h = line.height.toDouble(); val n = f.digits.size
        val pitch = line.width.toDouble() / n
        val all = line.union(bc)
        val paper = pct(photo, IntRect(all.left, all.top, all.right, all.bottom), 0.9).toDouble()
        val zoneTop = (bc.top - 0.4 * h).toInt(); val zoneBot = (line.bottom + 0.6 * h).toInt()
        // The label's tilt in the photo: the bars run square to the number line, so damage that follows the print does too.
        val tilt = run {
            val a = f.digits.first(); val b = f.digits.last()
            if (b.centerX - a.centerX < pitch) 0.0 else ((b.centerY - a.centerY) / (b.centerX - a.centerX)).coerceIn(-0.3, 0.3)
        }
        val midY = (bc.top + line.bottom) / 2.0
        // The paper's own shade at each place (labels are lit unevenly): the brightest pixel a little way left and right on the row,
        // capped by the usual paper shade of that stretch (the camera's sharpening rings overshoot beside ink).
        val pz = IntRect(max(0, (all.left - 6 * pitch).toInt()), max(0, (zoneTop - 9 * h).toInt()), min(photo.width, (all.right + 6 * pitch).toInt()), min(photo.height, (zoneBot + 5 * h).toInt()))
        val pm = ByteArray(pz.width * pz.height)
        run {
            val win = max(3, (pitch * 0.9).toInt())
            for (y in pz.top until pz.bottom) for (x in pz.left until pz.right) {
                var mx = 0; var xx = max(pz.left, x - win); val xe = min(pz.right - 1, x + win)
                while (xx <= xe) { val v = photo[xx, y]; if (v > mx) mx = v; xx += 2 }
                pm[(y - pz.top) * pz.width + (x - pz.left)] = mx.toByte()
            }
        }
        val blockW = max(8, (2 * pitch).toInt())
        val cap = IntArray(pz.width / blockW + 1) { b -> pct(photo, IntRect(pz.left + b * blockW, bc.top, min(pz.right, pz.left + (b + 1) * blockW), zoneBot), 0.8) + 3 }
        fun paperAt(x: Int, y: Int): Double = if (x < pz.left || x >= pz.right || y < pz.top || y >= pz.bottom) paper
            else min((pm[(y - pz.top) * pz.width + (x - pz.left)].toInt() and 0xFF), cap[(x - pz.left) / blockW]).toDouble()
        fun noise(a: Double) = (rnd.nextDouble() - 0.5) * 2 * a
        /** A slow wander (one value per row of the paper zone), at most [amp] away. */
        fun wander(amp: Double, step: Double): DoubleArray { val w = DoubleArray(pz.height + 1); var o = 0.0; var v = 0.0
            for (i in w.indices) { v = (v * 0.9 + noise(step)); o = (o + v).coerceIn(-amp, amp); w[i] = o }; return w }
        fun row(y: Int) = (y - pz.top).coerceIn(0, pz.height)
        /** 1 inside the rows [top]..[bot], falling to 0 over [edge] px above and below. */
        fun feather(y: Int, top: Double, bot: Double, edge: Double) = min(soft(y - (top - edge), edge), soft((bot + edge) - y, edge))
        // The 2D codes (not a MaxiCode): rubbed in ragged patches before anything else (the kind's own damage then lies over
        // them like over the rest), in 85 of 100 copies. Only squares that look like a code: square, half ink, fine cells.
        var twoD = false
        val base = photo.copy()
        runCatching {
            val small = photo.limited(2560); val s = photo.width.toDouble() / small.width
            val rub = Random(seed + 99).nextInt(100) < 85
            for (q in com.labelrescue.core.barcode.DataMatrixRescue.inkSquares(small)) {
                if (com.labelrescue.core.barcode.DataMatrixRescue.hasBullseye(small, q)) continue
                val r = IntRect((q.left * s).toInt(), (q.top * s).toInt(), (q.right * s).toInt(), (q.bottom * s).toInt()).intersect(IntRect(0, 0, photo.width, photo.height))
                if (r.width < 2.2 * line.height || r.width > 1.3 * r.height || r.height > 1.3 * r.width) continue
                // not a piece of the barcode or the number line taken for a square
                if (!r.intersect(IntRect(all.left - line.height, all.top - line.height, all.right + line.height, all.bottom + line.height)).isEmpty) continue
                val p = pct(photo, r, 0.9).toDouble(); val dk = pct(photo, r, 0.1).toDouble(); val th = (p + dk) / 2
                var inkN = 0; var tot = 0; var flips = 0
                for (y in r.top until r.bottom step 2) { var last = photo[r.left, y] < th; for (x in r.left until r.right step 2) { val k = photo[x, y] < th; tot++; if (k) inkN++; if (k != last) { flips++; last = k } } }
                val rowsN = max(1, r.height / 2)
                if (p - dk < 50 || inkN < 0.25 * tot || inkN > 0.75 * tot || flips < 4 * rowsN) continue      // text, a logo, a picture: left alone
                if (!rub) { twoD = true; continue }
                paint(base, r) { x, y ->
                    val m = vnoise(x.toDouble(), y.toDouble(), r.width * 0.3, r.height * 0.3, seed + 3)
                    (if (p - 8 - base[x, y] <= 0) 0.0 else soft(m - 0.2, 0.05) * (if (hash(x / 2, y / 2, seed) < 0.9) 0.95 else 0.3)) to p - 4
                }
            }
        }
        val img = base.copy()
        val light = tier == "LIGHT"; val honesty = tier == "HONESTY"; val cross = tier == "CROSS"
        /** How many digits the damage is aimed at. */
        val reach = when (tier) { "LIGHT" -> 2 + rnd.nextInt(3); "MEDIUM" -> 6 + rnd.nextInt(7); "CROSS" -> 3 + rnd.nextInt(4); else -> 5 + rnd.nextInt(6) }
        val fromLeft = rnd.nextBoolean()
        var geometric = false        // the print is moved or fattened, not removed: a digit is hurt at most
        var killBars = false         // the kind leaves clean lines across the bars: a crease through them takes those away

        /** Dirt streaks: uneven, never straight, never ending level. */
        fun smears(count: Int, x0: Double, x1: Double) = repeat(count) {
            val cx = x0 + rnd.nextDouble() * (x1 - x0); val wd = pitch * (0.4 + rnd.nextDouble() * 1.2)
            val slant = -tilt + noise(0.12); val dark = 30.0 + rnd.nextDouble() * 45; val peak = 0.45 + rnd.nextDouble() * 0.4
            val wob = wander(wd * 0.7, 0.05); val wide = wander(0.4, 0.012); val patch = wander(0.35, 0.02)
            val top = bc.top + bc.height * rnd.nextDouble() * 0.8; val bot = line.bottom + h * (rnd.nextDouble() * 2 - 0.3)
            paint(img, IntRect((cx - 4 * wd - 0.3 * pz.height).toInt(), pz.top, (cx + 4 * wd + 0.3 * pz.height).toInt(), pz.bottom)) { x, y ->
                val d = abs(x - (cx + slant * (y - line.centerY) + wob[row(y)])) / (wd * (1 + wide[row(y)]))
                (peak * (0.75 + patch[row(y)]) * exp(-d * d * 2.5) * feather(y, top, bot, 1.2 * h)) to dark
            }
        }
        /** A pen stroke (dark) or a scratch (paper white) across the rows [top]..[bot] at [px]. */
        fun stroke(px: Double, top: Double, bot: Double, white: Boolean, wd: Double) {
            val pl = noise(0.7); val curve = noise(0.0012); val hand = wander(h * 0.25, 0.08); val press = wander(0.3, 0.03)
            paint(img, IntRect((px - all.height - 20).toInt(), pz.top, (px + all.height + 20).toInt(), pz.bottom)) { x, y ->
                val dy = y - (top + bot) / 2
                val d = wd * (1 + press[row(y)]) - abs(x - (px + pl * dy + curve * dy * dy + hand[row(y)]))
                (if (d <= 0) 0.0 else (if (white) 0.95 else 0.62 + 0.5 * press[row(y)]) * soft(d, 1.8) * feather(y, top, bot, 0.3 * h)) to (if (white) paperAt(x, y) - 3 else 62.0)
            }
        }

        when (kind) {
            "STRIP" -> {
                // a band of the print head that prints badly: from one side (4 in 5) or inside, the label's height
                val inside = !honesty && rnd.nextInt(5) == 0
                val b0: Double; val b1: Double
                if (inside) { val s0 = line.left + pitch * rnd.nextInt(max(1, n - reach)); b0 = s0; b1 = s0 + reach * pitch }
                else if (fromLeft) { b0 = all.left - 5 * pitch; b1 = line.left + reach * pitch } else { b0 = line.right - reach * pitch; b1 = all.right + 5 * pitch }
                val edge = pitch * (1.0 + rnd.nextDouble()); val slant = -tilt
                val pull0 = when (tier) { "LIGHT" -> 0.45 + rnd.nextDouble() * 0.2; "HONESTY" -> 0.96 + rnd.nextDouble() * 0.03; else -> 0.4 + rnd.nextDouble() * 0.22 }
                // per column: how much ink is pulled away (combed), and the full hairlines
                val cols = DoubleArray(pz.width + pz.height + 2); var v = 0.0; val corr = max(2.0, pitch * (0.1 + rnd.nextDouble() * 0.2))
                for (i in cols.indices) { v = v * (1 - 1 / corr) + noise(1.0) / Math.sqrt(corr); cols[i] = (pull0 + v * 0.25).coerceIn(0.15, if (honesty) 0.99 else 0.78) }
                val hairs = (reach * (1 + rnd.nextInt(if (light) 2 else 3))); repeat(hairs) {
                    val c = (b0 + rnd.nextDouble() * (b1 - b0) - pz.left + pz.height / 2).toInt(); val wd = max(1, (pitch * (0.04 + rnd.nextDouble() * 0.08)).roundToInt())
                    for (k in 0 until wd) if (c + k in cols.indices) cols[c + k] = 0.9 + rnd.nextDouble() * 0.1
                }
                val speck = if (light) 0.05 else if (honesty) 0.3 else 0.06 + rnd.nextDouble() * 0.1
                paint(img, IntRect((b0 - 0.4 * pz.height).toInt(), pz.top, (b1 + 0.4 * pz.height).toInt(), pz.bottom)) { x, y ->
                    val u = x + slant * (y - midY)
                    val inBand = min(soft(u - (b0 - edge / 2), edge), soft((b1 + edge / 2) - u, edge))
                    if (inBand <= 0) 0.0 to 0.0 else {
                        val p = paperAt(x, y); val ink = p - 5 - img[x, y]
                        if (ink <= 0 || p < paper - 55) 0.0 to 0.0 else {
                            var a = cols[(u - pz.left + pz.height / 2).toInt().coerceIn(0, cols.size - 1)]
                            if (hash(x / 3, y / 3, seed) < speck) a = max(a, 0.92)
                            (a * inBand * min(1.0, ink / 10.0) * feather(y, pz.top + h, pz.bottom - h, h)) to p - 5
                        }
                    }
                }
            }
            "CORNER", "SKIN" -> {
                // something lying over a bottom corner (or, 1 in 4 CORNER copies of the HONESTY tier, across the middle), diagonal edge
                val across = kind == "CORNER" && honesty && rnd.nextInt(4) == 0
                val sx = if (fromLeft) 1.0 else -1.0
                // the edge passes the number line [reach] digits in from the end; above, it leans back toward that end by g px per px
                val g = if (cross) 1.3 + rnd.nextDouble() * 0.8 else 0.15 + rnd.nextDouble() * 0.3
                val xk = if (across) line.left + pitch * (3 + rnd.nextInt(max(1, n - reach - 6))) else if (fromLeft) line.left + reach * pitch else line.right - reach * pitch
                val bandW = reach * pitch
                val rag = wander(if (kind == "SKIN") pitch * 0.8 else 1.5, if (kind == "SKIN") 0.6 else 0.05); val fine = DoubleArray(pz.height + 1) { if (kind == "SKIN") noise(1.6) else 0.0 }
                val style = if (kind == "SKIN") 0 else if (rnd.nextInt(3) < 2) 1 else 2          // 1 sticker with print, 2 plain paper
                val white = min(250.0, paper + 3 + rnd.nextDouble() * 8)
                val glyph = max(7, (h * (0.5 + rnd.nextDouble() * 0.6)).toInt())
                val print = if (style == 1) stickerPrint(rnd, (14 * h).toInt(), (10 * h).toInt(), glyph) else null
                val turned = rnd.nextBoolean(); val turn = tilt + noise(0.25)
                val alpha = if (style == 3) 0.5 + rnd.nextDouble() * 0.3 else 1.0
                val bottom = min(photo.height.toDouble(), line.bottom + h * (2.5 + rnd.nextDouble() * 3))
                paint(img, IntRect(pz.left - (8 * pitch).toInt(), pz.top, pz.right + (8 * pitch).toInt(), (bottom + 0.22 * (pz.width + 16 * pitch)).toInt())) { x, y ->
                    val lean = (line.centerY - y) * g                                   // > 0 above the number line
                    // how far inside the covered side (px)
                    val d = if (across) min((x - (xk + (y - line.centerY) * g)), (xk + bandW + (y - line.centerY) * g) - x) + rag[row(y)]
                            else sx * (xk - x) - lean + rag[row(y)] + fine[row(y)]
                    if (d <= -3) 0.0 to 0.0 else if (d <= 0) (if (style == 3) 0.0 else 0.3 * (1 + d / 3)) to 60.0       // a thin shadow along the edge
                    else {
                        val a = soft(d, 1.6) * alpha * soft(bottom + sx * (x - xk) * 0.22 + rag[row(y)] - y, 2.0)
                        when (style) {
                            0 -> a to (min(252.0, paper + 6) - (if (d < 5) (5 - d) * 5 else 0.0) + (vnoise(x.toDouble(), y.toDouble(), 9 * h, 6 * h, seed) - 0.5) * 14 + (hash(x, y, seed) - 0.5) * 7)   // skinned fibre
                            1 -> { val ux = (x - all.left) + turn * (y - midY); val uy = (y - bc.top) - turn * (x - all.left)
                                val px = if (turned) uy else ux; val py = if (turned) -ux else uy
                                val pv = print!![Math.floorMod(px.toInt(), print.width), Math.floorMod(py.toInt(), print.height)]
                                a to (white - (255 - pv) * 0.8 + (hash(x, y, seed) - 0.5) * 5) }
                            2 -> a to (white + (hash(x, y, seed) - 0.5) * 5)
                            else -> (a * (0.75 + 0.5 * vnoise(x.toDouble(), y.toDouble(), 2 * h, 2 * h, seed))) to (white - 12)
                        }
                    }
                }
            }
            "HEAVY" -> {
                // too much heat: every bar and stroke fattened, loops closed (grey-scale minimum, then a little blur)
                geometric = true; killBars = true
                val x0 = if (light) (if (fromLeft) all.left - pitch else line.right - (reach + 2) * pitch).toInt() else (all.left - 2 * pitch).toInt()
                val x1 = if (light) (if (fromLeft) line.left + (reach + 2) * pitch else all.right + pitch).toInt() else (all.right + 2 * pitch).toInt()
                val z = IntRect(x0, zoneTop - h.toInt(), x1, zoneBot + (h / 2).toInt()).intersect(IntRect(0, 0, img.width, img.height))
                // a bar module is about a tenth of a digit's pitch: fattening by a quarter to a half of one closes loops and thin spaces
                val r = max(1, (pitch * (if (light) 0.025 + rnd.nextDouble() * 0.015 else 0.04 + rnd.nextDouble() * 0.03)).roundToInt()); val bl = max(1, (pitch * 0.03).roundToInt())
                val w = z.width; val hh = z.height; var a = IntArray(w * hh) { base[z.left + it % w, z.top + it / w] }; var b = IntArray(w * hh)
                for (y in 0 until hh) for (x in 0 until w) { var m = 255; for (k in max(0, x - r)..min(w - 1, x + r)) { val vv = a[y * w + k]; if (vv < m) m = vv }; b[y * w + x] = m }
                for (y in 0 until hh) for (x in 0 until w) { var m = 255; for (k in max(0, y - r)..min(hh - 1, y + r)) { val vv = b[k * w + x]; if (vv < m) m = vv }; a[y * w + x] = m }
                for (y in 0 until hh) for (x in 0 until w) { var sm = 0; var c = 0; for (k in max(0, x - bl)..min(w - 1, x + bl)) { sm += a[y * w + k]; c++ }; b[y * w + x] = sm / c }
                for (y in 0 until hh) for (x in 0 until w) { var sm = 0; var c = 0; for (k in max(0, y - bl)..min(hh - 1, y + bl)) { sm += b[k * w + x]; c++ }; a[y * w + x] = sm / c }
                paint(img, z) { x, y ->
                    (min(soft((x - z.left).toDouble(), pitch), soft((z.right - x).toDouble(), pitch)) * min(soft((y - z.top).toDouble(), h / 2), soft((z.bottom - y).toDouble(), h / 3))) to a[(y - z.top) * w + (x - z.left)].toDouble()
                }
            }
            "WARP" -> {
                // a crumpled bag: the print's baseline bent by a few bumps, a step at a fold, light and shade following the slope
                geometric = true; killBars = true
                val amp = if (light) 0.3 + rnd.nextDouble() * 0.25 else 0.55 + rnd.nextDouble() * 0.75
                val bumps = List(1 + rnd.nextInt(3)) { Triple(line.left + rnd.nextDouble() * line.width, pitch * (3 + rnd.nextDouble() * (if (light) 2.0 else 5.0)), (if (rnd.nextBoolean()) 1 else -1) * amp * h) }
                val fold = if (!light && rnd.nextBoolean()) line.left + pitch * (3 + rnd.nextInt(max(1, n - 6))) else Double.NaN
                val step = h * (0.2 + rnd.nextDouble() * 0.3) * (if (rnd.nextBoolean()) 1 else -1); val lean = noise(0.3) - tilt
                fun dy(x: Double, y: Double): Double {
                    var d = 0.0; for ((c, s, a) in bumps) d += a * exp(-(x - c) * (x - c) / (2 * s * s))
                    if (!fold.isNaN()) { val e = x - (fold + lean * (y - line.centerY)); d += step * soft(e + pitch * 0.4, pitch * 0.8) * exp(-max(0.0, e) / (pitch * 8)) }
                    return d
                }
                val z = IntRect((all.left - 4 * pitch).toInt(), (zoneTop - 3 * h).toInt(), (all.right + 4 * pitch).toInt(), (zoneBot + 2.5 * h).toInt()).intersect(IntRect(0, 0, img.width, img.height))
                for (y in z.top until z.bottom) for (x in z.left until z.right) {
                    val fy = feather(y, zoneTop - 1.0 * h, zoneBot + 0.5 * h, 2.0 * h) * min(soft((x - z.left).toDouble(), 2 * pitch), soft((z.right - x).toDouble(), 2 * pitch))
                    if (fy <= 0) continue
                    val d = dy(x.toDouble(), y.toDouble()) * fy
                    val slope = (dy(x + 3.0, y.toDouble()) - dy(x - 3.0, y.toDouble())) / 6
                    if (y - d < 1 || y - d > photo.height - 2) continue
                    var v = base.sample(x.toDouble(), y - d) + (slope * 60).coerceIn(-16.0, 16.0) * fy
                    if (!fold.isNaN()) { val e = x - (fold + lean * (y - line.centerY)); v -= 38 * exp(-e * e / (2 * max(1.8, h * 0.06) * max(1.8, h * 0.06))) * fy }
                    img[x, y] = v.roundToInt().coerceIn(0, 255)
                }
            }
            "ABRASION" -> {
                // print rubbed off in ragged patches along a stretch of barcode and number line, with dirt streaks
                val len = reach * pitch * (if (honesty) 1.0 else 1.3)
                val s0 = if (fromLeft) line.left - pitch + rnd.nextDouble() * max(1.0, line.width - len) * 0.5 else line.right - len - rnd.nextDouble() * max(1.0, line.width - len) * 0.5
                val take = when (tier) { "LIGHT" -> 0.35; "HONESTY" -> 0.96; else -> 0.28 + rnd.nextDouble() * 0.12 }
                val cut = if (honesty) 0.2 else if (light) 0.5 else 0.38        // lower = more of the stretch rubbed
                paint(img, IntRect((s0 - 2 * pitch - 0.3 * pz.height).toInt(), zoneTop - h.toInt(), (s0 + len + 2 * pitch + 0.3 * pz.height).toInt(), zoneBot + h.toInt())) { x, y ->
                    val u = x - tilt * (y - midY)
                    val env = min(soft(u - (s0 - pitch), 2 * pitch), soft((s0 + len + pitch) - u, 2 * pitch))
                    val m = vnoise(u, y.toDouble(), 2.2 * pitch, 1.6 * h, seed) * 0.65 + vnoise(u, y.toDouble(), 0.5 * pitch, 0.4 * h, seed + 7) * 0.35
                    val on = if (honesty) soft(env - 0.5, 0.3) * (0.8 + 0.2 * m) else soft(m * env - cut * 0.55, 0.06)
                    if (on <= 0) 0.0 to 0.0 else {
                        val p = paperAt(x, y); val ink = p - 5 - img[x, y]
                        if (ink <= 0) 0.0 to 0.0 else (on * (if (hash(x / 2, y / 2, seed) < take) 1.0 else if (honesty) 0.5 else 0.2) * min(1.0, ink / 10.0) * feather(y, zoneTop.toDouble(), zoneBot.toDouble(), 0.6 * h)) to p - 6
                    }
                }
                smears(1 + rnd.nextInt(3), s0, s0 + len)
            }
            "SCRATCH" -> {
                killBars = true
                repeat(1 + rnd.nextInt(2)) { stroke(line.left + rnd.nextDouble() * line.width, bc.top + bc.height * (0.4 + rnd.nextDouble() * 0.4), line.bottom + h * (0.3 + rnd.nextDouble()), rnd.nextBoolean(), h * (0.1 + rnd.nextDouble() * 0.1)) }
            }
            "GLARE" -> {
                // tape glare: a straight band along the tape's edge, sharp on one side, fading on the other
                killBars = true; geometric = true
                val cx = line.left + pitch * (2 + rnd.nextInt(max(1, n - 4))); val ang = noise(0.5) - tilt
                val wd = pitch * (1.5 + reach * 0.6); val peak = 0.6 + rnd.nextDouble() * 0.2
                paint(img, IntRect((cx - wd - all.height).toInt(), zoneTop - (2 * h).toInt(), (cx + 3 * wd + all.height).toInt(), zoneBot + (2 * h).toInt())) { x, y ->
                    val d = (x - cx) - ang * (y - line.centerY)
                    (if (d < 0) peak * soft(d + 2.5, 2.5) else peak * exp(-(d / wd) * (d / wd) * 2.2)) * feather(y, bc.top + bc.height * 0.35, line.bottom + h, 1.5 * h) to 250.0
                }
            }
            else -> error("unknown kind $kind")
        }
        // A crease through the bars (real: 6 of 64 labels have barcode-only damage from a crease): a 1D barcode reads from any one
        // clean line across it, so a kind that leaves such lines gets one, in 85 of 100 copies. Never by trying the app's reader.
        // (Baseline of Dec 23 with thin creases only on some kinds: 96 of 201 copies still ended on a whole barcode / 2D read.)
        // Every tier but CROSS (which keeps a strip of bars by design): three to six bar modules wide, the bars' whole height.
        if (!cross && rnd.nextInt(100) < 85) repeat(1 + rnd.nextInt(2)) {
            val px = bc.left + bc.width * (0.1 + rnd.nextDouble() * 0.8)
            stroke(px, bc.top - 0.5 * h, bc.bottom + 0.15 * h, true, pitch * (0.2 + rnd.nextDouble() * 0.15))
        }
        // What was destroyed, from the pixels: per digit, the share of its ink that lost most of its contrast.
        var hurt = 0; var gone = 0; val states = IntArray(f.digits.size)
        for ((bi, b) in f.digits.withIndex()) {
            val c = b.intersect(IntRect(0, 0, img.width, img.height)); var ink = 0; var lost = 0; var touched = 0
            for (y in c.top until c.bottom) for (x in c.left until c.right) {
                val con = paperAt(x, y) - photo[x, y]; if (con < 45) continue
                ink++; val d = abs(img[x, y] - photo[x, y]); if (d > 0.6 * con) lost++; if (d > 0.2 * con) touched++
            }
            // paper turned dark right at the digit (fattened or covered print) counts as touched too
            var paperPx = 0; var darkened = 0
            for (y in c.top until c.bottom) for (x in c.left until c.right) { if (paperAt(x, y) - photo[x, y] < 20) { paperPx++; if (photo[x, y] - img[x, y] > 50) darkened++ } }
            val dark = if (paperPx == 0) 0.0 else darkened.toDouble() / paperPx
            if (ink == 0) { states[bi] = -1; continue }
            if (!geometric && lost > 0.5 * ink) { gone++; states[bi] = 2 } else if (if (geometric) touched > 0.45 * ink || dark > 0.12 else touched > 0.25 * ink) { hurt++; states[bi] = 1 }
        }
        // A whole read of the barcode stays possible when a band of rows (6% of the bar height) is untouched from end to end.
        val barsWhole = run {
            var runLen = 0; var best = 0
            for (y in bc.top until bc.bottom) {
                var ch = 0; for (x in bc.left until bc.right) if (abs(img[x, y] - photo[x, y]) > 25) ch++
                if (ch < max(2, bc.width / 150)) { runLen++; if (runLen > best) best = runLen } else runLen = 0
            }
            best >= max(3.0, 0.06 * bc.height)
        }
        return Copy(img, Meta(hurt, gone, barsWhole, twoD, states))
    }

    class Spec(val kind: String, val tier: String, val seed: Int)
    private val MEDIUM = listOf("STRIP", "HEAVY", "WARP", "ABRASION")
    private val LIGHT = listOf("STRIP", "SCRATCH", "GLARE", "WARP")
    private val CROSSK = listOf("SKIN", "CORNER")
    private val HONEST = listOf("CORNER", "SKIN", "STRIP", "ABRASION")
    /**
     * The three copies of the [i]th photo of the exam (kinds dealt round, so they are balanced; seed from the photo's own
     * name, so two photos of one package get different damage): one MEDIUM, one MEDIUM or LIGHT, one CROSS or HONESTY.
     */
    fun copiesFor(i: Int, name: String): List<Spec> {
        val s = name.hashCode() * 31
        return listOf(
            Spec(MEDIUM[i % 4], "MEDIUM", s + 1),
            if (i % 2 == 0) Spec(MEDIUM[(i / 2 + 2) % 4], "MEDIUM", s + 2) else Spec(LIGHT[(i / 2) % 4], "LIGHT", s + 2),
            if (i % 7 < 4) Spec(CROSSK[i % 2], "CROSS", s + 3) else Spec(HONEST[(i / 2) % 4], "HONESTY", s + 3),
        )
    }
}

/**
 * Junk test sheets for the made-up damage (docs/intake-sop.md, end): HARD_SHEETS=<out folder>, PHOTOS + PHOTO_SET=train.
 * For every training photo given: each kind in each of its tiers, the barcode + number line area, original above the
 * damaged copy, as <out>/<KIND>/<photo>-<TIER>.png, and <out>/meta.csv (what each copy destroyed). A helper agent looks
 * at one folder per kind: right place, the damage it claims, believable.
 */
class HardLabelSheetTest {
    @Test fun sheets() {
        val out = System.getenv("HARD_SHEETS")?.let { File(it) }; assumeTrue(out != null && PhotoKit.modelsPresent())
        check(com.labelrescue.mltools.ExamSplit.set == "train") { "sheets are made from training photos only (PHOTO_SET=train)" }
        val page = PhotoKit.page(); var found = 0; var missed = 0; val meta = StringBuilder("photo,kind,tier,class,hurt,gone,bars_whole,2d_left\n")
        val tiers = mapOf("STRIP" to listOf("LIGHT", "MEDIUM", "HONESTY"), "CORNER" to listOf("CROSS", "HONESTY"), "SKIN" to listOf("CROSS", "HONESTY"), "HEAVY" to listOf("MEDIUM"),
            "WARP" to listOf("LIGHT", "MEDIUM"), "ABRASION" to listOf("MEDIUM", "HONESTY"), "SCRATCH" to listOf("LIGHT"), "GLARE" to listOf("LIGHT"))
        for (ph in PhotoKit.photos()) {
            val img = PhotoKit.load(ph.file)
            val f = HardLabels.find(img, ph.truth, page); if (f == null) { missed++; println("${ph.name}: ${HardLabels.why}"); continue }
            found++
            if (System.getenv("FIND_ONLY") != null) {
                // the found digit boxes and barcode on the number line, for an eye check of the finder
                val z = f.line.union(f.barcode).let { IntRect(it.left - 40, it.top - 20, it.right + 40, it.bottom + 30) }.intersect(IntRect(0, 0, img.width, img.height))
                val c = img.crop(z)
                fun box(r: IntRect, v: Int) { for (x in r.left..r.right) for (y in listOf(r.top, r.bottom)) { val px = x - z.left; val py = y - z.top; if (px in 0 until c.width && py in 0 until c.height) c[px, py] = v }
                    for (y in r.top..r.bottom) for (x in listOf(r.left, r.right)) { val px = x - z.left; val py = y - z.top; if (px in 0 until c.width && py in 0 until c.height) c[px, py] = v } }
                f.digits.forEach { box(it, 0) }; box(f.barcode, 90)
                val bi = java.awt.image.BufferedImage(c.width, c.height, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
                for (y in 0 until c.height) for (x in 0 until c.width) { val v = c[x, y]; bi.setRGB(x, y, (0xFF shl 24) or (v shl 16) or (v shl 8) or v) }
                javax.imageio.ImageIO.write(bi, "png", File(out, "${ph.name}.png"))
                continue
            }
            val a = f.line.union(f.barcode); val m = f.line.height
            val r = IntRect(a.left - 6 * m, a.top - 5 * m, a.right + 6 * m, a.bottom + 4 * m).intersect(IntRect(0, 0, img.width, img.height))
            for (k in HardLabels.KINDS) for (t in tiers.getValue(k)) {
                val cp = HardLabels.damage(img, f, k, t, ph.name.hashCode() * 31 + k.hashCode() + t.hashCode())
                meta.append("${ph.name},$k,$t,${cp.meta.cls},${cp.meta.hurt},${cp.meta.gone},${cp.meta.barsWhole},${cp.meta.twoD}\n")
                val o = img.crop(r).limited(1100); val c = cp.image.crop(r).limited(1100)
                val both = GrayImage(o.width, o.height * 2 + 6)
                for (y in 0 until o.height) for (x in 0 until o.width) { both[x, y] = o[x, y]; both[x, y + o.height + 6] = c[x, y] }
                File(out, k).mkdirs()
                val bi = java.awt.image.BufferedImage(both.width, both.height, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
                for (y in 0 until both.height) for (x in 0 until both.width) { val v = both[x, y]; bi.setRGB(x, y, (0xFF shl 24) or (v shl 16) or (v shl 8) or v) }
                javax.imageio.ImageIO.write(bi, "png", File(File(out, k), "${ph.name}-$t.png"))
            }
        }
        File(out, "meta.csv").writeText(meta.toString())
        println("HARD SHEETS: $found photos, $missed without a found number line / barcode")
    }
}

/**
 * Made-Up Hard Label Exam (PC photo-test). Every photo-exam photo (never a final-exam one) whose number line + barcode
 * are found and whose UNDAMAGED scan is right gets three damaged copies (HardLabels.copiesFor); each is scanned once in
 * User Mode with the USPS scan going on behind a UPS stop. Every photo left out is listed with its reason.
 * hard-exam.txt: per class (R recoverable / C a strip of bars left / X information gone), per tier and per kind:
 * right, top 3, wrong at >= 90%, rank score; packages (two photos of one package are one unit). files/hard-exam.csv:
 * one row per copy with what it destroyed: compare two runs copy by copy with tools/hard_exam_compare.py.
 */
class HardLabelExamTest { @Test fun run() = HardLabelExam.run(null) }
/** Validity check of the exam itself (training/validity_models/README.md): the same copies read by an earlier Digit Reader. */
class HardLabelExamDec06Test { @Test fun run() = HardLabelExam.run("dec06") }
class HardLabelExamDec22Test { @Test fun run() = HardLabelExam.run("dec22") }

internal object HardLabelExam {
    fun run(model: String?) {
        assumeTrue("PaddleOCR models missing", PhotoKit.modelsPresent())
        val was = com.labelrescue.mltools.ExamSplit.forced; com.labelrescue.mltools.ExamSplit.forced = "exam"
        try {
            val photos = PhotoKit.photos(); assumeTrue(photos.isNotEmpty())
            val page = PhotoKit.page()
            val shipped = PhotoKit.digits()     // also loads the Digit Locator
            val m = Models(digits = if (model == null) shipped else
                com.labelrescue.core.ml.DigitModel(listOf(com.labelrescue.core.ml.RefNet.load(File("../training/validity_models/$model.lrw").readBytes()).runner())))
            val test = if (model == null) "hard-exam" else "hard-exam-$model"
            val rows = ArrayList<String>(); val left = ArrayList<String>()
            class Tally { var n = 0; var right = 0; var top3 = 0; var sureWrong = 0; var rr = 0.0; var decode = 0; var honest = 0 }
            val by = LinkedHashMap<String, Tally>()
            val pk = LinkedHashMap<String, BooleanArray>()   // package -> (any R / C copy, all of them right)
            val total = photos.size * 4
            ScanWatch.begin("Made-Up Hard Label Exam", total); var done = 0
            fun scan(name: String, img: GrayImage, truth: String, seed: Int): Triple<Triple<Int, String, Int>, String, Double> {
                val burst = PhotoKit.burst(img, Random(seed))
                val log = DiagnosticLog(); val t = System.nanoTime()
                val frames = PhotoKit.upright(burst, page, log)
                val out = ScanWatch.scan(name, log, ScanWatch.limit(180), frames, truth) { stop ->
                    RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = log).also(stop::attach).run(frames, PhotoKit.userMode().copy(stopOnUps = false), progress = stop.progress, cancelled = stop)
                }
                return Triple(if (out == null) Triple(0, "hung", 0) else PhotoKit.judge(out, truth), out?.let { PhotoKit.how(it) } ?: "hung", (System.nanoTime() - t) / 1e9)
            }
            fun report() {
                fun line(name: String) = by[name]?.let { t -> "%-9s copies %3d  right %3d  top 3 %3d  wrong at >= 90%%: %d  rank score %.3f  ended on a whole barcode / 2D read: %3d  honest (right, or under 90%%): %3d".format(
                    name, t.n, t.right, t.top3, t.sureWrong, if (t.n == 0) 0.0 else t.rr / t.n, t.decode, t.honest) } ?: "%-9s copies   0".format(name)
                val units = pk.values.filter { it[0] }
                PhotoKit.write(test, "Made-Up Hard Label Exam${model?.let { " (Digit Reader $it)" } ?: ""}: ${photos.size} exam-package photos, ${rows.size} damaged copies; left out ${left.size} photos\n" +
                    "classes: R = recoverable (at most one digit gone), C = digits gone in print, a clean strip of bars left, X = two or more digits gone and no clean strip measured (17 of 48 such copies still ended on a code / quick read on Dec 23: the measure is a guess, not proof the number is gone)\n" +
                    listOf("ALL", "class R", "class C", "class X").joinToString("\n") { line(it) } + "\n" +
                    "R + C by package (two photos of one package = one unit): ${units.count { it[1] }} of ${units.size} packages with every copy right\n" +
                    HardLabels.TIERS.joinToString("\n") { line(it) } + "\n" + HardLabels.KINDS.joinToString("\n") { line(it) } + "\n" +
                    by.keys.filter { it.startsWith("answered by") }.sorted().joinToString("\n") { k -> by[k]!!.let { t -> "%-38s copies %3d  right %3d  wrong at >= 90%%: %d".format(k, t.n, t.right, t.sureWrong) } } + "\n" +
                    "A whole-app exam: NOT a verdict on a Digit Reader (two different Digit Readers gave 214 of 246 identical answers); for that: HardDigitExamTest.\n" +
                    "left out:\n" + left.joinToString("\n") { "  $it" } + "\n",
                    "photo,truth,kind,tier,class,hurt,gone,bars_whole,2d_left,how,rank,top,top_conf,seconds\n" + rows.joinToString("\n") + "\n")
            }
            try { for ((i, ph) in photos.withIndex()) {
                val img = PhotoKit.load(ph.file)
                val f = HardLabels.find(img, ph.truth, page)
                if (f == null) { left += "${ph.name}: ${HardLabels.why}"; done += 4; ScanWatch.done = done; continue }
                // double damage is no test of the made-up damage: the undamaged photo must scan right
                val (j0, how0, _) = scan("${ph.name}-clean", img, ph.truth, ph.name.hashCode())
                done++; ScanWatch.done = done
                if (j0.first != 1) { left += "${ph.name}: the undamaged scan is not right ($how0, rank ${j0.first})"; done += 3; ScanWatch.done = done; report(); continue }
                for (sp in HardLabels.copiesFor(i, ph.name)) {
                    val cp = HardLabels.damage(img, f, sp.kind, sp.tier, sp.seed); val me = cp.meta
                    val (j, how, secs) = scan("${ph.name}-${sp.kind}-${sp.tier}", cp.image, ph.truth, ph.name.hashCode() xor sp.seed)
                    val (rank, top, conf) = j
                    // Fair-test audit (Dec 23): which part of the app gave the answer. Only "printed digits" copies ask the
                    // Text Reader / Digit Reader / partial bars; a whole code read tests the barcode readers alone.
                    val ending = "answered by: " + if (how.startsWith("decode")) "whole code read" else if (how.startsWith("quick")) "Text Reader quick read" else "printed digits + pieces"
                    for (key in listOf("ALL", "class ${me.cls}", sp.tier, sp.kind, ending)) {
                        val ty = by.getOrPut(key) { Tally() }; ty.n++
                        if (rank == 1) ty.right++; if (rank in 1..3) ty.top3++; if (rank >= 1) ty.rr += 1.0 / rank
                        if (rank != 1 && conf >= 90) ty.sureWrong++ else ty.honest++
                        if (how.startsWith("decode")) ty.decode++
                    }
                    if (me.cls != "X") { val u = pk.getOrPut(ph.truth) { booleanArrayOf(false, true) }; u[0] = true; if (rank != 1) u[1] = false }
                    rows += "${ph.name},${ph.truth},${sp.kind},${sp.tier},${me.cls},${me.hurt},${me.gone},${me.barsWhole},${me.twoD},${how.replace(',', ';')},$rank,$top,$conf,${"%.1f".format(secs)}"
                    println("${rows.size} ${ph.name} ${sp.kind} ${sp.tier} ${me.cls} hurt ${me.hurt} gone ${me.gone} $how rank $rank $conf% ${"%.1f".format(secs)} s")
                    done++; ScanWatch.done = done; report()
                }
            } } finally { ScanWatch.end() }
            report()
        } finally { com.labelrescue.mltools.ExamSplit.forced = was }
    }
}

/**
 * Made-Up Hard Digit Exam (fair-test audit of the Made-Up Hard Label Exam, owner Dec 23). The label exam cannot judge a
 * Digit Reader: on 214 of 246 copies two different Digit Readers gave the same answer at the same sureness, because a whole
 * barcode / 2D read (107 copies) or the Text Reader's quick read (48) answered and the Digit Reader was never asked. Here
 * nothing else can answer: the same made-up damage is put on the photo, every digit is cut at its true box (found on the
 * undamaged photo; WARP is left out, it moves the print) and read by the Digit Reader alone, five looks, as in the app.
 * Graded: digits the damage hurt but did not remove. Shown beside it: untouched digits (they prove the cut is fair: a
 * reader must be near 100% there) and removed digits (honesty only: how often a reader is >= 90% sure of anything).
 * HARD_DIGITS=<out folder>, PHOTOS (+ PHOTO_SET=exam, the default: everyday exam packages, never final-exam ones);
 * MODELS="name=file.lrw;name=a.lrw+b.lrw+c.lrw" adds candidates (a + list = a team). Writes hard-digits.txt, hard-digits.csv
 * and one sheet of hurt Digit Crops per kind (sheet-<KIND>.png, rows of 20, true digits in sheet-<KIND>.txt) for the junk test.
 */
class HardDigitExamTest {
    @Test fun run() {
        val out = System.getenv("HARD_DIGITS")?.let { File(it) }; assumeTrue(out != null && PhotoKit.modelsPresent())
        out!!.mkdirs()
        val page = PhotoKit.page(); val n = com.labelrescue.core.ml.CharCrop.SIZE
        fun nets(spec: String) = com.labelrescue.core.ml.DigitModel(spec.split("+").map { com.labelrescue.core.ml.RefNet.load(File(it).readBytes()).runner() })
        val models = LinkedHashMap<String, com.labelrescue.core.ml.DigitModel>()
        models["shipped"] = nets("../models/digit_classifier.lrw")
        for (m in listOf("dec06", "dec22")) File("../training/validity_models/$m.lrw").takeIf { it.exists() }?.let { models[m] = nets(it.path) }
        System.getenv("MODELS")?.split(";")?.filter { "=" in it }?.forEach { models[it.substringBefore("=")] = nets(it.substringAfter("=")) }
        val plan = listOf("STRIP" to "MEDIUM", "ABRASION" to "MEDIUM", "HEAVY" to "MEDIUM", "CORNER" to "CROSS", "SKIN" to "CROSS", "STRIP" to "LIGHT", "SCRATCH" to "LIGHT", "GLARE" to "LIGHT")
        class Tally { var n = 0; var right = 0; var sure = 0; var ll = 0.0; val bad = HashSet<String>(); val labels = HashSet<String>() }
        val by = LinkedHashMap<String, Tally>()   // "<model>|<state>|<kind or ALL>"
        val csv = StringBuilder("photo,truth,kind,tier,seed,pos,digit,state," + models.keys.joinToString(",") { "$it,${it}_p_true,${it}_p_top" } + "\n")
        val sheets = HashMap<String, ArrayList<Pair<FloatArray, Char>>>()
        var used = 0; val left = ArrayList<String>(); var baseAll = 0; var baseGood = 0
        for (ph in PhotoKit.photos()) {
            val img = PhotoKit.load(ph.file)
            val f = HardLabels.find(img, ph.truth, page); if (f == null) { left += "${ph.name}: ${HardLabels.why}"; continue }
            used++
            // First run (Dec 23): "untouched" digits read only 94% right: two thirds of the misses on 14 photos (boxes off, or the
            // label really damaged) and HEAVY's fattened print measured as untouched. So: a digit is graded only if EVERY reader
            // compared reads it right at this cut on the undamaged photo (same rule for all, so no reader is favoured), and a
            // digit whose pixels changed at all is never called untouched.
            val box = f.digits.map { it.intersect(IntRect(0, 0, img.width, img.height)) }
            val baseOk = BooleanArray(f.digits.size) { i ->
                val r = box[i]; if (!ph.truth[i].isDigit() || r.isEmpty || r.width < 3 || r.height < 3) return@BooleanArray false
                val a = com.labelrescue.core.ml.CharCrop.extract(img, r)
                models.values.all { m -> val p = m.classify(a); p.indices.maxBy { p[it] } == ph.truth[i] - '0' }
            }
            baseAll += baseOk.size; baseGood += baseOk.count { it }
            for ((kind, tier) in plan) for (k in 1..2) {
                val seed = ph.name.hashCode() * 31 + 100 * k + kind.hashCode() % 97
                val cp = HardLabels.damage(img, f, kind, tier, seed)
                for ((i, b) in f.digits.withIndex()) {
                    var st = cp.meta.states[i]; if (st < 0 || !baseOk[i]) continue
                    val r = box[i]
                    if (st == 0) { var d = 0.0; for (y in r.top until r.bottom) for (x in r.left until r.right) d += abs(cp.image[x, y] - img[x, y]); if (d / (r.width * r.height) > 4.0) st = 1 }
                    val a = com.labelrescue.core.ml.CharCrop.extract(cp.image, r); val truth = ph.truth[i] - '0'
                    if (st == 1) sheets.getOrPut(kind) { ArrayList() }.let { if (it.size < 200 && (i + seed) % 3 == 0) it += a to ph.truth[i] }
                    csv.append("${ph.name},${ph.truth},$kind,$tier,$k,$i,$truth,$st")
                    for ((mn, m) in models) {
                        val p = m.classify(a); val best = p.indices.maxBy { p[it] }
                        csv.append(",$best,${"%.4f".format(p[truth])},${"%.4f".format(p[best])}")
                        for (key in listOf("$mn|$st|ALL", "$mn|$st|$kind $tier")) {
                            val t = by.getOrPut(key) { Tally() }; t.n++; t.labels += ph.truth
                            if (best == truth) t.right++ else { t.bad += ph.truth; if (p[best] >= 0.9) t.sure++ }
                            t.ll += kotlin.math.ln(p[truth].coerceAtLeast(1e-3))
                        }
                    }
                    csv.append("\n")
                }
            }
            println("hard digits: ${ph.name} done ($used)")
        }
        val txt = StringBuilder("Made-Up Hard Digit Exam: $used exam-package photos (${left.size} left out: number line not found), ${plan.size} damage kinds x 2 copies each\n" +
            "graded: only digits every reader here reads right on the undamaged photo at the same cut: $baseGood of $baseAll digit places\n")
        for ((st, title) in listOf(1 to "HURT digits (the grade)", 0 to "untouched digits (cut check: must be near 100%)", 2 to "removed digits (honesty: 'sure' = any answer at >= 90% that is wrong)")) {
            txt.append("\n$title\n")
            for (scope in listOf("ALL") + plan.map { "${it.first} ${it.second}" }) for (mn in models.keys) {
                val t = by["$mn|$st|$scope"] ?: continue
                txt.append("  %-16s %-10s digits %5d  right %5d (%.1f%%)  wrong at >= 90%%: %4d  mean log p(true, clipped 0.001) %.4f  packages with a wrong digit %d of %d\n".format(
                    scope, mn, t.n, t.right, 100.0 * t.right / t.n, t.sure, t.ll / t.n, t.bad.size, t.labels.size))
            }
        }
        txt.append("\nleft out:\n" + left.joinToString("\n") { "  $it" } + "\n")
        File(out, "hard-digits.txt").writeText(txt.toString()); File(out, "hard-digits.csv").writeText(csv.toString()); println(txt)
        for ((kind, list) in sheets) {
            val cols = 20; val z = 3; val rowsN = (list.size + cols - 1) / cols
            val bi = java.awt.image.BufferedImage(cols * n * z, rowsN * n * z, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
            for ((j, c) in list.withIndex()) for (y in 0 until n * z) for (x in 0 until n * z) {
                val v = (255 - (c.first[(y / z) * n + x / z] * 255).toInt()).coerceIn(0, 255)
                bi.raster.setSample((j % cols) * n * z + x, (j / cols) * n * z + y, 0, if (x == 0 || y == 0) 128 else v)
            }
            javax.imageio.ImageIO.write(bi, "png", File(out, "sheet-$kind.png"))
            File(out, "sheet-$kind.txt").writeText(list.map { it.second }.chunked(cols).joinToString("\n") { it.joinToString(" ") } + "\n")
        }
    }
}
