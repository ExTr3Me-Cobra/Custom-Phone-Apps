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
        val ms = ArrayList<Double>(); val turnedOriginals = ArrayList<String>()
        for (ph in photos) {
            val img = PhotoKit.load(ph.file).limited(2560)
            for (k in intArrayOf(0, 1, 3)) {
                val t = if (k == 0) img else img.rotated90(k).first
                val v = SidewaysCheck.check(t, page::detect, page.lineReader, if (System.getenv("SIDE_DEBUG") != null && k == 0) { m -> println("${ph.name}: $m") } else null)
                ms += v.ms.toDouble()
                val want = (4 - k) % 4
                if (k == 0) { asTaken++; if (v.turns != 0) { asTakenTurned++; turnedOriginals += "${ph.name} (${v.turns}: ${v.note})" } }
                else when (v.turns) { want -> back++; 0 -> stayed++; else -> wrongWay++ }
                rows += "${ph.name},$k,${v.turns},${v.tall},${v.wide},${v.ms},\"${v.note}\""
            }
        }
        val n = photos.size
        PhotoKit.write("sideways",
            "Sideways Label Check on $n photos (as taken + turned both ways)\n" +
            "turned photos put back upright: $back of ${2 * n}; left sideways: $stayed; turned the wrong way: $wrongWay\n" +
            "photos as taken that it turned: $asTakenTurned of $asTaken (look at each by eye):\n" + turnedOriginals.joinToString("\n") { "  $it" } + "\n" +
            "time per check: median ${"%.0f".format(PhotoKit.median(ms))} ms, mean ${"%.0f".format(ms.average())} ms (this machine)\n",
            "photo,turned_by,check_turns,tall,wide,ms,note\n" + rows.joinToString("\n") + "\n")
    }
}
