package com.labelrescue.mltools.debug

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ocr.OcrSymbol
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.core.ups.UpsCharacterCropper
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * UPS Digit Crops: PHOTOS = "path|1Z number|tag" lines, OUT = folder. Finds the printed 1Z line with the text reader,
 * cuts each of its 18 characters at the reader's symbol boxes (<1Z>_<photo>_<pos>_<char>.png; boxes.txt + frame_*.jpg for the review page) and writes reads.csv
 * (file,pos,number char,reader char,model digit,model prob,tag) so a person can confirm each character.
 */
class UpsCropsFromPhotoTest {
    @Test fun crops() {
        val list = System.getenv("PHOTOS"); val outDir = System.getenv("OUT")?.let { File(it) }
        assumeTrue(list != null && outDir != null)
        outDir!!.mkdirs()
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val digits = DigitModel(RefNet.load(File("../models/digit_classifier.lrw").readBytes()).runner())
        val csv = StringBuilder("file,tracking,pos,number_char,reader_char,model_digit,model_prob,tag\n")
        val summary = StringBuilder(); val boxes = StringBuilder()
        for (row in File(list!!).readLines().filter { "|" in it }) {
            val parts = row.split("|").map { it.trim() }
            // Only 1Z rows: a test filter like *CropsFromPhotoTest* also starts this test on a USPS list, and its cuts
            // (same file names) used to overwrite the USPS Digit Crops CropsFromPhotoTest had just written (found Dec 19).
            if (!parts.getOrElse(1) { "" }.uppercase().startsWith("1Z")) continue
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
            val cut = UpsCharacterCropper.cut(f, syms.map { it.box!! }, ups) ?: continue
            val how = cut.how
            val stem = File(path).nameWithoutExtension
            // the frame the boxes are in + one line per character (review page number line picture and yellow boxes)
            val fb = BufferedImage(f.width, f.height, BufferedImage.TYPE_BYTE_GRAY); fb.raster.setDataElements(0, 0, f.width, f.height, f.data)
            val pic = File(outDir, "frame_${stem}_$ups.jpg"); ImageIO.write(fb, "jpg", pic)
            for ((pos, r) in cut.where.withIndex()) boxes.append("${pic.path}|$ups|$pos|${r.left},${r.top},${r.right},${r.bottom}|seen\n")
            for ((pos, part) in cut.parts.withIndex()) {
                val (src, cell, glyph) = part
                val c = cut.crops[pos]
                val o = BufferedImage(CharCrop.SIZE, CharCrop.SIZE, BufferedImage.TYPE_BYTE_GRAY)
                for (i in c.indices) { val v = 255 - (c[i] * 255).toInt().coerceIn(0, 255); o.raster.setSample(i % CharCrop.SIZE, i / CharCrop.SIZE, 0, v) }
                val name = "${ups}_${stem}_${pos}_${ups[pos]}.png"
                ImageIO.write(o, "png", File(outDir, name))
                val p = digits.classify(src, cell, glyph); val d = p.indices.maxByOrNull { p[it] }!!
                csv.append("$name,$ups,$pos,${ups[pos]},${syms[pos].text.uppercase()},$d,${"%.3f".format(p[d])},$tag\n")
            }
            summary.append("${File(path).name} $ups: cells by $how\n")
            summary.append("${File(path).name} $ups: cut ${syms.size}, reader differs at $bestMiss, frame ${f.width}\n")
        }
        File(outDir, "reads.csv").writeText(csv.toString()); File(outDir, "summary.txt").writeText(summary.toString())
        File(outDir, "boxes.txt").writeText(boxes.toString())
    }

}
