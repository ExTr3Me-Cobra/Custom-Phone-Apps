package com.labelrescue.mltools.debug

import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.RefNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Digit Cropper bench: the shipped Digit Reader on every Digit Crop in DIR (<truth>_<pos>_<digit>.png, as
 * CropsFromPhotoTest writes them). OUT gets file,prediction,p,p_true; the last line sums it up
 * (right = read as its own digit, mean p of the true digit). A better cut reads right more often.
 */
class CropScoreTest {
    @Test fun score() {
        val dir = System.getenv("DIR")?.let { File(it) }; val out = System.getenv("OUT")?.let { File(it) }
        assumeTrue(dir != null && out != null)
        val net = RefNet.load(File(System.getenv("MODEL") ?: "../models/digit_classifier.lrw").readBytes()).runner()
        val re = Regex("([0-9A-Z]+)_(\\d+)_(\\d)\\.png")
        val sb = StringBuilder(); var n = 0; var right = 0; var pt = 0.0
        for (f in dir!!.listFiles()!!.sortedBy { it.name }) {
            val m = re.matchEntire(f.name) ?: continue
            val d = m.groupValues[3].toInt()
            val bi = ImageIO.read(f)
            val x = FloatArray(CharCrop.SIZE * CharCrop.SIZE) { (255 - bi.raster.getSample(it % CharCrop.SIZE, it / CharCrop.SIZE, 0)) / 255f }
            val p = net.run(x, CharCrop.SIZE, CharCrop.SIZE)
            val best = p.indices.maxBy { p[it] }
            n++; if (best == d) right++; pt += p[d]
            sb.append("${f.name},$best,${"%.3f".format(p[best])},${"%.3f".format(p[d])}\n")
        }
        sb.append("TOTAL $n crops, right $right (%.2f%%), mean p_true %.4f\n".format(100.0 * right / maxOf(1, n), pt / maxOf(1, n)))
        out!!.writeText(sb.toString())
    }
}
