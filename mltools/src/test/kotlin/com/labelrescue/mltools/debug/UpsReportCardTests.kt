package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ups.UpsPatterns
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * UPS Report Card: the archived photos with a proven 1Z number (private repo ups.list,
 * "path|1Z|proven"), User Mode, burst seeds 1 and 2, with every decoded 1Z barcode and MaxiCode
 * HIDDEN, so what is judged is the printed-text UPS tools (Burst Fusion, Shipper Patterns,
 * lookalike fixes) and UPS Barcode Repair (bar measuring). Per scan: rank of the true 1Z among the
 * app's UPS answers (by confidence), the top answer and its confidence. Confident-wrong = a top
 * UPS answer >= 90% that isn't the true number (zero tolerance). Scans the app ends on a clean
 * USPS barcode, or on the package's proven USPS number (photos.list next to ups.list; UPS Ground Saver and
 * other dual-number labels), are counted apart (the UPS number doesn't matter there).
 * List: UPS_PHOTOS, else ups.list next to the photo folder of PHOTOS.
 * Output: $LR_OUT/ups-report-card-<tool>.txt and files/ups-report-card-<tool>.csv.
 */
internal object UpsReportCard {
    fun photos(): List<PhotoKit.Photo> {
        val list = System.getenv("UPS_PHOTOS")?.let { File(it) }
            ?: System.getenv("PHOTOS")?.let { File(File(it).parentFile, "photos/../ups.list") }
        assumeTrue("no ups.list", list != null && list.exists())
        val usps = File(list!!.parentFile, "photos.list").takeIf { it.exists() }?.readLines().orEmpty()
            .map { it.split("|") }.filter { it.size >= 2 && it[1].isNotBlank() }.associate { File(it[0].trim()).nameWithoutExtension to it[1].trim() }  // PC runner: "NNNN|number"
        return list.readLines().mapNotNull { row ->
            val p = row.split("|").map { it.trim() }
            if (p.size < 3 || p[2] != "proven") return@mapNotNull null
            val f = File(p[0]).let { if (it.isAbsolute) it else File(list.parentFile, p[0]) }
            if (f.exists()) { uspsTruth[f.nameWithoutExtension] = usps[f.nameWithoutExtension] ?: ""; PhotoKit.Photo(f.nameWithoutExtension, p[1], f) } else null
        }
    }

    /** Proven USPS number of each UPS photo (by photo name), when the package has one. */
    private val uspsTruth = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun run(tool: String, change: String, setup: () -> Unit = {}) {
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val photos = photos(); assumeTrue("no UPS photos", photos.isNotEmpty())
        RecoveryPipeline.UPS_SYMBOLS_HIDDEN = true
        setup()
        val page = PhotoKit.page(); val m = Models(digits = PhotoKit.digits())
        val rows = ArrayList<String>(); val lines = StringBuilder()
        var right = 0; var inList = 0; var usps = 0; var done = 0; val sure = ArrayList<String>(); val times = ArrayList<Double>()
        val work = ReportCard.SEEDS.asSequence().flatMap { sd -> photos.asSequence().map { sd to it } }
        com.labelrescue.mltools.CaseParallel.forEachOrdered(work, { (sd, ph) ->
            val frames = PhotoKit.burst(PhotoKit.load(ph.file), Random(ph.truth.hashCode() xor sd))
            val t = System.nanoTime()
            val out = RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = DiagnosticLog()).run(frames, PhotoKit.userMode())
            out to (System.nanoTime() - t) / 1e9
        }) { (sd, ph), (out, s) ->
            done++; times += s
            val ups = out.ups.sortedByDescending { it.confidence }
            val rank = ups.indexOfFirst { it.tracking == ph.truth } + 1
            val top = ups.firstOrNull()
            val ut = uspsTruth[ph.name].orEmpty()
            val how = if (out.fullDecode != null) "usps-decode"
                else if (ut.isNotEmpty() && PhotoKit.judge(out, ut).first == 1) "usps-answer" else PhotoKit.how(out)
            if (rank == 1) right++ else if (rank > 1) inList++
            if (how.startsWith("usps-")) usps++
            if (top != null && top.tracking != ph.truth && top.confidence >= 0.90) sure += "${ph.name}/seed $sd"
            rows += listOf(ph.name, ph.truth, sd, how.replace(',', ';'), rank, top?.tracking ?: "-", top?.source?.replace(',', ';') ?: "-",
                ((top?.confidence ?: 0.0) * 100).toInt(), "%.1f".format(s)).joinToString(",")
            lines.append("${ph.name} seed $sd: $how, ${if (rank == 1) "RIGHT" else if (rank > 1) "rank $rank" else "missed"}, top ${top?.tracking ?: "-"} (${top?.source ?: "-"}), ${"%.1f".format(s)} s\n")
            val total = photos.size * ReportCard.SEEDS.size
            val head = "UPS Report Card (1Z barcodes/MaxiCodes hidden): $tool ($change)\n" +
                "$done of $total scans; right $right; in the list $inList; ended on a USPS barcode or the proven USPS number $usps; " +
                "confident-wrong (>= 90%): ${if (sure.isEmpty()) "none" else sure.joinToString()}\n" +
                "time per scan: median ${"%.1f".format(PhotoKit.median(times))} s\n\n"
            PhotoKit.write("ups-report-card-$tool", head + lines, "photo,truth,seed,how,rank,top,top_source,top_conf,seconds\n" + rows.joinToString("\n") + "\n")
        }
    }
}

class UpsReportCardAllOnTest { @Test fun allOn() = UpsReportCard.run("all-on", "every UPS tool as shipped") }
class UpsReportCardOffBurstFusionTest { @Test fun off() = UpsReportCard.run("ups-burst-fusion", "UPS Burst Fusion off") { RecoveryPipeline.UPS_FUSION = false } }
class UpsReportCardOffBarcodeRepairTest { @Test fun off() = UpsReportCard.run("ups-barcode-repair", "UPS Barcode Repair off") { RecoveryPipeline.UPS_REPAIR = false } }
class UpsReportCardOffShipperPatternsTest { @Test fun off() = UpsReportCard.run("ups-shipper-patterns", "UPS Shipper Patterns off") { UpsPatterns.ON = false } }
class UpsReportCardOffRankedReadingTest { @Test fun off() = UpsReportCard.run("ups-ranked-reading", "UPS Ranked Reading off") { com.labelrescue.core.ups.UpsRanker.ON = false } }
