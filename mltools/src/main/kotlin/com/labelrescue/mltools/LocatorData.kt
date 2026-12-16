package com.labelrescue.mltools

import com.labelrescue.core.fusion.DigitLocator
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.synth.Synth
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Practice strips for the Digit Locator Model: a made-up number line (any pitch, group gap, length, font) with what
 * sits around a real one (barcode above, other text, ruled lines), cut the way the app cuts its strip but with the
 * errors the app makes (wrong height, off-centre, tilted, stretched toward one end, wavy), then damaged like real
 * labels (dead print lines, fading, smudges, scuffs, tears). The truth is each digit's cell, known exactly.
 */
object LocatorData {
    const val W = 704
    private const val CW = 1700
    private const val CH = 320

    class Sample(val x: ByteArray, val y: ByteArray)

    fun sample(rnd: Random): Sample {
        val bi = BufferedImage(CW, CH, BufferedImage.TYPE_BYTE_GRAY)
        val g = bi.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, if (rnd.nextInt(4) != 0) RenderingHints.VALUE_TEXT_ANTIALIAS_ON else RenderingHints.VALUE_TEXT_ANTIALIAS_OFF)
        val paper = 205 + rnd.nextInt(45)
        g.color = Color(paper, paper, paper); g.fillRect(0, 0, CW, CH)
        val inkV = rnd.nextInt(10, 70); val ink = Color(inkV, inkV, inkV)
        g.color = ink

        val none = rnd.nextInt(25) == 0     // a strip with no number line at all
        val n = when (rnd.nextInt(20)) { in 0..10 -> 22; in 11..15 -> 26; 16 -> 20; 17 -> 30; 18 -> 34; else -> 22 }
        val font = LabelFonts.random(rnd, 26f + rnd.nextInt(20))
        g.font = font
        val fm = g.fontMetrics
        val adv = fm.charWidth('0') * (0.88 + rnd.nextDouble() * 0.45)
        val gapR = if (rnd.nextInt(10) == 0) 0.0 else 0.2 + rnd.nextDouble() * 1.0
        val groups = com.labelrescue.core.usps.TrackingFormat.groups(n)
        val starts = HashSet<Int>().also { s -> var i = 0; for (gl in groups) { i += gl; if (i < n) s += i } }
        // Now and then one gap is missing (two groups printed as one).
        if (gapR > 0 && starts.size > 1 && rnd.nextInt(12) == 0) starts.remove(starts.random(rnd))
        if (gapR == 0.0) starts.clear()
        val base = 175
        val frc = g.fontRenderContext
        val cells = ArrayList<DoubleArray>()   // canvas: left, top, right, bottom
        var cx = 200.0 + rnd.nextInt(60)
        val digits = CharArray(n) { '0' + rnd.nextInt(10) }
        var inkTop = Double.MAX_VALUE; var inkBot = -Double.MAX_VALUE
        if (!none) for (i in 0 until n) {
            if (i in starts) cx += gapR * adv
            val s = digits[i].toString()
            val gx = cx + (adv - fm.charWidth(digits[i])) / 2
            g.drawString(s, gx.toFloat(), base.toFloat())
            val b = font.createGlyphVector(frc, s).getGlyphPixelBounds(0, frc, gx.toFloat(), base.toFloat())
            cells += doubleArrayOf(cx, b.y.toDouble(), cx + adv, (b.y + b.height).toDouble())
            inkTop = min(inkTop, b.y.toDouble()); inkBot = max(inkBot, (b.y + b.height).toDouble())
            cx += adv
        }
        if (none) { inkBot = base.toDouble(); inkTop = base - font.size * 0.72 }
        val hD = inkBot - inkTop
        val x0 = cells.firstOrNull()?.get(0) ?: 220.0; val x1 = cells.lastOrNull()?.get(2) ?: 1200.0

        // What sits around a number line.
        if (rnd.nextInt(4) != 0) {      // barcode above
            val gapA = 5 + rnd.nextInt(40); val bh = 40 + rnd.nextInt(80)
            var bx = x0 - rnd.nextInt(80) + rnd.nextInt(60)
            val end = x1 + rnd.nextInt(80) - rnd.nextInt(60)
            val mod = 1.6 + rnd.nextDouble() * 2.4
            while (bx < end) { val wBar = mod * (1 + rnd.nextInt(4)); if (rnd.nextBoolean()) g.fillRect(bx.toInt(), (inkTop - gapA - bh).toInt(), max(1, wBar.toInt()), bh); bx += wBar }
        } else if (rnd.nextBoolean()) { g.font = LabelFonts.random(rnd, 18f + rnd.nextInt(16)); g.drawString(randomText(rnd, 10 + rnd.nextInt(16)), (x0 + rnd.nextInt(200)).toFloat(), (inkTop - 8 - rnd.nextInt(30)).toFloat()) }
        if (rnd.nextBoolean()) { g.font = LabelFonts.random(rnd, 16f + rnd.nextInt(22)); val f2 = g.fontMetrics
            g.drawString(randomText(rnd, 8 + rnd.nextInt(24)), (x0 - 60 + rnd.nextInt(300)).toFloat(), (inkBot + 6 + rnd.nextInt(30) + f2.ascent).toFloat()) }
        if (rnd.nextInt(5) == 0) { val yl = if (rnd.nextBoolean()) inkBot + 2 + rnd.nextInt((hD * 0.9).toInt() + 1) else inkTop - 2 - rnd.nextInt((hD * 0.6).toInt() + 1)
            g.fillRect(rnd.nextInt(200), yl.toInt(), CW - rnd.nextInt(300), 1 + rnd.nextInt(5)) }
        if (rnd.nextInt(7) == 0) { g.font = font; val t = randomText(rnd, 2 + rnd.nextInt(5))
            if (rnd.nextBoolean()) g.drawString(t, (x0 - 1.8 * adv - g.fontMetrics.stringWidth(t)).toFloat(), base.toFloat()) else g.drawString(t, (x1 + 1.8 * adv).toFloat(), base.toFloat()) }
        g.dispose()
        val canvas = GrayImage(CW, CH, (bi.raster.getDataElements(0, 0, CW, CH, null) as ByteArray).copyOf())

        // The app's strip, with its errors.
        val H = DigitLocator.H
        val s = hD / (DigitLocator.DIGIT * (0.72 + rnd.nextDouble() * 0.66))        // canvas px per strip px
        val xStart = x0 - (if (rnd.nextInt(12) == 0) -rnd.nextDouble() * 3 else rnd.nextDouble() * 7) * adv
        val q = if (rnd.nextInt(5) < 2) 0.0 else (rnd.nextDouble() * 2 - 1) * 0.28
        val tilt = (rnd.nextDouble() * 2 - 1) * 0.07
        val amp = if (rnd.nextInt(5) < 3) 0.0 else rnd.nextDouble() * 0.22 * hD
        val lambda = 150 + rnd.nextDouble() * 600; val phase = rnd.nextDouble() * 2 * PI
        val yMid = (inkTop + inkBot) / 2 + (rnd.nextDouble() * 2 - 1) * 0.3 * hD
        val vs = 0.88 + rnd.nextDouble() * 0.24
        fun canvasX(u: Double) = xStart + s * (u + q * u * u / W)
        fun yShift(u: Double) = tilt * (canvasX(u) - xStart) + amp * sin(2 * PI * u / lambda + phase)
        fun uOf(x: Double): Double { val d = (x - xStart) / s; return if (q == 0.0) d else { val a = q / W; val disc = 1 + 4 * a * d; if (disc <= 0) -1e6 else (-1 + sqrt(disc)) / (2 * a) } }
        var strip = GrayImage(W, H)
        for (v in 0 until H) for (u in 0 until W) {
            val uu = u + 0.5
            strip[u, v] = canvas.sample(canvasX(uu), yMid + yShift(uu) + s * vs * (v + 0.5 - H / 2.0), outside = paper).roundToInt().coerceIn(0, 255)
        }
        var boxes = cells.map { c ->
            val ul = uOf(c[0]); val ur = uOf(c[2]); val um = (ul + ur) / 2
            fun vOf(y: Double) = H / 2.0 + (y - yMid - yShift(um)) / (s * vs)
            doubleArrayOf(ul, vOf(c[1]), ur, vOf(c[3]))
        }
        var groupStarts: Set<Int> = starts

        // Damage as on real labels.
        val line = IntRect(0, (H * 0.2).toInt(), W, (H * 0.8).toInt())
        if (rnd.nextInt(3) == 0) repeat(1 + rnd.nextInt(6)) {     // dead print-head lines
            val lw = 1 + rnd.nextInt(3); val xx = rnd.nextInt(W - lw); val soft = rnd.nextInt(3) == 0
            for (x in xx until xx + lw) for (y in 0 until H) strip[x, y] = if (soft) (strip[x, y] + paper) / 2 else max(strip[x, y], paper - rnd.nextInt(8))
        }
        if (rnd.nextInt(12) == 0) { val bw = 6 + rnd.nextInt(30); val xx = rnd.nextInt(W - bw); for (x in xx until xx + bw) for (y in 0 until H) strip[x, y] = max(strip[x, y], paper - rnd.nextInt(8)) }
        if (rnd.nextInt(9) == 0) {      // a scuff along the line
            val y0 = rnd.nextInt(H - 6); val hh = 2 + rnd.nextInt(8); val xa = rnd.nextInt(W / 2); val xb = xa + 40 + rnd.nextInt(W / 2)
            for (y in y0 until min(H, y0 + hh)) for (x in xa until min(W, xb)) strip[x, y] = (strip[x, y] + 2 * paper) / 3
        }
        strip = Damage.heavy(strip, line, rnd, rnd.nextInt(3))
        if (rnd.nextInt(4) != 0) strip = Synth.blur(strip, 0.3 + rnd.nextDouble() * 1.5)
        if (rnd.nextInt(3) == 0) strip = Synth.fade(strip, rnd.nextDouble() * 0.6)
        if (rnd.nextInt(4) == 0) strip = Synth.shade(strip, rnd.nextInt(10, 60))
        strip = Synth.noise(strip, 1.0 + rnd.nextDouble() * 9, rnd)
        // Torn away or past the label's edge: the digits there are gone (not taught as present).
        if (rnd.nextInt(8) == 0) {
            val cut = W / 6 + rnd.nextInt(2 * W / 3); val left = rnd.nextBoolean(); val fill = if (rnd.nextBoolean()) rnd.nextInt(40, 230) else 235
            val jag = IntArray(H) { rnd.nextInt(7) - 3 }
            for (y in 0 until H) for (x in 0 until W) if (if (left) x < cut + jag[y] else x >= cut + jag[y]) strip[x, y] = (fill + rnd.nextInt(9) - 4).coerceIn(0, 255)
            val keep = boxes.indices.filter { i -> val c = (boxes[i][0] + boxes[i][2]) / 2; if (left) c >= cut + 3 else c < cut - 3 }
            val map = keep.withIndex().associate { (k, i) -> i to k }
            groupStarts = groupStarts.filter { it in map && (it - 1) in map }.map { map[it]!! }.toSet()
            boxes = keep.map { boxes[it] }
        }
        strip = DigitLocator.normalized(strip)
        return Sample(strip.data.copyOf(), DigitLocator.targets(W, boxes, groupStarts))
    }

    private fun randomText(rnd: Random, len: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789   #:-/."
        return String(CharArray(len) { chars[rnd.nextInt(chars.length)] })
    }
}
