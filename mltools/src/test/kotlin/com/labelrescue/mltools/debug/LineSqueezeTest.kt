package com.labelrescue.mltools.debug

import com.labelrescue.core.image.IntRect
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Does the Text Reader lose digits because a long number line is squeezed into its fixed input width (Dec 18: "9999"
 * read as "999" on phone scans 155430 / 155810)? SQUEEZE=<photos.list>: on every photo, the detected line that reads
 * closest to the true number is read whole (as the app does) and as two overlapping halves (never squeezed, joined on
 * the digits they share). Prints, for squeezed and unsqueezed lines apart, how often each way spells the true number.
 * Measuring only; nothing here runs in the app.
 */
class LineSqueezeTest {
    private fun digits(s: String) = s.filter { it.isDigit() }

    /** Left and right halves' digits joined on their longest shared run (at least 3 digits; edge digits may be cut). */
    private fun join(a: String, b: String): List<String> {
        val out = ArrayList<String>()
        for (da in 0..1) for (db in 0..1) {
            val l = a.dropLast(da); val r = b.drop(db)
            for (k in minOf(l.length, r.length) downTo 3) if (l.endsWith(r.take(k))) { out += l + r.drop(k); break }
        }
        return out.distinct()
    }

    @Test fun squeeze() {
        val list = System.getenv("SQUEEZE")?.let { File(it) }; assumeTrue(list != null && PhotoKit.modelsPresent())
        val page = PhotoKit.page(); val rec = page.lineReader
        val limit = 640.0 / 48
        class Tally { var n = 0; var whole = 0; var halves = 0; var wholeShort = 0; var halvesOnly = 0; var wholeOnly = 0 }
        val t = mapOf(true to Tally(), false to Tally()); var stretchRight = 0; var stretchOnly = 0; var stretchLost = 0; var twinDrop = 0
        for (row in list!!.readLines()) {
            val p = row.split("|"); if (p.size < 2) continue
            val truth = p[1].trim(); if (truth.length < 20 || !truth.all { it.isDigit() }) continue
            val f = File(list.parentFile, p[0]); if (!f.exists()) continue
            val img = PhotoKit.load(f).limited(2400)
            var best: IntRect? = null; var bestText = ""; var bestScore = 0
            for (b in page.detect(img)) {
                if (b.width < 6 * b.height) continue
                val d = digits(rec.recognize(img.crop(b)).text)
                // Score: digits shared with the true number from either end.
                val s = maxOf(d.commonPrefixWith(truth).length, d.commonSuffixWith(truth).length)
                if (s > bestScore && d.length >= truth.length - 4) { bestScore = s; best = b; bestText = d }
            }
            val b = best ?: continue
            val squeezed = b.width.toDouble() / b.height > limit
            val cut = (b.width * 0.58).toInt()
            val left = digits(rec.recognize(img.crop(IntRect(b.left, b.top, b.left + cut, b.bottom))).text)
            val right = digits(rec.recognize(img.crop(IntRect(b.right - cut, b.top, b.right, b.bottom))).text)
            val joined = join(left, right)
            // Stretched: the line pulled sideways until it fills the reader's input (more reading steps per digit).
            val crop = img.crop(b)
            val wide = digits(rec.recognize(crop.scaled((crop.height * limit).toInt(), crop.height)).text)
            val st = wide.contains(truth)
            val w = bestText.contains(truth); val h = joined.any { it.contains(truth) }
            if (st) stretchRight++
            if (st && !w) stretchOnly++; if (w && !st) stretchLost++
            if (!w) {
                // Is the whole read the true number with one digit of a repeated run left out?
                val twin = truth.indices.any { i -> i > 0 && truth[i] == truth[i - 1] && bestText.contains(truth.removeRange(i, i + 1)) }
                if (twin) twinDrop++
                println("WRONG ${f.name} ratio %.1f twin=$twin stretched=${if (st) "right" else wide} truth $truth whole $bestText".format(b.width.toDouble() / b.height))
            }
            val y = t.getValue(squeezed); y.n++
            if (w) y.whole++; if (h) y.halves++
            if (!w && bestText.length < truth.length) y.wholeShort++
            if (h && !w) y.halvesOnly++; if (w && !h) y.wholeOnly++
            if (w != h) println("${f.name} ratio %.1f ${if (squeezed) "squeezed" else "fits"} truth $truth whole $bestText halves $left | $right".format(b.width.toDouble() / b.height))
        }
        println("STRETCHED right $stretchRight; only stretched $stretchOnly; only whole $stretchLost; whole read wrong by one digit of a repeated run left out: $twinDrop")
        for ((sq, y) in t) println("LINES ${if (sq) "squeezed" else "fitting"}: ${y.n}; whole read right ${y.whole} (a digit short ${y.wholeShort}); halves right ${y.halves}; only halves ${y.halvesOnly}; only whole ${y.wholeOnly}")
    }
}
