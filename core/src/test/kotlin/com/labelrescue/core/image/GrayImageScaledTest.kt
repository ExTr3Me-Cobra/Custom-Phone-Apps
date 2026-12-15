package com.labelrescue.core.image

import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.random.Random

/** The fast area-average downscale must give exactly the same bytes as the plain per-pixel loop. */
class GrayImageScaledTest {
    private fun reference(src: GrayImage, newW: Int, newH: Int): GrayImage {
        val out = GrayImage(max(1, newW), max(1, newH))
        val sx = src.width.toDouble() / out.width
        val sy = src.height.toDouble() / out.height
        for (y in 0 until out.height) for (x in 0 until out.width) {
            val x0 = (x * sx).toInt(); val x1 = max(x0 + 1, ((x + 1) * sx).toInt())
            val y0 = (y * sy).toInt(); val y1 = max(y0 + 1, ((y + 1) * sy).toInt())
            var s = 0; var n = 0
            for (yy in y0 until min(y1, src.height)) for (xx in x0 until min(x1, src.width)) { s += src[xx, yy]; n++ }
            out[x, y] = if (n > 0) s / n else 255
        }
        return out
    }

    @Test
    fun areaDownscaleIsBitIdentical() {
        val rnd = Random(1215)
        repeat(300) {
            val w = rnd.nextInt(2, 700); val h = rnd.nextInt(2, 700)
            val img = GrayImage(w, h, ByteArray(w * h) { rnd.nextInt(256).toByte() })
            // Only sizes that take the area path (sx >= 2 or sy >= 2), including one axis upscaled.
            val nw = if (rnd.nextBoolean()) rnd.nextInt(1, max(2, w / 2 + 1)) else rnd.nextInt(1, w * 2)
            val nh = if (nw * 2 > w) rnd.nextInt(1, max(2, h / 2 + 1)) else rnd.nextInt(1, h * 2)
            assertArrayEquals("${w}x$h -> ${nw}x$nh", reference(img, nw, nh).data, img.scaled(nw, nh).data)
        }
        val big = GrayImage(2400, 1800, ByteArray(2400 * 1800) { rnd.nextInt(256).toByte() })
        assertArrayEquals(reference(big, 960, 720).data, big.scaled(960, 720).data)
        assertArrayEquals(reference(big, 959, 719).data, big.scaled(959, 719).data)
    }
}
