package com.labelrescue.mltools.debug

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ocr.OcrSymbol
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
 * UPS Digit Crops: PHOTOS = "path|1Z number|tag" lines, OUT = folder. Finds the printed 1Z line with the text reader,
 * cuts each of its 18 characters at the reader's symbol boxes (<1Z>_<pos>_<char>.png) and writes reads.csv
 * (file,pos,number char,reader char,model digit,model prob,tag) so a person can confirm each character.
 */
class UpsCropsFromPhotoTest {
    @Test fun crops() {
        val list = System.getenv("PHOTOS"); val outDir = System.getenv("OUT")?.let { File(it) }
        assumeTrue(list != null && outDir != null)
        outDir!!.mkdirs()
        val dict = File("../models/ppocr/dict.txt").readLines()
        val page = PaddlePage(OrtDetNet(File("../build/ppocr/det_static.onnx").readBytes()), PaddleLineRecognizer(OrtSequenceNet(File("../build/ppocr/rec.onnx").readBytes()), dict))
        val digits = DigitModel(RefNet.load(File("../models/digit_classifier.lrw").readBytes()).runner())
        val csv = StringBuilder("file,tracking,pos,number_char,reader_char,model_digit,model_prob,tag\n")
        val summary = StringBuilder()
        for (row in File(list!!).readLines().filter { "|" in it }) {
            val parts = row.split("|").map { it.trim() }
            val (path, ups) = parts; val tag = parts.getOrElse(2) { "" }
            val bi = ImageIO.read(File(path)); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val full = GrayImage.fromArgb(bi.width, bi.height, px)
            var best: Pair<GrayImage, List<OcrSymbol>>? = null; var bestMiss = 99
            for (f in listOf(full, full.limited(1440))) {
                for (line in page.recognize(f).lines) {
                    val syms = line.elements.flatMap { it.symbols }.filter { it.text.length == 1 && it.text[0].isLetterOrDigit() && it.box != null }
                    if (syms.size < ups.length) continue
                    for (s in 0..syms.size - ups.length) {
                        val miss = ups.indices.count { syms[s + it].text[0].uppercaseChar() != ups[it] }
                        if (miss < bestMiss) { bestMiss = miss; best = f to syms.subList(s, s + ups.length) }
                    }
                }
                if (bestMiss == 0) break
            }
            if (best == null || bestMiss > 4) { summary.append("${File(path).name} $ups: no 1Z line (best miss $bestMiss)\n"); continue }
            val (f, syms) = best!!
            val (glyphs, how) = cells(f, syms.map { it.box!! })
            val stem = File(path).nameWithoutExtension
            for ((pos, g) in glyphs.withIndex()) {
                val (cell, glyph) = g
                val c = CharCrop.extract(f, cell, glyph)
                val o = BufferedImage(CharCrop.SIZE, CharCrop.SIZE, BufferedImage.TYPE_BYTE_GRAY)
                for (i in c.indices) { val v = 255 - (c[i] * 255).toInt().coerceIn(0, 255); o.raster.setSample(i % CharCrop.SIZE, i / CharCrop.SIZE, 0, v) }
                val name = "${ups}_${stem}_${pos}_${ups[pos]}.png"
                ImageIO.write(o, "png", File(outDir, name))
                val p = digits.classify(f, cell, glyph); val d = p.indices.maxByOrNull { p[it] }!!
                csv.append("$name,$ups,$pos,${ups[pos]},${syms[pos].text.uppercase()},$d,${"%.3f".format(p[d])},$tag\n")
            }
            summary.append("${File(path).name} $ups: cells by $how\n")
            summary.append("${File(path).name} $ups: cut ${syms.size}, reader differs at $bestMiss, frame ${f.width}\n")
        }
        File(outDir, "reads.csv").writeText(csv.toString()); File(outDir, "summary.txt").writeText(summary.toString())
    }

    /**
     * Whole-line cutting: the 1Z line's ink band, column ink across the line, ink runs. 18 runs -> one per character
     * (wide W/M/N kept whole); otherwise cells between the midpoints of the reader's symbol centres, glyph = ink inside the cell.
     */
    private fun cells(img: GrayImage, boxes: List<IntRect>): Pair<List<Pair<IntRect, IntRect?>>, String> {
        val n = boxes.size
        val cw = (boxes.last().centerX - boxes.first().centerX).toDouble() / (n - 1)
        val left = (boxes.first().centerX - cw * 0.75).toInt().coerceAtLeast(0)
        val right = (boxes.last().centerX + cw * 0.75).toInt().coerceAtMost(img.width - 1)
        val top0 = boxes.minOf { it.top }; val bot0 = boxes.maxOf { it.bottom }
        val span = IntRect(left, top0.coerceAtLeast(0), right, bot0.coerceAtMost(img.height - 1))
        val band = CharCrop.inkBand(img, span) ?: span
        val h = band.height.coerceAtLeast(1)
        val vals = ArrayList<Int>()
        for (y in band.top until band.bottom) for (x in left until right) vals.add(img.get(x, y))
        vals.sort()
        val lo = vals[(vals.size * 0.05).toInt()]; val hi = vals[(vals.size * 0.95).toInt().coerceAtMost(vals.size - 1)]
        val t = lo + 0.45 * (hi - lo)
        val ink = { x: Int, y: Int -> img.get(x, y) < t }
        val col = IntArray(right - left) { i -> (band.top until band.bottom).count { y -> ink(left + i, y) } }
        val on = BooleanArray(col.size) { col[it] >= 0.06 * h }
        // runs, bridging gaps up to 0.035h
        val runs = ArrayList<IntArray>()
        var i = 0
        while (i < on.size) {
            if (!on[i]) { i++; continue }
            var j = i
            while (j < on.size) { if (on[j]) { j++; continue }; var k = j; while (k < on.size && !on[k]) k++; if (k < on.size && k - j <= 0.035 * h) j = k else break }
            if (j - i >= 0.1 * h) runs.add(intArrayOf(left + i, left + j))
            i = j
        }
        fun glyphIn(x0: Int, x1: Int): IntRect? {
            var t0 = -1; var b0 = -1
            for (y in band.top until band.bottom) if ((x0 until x1).count { ink(it, y) } > 0) { if (t0 < 0) t0 = y; b0 = y }
            var l0 = -1; var r0 = -1
            for (x in x0 until x1) if (col[x - left] >= 0.06 * h) { if (l0 < 0) l0 = x; r0 = x }
            if (t0 < 0 || l0 < 0) return null
            return IntRect(l0, t0, r0 + 1, b0 + 1)
        }
        val tall = { r: IntArray -> glyphIn(r[0], r[1])?.let { it.height >= 0.45 * h } ?: false }
        val good = runs.filter(tall)
        if (good.size == n) return good.map { r ->
            val g = glyphIn(r[0], r[1]); val cx = (r[0] + r[1]) / 2; val w = maxOf(r[1] - r[0], (cw * 0.9).toInt())
            IntRect(cx - w / 2, band.top, cx + w / 2, band.bottom) to g
        } to "runs"
        val cs = boxes.map { it.centerX.toDouble() }
        return cs.indices.map { p ->
            val a = if (p == 0) cs[0] - cw / 2 else (cs[p - 1] + cs[p]) / 2
            val b = if (p == n - 1) cs[p] + cw / 2 else (cs[p] + cs[p + 1]) / 2
            val x0 = a.toInt().coerceAtLeast(0); val x1 = b.toInt().coerceAtMost(img.width - 1)
            IntRect(x0, band.top, x1, band.bottom) to glyphIn(x0, x1)
        } to "centres (${good.size} runs)"
    }
}
