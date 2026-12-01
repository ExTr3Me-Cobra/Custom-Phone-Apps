package com.labelrescue.mltools.debug

import com.labelrescue.core.image.GrayImage
import com.labelrescue.mltools.Damage
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.random.Random

/** Six synthetic creases on a real label crop (IMG), side by side in OUT, to check they look real. */
class CreasePreviewTest {
    @Test fun preview() {
        val src = System.getenv("IMG")?.let { File(it) }; val out = System.getenv("OUT")?.let { File(it) }
        assumeTrue(src != null && out != null)
        val bi = ImageIO.read(src); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
        val img = GrayImage.fromArgb(bi.width, bi.height, px)
        val o = BufferedImage(bi.width, bi.height * 6, BufferedImage.TYPE_BYTE_GRAY)
        for (k in 0 until 6) {
            val c = Damage.crease(img, Random(k + 7))
            for (y in 0 until c.height) for (x in 0 until c.width) o.raster.setSample(x, k * bi.height + y, 0, c[x, y])
        }
        ImageIO.write(o, "png", out)
    }
}
