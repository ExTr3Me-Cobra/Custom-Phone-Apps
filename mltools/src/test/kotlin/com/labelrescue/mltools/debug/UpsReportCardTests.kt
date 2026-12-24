package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryOutput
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
 * other dual-number labels), are scanned again with USPS answers off so their UPS reading finishes and the
 * 1Z is judged on every scan (Dec 15; how "ups-full", app_how/app_rank keep the app scan's result).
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
            // Final-exam packages are in no everyday card (fair-test audit, Dec 23; before, this card scanned them).
            if (com.labelrescue.mltools.ExamSplit.isFinal(usps[f.nameWithoutExtension].orEmpty())) return@mapNotNull null
            if (f.exists()) { uspsTruth[f.nameWithoutExtension] = usps[f.nameWithoutExtension] ?: ""; PhotoKit.Photo(f.nameWithoutExtension, p[1], f) } else null
        }
    }

    /** Proven USPS number of each UPS photo (by photo name), when the package has one. */
    private val uspsTruth = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** What UPS Barcode Repair alone said in each scan ("number sureness" or "nothing"), from the scan log. */
    private val repairLines = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val judgeLines = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun run(tool: String, change: String, setup: () -> Unit = {}) {
        repairLines.clear()
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val photos = photos(); assumeTrue("no UPS photos", photos.isNotEmpty())
        RecoveryPipeline.UPS_SYMBOLS_HIDDEN = true
        setup()
        val page = PhotoKit.page(); val m = Models(digits = PhotoKit.digits())
        // Pass 1, the app's User Mode: how the scan ends (a USPS barcode or the proven USPS number ends it first).
        val first = java.util.concurrent.ConcurrentHashMap<Pair<Int, String>, Pair<RecoveryOutput?, Double>>()
        val work = ReportCard.SEEDS.asSequence().flatMap { sd -> photos.asSequence().map { sd to it } }
        // Owner, Dec 15: a scan past its limit is cut off and counts as HUNG (missed), so one hung scan can't stall the job.
        val limit = ScanWatch.limit(300)
        val giveUpSec = limit * 2 + 60
        fun scan(ph: PhotoKit.Photo, sd: Int, opt: RecoveryPipeline.Options, tag: String): Pair<RecoveryOutput?, Double> {
            val burst = PhotoKit.burst(PhotoKit.load(ph.file), Random(ph.truth.hashCode() xor sd))
            val t = System.nanoTime()
            val log = DiagnosticLog()
            val frames = PhotoKit.upright(burst, page, log)  // Sideways Label Check, as the app does before the scan
            val out = ScanWatch.scan("${ph.name}-s$sd$tag", log, limit, frames, uspsTruth[ph.name]?.takeIf { it.isNotEmpty() }) { stop ->
                RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = log).also(stop::attach).run(frames, opt, progress = stop.progress, cancelled = stop)
            }
            log.text().lineSequence().filter { it.contains("UPS Barcode Repair judge:") || it.contains("UPS Barcode Repair backs") || it.contains("UPS printed reads disagree") }
                .joinToString(" || ") { it.substringAfter("] ").trim() }.takeIf { it.isNotEmpty() }?.let { judgeLines["${ph.name}-s$sd$tag"] = it }
            log.text().lineSequence().lastOrNull { it.contains("UPS Barcode Repair:") }?.let { repairLines["${ph.name}-s$sd$tag"] = it.substringAfter("-> ").trim() }
            return out to (System.nanoTime() - t) / 1e9
        }
        fun appHow(ph: PhotoKit.Photo, out: RecoveryOutput): String {
            val ut = uspsTruth[ph.name].orEmpty()
            return if (out.fullDecode != null) "usps-decode"
                else if (ut.isNotEmpty() && PhotoKit.judge(out, ut).first == 1) "usps-answer" else PhotoKit.how(out)
        }
        val total = photos.size * ReportCard.SEEDS.size
        ScanWatch.begin("UPS Report Card $tool, pass 1 (app scans)", total)
        var n1 = 0
        com.labelrescue.mltools.CaseParallel.forEachOrdered(work, { (sd, ph) -> scan(ph, sd, PhotoKit.userMode(), "") },
            giveUp = { null to giveUpSec.toDouble() }, giveUpSec = giveUpSec) { (sd, ph), r -> first[sd to ph.name] = r; ScanWatch.done = ++n1 }
        // Pass 2 (owner, Dec 15): a scan that ended on the USPS answer never finished its UPS reading, so the 1Z wasn't
        // judged. Those scans again with USPS answers off (no USPS barcode decode or Data Matrix rescue, no early stop,
        // no time limit; test only, the app is unchanged): the UPS tools read every frame and the 1Z is judged on all scans.
        val again = work.filter { (sd, ph) -> first.getValue(sd to ph.name).first?.let { appHow(ph, it).startsWith("usps-") } == true }.toList()
        val second = java.util.concurrent.ConcurrentHashMap<Pair<Int, String>, Pair<RecoveryOutput?, Double>>()
        val fd = RecoveryPipeline.NO_FULL_DECODE; val dm = RecoveryPipeline.DATAMATRIX_RESCUE
        RecoveryPipeline.NO_FULL_DECODE = true; RecoveryPipeline.DATAMATRIX_RESCUE = false
        ScanWatch.begin("UPS Report Card $tool, pass 2 (UPS reading finished)", again.size, keepHung = true)
        var n2 = 0
        try {
            com.labelrescue.mltools.CaseParallel.forEachOrdered(again.asSequence(), { (sd, ph) ->
                scan(ph, sd, PhotoKit.userMode(timeBudget = false).copy(earlyStop = false, giveUpWhenEmpty = false), "-full")
            }, giveUp = { null to giveUpSec.toDouble() }, giveUpSec = giveUpSec) { (sd, ph), r -> second[sd to ph.name] = r; ScanWatch.done = ++n2 }
        } finally { RecoveryPipeline.NO_FULL_DECODE = fd; RecoveryPipeline.DATAMATRIX_RESCUE = dm; ScanWatch.end() }
        val rows = ArrayList<String>(); val lines = StringBuilder()
        var right = 0; var inList = 0; var usps = 0; var done = 0; val sure = ArrayList<String>(); val times = ArrayList<Double>()
        val hung = ArrayList<String>()
        var repRight = 0; var repWrong = 0; var repSureWrong = 0; var repNone = 0; var repRan = 0
        for ((sd, ph) in work) {
            val (appOut, s) = first.getValue(sd to ph.name)
            val app = if (appOut == null) "hung" else appHow(ph, appOut)
            val full = second[sd to ph.name]
            if (appOut == null) hung += "${ph.name}/seed $sd"
            if (full != null && full.first == null) hung += "${ph.name}/seed $sd (UPS reading finished)"
            // A hung scan counts as missed (rank 0): its UPS list is empty.
            val outUps = (if (full != null) full.first?.ups else appOut?.ups).orEmpty()
            done++; if (appOut != null) times += s
            val ups = outUps.sortedByDescending { it.confidence }
            val rank = ups.indexOfFirst { it.tracking == ph.truth } + 1
            val appRank = appOut?.ups.orEmpty().sortedByDescending { it.confidence }.indexOfFirst { it.tracking == ph.truth } + 1
            val top = ups.firstOrNull()
            val how = if (appOut == null || (full != null && full.first == null)) "hung" else if (full != null) "ups-full" else app
            if (rank == 1) right++ else if (rank > 1) inList++
            if (app.startsWith("usps-")) usps++
            if (top != null && top.tracking != ph.truth && top.confidence >= 0.90) sure += "${ph.name}/seed $sd"
            rows += listOf(ph.name, ph.truth, sd, how.replace(',', ';'), rank, top?.tracking ?: "-", top?.source?.replace(',', ';') ?: "-",
                ((top?.confidence ?: 0.0) * 100).toInt(), "%.1f".format(s), app.replace(',', ';'), appRank, full?.second?.let { "%.1f".format(it) } ?: "").joinToString(",")
            // UPS Barcode Repair's own job: the 1Z it read from the damaged bars alone (the last scan of this photo that ran it).
            (judgeLines["${ph.name}-s$sd-full"] ?: judgeLines["${ph.name}-s$sd"])?.let { lines.append("${ph.name} seed $sd: $it\n") }
            val rep = repairLines["${ph.name}-s$sd-full"] ?: repairLines["${ph.name}-s$sd"]
            if (rep != null) {
                repRan++
                val num = rep.substringBefore(' '); val cf = rep.substringAfter(' ', "").substringBefore(' ').toDoubleOrNull() ?: 0.0
                if (rep == "nothing") repNone++ else if (num == ph.truth) repRight++ else { repWrong++; if (cf >= 0.9) repSureWrong++ }
                lines.append("${ph.name} seed $sd: UPS Barcode Repair alone: $rep ${if (rep == "nothing") "" else if (num == ph.truth) "RIGHT" else if (cf >= 0.9) "CONFIDENT-WRONG" else "wrong (below 90%, not used)"}\n")
            }
            lines.append("${ph.name} seed $sd: $app${if (full != null) " -> UPS reading finished" else ""}, ${if (rank == 1) "RIGHT" else if (rank > 1) "rank $rank" else "missed"}" +
                "${if (full != null) " (app scan: ${if (appRank == 1) "right" else if (appRank > 1) "rank $appRank" else "missed"})" else ""}, top ${top?.tracking ?: "-"} (${top?.source ?: "-"}), ${"%.1f".format(s)} s\n")
        }
        val head = "UPS Report Card (1Z barcodes/MaxiCodes hidden): $tool ($change)\n" +
            "$done of $total scans; right $right; in the list $inList; ended on a USPS barcode or the proven USPS number in the app scan $usps " +
            "(${second.size} finished their UPS reading with USPS answers off); " +
            "confident-wrong (>= 90%): ${if (sure.isEmpty()) "none" else sure.joinToString()}\n" +
            "hung (cut off after $limit s, counted as missed): ${if (hung.isEmpty()) "none" else "${hung.size} (${hung.joinToString()})"}\n" +
            "time per app scan: median ${"%.1f".format(PhotoKit.median(times))} s\n" +
            (if (repRan > 0) "UPS Barcode Repair alone (bars only, $repRan scans it ran in): right $repRight, wrong below 90% $repWrong, confident-wrong $repSureWrong, nothing $repNone\n" else "") + "\n"
        PhotoKit.write("ups-report-card-$tool", head + lines,
            "photo,truth,seed,how,rank,top,top_source,top_conf,seconds,app_how,app_rank,full_seconds\n" + rows.joinToString("\n") + "\n")
    }
}

class UpsReportCardAllOnTest { @Test fun allOn() = UpsReportCard.run("all-on", "every UPS tool as shipped") }
class UpsReportCardOffBurstFusionTest { @Test fun off() = UpsReportCard.run("ups-burst-fusion", "UPS Burst Fusion off") { RecoveryPipeline.UPS_FUSION = false } }
class UpsReportCardOffBarcodeRepairTest { @Test fun off() = UpsReportCard.run("ups-barcode-repair", "UPS Barcode Repair off") { RecoveryPipeline.UPS_REPAIR = false } }
/** Off in the app; this switches it ON and also reports what the repair alone read from the bars (its own job). */
class UpsReportCardOnBarcodeRepairTest { @Test fun on() = UpsReportCard.run("ups-barcode-repair-on", "UPS Barcode Repair on") { RecoveryPipeline.UPS_REPAIR = true } }
class UpsReportCardOffLabelDropFillTest { @Test fun off() = UpsReportCard.run("label-drop-fill-off", "Label Dropped Character Fill off") { RecoveryPipeline.LABEL_DROP_FILL = false } }
class UpsReportCardOffStickerFirstTest { @Test fun off() = UpsReportCard.run("sticker-first-off", "Sticker First off") { RecoveryPipeline.STICKER_FIRST = false } }
class UpsReportCardOffStickerHandOverTest { @Test fun off() = UpsReportCard.run("sticker-hand-over-off", "Sticker Hand-Over off") { RecoveryPipeline.STICKER_HANDOVER = false } }
class UpsReportCardOffScanPlannerTest { @Test fun off() = UpsReportCard.run("scan-planner-off", "Scan Planner off") { RecoveryPipeline.PLAN = false } }
class UpsReportCardOffShipperPatternsTest { @Test fun off() = UpsReportCard.run("ups-shipper-patterns", "UPS Shipper Patterns off") { UpsPatterns.ON = false } }
class UpsReportCardOffRankedReadingTest { @Test fun off() = UpsReportCard.run("ups-ranked-reading", "UPS Ranked Reading off") { com.labelrescue.core.ups.UpsRanker.ON = false } }
/** UPS Barcode Repair on with the old whole-photo bar measuring (Code128Partial.UPS_AREAS off): judges the Dec 18 area-first measuring. */
class UpsReportCardOnBarcodeRepairWholePhotoTest { @Test fun on() = UpsReportCard.run("ups-repair-whole-photo", "UPS Barcode Repair on, bars measured on the whole photo") { RecoveryPipeline.UPS_REPAIR = true; com.labelrescue.core.barcode.Code128Partial.UPS_AREAS = false } }
