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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Made-Up Hard Labels (owner, Dec 23: the real cards score so close to 100% that models cannot be told apart, and real
 * hard labels are few). A clean photo gets damage of one of the kinds seen on the owner's real labels, drawn over the
 * USPS barcode AND the number line (a 1D barcode reads from any one clean line across it, so the damage runs the
 * barcode's full height), and its 2D codes are scuffed, so the scan has to work from damaged bars and damaged digits.
 * The photo is damaged before the burst is made, so every frame shows the same damage with its own shake and blur.
 *
 * Kinds and the real labels they are modelled on (training/postage_eye_notes.txt):
 *  VOID     dead print-head lines: thin unprinted stripes down through bars and digits (182842, 161316, 154815)
 *  STICKER  a small white sticker over one end of the number line and barcode (155056: a UPS sticker over ~8 digits)
 *  TEAR     the label torn away at one end, cardboard showing (torn labels of the Dec exports)
 *  GLARE    tape glare: a washed-out patch over bars and digits (154927, 170057)
 *  FADE     thin, grey, low-contrast print with dropouts (155124, 182601)
 *  SMEAR    dirty streaks under tape running down across the number line (160037)
 *  CREASE   a fold through the digits: a dark crease line with the print shifted across it (155056, 174643), plus a pen / scuff stroke (154758)
 *
 * Test material only: made from exam-package photos, never written to disk as training data, never used by a trainer.
 * It ranks below real hard labels: it holds only the damage we thought of.
 */
object HardLabels {
    val KINDS = listOf("VOID", "STICKER", "TEAR", "GLARE", "FADE", "SMEAR", "CREASE")

    class Found(val line: IntRect, val digits: List<IntRect>, val barcode: IntRect)

    /** The printed number line of [truth] (text reader on the photo) and the barcode right above it; null when not found. */
    fun find(photo: GrayImage, truth: String, text: TextRecognizer): Found? {
        val small = photo.limited(2560); val f = photo.width.toDouble() / small.width
        val page = text.recognize(small)
        val best = page.lines.mapNotNull { l ->
            val ds = l.elements.flatMap { it.symbols }.filter { it.text.length == 1 && it.text[0].isDigit() && it.box != null }
            val s = ds.joinToString("") { it.text }
            if (s.length < truth.length - 2 || s.length > truth.length + 2) return@mapNotNull null
            val same = if (s.length == truth.length) s.indices.count { s[it] == truth[it] } else 0
            if (same < truth.length - 3) null else ds to same
        }.maxByOrNull { it.second }?.first ?: return null
        fun up(r: IntRect) = IntRect((r.left * f).toInt(), (r.top * f).toInt(), (r.right * f).roundToInt(), (r.bottom * f).roundToInt())
        val digits = best.map { up(it.box!!) }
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
        if (bottom < 0 || bottom - top < h) return null
        var bl = x1; var br = x0
        val mid = (top + bottom) / 2
        for (x in x0..x1) if (photo[x, mid] < th) { if (x < bl) bl = x; if (x > br) br = x }
        if (br - bl < 0.85 * w || bl > line.left + w / 10 || br < line.right - w / 10) return null   // the barcode spans the number line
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

    /** The damaged copy of [photo]. Same [seed] = same damage. */
    fun damage(photo: GrayImage, f: Found, kind: String, seed: Int): GrayImage {
        val rnd = Random(seed); val img = photo.copy()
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
        val pz = IntRect(max(0, (all.left - 6 * pitch).toInt()), max(0, (zoneTop - 5 * h).toInt()), min(photo.width, (all.right + 6 * pitch).toInt()), min(photo.height, (zoneBot + 5 * h).toInt()))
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
        /** 1 inside the print zone's rows, falling to 0 over [edge] px above and below: no damage ends on a ruled line. */
        fun feather(y: Int, top: Double, bot: Double, edge: Double) = min(soft(y - (top - edge), edge), soft((bot + edge) - y, edge))
        // What lies beside the label (the box): the shade a tear or a lifted end shows.
        val board = run {
            val side = IntRect(max(0, (all.left - 14 * pitch).toInt()), max(0, (zoneTop - 8 * h).toInt()), min(photo.width, (all.right + 14 * pitch).toInt()), min(photo.height, (zoneBot + 8 * h).toInt()))
            val dark = pct(photo, side, 0.12).toDouble()
            (if (paper - dark > 60) dark + 25 else paper - 85).coerceIn(55.0, 150.0)
        }
        when (kind) {
            "VOID" -> repeat(2 + rnd.nextInt(3)) {
                // an unprinted stripe down the whole print, square to the number line
                val cx = line.left + pitch * (0.5 + rnd.nextInt(n)) + noise(pitch * 0.4)
                val wd = pitch * (0.22 + rnd.nextDouble() * 0.45); val slant = -tilt
                val strength = 0.82 + rnd.nextDouble() * 0.18
                paint(img, IntRect((cx - wd - 0.4 * pz.height).toInt(), pz.top, (cx + wd + 0.4 * pz.height).toInt(), pz.bottom)) { x, y ->
                    val d = wd / 2 - abs(x - (cx + slant * (y - line.centerY)))
                    if (d <= 0) 0.0 to 0.0 else {
                        val p = paperAt(x, y); val ink = p - 4 - img[x, y]          // only print goes missing: paper stays as it is
                        (if (ink <= 0) 0.0 else strength * soft(d, 1.5) * min(1.0, ink / 10.0)) to p - 4
                    }
                }
            }
            "STICKER" -> {
                // a small sticker over one END of the number line and the barcode above it
                val k = 4 + rnd.nextInt(5); val left = rnd.nextBoolean()
                val edge = if (left) line.left + pitch * k else line.right - pitch * k
                val sx0 = if (left) min(line.left, bc.left) - pitch * (1.5 + rnd.nextDouble() * 2) else edge
                val sx1 = if (left) edge else max(line.right, bc.right) + pitch * (1.5 + rnd.nextDouble() * 2)
                val sy0 = bc.top + bc.height * (0.05 + rnd.nextDouble() * 0.35); val sy1 = line.bottom + h * (0.6 + rnd.nextDouble() * 1.2)
                val turn = tilt + noise(0.06); val white = min(250.0, paper + 4 + rnd.nextDouble() * 8)
                val mx = (sx0 + sx1) / 2; val my = (sy0 + sy1) / 2; val rad = h * 0.25
                // its print: a few rows of small characters of uneven width, two short bold words
                val rows = 4 + rnd.nextInt(3); val glyph = h * (0.28 + rnd.nextDouble() * 0.12)
                val skip = IntArray(rows) { rnd.nextInt(7) }; val bold = rnd.nextInt(rows)
                val shade = DoubleArray(64) { 50.0 + rnd.nextDouble() * 35 }
                paint(img, IntRect((sx0 - 3 * h).toInt(), (sy0 - 3 * h).toInt(), (sx1 + 3 * h).toInt(), (sy1 + 3 * h).toInt())) { x, y ->
                    val ux = (x - mx) + turn * (y - my) + mx; val uy = (y - my) - turn * (x - mx) + my
                    // rounded corners
                    val dx = min(ux - sx0, sx1 - ux); val dy = min(uy - sy0, sy1 - uy)
                    val d = if (dx < rad && dy < rad) rad - Math.hypot(rad - dx, rad - dy) else min(dx, dy)
                    if (d <= 0) {
                        // a soft shadow below and to the right of the sticker
                        val sd = if (ux - sx1 > -rad || uy - sy1 > -rad) -d else 99.0
                        (if (sd < h * 0.18 && (ux > sx0 + rad) && (uy > sy0 + rad)) 0.35 * (1 - sd / (h * 0.18)) else 0.0) to 40.0
                    } else {
                        val ry = (uy - sy0 - h * 0.3) / (glyph * 1.7); val r = ry.toInt()
                        val inRow = ry >= 0 && r < rows && (ry - r) < 0.55
                        val gx = ((ux - sx0 - h * 0.3) / (glyph * 0.62)); val g = gx.toInt()
                        val on = inRow && gx >= 0 && ux < sx1 - h * 0.3 && Math.floorMod(g * 31 + r * 17 + seed, 7) != skip[r] && (gx - g) < (if (r == bold) 0.82 else 0.6) &&
                            Math.floorMod((g * 131 + ((ry - r) * 6).toInt() * 71 + seed), 5) != 0
                        soft(d, 1.6) to (if (on) shade[Math.floorMod(g + r * 7, 64)] else white + noise(2.5))
                    }
                }
            }
            "TEAR" -> {
                // one end of the label is gone: from a ragged edge outward the box shows, to the side of the photo
                val k = 3 + rnd.nextInt(6); val left = rnd.nextBoolean()
                val base = if (left) line.left + pitch * k else line.right - pitch * k
                val lean = noise(0.3) - tilt; val bow = (0.6 + rnd.nextDouble()) / (all.height * 3.0)
                val rag = wander(pitch * 0.9, 0.7); val fine = DoubleArray(pz.height + 1) { noise(1.5) }
                val y0 = max(0, (zoneTop - 7 * h).toInt()); val y1 = min(photo.height, (zoneBot + 7 * h).toInt())
                val grain = wander(10.0, 1.2)
                val flute = h * (0.35 + rnd.nextDouble() * 0.2)
                paint(img, IntRect(if (left) 0 else (base - all.height).toInt(), y0, if (left) (base + all.height).toInt() else photo.width, y1)) { x, y ->
                    val dy = y - midY
                    // the tear bows back toward the missing end above and below the print, so the torn piece has no straight side
                    val e = base + lean * dy + rag[row(y)] + fine[row(y)] + (if (left) -1 else 1) * bow * dy * dy
                    val d = if (left) e - x else x - e
                    when {
                        d > 4 -> 1.0 to board + grain[row(y)] * 0.6 + noise(5.0) + 3.0 * kotlin.math.sin((x * 0.2 + y) / flute)
                        d > 0 -> 1.0 to min(255.0, paper + 6) - (4 - d) * 6 + noise(6.0)                  // torn paper fibre: light, uneven
                        d > -2.5 -> 0.3 to 70.0                                                         // the lifted edge's thin shadow
                        else -> 0.0 to 0.0
                    }
                }
            }
            "GLARE" -> repeat(1 + rnd.nextInt(2)) {
                // always over part of the number line, reaching up into the bars
                val cx = line.left + rnd.nextDouble() * line.width; val cy = line.centerY - rnd.nextDouble() * bc.height * 0.25
                val rx = pitch * (2.5 + rnd.nextDouble() * 4); val ry = all.height * (0.5 + rnd.nextDouble() * 0.6)
                val lean = noise(0.5); val peak = 0.88 + rnd.nextDouble() * 0.1
                paint(img, IntRect((cx - 2 * rx - ry).toInt(), (cy - 2 * ry - rx).toInt(), (cx + 2 * rx + ry).toInt(), (cy + 2 * ry + rx).toInt())) { x, y ->
                    val u = (x - cx) + lean * (y - cy); val v = (y - cy)
                    val q = (u / rx) * (u / rx) + (v / ry) * (v / ry)
                    peak * exp(-q * q * 1.2) to 252.0
                }
            }
            "FADE" -> {
                // thin grey print: the ink pulled most of the way to the paper, uneven along the print head, dying away past the print
                val keep = 0.22 + rnd.nextDouble() * 0.16
                val band = DoubleArray(pz.width + 1); var b = 0.0
                for (i in band.indices) { b = (b * 0.985 + noise(0.035)).coerceIn(-0.25, 0.25); band[i] = b }
                paint(img, pz) { x, y ->
                    val a = (1 - keep + band[(x - pz.left + ((y - midY) * tilt).toInt()).coerceIn(0, band.size - 1)]).coerceIn(0.4, 0.97)
                    val p = paperAt(x, y); val ink = p - 6 - img[x, y]
                    val fx = min(soft(x - (all.left - 3 * pitch), 2 * pitch), soft((all.right + 3 * pitch) - x, 2 * pitch))
                    (if (ink <= 0) 0.0 else a * min(1.0, ink / 12.0) * fx * feather(y, bc.top - 0.2 * h, line.bottom + 0.1 * h, 0.7 * h)) to p - 6
                }
            }
            "SMEAR" -> repeat(3 + rnd.nextInt(4)) {
                // dirt dragged under the tape: uneven dark streaks of their own length, never straight, never ending level
                val cx = line.left + rnd.nextDouble() * line.width; val wd = pitch * (0.5 + rnd.nextDouble() * 1.6)
                val slant = -tilt + noise(0.12); val dark = 30.0 + rnd.nextDouble() * 45; val peak = 0.6 + rnd.nextDouble() * 0.35
                val wob = wander(wd * 0.7, 0.05); val wide = wander(0.4, 0.012); val patch = wander(0.35, 0.02)
                val top = bc.top - h * rnd.nextDouble() * 4 + bc.height * rnd.nextDouble() * 0.7; val bot = line.bottom + h * (rnd.nextDouble() * 4 - 0.3)
                paint(img, IntRect((cx - 4 * wd - 0.3 * pz.height).toInt(), pz.top, (cx + 4 * wd + 0.3 * pz.height).toInt(), pz.bottom)) { x, y ->
                    val w2 = wd * (1 + wide[row(y)])
                    val d = abs(x - (cx + slant * (y - line.centerY) + wob[row(y)])) / w2
                    (peak * (0.75 + patch[row(y)]) * exp(-d * d * 2.5) * feather(y, top, bot, 1.2 * h) * (0.8 + 0.2 * rnd.nextDouble())) to dark
                }
            }
            "CREASE" -> {
                // a fold: the print on one side shifted, the fold itself a soft dark line that wanders, lit on one flank
                val cx = line.left + pitch * (3 + rnd.nextInt(max(1, n - 6))); val lean = noise(0.35) - tilt
                val shift = (h * (0.18 + rnd.nextDouble() * 0.25)) * (if (rnd.nextBoolean()) 1 else -1)
                val path = wander(pitch * 0.5, 0.12); val depth = wander(0.35, 0.03)
                val cw = max(1.8, h * 0.06)
                val c = IntRect((cx - 0.5 * pz.height).toInt(), pz.top, pz.right, pz.bottom).intersect(IntRect(0, 0, img.width, img.height))
                for (y in c.top until c.bottom) for (x in c.left until c.right) {
                    val e = cx + lean * (y - line.centerY) + path[row(y)]; val d = x - e
                    val fy = feather(y, zoneTop - 2.0 * h, zoneBot + 2.0 * h, 2.5 * h)
                    if (d >= 0) {
                        val fall = exp(-d / (pitch * 7)) * fy                                        // the shift dies away from the fold and past the print
                        if (fall > 0.02) img[x, y] = photo.sample(x - shift * 0.4 * fall, y - shift * fall).roundToInt().coerceIn(0, 255)
                    }
                    val g = exp(-(d * d) / (2 * cw * cw))
                    val shade = (-62.0 * g * (1 + depth[row(y)]) + (if (d > 0) 20.0 * exp(-(d - 2.5 * cw) * (d - 2.5 * cw) / (8 * cw * cw)) else 0.0)) * fy
                    if (abs(shade) > 0.5) img[x, y] = (img[x, y] + shade).roundToInt().coerceIn(0, 255)
                }
                // a pen / scuff stroke through a few digits and up into the bars: a hand's curve, uneven pressure
                val px = line.left + rnd.nextDouble() * line.width; val pl = noise(0.9); val wd = h * (0.08 + rnd.nextDouble() * 0.08)
                val curve = noise(0.0012); val hand = wander(h * 0.25, 0.08); val press = wander(0.3, 0.03)
                val top = bc.top + bc.height * rnd.nextDouble() * 0.6; val bot = line.bottom + h * (0.3 + rnd.nextDouble())
                paint(img, IntRect((px - all.height - 20).toInt(), pz.top, (px + all.height + 20).toInt(), pz.bottom)) { x, y ->
                    val dy = y - line.centerY
                    val d = wd * (1 + press[row(y)]) - abs(x - (px + pl * dy + curve * dy * dy + hand[row(y)]))
                    (if (d <= 0) 0.0 else (0.62 + 0.5 * press[row(y)]) * soft(d, 2.2) * feather(y, top, bot, 0.5 * h)) to 62.0
                }
            }
        }
        // The 2D codes (not a MaxiCode): scuffed, so the label has no whole symbol left to read the number from.
        runCatching {
            val small = img.limited(2560); val s = img.width.toDouble() / small.width
            for (q in com.labelrescue.core.barcode.DataMatrixRescue.inkSquares(small)) {
                if (com.labelrescue.core.barcode.DataMatrixRescue.hasBullseye(small, q)) continue
                val r = IntRect((q.left * s).toInt(), (q.top * s).toInt(), (q.right * s).toInt(), (q.bottom * s).toInt())
                // not a piece of the barcode or the number line taken for a square
                if (r.width < 2.2 * line.height) continue
                if (!r.intersect(IntRect(all.left - line.height, all.top - line.height, all.right + line.height, all.bottom + line.height)).isEmpty) continue
                val cx = r.left + r.width * (0.3 + rnd.nextDouble() * 0.4); val cy = r.top + r.height * (0.3 + rnd.nextDouble() * 0.4)
                val rad = r.width * (0.38 + rnd.nextDouble() * 0.15)
                paint(img, IntRect(r.left - 4, r.top - 4, r.right + 4, r.bottom + 4)) { x, y ->
                    val d = Math.hypot(x - cx, y - cy) / rad
                    0.93 * exp(-d * d * d * d) to min(252.0, paper + 8)
                }
            }
        }
        return img
    }

    /** The two kinds a photo gets (fixed by its number), and the seed of each. */
    fun kindsFor(truth: String): List<Pair<String, Int>> {
        val k = Math.floorMod(truth.hashCode(), KINDS.size)
        return listOf(KINDS[k] to truth.hashCode() * 31 + 1, KINDS[(k + 3) % KINDS.size] to truth.hashCode() * 31 + 2)
    }
}

/**
 * Junk test sheets for the made-up damage (docs/intake-sop.md, end): HARD_SHEETS=<out folder>, PHOTOS + PHOTO_SET=train.
 * For every [EVERY]th training photo and every kind: the barcode + number line area, original above the damaged copy,
 * as <out>/<KIND>/<photo>.png. A helper agent looks at one folder per kind: right place, the damage it claims, believable.
 */
class HardLabelSheetTest {
    @Test fun sheets() {
        val out = System.getenv("HARD_SHEETS")?.let { File(it) }; assumeTrue(out != null && PhotoKit.modelsPresent())
        check(com.labelrescue.mltools.ExamSplit.set == "train") { "sheets are made from training photos only (PHOTO_SET=train)" }
        val page = PhotoKit.page(); var found = 0; var missed = 0
        for (ph in PhotoKit.photos()) {
            val img = PhotoKit.load(ph.file)
            val f = HardLabels.find(img, ph.truth, page); if (f == null) { missed++; println("${ph.name}: number line / barcode not found"); continue }
            found++
            val a = f.line.union(f.barcode); val m = f.line.height
            val r = IntRect(a.left - 3 * m, a.top - 2 * m, a.right + 3 * m, a.bottom + 2 * m)
            for (k in HardLabels.KINDS) {
                val d = HardLabels.damage(img, f, k, ph.truth.hashCode() * 31 + k.hashCode())
                val o = img.crop(r).limited(1100); val c = d.crop(r).limited(1100)
                val both = GrayImage(o.width, o.height * 2 + 6)
                for (y in 0 until o.height) for (x in 0 until o.width) { both[x, y] = o[x, y]; both[x, y + o.height + 6] = c[x, y] }
                File(out, k).mkdirs()
                val bi = java.awt.image.BufferedImage(both.width, both.height, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
                for (y in 0 until both.height) for (x in 0 until both.width) { val v = both[x, y]; bi.setRGB(x, y, (0xFF shl 24) or (v shl 16) or (v shl 8) or v) }
                javax.imageio.ImageIO.write(bi, "png", File(File(out, k), "${ph.name}.png"))
            }
        }
        println("HARD SHEETS: $found photos, $missed without a found number line / barcode")
    }
}

/**
 * Made-Up Hard Label exam (PC photo-test): every exam-package photo (never a final-exam one) gets two damage kinds
 * (HardLabels.kindsFor); each damaged photo is scanned once in User Mode with the USPS scan going on behind a UPS stop.
 * Writes hard-exam.txt / files/hard-exam.csv: right / in the top 3 / wrong at >= 90% per kind, rank score, and how each scan ended.
 */
class HardLabelExamTest {
    @Test fun run() {
        assumeTrue("PaddleOCR models missing", PhotoKit.modelsPresent())
        val was = com.labelrescue.mltools.ExamSplit.forced; com.labelrescue.mltools.ExamSplit.forced = "exam"
        try {
            val photos = PhotoKit.photos(); assumeTrue(photos.isNotEmpty())
            val page = PhotoKit.page(); val m = Models(digits = PhotoKit.digits())
            val rows = ArrayList<String>(); var skipped = 0
            class Tally { var n = 0; var right = 0; var top3 = 0; var sureWrong = 0; var rr = 0.0; var decode = 0 }
            val by = LinkedHashMap<String, Tally>(); HardLabels.KINDS.forEach { by[it] = Tally() }
            val total = photos.size * 2
            ScanWatch.begin("Made-Up Hard Label exam", total)
            fun report() {
                val all = by.values
                fun line(name: String, t: List<Tally>) = "%-8s scans %3d  right %3d  top 3 %3d  wrong at >= 90%%: %d  rank score %.3f  ended on a whole barcode / 2D read: %d".format(
                    name, t.sumOf { it.n }, t.sumOf { it.right }, t.sumOf { it.top3 }, t.sumOf { it.sureWrong }, if (t.sumOf { it.n } == 0) 0.0 else t.sumOf { it.rr } / t.sumOf { it.n }, t.sumOf { it.decode })
                PhotoKit.write("hard-exam", "Made-Up Hard Label exam: ${photos.size} exam-package photos, two damage kinds each (number line / barcode not found on $skipped photos: left out)\n" +
                    line("ALL", all.toList()) + "\n" + by.entries.joinToString("\n") { line(it.key, listOf(it.value)) } + "\n",
                    "photo,truth,kind,how,rank,top,top_conf,seconds\n" + rows.joinToString("\n") + "\n")
            }
            try { for (ph in photos) {
                val img = PhotoKit.load(ph.file)
                val f = HardLabels.find(img, ph.truth, page)
                if (f == null) { skipped++; ScanWatch.done = rows.size; continue }
                for ((kind, seed) in HardLabels.kindsFor(ph.truth)) {
                    val burst = PhotoKit.burst(HardLabels.damage(img, f, kind, seed), Random(ph.truth.hashCode() xor seed))
                    val log = DiagnosticLog(); val t = System.nanoTime()
                    val frames = PhotoKit.upright(burst, page, log)
                    val out = ScanWatch.scan("${ph.name}-$kind", log, ScanWatch.limit(180), frames, ph.truth) { stop ->
                        RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = log).also(stop::attach).run(frames, PhotoKit.userMode().copy(stopOnUps = false), progress = stop.progress, cancelled = stop)
                    }
                    val secs = (System.nanoTime() - t) / 1e9
                    val (rank, top, conf) = if (out == null) Triple(0, "hung", 0) else PhotoKit.judge(out, ph.truth)
                    val how = out?.let { PhotoKit.how(it) } ?: "hung"
                    val ty = by.getValue(kind); ty.n++
                    if (rank == 1) ty.right++; if (rank in 1..3) ty.top3++; if (rank >= 1) ty.rr += 1.0 / rank
                    if (rank != 1 && conf >= 90) ty.sureWrong++
                    if (how.startsWith("decode")) ty.decode++
                    rows += "${ph.name},${ph.truth},$kind,${how.replace(',', ';')},$rank,$top,$conf,${"%.1f".format(secs)}"
                    println("${rows.size}/$total ${ph.name} $kind $how rank $rank $conf% ${"%.1f".format(secs)} s")
                    ScanWatch.done = rows.size; report()
                }
            } } finally { ScanWatch.end() }
            report()
        } finally { com.labelrescue.mltools.ExamSplit.forced = was }
    }
}
