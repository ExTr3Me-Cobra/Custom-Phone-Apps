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
 * placement; everything outside the box is blanked) to <true number>_hand_<position>_<digit>.png. Driven by tools/hand_crop.py.
 */
class HandCropTest {
    @Test fun crops() {
        val cases = System.getenv("CASES"); val outDir = System.getenv("OUT")?.let { File(it) }
        assumeTrue(cases != null && outDir != null)
        outDir!!.mkdirs()
        val rows = File(cases!!).readLines().filter { it.count { c -> c == '|' } == 3 }
        var done = 0
        for (row in rows) {
            val (path, truth, posS, boxS) = row.split("|").map { it.trim() }
            val pos = posS.toInt(); val b = boxS.split(",").map { it.trim().toInt() }
            val bi = ImageIO.read(File(path)); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val img = GrayImage.fromArgb(bi.width, bi.height, px)
            val box = IntRect(b[0], b[1], b[2], b[3])
            val c = CharCrop.extract(img, box, box)
            // Nothing outside the hand-placed box stays (owner, Dec 18: no rule under the digit, no neighbour slivers).
            val r = CharCrop.square(box); val n = CharCrop.SIZE
            val x0 = Math.ceil((box.left - r.left) * n.toDouble() / r.width).toInt(); val x1 = Math.floor((box.right - r.left) * n.toDouble() / r.width).toInt()
            val y0 = Math.ceil((box.top - r.top) * n.toDouble() / r.height).toInt(); val y1 = Math.floor((box.bottom - r.top) * n.toDouble() / r.height).toInt()
            for (y in 0 until n) for (x in 0 until n) if (x < x0 || x >= x1 || y < y0 || y >= y1) c[y * n + x] = 0f
            val o = BufferedImage(CharCrop.SIZE, CharCrop.SIZE, BufferedImage.TYPE_BYTE_GRAY)
            for (i in c.indices) { val v = 255 - (c[i] * 255).toInt().coerceIn(0, 255); o.raster.setSample(i % CharCrop.SIZE, i / CharCrop.SIZE, 0, v) }
            ImageIO.write(o, "png", File(outDir, "${truth}_hand_${pos}_${truth[pos]}.png"))
            println("hand crop: $truth position $pos")
            // Runner window: the hand box on its photo and the Digit Crop as saved (display only; drawn after the file is written).
            done++
            if (com.labelrescue.mltools.LiveFeed.on) {
                LiveViews.cutter(img, listOf(LiveViews.Cut(box, c, truth[pos], 0x22c55e)))
                com.labelrescue.mltools.LiveFeed.update("Hand Recrop", "Digit Crop $done of ${rows.size}: $truth position $pos", done.toDouble() / rows.size,
                    listOf(Triple("Hand Digit Crops cut", "$done", "#22c55e")), listOf("cut.ppm" to "Hand box on the photo and the Digit Crop as saved"))
            }
        }
    }
}
