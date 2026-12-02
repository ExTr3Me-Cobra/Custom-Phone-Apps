package com.labelrescue.mltools.debug

import com.labelrescue.mltools.Generators
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.random.Random

/** A sheet of synthetic training digit crops, as the digit model sees them (OUT = png path). */
class SynthDigitSheetTest {
    @Test fun sheet() {
        val out = System.getenv("OUT")?.let { File(it) }; assumeTrue(out != null)
        val cols = 20; val rows = 15; val c = 64
        val img = BufferedImage(cols * (c + 4), rows * (c + 16), BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics(); g.color = Color.WHITE; g.fillRect(0, 0, img.width, img.height)
        val rnd = Random(2026)
        for (i in 0 until cols * rows) {
            val (px, d) = Generators.digitSample(rnd)
            val t = BufferedImage(32, 32, BufferedImage.TYPE_BYTE_GRAY)
            for (k in px.indices) t.raster.setSample(k % 32, k / 32, 0, 255 - (px[k].toInt() and 0xFF))
            val x = (i % cols) * (c + 4); val y = (i / cols) * (c + 16)
            g.drawImage(t, x, y, c, c, null)
            g.color = Color.RED; g.drawString("$d", x + 28, y + c + 13)
        }
        ImageIO.write(img, "png", out)
    }
}
