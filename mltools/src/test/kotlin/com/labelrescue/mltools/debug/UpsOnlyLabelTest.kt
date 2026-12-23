package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.ml.Models
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.random.Random

/**
 * UPS Only Label's own check (Dec 23): every TRAINING-package photo (each carries a USPS number) scanned in User Mode with
 * the check on. None may come out as "UPS label, no USPS number" (a false alarm loses the USPS answer). The exam photos
 * get the same question from the Report Card (test OffUpsOnlyLabel); the one plain UPS label the owner has sent (export
 * 20261222-1655, photo 161316, no USPS number so in no photo set) is scanned with OneScanTest. Writes ups-only.txt / .csv.
 */
class UpsOnlyLabelTest {
    @Test fun run() {
        assumeTrue("PaddleOCR models missing", PhotoKit.modelsPresent())
        val wasSet = com.labelrescue.mltools.ExamSplit.forced; val was = RecoveryPipeline.UPS_ONLY
        com.labelrescue.mltools.ExamSplit.forced = "train"; RecoveryPipeline.UPS_ONLY = true
        try {
            val photos = PhotoKit.photos(); assumeTrue(photos.isNotEmpty())
            val page = PhotoKit.page(); val m = Models(digits = PhotoKit.digits())
            val rows = ArrayList<String>(); val alarms = ArrayList<String>(); var right = 0
            ScanWatch.begin("UPS Only Label check", photos.size)
            try { for (ph in photos) {
                val burst = PhotoKit.burst(PhotoKit.load(ph.file), Random(ph.truth.hashCode() xor 1))
                val log = DiagnosticLog()
                val frames = PhotoKit.upright(burst, page, log)
                val out = ScanWatch.scan("${ph.name}-s1", log, Long.MAX_VALUE, frames, ph.truth) { w ->
                    RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = log).also(w::attach).run(frames, PhotoKit.userMode(), progress = w.progress)
                }!!
                val (rank, _, conf) = PhotoKit.judge(out, ph.truth)
                if (rank == 1) right++
                if (out.upsOnlyLabel) alarms += ph.name
                rows += "${ph.name},${ph.truth},${out.upsOnlyLabel},$rank,$conf"
                println("${rows.size}/${photos.size} ${ph.name} upsOnly=${out.upsOnlyLabel} rank $rank")
                ScanWatch.done = rows.size
            } } finally { ScanWatch.end() }
            PhotoKit.write("ups-only",
                "UPS Only Label check on ${photos.size} training-package photos (each has a USPS number; seed 1)\n" +
                "called a UPS-only label (false alarms, must be 0): ${alarms.size}\n" + alarms.joinToString("") { "  $it\n" } +
                "true number on top: $right of ${photos.size}\n",
                "photo,truth,ups_only,rank,top_conf\n" + rows.joinToString("\n") + "\n")
        } finally { com.labelrescue.mltools.ExamSplit.forced = wasSet; RecoveryPipeline.UPS_ONLY = was }
    }
}
