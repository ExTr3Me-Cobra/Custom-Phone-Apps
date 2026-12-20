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
 * Crop Probe: what CharCrop.extract makes of given boxes on a photo (the Digit Crop as the app would save it), with the glyph it finds.
 *   PROBE="<photo>|l,t,r,b;l,t,r,b;..." [PROBE_MAX=1440: photo limited to that size first, boxes scaled] OUT=<dir> ./gradlew :mltools:test --rerun --tests '*CropProbeTest*'
 */
class CropProbeTest {
    @Test fun probe() {
        val p = System.getenv("PROBE"); val outDir = System.getenv("OUT")?.let { File(it) }
        assumeTrue(p != null && outDir != null)
        outDir!!.mkdirs()
        val bi = ImageIO.read(File(p!!.substringBefore("|")))
        val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
        val full = GrayImage.fromArgb(bi.width, bi.height, px)
        val lim = System.getenv("PROBE_MAX")?.toIntOrNull()
        val img = if (lim != null) full.limited(lim) else full
        val k = if (System.getenv("PROBE_FRAME") != null) 1.0 else img.width.toDouble() / full.width
        val sb = StringBuilder()
        p.substringAfter("|").split(";").forEachIndexed { i, b ->
            val v = b.trim().split(",").map { (it.trim().toInt() * k).toInt() }
            val box = IntRect(v[0], v[1], v[2], v[3])
            val g = CharCrop.glyphAt(img, box)
            sb.append("$i box $box glyph $g cut ${CharCrop.cut(img, box, g).found} all ${CharCrop.glyphs(img, box)}\n")
            val c = CharCrop.extract(img, box)
            val o = BufferedImage(CharCrop.SIZE, CharCrop.SIZE, BufferedImage.TYPE_BYTE_GRAY)
            for (j in c.indices) o.raster.setSample(j % CharCrop.SIZE, j / CharCrop.SIZE, 0, 255 - (c[j] * 255).toInt().coerceIn(0, 255))
            ImageIO.write(o, "png", File(outDir, "probe_%02d.png".format(i)))
        }
        File(outDir, "probe.txt").writeText(sb.toString()); println(sb)
    }
}
