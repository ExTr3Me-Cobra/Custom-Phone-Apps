package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * The app's training crops (learn mode on an intact label), cut on the desktop from full-resolution
 * photos: PHOTOS = "path|truth" lines (path = a photo or a burst-sample folder), OUT = folder for <truth>_<pos>_<digit>.png, the log and number_lines.txt
 * FORCE=1 cuts the located digits even when the decode misses (damaged labels; names by the true number, eye review decides).
 * (path|truth|digits located|left,top,right,bottom of the number line in full-photo pixels).
 */
class CropsFromPhotoTest {
    @Test fun crops() {
        val list = System.getenv("PHOTOS"); val outDir = System.getenv("OUT")?.let { File(it) }
        assumeTrue(list != null && outDir != null)
        outDir!!.mkdirs()
        // The Digit Locator as the phone runs it (on since Dec 16); without it the pipeline falls back to the old digit grid,
        // so these Digit Crops would not be the app's. LR_NO_LOCATOR=1 = digit grid.
        val lf = File("../models/digit_locator.lrw")
        if (System.getenv("LR_NO_LOCATOR") == null && lf.exists()) com.labelrescue.core.fusion.DigitLocator.NET =
            com.labelrescue.core.fusion.DigitLocator.fixedWidth(com.labelrescue.core.ml.RefNet.load(lf.readBytes()).runner(), com.labelrescue.core.fusion.DigitLocator.MAX_W)
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val summary = StringBuilder()
        val lines = StringBuilder()
        val boxes = StringBuilder()
        val rowsIn = File(list!!).readLines().filter { "|" in it }
        val total = rowsIn.size; var done = 0; var saved = 0; var proved = 0
        for (row in rowsIn) {
            val parts = row.split("|").map { it.trim() }
            val path = parts[0]; val truth = parts[1]
            // Optional 3rd field = quarter turns clockwise that stand a photo saved sideways upright (training/hand_boxes.csv
            // turns); boxes are written back in the photo's raw pixels, like the hand boxes.
            val given = parts.getOrNull(2)?.toIntOrNull()
            val log = DiagnosticLog()
            var back = com.labelrescue.core.image.Affine.IDENTITY
            fun load(f: File): GrayImage { val bi = ImageIO.read(f); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width); return GrayImage.fromArgb(bi.width, bi.height, px) }
            // A folder = a burst sample (the phone's own frames, f00.jpg ...), used as the scan's frames.
            val frames = if (File(path).isDirectory) File(path).listFiles()!!.filter { it.name.matches(Regex("f\\d+\\.jpg")) }.sortedBy { it.name }.map(::load)
                else load(File(path)).let { raw ->
                    // No turns field: the Sideways Label Check decides, like the app (turns composed into `back`, so boxes stay raw pixels).
                    val turns = given ?: if (!com.labelrescue.core.ocr.SidewaysCheck.ON) 0 else
                        com.labelrescue.core.ocr.SidewaysCheck.check(raw.limited(1440), page::detect, page.lineReader).let { v ->
                            log.line(if (v.turns == 0) "sideways check: ${v.note} (${v.ms} ms)" else "sideways label: turned ${v.turns} quarter turn(s) clockwise (${v.note}; ${v.ms} ms)"); v.turns }
                    val (t, b) = raw.rotated90(turns); back = b; listOf(t.limited(1440), t) }
            fun raw(r: com.labelrescue.core.image.IntRect) = back.mapRect(r)
            val out = RecoveryPipeline(listOf(ZxingDecoder()), page, log = log).run(frames, RecoveryPipeline.Options(learnFromIntact = true))
            val got = out.fullDecode?.tracking
            var n = 0
            // FORCE=1 (damaged labels that don't decode): cut the located digits anyway and name them by the true number, for eye review.
            val force = System.getenv("FORCE") == "1"
            if (got == truth || force) for ((pos, loc) in out.locations) {
                if (pos >= truth.length) continue
                val f = frames[loc.frame]
                val c = CharCrop.extract(f, loc.box)
                val o = BufferedImage(CharCrop.SIZE, CharCrop.SIZE, BufferedImage.TYPE_BYTE_GRAY)
                for (i in c.indices) { val v = 255 - (c[i] * 255).toInt().coerceIn(0, 255); o.raster.setSample(i % CharCrop.SIZE, i / CharCrop.SIZE, 0, v) }
                ImageIO.write(o, "png", File(outDir, "${truth}_${File(path).nameWithoutExtension}_${pos}_${truth[pos]}.png")); n++
            }
            // Runner window: this photo's number line with the boxes and the Digit Crops (display only; the files are written above).
            done++; saved += n; if (got == truth) proved++
            if (com.labelrescue.mltools.LiveFeed.on) {
                val f0 = out.locations.values.groupingBy { it.frame }.eachCount().maxByOrNull { it.value }?.key
                val shown = out.locations.toSortedMap().filter { it.key < truth.length && it.value.frame == f0 }
                if (f0 != null) LiveViews.cutter(frames[f0], shown.map { (pos, l) -> LiveViews.Cut(l.box, CharCrop.extract(frames[f0], l.box), truth[pos],
                    if (got != truth && !force) 0x6b7280 else if (l.estimated) 0xf59e0b else 0x22c55e) })
                com.labelrescue.mltools.LiveFeed.update("Digit Crops From Photos", "Photo $done of $total: ${shown.size} digits located", done.toDouble() / total,
                    listOf(Triple("Digit Crops saved", "$saved", "#22c55e"), Triple("Barcode proved the number", "$proved of $done", "#3b82f6")),
                    listOf("cut.ppm" to "Number line: green = saved, orange = guessed box, grey = not saved"))
            }
            // Every located digit's box in full-photo pixels (review page: the yellow mark on the number line picture).
            for ((pos, loc) in out.locations) {
                if (pos >= truth.length) continue
                val k = frames.last().width.toDouble() / frames[loc.frame].width
                val r = raw(com.labelrescue.core.image.IntRect((loc.box.left * k).toInt(), (loc.box.top * k).toInt(), (loc.box.right * k).toInt(), (loc.box.bottom * k).toInt()))
                boxes.append("$path|$truth|$pos|${r.left},${r.top},${r.right},${r.bottom}|${if (loc.estimated) "est" else "seen"}\n")
                // What the Digit Crop is really cut around (the glyph found in the box, else the box): tools/cropper_cases.py grades its sides.
                val fr = frames[loc.frame]
                val (cb, cg) = CharCrop.cut(fr, loc.box, CharCrop.glyphAt(fr, loc.box))
                val c = raw((cg ?: cb).let { com.labelrescue.core.image.IntRect((it.left * k).toInt(), (it.top * k).toInt(), (it.right * k).toInt(), (it.bottom * k).toInt()) })
                File(outDir, "digit_cuts.txt").appendText("$path|$truth|$pos|${c.left},${c.top},${c.right},${c.bottom}|${if (cg == null) "box" else "glyph"}\n")
            }
            // Number-line box (for the review page's Number Scan Crop): union of the located digits, in full-photo pixels.
            val locs = out.locations.values.filter { !it.estimated }
            if (locs.isNotEmpty()) {
                val fr = frames[locs[0].frame]; val full = frames.last()
                val same = locs.filter { it.frame == locs[0].frame }
                val k = full.width.toDouble() / fr.width
                val r = raw(com.labelrescue.core.image.IntRect((same.minOf { it.box.left } * k).toInt(), (same.minOf { it.box.top } * k).toInt(), (same.maxOf { it.box.right } * k).toInt(), (same.maxOf { it.box.bottom } * k).toInt()))
                lines.append("$path|$truth|${same.size}|${r.left},${r.top},${r.right},${r.bottom}\n")
            }
            val grid = log.text().lines().filter { "learn:" in it }.joinToString(" / ") { it.substringAfter("] ") }
            summary.append("${File(path).name}: decode ${got ?: "-"}${if (got != null && got != truth) " (NOT the truth)" else ""}; $n crops; $grid\n")
            File(outDir, "${File(path).nameWithoutExtension}.log").writeText(log.text())
        }
        File(outDir, "number_lines.txt").writeText(lines.toString())
        File(outDir, "digit_boxes.txt").writeText(boxes.toString())
        File(outDir, "summary.txt").writeText(summary.toString()); println(summary)
    }
}
