package com.labelrescue.mltools.debug

import com.labelrescue.core.ocr.SidewaysCheck
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Sideways Label Check on real photos (PHOTOS list, EVERY / LIMIT as usual): each photo as taken, turned a quarter turn
 * clockwise and counter-clockwise. A photo as taken should stay (unless the photo itself is sideways: listed for an eye
 * check), a turned one should be turned back. Writes sideways.txt / sideways.csv.
 */
class SidewaysTest {
    @Test fun run() {
        assumeTrue("PaddleOCR models missing", PhotoKit.modelsPresent())
        val photos = PhotoKit.photos()
        val page = PhotoKit.page()
        val rows = ArrayList<String>()
        var asTaken = 0; var asTakenTurned = 0; var back = 0; var wrongWay = 0; var stayed = 0
        val turnsN = if (SidewaysCheck.UPSIDE) 4 else 3
        var halfN = 0; var halfBack = 0
        val ms = ArrayList<Double>(); val turnedOriginals = ArrayList<String>()
        for (ph in photos) {
            val img = PhotoKit.load(ph.file).limited(2560)
            for (k in (if (SidewaysCheck.UPSIDE) intArrayOf(0, 1, 2, 3) else intArrayOf(0, 1, 3))) {
                val t = if (k == 0) img else img.rotated90(k).first
                val v = SidewaysCheck.check(t, page::detect, page.lineReader, if (System.getenv("SIDE_DEBUG") != null && k == 0) { m -> println("${ph.name}: $m") } else null)
                ms += v.ms.toDouble()
                val want = (4 - k) % 4
                if (k == 0) { asTaken++; if (v.turns != 0) { asTakenTurned++; turnedOriginals += "${ph.name} (${v.turns}: ${v.note})" } }
                else { if (k == 2) { halfN++; if (v.turns == 2) halfBack++ }; when (v.turns) { want -> back++; 0 -> stayed++; else -> wrongWay++ } }
                rows += "${ph.name},$k,${v.turns},${v.tall},${v.wide},${v.ms},\"${v.note}\""
                // Runner window: the photo as handed to the check and as the check turned it (display only, after the check).
                if (com.labelrescue.mltools.LiveFeed.on) {
                    val f = com.labelrescue.mltools.LiveFeed
                    f.gray("given.ppm", t, 300); f.gray("upright.ppm", if (v.turns == 0) t else t.rotated90(v.turns).first, 300)
                    f.update("Sideways Label Check", "Photo ${rows.size / turnsN + 1} of ${photos.size}: turned ${k * 90} degrees, check turned it ${v.turns * 90} (${v.ms} ms)",
                        rows.size / (turnsN.toDouble() * photos.size),
                        listOf(Triple("Turned photos put back", "$back", "#22c55e"), Triple("Left sideways", "$stayed", "#f59e0b"),
                            Triple("Turned the wrong way", "$wrongWay", "#ef4444"), Triple("As-taken photos it turned", "$asTakenTurned of $asTaken", "#94a3b8")),
                        listOf("given.ppm" to "Photo as given to the check", "upright.ppm" to "After the check"))
                }
            }
        }
        val n = photos.size
        PhotoKit.write("sideways",
            "Sideways Label Check on $n photos (as taken + turned both ways)\n" +
            "turned photos put back upright: $back of ${(if (SidewaysCheck.UPSIDE) 3 else 2) * n}; left as given: $stayed; turned the wrong way: $wrongWay\n" +
            (if (SidewaysCheck.UPSIDE) "upside-down photos put back: $halfBack of $halfN\n" else "") +
            "photos as taken that it turned: $asTakenTurned of $asTaken (look at each by eye):\n" + turnedOriginals.joinToString("\n") { "  $it" } + "\n" +
            "time per check: median ${"%.0f".format(PhotoKit.median(ms))} ms, mean ${"%.0f".format(ms.average())} ms (this machine)\n",
            "photo,turned_by,check_turns,tall,wide,ms,note\n" + rows.joinToString("\n") + "\n")
    }
}

/** The same check with the Upside-Down Label Check switched on: every photo also half-turned (must be turned back; none as taken may be turned). */
class UpsideDownTest {
    @Test fun run() {
        val was = SidewaysCheck.UPSIDE
        SidewaysCheck.UPSIDE = true
        try { SidewaysTest().run() } finally { SidewaysCheck.UPSIDE = was }
    }
}
