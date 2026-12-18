package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.Code128Partial
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/** Diagnostics for the Damaged Barcode Solver's anchors: ANCHOR_PHOTO=<photo> ANCHOR_RECT=l,t,r,b prints, per scanline of that area,
 *  whether the start / stop pattern was found and the first runs after the quiet zone (build/bar-anchors.txt). */
class BarAnchorsTest {
    @Test fun anchors() {
        val f = System.getenv("ANCHOR_PHOTO")?.let { File(it) }; assumeTrue(f != null && f.exists())
        val bi = ImageIO.read(f); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
        var img = GrayImage.fromArgb(bi.width, bi.height, px)
        System.getenv("ANCHOR_RECT")?.split(",")?.map { it.trim().toInt() }?.let { img = img.crop(IntRect(it[0], it[1], it[2], it[3])) }
        val sb = StringBuilder()
        for (close in listOf(0, 1)) { sb.append("close $close\n"); Code128Partial().debugAnchors(img, close).forEach { sb.append("  $it\n") } }
        File("build/bar-anchors.txt").writeText(sb.toString())
    }
}
