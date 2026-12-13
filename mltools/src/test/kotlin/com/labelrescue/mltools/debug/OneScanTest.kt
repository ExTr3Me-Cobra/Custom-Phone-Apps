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
 * (User Mode burst); UPS_HIDDEN=1 hides decoded 1Z barcodes/MaxiCodes as the UPS Report Card does. Writes the scan's diagnostic log and its judgement to build/one-scan.txt.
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
        File("build/one-scan.txt").writeText("rank $rank, top $top $conf%, format ${out.format}\nups: ${out.ups.joinToString { "${it.tracking} ${(it.confidence * 100).toInt()}% ${it.source}" }}\n\n" + log.text())
    }
}
