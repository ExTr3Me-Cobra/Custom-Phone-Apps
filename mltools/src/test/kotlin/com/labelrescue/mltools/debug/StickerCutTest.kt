package com.labelrescue.mltools.debug

import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ups.UpsSticker
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Sticker cutter check (Dec 23). STICKER_CUT=<private photo repo>, OUT=<new folder>, ONLY=<part of a sample name, optional>:
 * every UPS sticker sample with a checked 1Z (stickers/<export>/<sample>/reader_input.jpg or photo.jpg + meta.txt truth=),
 * final-exam packages left out, is read and cut like the app does (UpsSticker.readDetailed + characterCuts). Per sample:
 * <sample>.png = the cut boxes on the picture's number line over the row of 18 Character Crops; boxes.txt
 * (sample|1Z|pos|left,top,right,bottom) and summary.txt (how each was cut, box widths, slips: a box whose centre is
 * not right of the one before it, or boxes that overlap by more than a third). review_boxes.txt + <sample>_reader.png = the
 * cutter's own boxes for the review page's yellow boxes (picture|1Z|pos|box|seen, like digit_boxes.txt).
 */
class StickerCutTest {
    @Test fun run() {
        val root = System.getenv("STICKER_CUT")?.let { File(it) }; val out = System.getenv("OUT")?.let { File(it) }
        assumeTrue(root != null && out != null && PhotoKit.modelsPresent()); out!!.mkdirs()
        val only = System.getenv("ONLY")
        val page = PhotoKit.page()
        val usps = File(root, "photos.list").readLines().map { it.split("|") }.filter { it.size >= 2 }.associate { it[0] to it[1] }
        val finalUps = File(root, "ups.list").readLines().map { it.split("|") }.filter { it.size >= 2 && com.labelrescue.mltools.ExamSplit.isFinal(usps[it[0]].orEmpty()) }.map { it[1] }.toSet()
        val sum = StringBuilder(); val boxes = StringBuilder(); val review = StringBuilder(); var cut = 0; var slipped = 0; var none = 0
        for (ex in File(root, "stickers").listFiles().orEmpty().sortedBy { it.name }) for (d in ex.listFiles().orEmpty().sortedBy { it.name }) {
            if (only != null && only !in d.name) continue
            val truth = File(d, "meta.txt").takeIf { it.exists() }?.readLines()?.firstOrNull { it.startsWith("truth=") }?.substringAfter("=")?.trim().orEmpty()
            val img = listOf("reader_input.jpg", "photo.jpg").map { File(d, it) }.firstOrNull { it.exists() }
            if (truth.length != 18 || img == null || truth in finalUps) continue
            var got: Triple<List<Pair<Int, FloatArray>>, String, List<Pair<Int, IntRect>>>? = null; var det: UpsSticker.Detail? = null
            val raw = PhotoKit.load(img)
            for (q in listOf(0, 2, 1, 3)) {
                val dd = UpsSticker.readDetailed(page, if (q == 0) raw else raw.rotated90(q).first)
                got = UpsSticker.characterCuts(dd, truth); if (got != null) { det = dd; break }
            }
            val name = "${ex.name}_${d.name}"
            if (got == null || det == null) { none++; sum.append("$name: NOT CUT (no line matched)\n"); continue }
            cut++
            val where = got.third.sortedBy { it.first }
            val slips = where.zipWithNext().count { (a, b) -> b.second.centerX <= a.second.centerX || (a.second.right - b.second.left) > 0.34 * minOf(a.second.width, b.second.width) }
            if (slips > 0) slipped++
            sum.append("$name: ${got.second}; widths ${where.joinToString(" ") { it.second.width.toString() }}; slips $slips\n")
            for ((pos, b) in where) boxes.append("$name|$truth|$pos|${b.left},${b.top},${b.right},${b.bottom}\n")
            // Yellow boxes for the review page (tools/review_numbers.py --boxes review_boxes.txt --kind stk): the picture the boxes
            // were measured on (the reader's own, already turned upright) is saved beside them, so box and picture always match.
            run {
                val ri = det.image
                val rb = java.awt.image.BufferedImage(ri.width, ri.height, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
                val line = IntArray(ri.width)
                for (y in 0 until ri.height) { for (x in 0 until ri.width) line[x] = ri.sample(x.toDouble(), y.toDouble(), 255).toInt().coerceIn(0, 255); rb.raster.setSamples(0, y, ri.width, 1, 0, line) }
                val pic = File(out, "${name}_reader.png"); javax.imageio.ImageIO.write(rb, "png", pic)
                for ((pos, b) in where) review.append("${pic.absolutePath}|$truth|$pos|${b.left},${b.top},${b.right},${b.bottom}|seen\n")
            }
            // picture: the line with the boxes (alternating shades, position numbers by height), the 18 crops under it
            val im = det.image
            val all = where.map { it.second }.reduce { a, b -> a.union(b) }
            val z = IntRect(all.left - 30, all.top - 30, all.right + 30, all.bottom + 30).intersect(IntRect(0, 0, im.width, im.height))
            val sc = 1400.0 / z.width; val lh = (z.height * sc).toInt()
            val bi = java.awt.image.BufferedImage(1400, lh + 90, java.awt.image.BufferedImage.TYPE_INT_RGB)
            val g = bi.createGraphics(); g.color = java.awt.Color.WHITE; g.fillRect(0, 0, bi.width, bi.height)
            for (y in 0 until lh) for (x in 0 until 1400) { val v = im.sample(z.left + x / sc, z.top + y / sc, 255).toInt().coerceIn(0, 255); bi.setRGB(x, y, (v shl 16) or (v shl 8) or v) }
            for ((pos, b) in where) {
                g.color = if (pos % 2 == 0) java.awt.Color(230, 0, 0) else java.awt.Color(0, 90, 255)
                g.drawRect(((b.left - z.left) * sc).toInt(), ((b.top - z.top) * sc).toInt() - (if (pos % 2 == 0) 0 else 3), (b.width * sc).toInt(), (b.height * sc).toInt() + (if (pos % 2 == 0) 0 else 6))
                g.drawString("$pos", ((b.left - z.left) * sc).toInt() + 2, 12 + (pos % 2) * 12)
            }
            for ((pos, c) in got.first) for (y in 0 until CharCrop.SIZE) for (x in 0 until CharCrop.SIZE) {
                val v = 255 - (c[y * CharCrop.SIZE + x] * 255).toInt().coerceIn(0, 255)
                for (dy in 0..1) for (dx in 0..1) bi.setRGB(20 + pos * 74 + x * 2 + dx, lh + 20 + y * 2 + dy, (v shl 16) or (v shl 8) or v)
            }
            g.color = java.awt.Color.BLACK; g.drawString(truth.toList().joinToString("          "), 40, lh + 14); g.dispose()
            javax.imageio.ImageIO.write(bi, "png", File(out, "$name.png"))
        }
        sum.append("STICKER CUT: $cut cut, $slipped with a slip, $none not cut\n")
        File(out, "summary.txt").writeText(sum.toString()); File(out, "boxes.txt").writeText(boxes.toString()); File(out, "review_boxes.txt").writeText(review.toString()); print(sum.lines().takeLast(2).joinToString("\n"))
    }
}
