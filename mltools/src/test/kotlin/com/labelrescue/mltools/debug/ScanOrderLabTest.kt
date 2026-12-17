package com.labelrescue.mltools.debug

import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.ml.Models
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.barcode.ZxingDecoder
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Scan Order Lab: every photo of the set (PHOTOS, PHOTO_SET) scanned one at a time in User Mode, each scan's timed log
 * kept (LR_OUT/logs/<photo>-s<seed>.log, local only: logs can show label text) plus a table of how each scan ended,
 * its seconds and its time by stage. tools/scan_order.py reads the logs: which tool ended each scan, and how long the
 * scan took to reach it. LR_NO_PLAN=1 = the Scan Planner off (one fixed order; see RecoveryPipeline.PLAN); SEEDS=1,2; one scan at a
 * time so seconds compare between routes of one machine.
 */
class ScanOrderLabTest {
    @Test fun lab() {
        assumeTrue(System.getenv("ORDER_LAB") != null && PhotoKit.modelsPresent())
        val photos = PhotoKit.photos(); assumeTrue(photos.isNotEmpty())
        val seeds = (System.getenv("SEEDS") ?: "1").split(",").map { it.trim().toInt() }
        val tag = System.getenv("LAB_TAG") ?: "standard"
        val base = File(System.getenv("LR_OUT") ?: "build/photo-tests"); val logs = File(base, "logs-$tag"); logs.mkdirs()
        val page = PhotoKit.page(); val m = Models(digits = PhotoKit.digits())
        val rows = ArrayList<String>()
        for (sd in seeds) for (ph in photos) {
            val frames = PhotoKit.burst(PhotoKit.load(ph.file), Random(ph.truth.hashCode() xor sd))
            val log = DiagnosticLog()
            val t = System.nanoTime()
            val out = RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = log).run(frames, PhotoKit.userMode())
            val secs = (System.nanoTime() - t) / 1e9
            val (rank, top, conf) = PhotoKit.judge(out, ph.truth)
            val how = PhotoKit.how(out)
            log.line("ORDER LAB: seed $sd, $how, rank $rank, top $top $conf%, ${"%.1f".format(secs)} s")
            File(logs, "${ph.name}-s$sd.log").writeText(log.text())
            rows += listOf(ph.name, ph.truth, sd, how.replace(',', ';'), rank, top, conf, "%.2f".format(secs),
                out.stageMs.entries.joinToString(";") { "${it.key}=${it.value}" }).joinToString(",")
            File(base, "order-lab-$tag.csv").writeText("photo,truth,seed,how,rank,top,top_conf,seconds,stage_ms\n" + rows.joinToString("\n") + "\n")
            println("${rows.size}/${photos.size * seeds.size} ${ph.name} s$sd $how rank $rank $conf% ${"%.1f".format(secs)} s")
        }
    }
}
