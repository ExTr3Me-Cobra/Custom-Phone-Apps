package com.labelrescue.mltools.debug

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Hand recrop (owner, Dec 17: a Digit Crop marked Red is cut again by hand): CASES = file of
 * "photo|true number|position|left,top,right,bottom" lines (the box placed by eye around the digit, full-photo pixels),
 * OUT = folder. Cuts each box the way the app saves a Digit Crop (CharCrop, the box taken as the digit itself, no tool
 * placement) to <true number>_hand_<position>_<digit>.png. Driven by tools/hand_crop.py.
 */
class HandCropTest {
    @Test fun crops() {
        val cases = System.getenv("CASES"); val outDir = System.getenv("OUT")?.let { File(it) }
        assumeTrue(cases != null && outDir != null)
        outDir!!.mkdirs()
        for (row in File(cases!!).readLines().filter { it.count { c -> c == '|' } == 3 }) {
            val (path, truth, posS, boxS) = row.split("|").map { it.trim() }
            val pos = posS.toInt(); val b = boxS.split(",").map { it.trim().toInt() }
            val bi = ImageIO.read(File(path)); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val img = GrayImage.fromArgb(bi.width, bi.height, px)
            val box = IntRect(b[0], b[1], b[2], b[3])
            val c = CharCrop.extract(img, box, box)
            val o = BufferedImage(CharCrop.SIZE, CharCrop.SIZE, BufferedImage.TYPE_BYTE_GRAY)
            for (i in c.indices) { val v = 255 - (c[i] * 255).toInt().coerceIn(0, 255); o.raster.setSample(i % CharCrop.SIZE, i / CharCrop.SIZE, 0, v) }
            ImageIO.write(o, "png", File(outDir, "${truth}_hand_${pos}_${truth[pos]}.png"))
            println("hand crop: $truth position $pos")
        }
    }
}
