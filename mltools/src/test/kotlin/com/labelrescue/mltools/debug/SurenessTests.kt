package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.candidates.CandidateEngine
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.fusion.Sureness
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.ml.Models
import com.labelrescue.mltools.ExamSplit
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Training rows for the Sureness Double-Check Model (core/fusion/Sureness.kt): every photo with a
 * proven number (train AND exam, marked in the "set" column), User Mode, burst seeds 1..SEEDS
 * (default 4), with the exam Digit Reader Model (trained without the exam packages). One row per scan
 * that did not decode in full: the scan-level signals, whether the top answer was right, and the
 * ranking's own percentage. training/fit_sureness.py fits on these (leave-one-package-out) and
 * reports on the exam rows. Output: files/sureness-data.csv (numbers only, no label text).
 */
class SurenessDataTest {
    @Test fun collect() {
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val list = System.getenv("PHOTOS")?.let { File(it) }
        assumeTrue("PHOTOS not set", list != null && list.exists())
        val photos = list!!.readLines().mapNotNull { row ->
            val p = row.split("|").map { it.trim() }
            if (p.size < 2 || p[1].isEmpty()) return@mapNotNull null
            val f = File(p[0]).let { if (it.isAbsolute) it else File(list.parentFile, p[0]) }
            if (f.exists()) PhotoKit.Photo(f.nameWithoutExtension, p[1], f) else null
        }.let { all -> System.getenv("LIMIT")?.toIntOrNull()?.let { all.take(it) } ?: all }
        val seeds = (1..(System.getenv("SEEDS")?.toIntOrNull() ?: 4)).toList()
        val page = PhotoKit.page(); val m = Models(digits = PhotoKit.digits())
        val head = "photo,truth,set,seed,how,right,share," + Sureness.NAMES.joinToString(",")
        val rows = ArrayList<String>()
        // Label Rescue Sherlock's training rows from the same scans (training/fit_fusion.py; owner, Dec 6:
        // refit after every Model Training): per digit position and source, the probabilities and the truth.
        val sherlock = ArrayList<String>()
        var done = 0; var right = 0; var kept = 0
        val total = photos.size * seeds.size
        val work = seeds.asSequence().flatMap { sd -> photos.asSequence().map { sd to it } }
        // Runner window: scan list + Label Theatre (display only; no cut-off is passed, so every scan runs as before).
        ScanWatch.begin("Sureness data", total)
        try { com.labelrescue.mltools.CaseParallel.forEachOrdered(work, { (sd, ph) ->
            val frames = PhotoKit.burst(PhotoKit.load(ph.file), Random(ph.truth.hashCode() xor sd))
            val out = ScanWatch.scan("${ph.name}-s$sd", com.labelrescue.core.fusion.DiagnosticLog(), Long.MAX_VALUE, frames, ph.truth) { w ->
                RecoveryPipeline(listOf(ZxingDecoder()), page, models = m).also(w::attach).run(frames, PhotoKit.userMode(), progress = w.progress)
            }!!
            val f = out.format
            val r = if (out.fullDecode == null && f != null) CandidateEngine().rank(f, out.slots, out.prior(HistoryStats.EMPTY), out.exactEvidence()) else null
            Triple(out, r, frames[0])
        }) { (sd, ph), (out, r, first) ->
            done++
            val best = r?.best
            val ok = best?.tracking == ph.truth
            if (ok) right++
            val feats = if (r != null) Sureness.features(out, r) else null
            if (best != null && feats != null) {
                kept++
                rows += listOf(ph.name, ph.truth, if (ExamSplit.isFinal(ph.truth)) "final" else if (ExamSplit.isExam(ph.truth)) "exam" else "train", sd, PhotoKit.how(out),
                    if (ok) 1 else 0, "%.4f".format(best.confidence)).joinToString(",") + "," +
                    feats.joinToString(",") { "%.4f".format(java.util.Locale.US, it) }
            }
            val f = out.format
            if (f != null && out.fullDecode == null && ph.truth.length == f.length) {
                for (i in ph.truth.indices) for ((src, ds) in out.perSource) {
                    val sd2 = ds.getOrNull(i) ?: continue
                    if (sd2.alphabet != com.labelrescue.core.candidates.SlotDist.DIGITS) continue
                    sherlock += listOf("${ph.name}-s$sd", i.toString(), ph.truth[i].toString(), src.name, if (i in out.deadCrossed) "1" else "0").joinToString(",") +
                        "," + sd2.probs.joinToString(",") { "%.5f".format(java.util.Locale.US, it) }
                }
            }
            PhotoKit.write("sherlock-data", "Label Rescue Sherlock training rows: ${sherlock.size} (digit position x source) from $done scans\n",
                "file,pos,truth,source,crossed," + (0..9).joinToString(",") { "p$it" } + "\n" + sherlock.joinToString("\n") + "\n")
            live(done, total, right, emptyList(), first, "Sureness rows: ${ph.name}, seed $sd ($kept rows so far)")
            ScanWatch.done = done
            PhotoKit.write("sureness-data", "Sureness Double-Check Model training rows: $kept rows from $done scans " +
                "(${photos.size} photos x seeds ${seeds.joinToString()}); scans that decoded in full have no row\n",
                head + "\n" + rows.joinToString("\n") + "\n")
        } } finally { ScanWatch.end() }
    }
}
