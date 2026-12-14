package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Everything readable on whole-label photos, for finding what predicts a number's first digits.
 * DIR = folder of .jpg photos, OUT = TSV: file, source (whole|tile|bar), kind, box as fractions of
 * the photo (x0 y0 x1 y1), text.
 */
class LabelSurveyTest {
    @Test fun survey() {
        val dir = System.getenv("DIR")?.let { File(it) }; val out = System.getenv("OUT")?.let { File(it) }
        assumeTrue(dir != null && out != null)
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val zx = ZxingDecoder()
        val sb = StringBuilder()
        for (f in dir!!.listFiles { x -> x.name.endsWith(".jpg") }!!.sortedBy { it.name }) {
            val bi = ImageIO.read(f); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val full = GrayImage.fromArgb(bi.width, bi.height, px)
            val W = full.width.toDouble(); val H = full.height.toDouble()
            fun row(src: String, kind: String, r: IntRect?, ox: Int, oy: Int, sc: Double, text: String) {
                val b = r?.let { "%.3f %.3f %.3f %.3f".format((it.left * sc + ox) / W, (it.top * sc + oy) / H, (it.right * sc + ox) / W, (it.bottom * sc + oy) / H) } ?: "- - - -"
                sb.append("${f.name}\t$src\t$kind\t$b\t${text.replace('\t', ' ').replace('\n', ' ').replace(Char(29), '|')}\n")
            }
            val small = full.limited(1440); val sc = W / small.width
            // Barcodes: whole photo, its smaller copy and 3x3 overlapping tiles (small DataMatrix codes).
            val seen = HashSet<String>()
            fun bars(img: GrayImage, ox: Int, oy: Int, s: Double) = runCatching { zx.decode(img) }.getOrDefault(emptyList()).forEach { b ->
                if (seen.add(b.text)) row("bar", "${b.kind}/${b.decoder}", b.box, ox, oy, s, b.text)
            }
            bars(full, 0, 0, 1.0); bars(small, 0, 0, sc)
            val tw = full.width / 2; val th = full.height / 2
            for (ty in 0..2) for (tx in 0..2) {
                val r = IntRect(tx * full.width / 4, ty * full.height / 4, minOf(full.width, tx * full.width / 4 + tw), minOf(full.height, ty * full.height / 4 + th))
                bars(full.crop(r), r.left, r.top, 1.0)
            }
            for (l in page.recognize(small).lines) row("whole", "text", l.box, 0, 0, sc, l.text)
            // Text in 2x2 overlapping tiles at higher resolution (small print in the postage box).
            for (ty in 0..1) for (tx in 0..1) {
                val r = IntRect(tx * full.width * 2 / 5, ty * full.height * 2 / 5, minOf(full.width, tx * full.width * 2 / 5 + full.width * 3 / 5), minOf(full.height, ty * full.height * 2 / 5 + full.height * 3 / 5))
                val t = full.crop(r); val ts = t.limited(1440); val s = t.width.toDouble() / ts.width
                for (l in page.recognize(ts).lines) row("tile", "text", l.box, r.left, r.top, s, l.text)
            }
            System.err.println("survey ${f.name}")
        }
        out!!.writeText(sb.toString())
    }
}
