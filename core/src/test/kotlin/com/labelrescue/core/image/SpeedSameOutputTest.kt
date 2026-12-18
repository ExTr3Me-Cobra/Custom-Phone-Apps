package com.labelrescue.core.image

import com.labelrescue.core.barcode.Code128Partial
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.random.Random

/** Speed rewrites (efficiency audit Dec 18) against the plain loops they replaced: the output must be bit-identical. */
class SpeedSameOutputTest {
    private fun plainBlur(img: GrayImage, sigma: Double): GrayImage {
        if (sigma <= 0.05) return img.copy()
        val r = max(1, (sigma * 3).toInt())
        val k = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        val ks = k.sum(); for (i in k.indices) k[i] /= ks
        val tmp = DoubleArray(img.width * img.height)
        for (y in 0 until img.height) for (x in 0 until img.width) {
            var a = 0.0
            for (i in -r..r) a += k[i + r] * img.getClamped(x + i, y)
            tmp[y * img.width + x] = a
        }
        val out = GrayImage(img.width, img.height)
        for (y in 0 until img.height) for (x in 0 until img.width) {
            var a = 0.0
            for (i in -r..r) a += k[i + r] * tmp[(y + i).coerceIn(0, img.height - 1) * img.width + x]
            out[x, y] = a.roundToInt()
        }
        return out
    }

    @Test fun gaussianBlurIsUnchanged() {
        val rnd = Random(7)
        for ((w, h) in listOf(1 to 1, 2 to 5, 3 to 3, 7 to 2, 40 to 33, 97 to 61, 5 to 200)) for (sigma in listOf(0.0, 0.3, 0.6, 1.2, 2.5, 4.0)) {
            val img = GrayImage(w, h); rnd.nextBytes(img.data)
            assertArrayEquals("blur ${w}x$h sigma $sigma", plainBlur(img, sigma).data, Filters.gaussianBlur(img, sigma).data)
        }
    }

    private fun plainLocalDark(prof: DoubleArray, lo: Double, hi: Double): DoubleArray {
        val w = prof.size
        val r = max(8, w / 16)
        val mn = DoubleArray(w); val mx = DoubleArray(w)
        for (x in 0 until w) {
            var a = 255.0; var b = 0.0
            for (k in max(0, x - r)..min(w - 1, x + r)) { val v = prof[k]; if (v < a) a = v; if (v > b) b = v }
            mn[x] = a; mx[x] = b
        }
        val sr = max(2, r / 2)
        fun smooth(v: DoubleArray) = DoubleArray(w) { x -> var s = 0.0; var n = 0; for (k in max(0, x - sr)..min(w - 1, x + sr)) { s += v[k]; n++ }; s / n }
        val l = smooth(mn); val h = smooth(mx)
        val minRange = max(30.0, 0.3 * (hi - lo))
        return DoubleArray(w) { x ->
            val (a, b) = if (h[x] - l[x] >= minRange) l[x] to h[x] else lo to hi
            ((b - prof[x]) / (b - a)).coerceIn(0.0, 1.0)
        }
    }

    @Test fun localDarkIsUnchanged() {
        val rnd = Random(11); val c = Code128Partial()
        for (w in listOf(1, 2, 9, 40, 41, 200, 777, 1600)) repeat(6) { round ->
            // Bar-like profiles (runs of dark and light, thirds of grey levels as the 3-row average gives) plus flat stretches.
            var level = 200.0
            val prof = DoubleArray(w) { if (rnd.nextInt(5) == 0) level = if (round == 5) 128.0 else rnd.nextInt(0, 766) / 3.0; level + if (round % 2 == 0) rnd.nextInt(-9, 10) / 3.0 else 0.0 }
                .also { for (i in it.indices) it[i] = it[i].coerceIn(0.0, 255.0) }
            val s = prof.sortedArray(); val lo = s[(w * 0.03).toInt()]; val hi = s[min(w - 1, (w * 0.97).toInt())]
            val want = plainLocalDark(prof, lo, hi); val got = c.localDark(prof, lo, hi)
            assertArrayEquals("localDark w=$w round $round", LongArray(w) { want[it].toRawBits() }, LongArray(w) { got[it].toRawBits() })
        }
    }
}
