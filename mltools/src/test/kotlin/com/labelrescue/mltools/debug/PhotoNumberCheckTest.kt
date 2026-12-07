package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.usps.ImpbParser
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Checks each photo's listed true number against what ZXing decodes from the photo itself (full size and half size).
 * PHOTOS=<labelrescue-photos folder>. Prints MISMATCH (decoded numbers don't include the listed one), FILL (no number
 * listed, one decoded) and a summary. A mismatch can also be a second package's barcode in the photo: look by eye.
 */
class PhotoNumberCheckTest {
    @Test fun run() {
        val root = System.getenv("PHOTOS"); assumeTrue("PHOTOS not set", root != null)
        val zx = ZxingDecoder()
        var ok = 0; var none = 0; var bad = 0; var fill = 0
        for (line in File(root, "photos.list").readLines()) {
            val (path, truth) = line.split("|").let { it[0] to it.getOrElse(1) { "" }.trim() }
            val f = File(root, path); if (!f.exists()) continue
            val bi = ImageIO.read(f) ?: continue
            val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val img = GrayImage.fromArgb(bi.width, bi.height, px)
            val found = LinkedHashSet<String>()
            for (im in listOf(img, img.scaledBy(0.5))) for (r in zx.decode(im)) ImpbParser.extractFromPayload(r.text).forEach { found += it.tracking }
            when {
                found.isEmpty() -> {
                    none++
                    val p = if (truth.isEmpty()) null else ImpbParser.parse(truth)
                    if (truth.isNotEmpty() && (p == null || !p.checkValid)) println("CHECKDIGIT $path listed $truth fails the check digit")
                    if (truth.isEmpty()) println("BLANK $path")
                }
                truth.isEmpty() -> { fill++; println("FILL $path decoded ${found.joinToString(",")}") }
                truth in found -> ok++
                else -> { bad++; println("MISMATCH $path listed $truth decoded ${found.joinToString(",")}") }
            }
        }
        println("CHECK agree $ok, mismatch $bad, blank-but-decoded $fill, no decode $none")
    }
}
