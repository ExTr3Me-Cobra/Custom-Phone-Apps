package com.labelrescue.core.fusion

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.NetRunner
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Other ways of marking digits along a number-line strip for [DigitLocator.align] (no Digit Locator Model):
 * from the ink itself, and from the Digit Reader Model slid along the line.
 */
object DigitMarks {
    private const val DARK = 128

    /** The rows the number line's ink sits in (top, bottom): grown from the inkiest row in the strip's middle half. */
    fun band(strip: GrayImage): Pair<Int, Int> {
        val h = strip.height; val w = strip.width
        // The middle third of the strip always holds digits of the line (the strip is centred on the reader's boxes).
        val xa = w / 3; val xb = 2 * w / 3
        val f = DoubleArray(h) { y -> var c = 0; for (x in xa until xb) if (strip[x, y] < DARK) c++; c.toDouble() / (xb - xa) }
        var m = h / 2; for (y in h / 4 until 3 * h / 4) if (f[y] > f[m]) m = y
        if (f[m] < 0.01) return (h - DigitLocator.DIGIT.toInt()) / 2 to (h + DigitLocator.DIGIT.toInt()) / 2
        val cut = 0.3 * f[m]
        var t = m; while (t > 0 && f[t - 1] >= cut && m - t < 1.6 * DigitLocator.DIGIT) t--
        var b = m; while (b < h - 1 && f[b + 1] >= cut && b - t < 1.6 * DigitLocator.DIGIT) b++
        return t to b + 1
    }

    /** Marks from ink alone: inked stretches are digits, blank stretches wider than the usual gap are group gaps. */
    fun ink(strip: GrayImage): DigitLocator.Marks {
        val (t, b) = band(strip); val bh = max(4, b - t); val w = strip.width
        val inked = BooleanArray(w) { x -> var c = 0; for (y in t until b) if (strip[x, y] < DARK) c++; c >= max(2, bh / 8) }
        // A dead print line cuts a digit in two: blank stretches thinner than any real gap are bridged first.
        run { var x = 0; while (x < w) { if (inked[x]) { x++; continue }; var e = x; while (e < w && !inked[e]) e++; if (x > 0 && e < w && e - x <= max(1.0, 0.1 * bh)) for (u in x until e) inked[u] = true; x = e } }
        // One mark per glyph: a bump at the middle of each inked stretch as wide as a digit; a wider stretch
        // (digits touching, a smear) gets one per digit width.
        val peak = DoubleArray(w)
        fun bump(c: Double) { for (u in max(0, (c - 6).toInt()) until min(w, (c + 7).toInt())) peak[u] = max(peak[u], exp(-(u + 0.5 - c) * (u + 0.5 - c) / (2 * 2.0 * 2.0))) }
        run {
            var x = 0
            while (x < w) {
                if (!inked[x]) { x++; continue }
                var e = x; while (e < w && inked[e]) e++
                val len = e - x
                if (len >= 0.08 * bh && len <= 0.85 * bh) bump((x + e) / 2.0)
                else if (len > 0.85 * bh && len <= 6 * bh) { val k = max(2, (len / (0.68 * bh)).roundToInt()); for (i in 0 until k) bump(x + (i + 0.5) * len / k) }
                x = e
            }
        }
        fun share(x: Int): Double = peak[x.coerceIn(0, w - 1)]
        val gapAt = DoubleArray(w)
        var x = 0
        while (x < w) {
            if (inked[x]) { x++; continue }
            var e = x; while (e < w && !inked[e]) e++
            val len = e - x
            if (x > 0 && e < w && len >= 0.38 * bh && len <= 1.3 * bh) { val c = (x + e) / 2.0; for (u in max(0, x - 4) until min(w, e + 4)) gapAt[u] = max(gapAt[u], exp(-(u - c) * (u - c) / (2 * 2.5 * 2.5))) }
            x = e
        }
        val m = w / DigitLocator.STRIDE
        return DigitLocator.Marks(
            FloatArray(m) { j -> max(share(j * DigitLocator.STRIDE), share(j * DigitLocator.STRIDE + 1)).toFloat() },
            FloatArray(m) { j -> gapAt[min(w - 1, j * DigitLocator.STRIDE + 1)].toFloat() },
            FloatArray(m) { t.toFloat() / strip.height }, FloatArray(m) { b.toFloat() / strip.height })
    }

    /** Marks from the Digit Reader Model slid along the line: a place it reads as one clear digit is a digit centre. */
    fun sliding(digits: NetRunner, strip: GrayImage): DigitLocator.Marks {
        val base = ink(strip)
        val (t, b) = band(strip); val bh = max(6, b - t); val w = strip.width
        val half = max(3, (0.36 * bh).roundToInt())
        val m = w / DigitLocator.STRIDE
        val raw = FloatArray(m) { j ->
            val c = j * DigitLocator.STRIDE + 1
            if (c - half < 0 || c + half > w) 0f else {
                val p = digits.run(CharCrop.closer(CharCrop.extract(strip, IntRect(c - half, t, c + half, b), null)), CharCrop.SIZE, CharCrop.SIZE)
                var best = 0f; for (k in 0 until 10) best = max(best, p[k])
                ((best - 0.6f) / 0.4f).coerceIn(0f, 1f)
            }
        }
        // A digit read is steadier at its centre than off it: light smoothing, kept only where there is ink.
        val heat = FloatArray(m) { j -> val a = raw[max(0, j - 1)]; val c = raw[min(m - 1, j + 1)]; (0.25f * a + 0.5f * raw[j] + 0.25f * c) }
        return DigitLocator.Marks(heat, base.gap, base.top, base.bottom)
    }
    private fun share0(m: DigitLocator.Marks, j: Int) = m.centre[j].toDouble()
}
