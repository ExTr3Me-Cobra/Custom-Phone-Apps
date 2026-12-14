package com.labelrescue.mltools.debug

import com.labelrescue.core.fusion.DigitGrid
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
 * The digit grid's shape across labels with known numbers: digit pitch / digit height and group
 * gap / pitch, per label (GRID_LIST = "image|truth|l,t,r,b" lines; the box is the number line).
 */
class GridStatsTest {
    @Test fun stats() {
        val list = System.getenv("GRID_LIST"); assumeTrue(list != null)
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val out = StringBuilder()
        for (row in File(list!!).readLines().filter { it.count { c -> c == '|' } >= 2 }) {
            val (path, truth, box) = row.split("|").map { it.trim() }
            val bi = ImageIO.read(File(path)) ?: continue
            val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val img = GrayImage.fromArgb(bi.width, bi.height, px)
            val (l, t, r, b) = box.split(",").map { it.trim().toInt() }
            val area = IntRect(l, t, r, b).let { it.inflate(it.width / 20, it.height / 2) }.intersect(IntRect(0, 0, img.width, img.height))
            val crop = img.crop(area)
            // Digit boxes along the line, in order; used when the digits read match the truth 1:1.
            val syms = page.recognize(crop).lines.flatMap { it.elements }.flatMap { it.symbols }.filter { it.text[0].isDigit() && it.box != null }
                .sortedBy { it.box!!.centerX }
            val digits = syms.joinToString("") { it.text }
            val n = truth.length
            val start = digits.indexOf(truth.take(6)).takeIf { it >= 0 } ?: continue
            val use = syms.drop(start).take(n)
            if (use.size < n) continue
            val g = DigitGrid.fit(crop, n, use.map { it.box }) { i -> use[i].text[0] == truth[i] } ?: continue
            val pitch = g[1].centerX - g[0].centerX
            val gap = (g[4].centerX - g[3].centerX) - pitch
            val h = g[0].height / 1.08
            out.append("%s n=%d pitch/height %.3f gap/pitch %.3f\n".format(File(path).name, n, pitch / h, gap / pitch))
        }
        File("build/grid-stats.txt").writeText(out.toString()); println(out)
    }
}
