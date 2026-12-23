package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ups.UpsSticker
import com.labelrescue.core.ups.UpsStickerMerge
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Sticker And Label Merge's own check (Dec 23). STICKER_MERGE=<private photo repo>: every UPS sticker sample with a
 * checked 1Z (stickers/<export>/<sample>/photo.jpg or reader_input.jpg + meta.txt truth=) is read by the UPS Sticker
 * reader; every label photo of ups.list whose proven 1Z has a sticker sample is scanned with the UPS symbols hidden
 * (as the UPS Report Card does), so its 1Z comes from the printed line. Then:
 *  - own package: the sticker alone, the merge as the app would use it (only when the sticker is under 90%), and the
 *    merge forced (whatever the sticker's sureness): right / wrong;
 *  - other packages: every label's reads against every OTHER sticker: any merge is a false merge (must be 0).
 * Final-exam packages are left out. Writes sticker-merge.txt.
 */
class StickerMergeTest {
    @Test fun run() {
        val root = System.getenv("STICKER_MERGE")?.let { File(it) }; assumeTrue(root != null && PhotoKit.modelsPresent())
        val was = UpsStickerMerge.ON; val hid = RecoveryPipeline.UPS_SYMBOLS_HIDDEN
        UpsStickerMerge.ON = true; RecoveryPipeline.UPS_SYMBOLS_HIDDEN = true
        try {
            val page = PhotoKit.page(); val m = Models(digits = PhotoKit.digits())
            val usps = File(root, "photos.list").readLines().map { it.split("|") }.filter { it.size >= 2 }.associate { it[0] to it[1] }
            class Stk(val name: String, val truth: String, val own: UpsSticker.Result?, val raw: List<String>)
            val stickers = File(root, "stickers").listFiles().orEmpty().sortedBy { it.name }.flatMap { ex -> ex.listFiles().orEmpty().sortedBy { it.name }.mapNotNull { d ->
                val truth = File(d, "meta.txt").takeIf { it.exists() }?.readLines()?.firstOrNull { it.startsWith("truth=") }?.substringAfter("=")?.trim().orEmpty()
                val img = listOf("photo.jpg", "reader_input.jpg").map { File(d, it) }.firstOrNull { it.exists() }
                if (truth.length != 18 || img == null) null else {
                    val det = UpsSticker.readDetailed(page, PhotoKit.load(img))
                    println("sticker ${d.name}: ${det.result?.number?.tracking} ${det.result?.number?.confidence}")
                    Stk("${ex.name}/${d.name}", truth, det.result, UpsSticker.rawReads(det))
                }
            } }
            val want = stickers.map { it.truth }.toSet()
            class Lab(val name: String, val truth: String, val raw: List<String>, val valid: List<String>)
            val labels = File(root, "ups.list").readLines().map { it.split("|") }.filter { it.size >= 3 && it[2] == "proven" && it[1] in want }
                .filter { !com.labelrescue.mltools.ExamSplit.isFinal(usps[it[0]].orEmpty()) }.mapNotNull { p ->
                    val f = File(root, p[0]); if (!f.exists()) return@mapNotNull null
                    val frames = PhotoKit.upright(PhotoKit.burst(PhotoKit.load(f), Random(p[1].hashCode() xor 1)), page)
                    val fd = RecoveryPipeline.NO_FULL_DECODE; val dm = RecoveryPipeline.DATAMATRIX_RESCUE
                    RecoveryPipeline.NO_FULL_DECODE = true; RecoveryPipeline.DATAMATRIX_RESCUE = false
                    val out = try { RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = DiagnosticLog())
                        .run(frames, PhotoKit.userMode(timeBudget = false).copy(earlyStop = false, giveUpWhenEmpty = false)) }
                        finally { RecoveryPipeline.NO_FULL_DECODE = fd; RecoveryPipeline.DATAMATRIX_RESCUE = dm }
                    println("label ${f.name}: ${out.upsRaw.size} raw 1Z reads, valid ${out.ups.filter { !it.corrected }.map { it.tracking }}")
                    Lab(f.nameWithoutExtension, p[1], out.upsRaw, out.ups.filter { !it.corrected }.map { it.tracking })
                }
            val sb = StringBuilder("Sticker And Label Merge check: ${stickers.size} sticker samples, ${labels.size} label photos of the same packages\n\nOwn package:\n")
            var appUsed = 0; var appRight = 0; var forcedRight = 0; var forcedWrong = 0; var aloneRight = 0; var pairs = 0; var votesRight = 0; var votesWrong = 0
            for (l in labels) for (s in stickers.filter { it.truth == l.truth }) {
                pairs++
                val alone = s.own?.number
                val forced = UpsStickerMerge.merge(s.raw, l.raw, l.valid)
                // The hard case made up from real reads: the sticker never read the true number whole, the label has no valid read.
                val votes = UpsStickerMerge.merge(s.raw.filter { it != l.truth }, l.raw.filter { it != l.truth })
                if (votes != null) { if (votes.number.tracking == l.truth) votesRight++ else votesWrong++ }
                val app = if (alone != null && alone.confidence >= UpsStickerMerge.SURE) null else forced
                if (alone?.tracking == l.truth) aloneRight++
                if (app != null) { appUsed++; if (app.number.tracking == l.truth) appRight++ }
                if (forced != null) { if (forced.number.tracking == l.truth) forcedRight++ else forcedWrong++ }
                sb.append("  ${l.name} + ${s.name}: sticker alone ${alone?.let { (if (it.tracking == l.truth) "right" else "WRONG") + " ${(it.confidence * 100).toInt()}%" } ?: "nothing"}; " +
                    "label ${l.raw.size} raw reads, ${l.valid.size} whole valid (${if (l.truth in l.valid) "true one among them" else "not the true one"}); " +
                    "merge forced: ${forced?.let { (if (it.number.tracking == l.truth) "right" else "WRONG") + " ${(it.number.confidence * 100).toInt()}%, ${it.apart} of ${it.shared} apart" } ?: "no merge"}; " +
                    "votes only (no whole valid read used, the sticker's own right reads taken out): ${votes?.let { (if (it.number.tracking == l.truth) "right" else "WRONG") + " ${(it.number.confidence * 100).toInt()}%" } ?: "no merge"}; " +
                    "app would ${if (app == null) "keep the sticker's read" else "use the merge"}\n")
            }
            var cross = 0; var falseMerge = 0; var falseSure = 0
            for (l in labels) for (s in stickers.filter { it.truth != l.truth }) {
                cross++
                UpsStickerMerge.merge(s.raw, l.raw, l.valid)?.let { mg ->
                    falseMerge++; if (mg.number.confidence >= UpsStickerMerge.SURE) falseSure++
                    sb.append("  FALSE MERGE: label ${l.name} + sticker ${s.name} (${mg.apart} of ${mg.shared} apart) -> ${mg.number.tracking} ${(mg.number.confidence * 100).toInt()}%\n")
                }
            }
            sb.append("\nown-package pairs: $pairs; sticker alone right: $aloneRight; merge forced right $forcedRight, wrong $forcedWrong; the app would use the merge on $appUsed (right $appRight); votes only (true-number reads taken out of both sides): right $votesRight, wrong $votesWrong\n")
            sb.append("other-package pairs: $cross; merged anyway (must be 0): $falseMerge, of those at >= 90%: $falseSure\n")
            PhotoKit.write("sticker-merge", sb.toString(), "")
            println(sb)
        } finally { UpsStickerMerge.ON = was; RecoveryPipeline.UPS_SYMBOLS_HIDDEN = hid }
    }
}
