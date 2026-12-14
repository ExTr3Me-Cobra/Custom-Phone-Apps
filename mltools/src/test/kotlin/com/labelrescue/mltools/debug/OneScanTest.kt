package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.ml.Models
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * One scan explained (container use): ONE_PHOTO=<path> ONE_TRUTH=<number> [SEED=1], as the Report Card scans it
 * (User Mode burst); UPS_HIDDEN=1 hides decoded 1Z barcodes/MaxiCodes as the UPS Report Card does. Writes the scan's diagnostic log and its judgement to build/one-scan.txt; CROPS_OUT=<png> also saves its Digit Crops as a strip.
 */
class OneScanTest {
    @Test fun scan() {
        val f = System.getenv("ONE_PHOTO")?.let { File(it) }; val truth = System.getenv("ONE_TRUTH") ?: ""
        assumeTrue(f != null && f.exists() && PhotoKit.modelsPresent())
        val sd = System.getenv("SEED")?.toIntOrNull() ?: 1
        val frames = PhotoKit.burst(PhotoKit.load(f!!), Random(truth.hashCode() xor sd))
        RecoveryPipeline.UPS_SYMBOLS_HIDDEN = System.getenv("UPS_HIDDEN") != null
        val log = DiagnosticLog()
        val out = RecoveryPipeline(listOf(ZxingDecoder()), PhotoKit.page(), models = Models(digits = PhotoKit.digits()), log = log)
            .run(frames, PhotoKit.userMode())
        val (rank, top, conf) = PhotoKit.judge(out, truth)
        // CROPS_OUT=<png>: the Digit Crops the scan shows, in position order (nearest-neighbour, 64 px tall).
        System.getenv("CROPS_OUT")?.let { path ->
            val locs = out.locations.toSortedMap()
            val h = 64; val ws = locs.values.map { l -> (l.box.width * h / l.box.height.coerceAtLeast(1)).coerceAtLeast(8) }
            val img = java.awt.image.BufferedImage(ws.sum() + 4 * ws.size, h, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
            var x = 0
            for ((l, w) in locs.values.zip(ws)) {
                val fr = frames[l.frame]
                for (yy in 0 until h) for (xx in 0 until w) {
                    val sx = (l.box.left + xx * l.box.width / w).coerceIn(0, fr.width - 1); val sy = (l.box.top + yy * l.box.height / h).coerceIn(0, fr.height - 1)
                    val v = fr[sx, sy]; img.raster.setSample(x + xx, yy, 0, v)
                }
                x += w + 4
            }
            javax.imageio.ImageIO.write(img, "png", File(path))
        }
        File("build/one-scan.txt").writeText("rank $rank, top $top $conf%, format ${out.format}\nups: ${out.ups.joinToString { "${it.tracking} ${(it.confidence * 100).toInt()}% ${it.source}" }}\n\n" + log.text())
    }
}
