package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.ml.Models
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.ups.UpsSigns
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Which photos count as UPS labels (UpsSigns on the read label text, or a UPS number read) in one User Mode scan.
 * PHOTOS=<labelrescue-photos>/photos.list (every photo, not only the exam). Prints SIGN/UPSREAD lines with the
 * matched text and whether the photo is in ups.list, so false UPS signs on USPS-only labels show up.
 */
class UpsSignsPhotoCheckTest {
    @Test fun run() {
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val list = System.getenv("PHOTOS")?.let { File(it) }; assumeTrue("PHOTOS not set", list != null && list.exists())
        val ups = File(list!!.parentFile, "ups.list").takeIf { it.exists() }?.readLines().orEmpty().map { File(it.split("|")[0].trim()).nameWithoutExtension }.toSet()
        val photos = list.readLines().mapNotNull { row ->
            val f = File(list.parentFile, row.split("|")[0].trim()); if (f.exists() && javax.imageio.ImageIO.read(f) != null) f else null
        }.take(System.getenv("LIMIT")?.toIntOrNull() ?: Int.MAX_VALUE)
        val page = PhotoKit.page(); val m = Models(digits = PhotoKit.digits())
        var flagged = 0; var falseFlag = 0
        com.labelrescue.mltools.CaseParallel.forEachOrdered(photos.asSequence(), { f ->
            RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = DiagnosticLog()).run(PhotoKit.burst(PhotoKit.load(f), Random(f.name.hashCode())), PhotoKit.userMode())
        }) { f, out ->
            val sign = UpsSigns.which(out.labelText)
            val isUps = f.nameWithoutExtension in ups
            if (sign != null || out.ups.isNotEmpty()) {
                flagged++; if (!isUps) falseFlag++
                val ctx = sign?.let { s -> val t = out.labelText.lowercase(); val i = t.indexOf(s); out.labelText.substring((i - 25).coerceAtLeast(0), (i + s.length + 25).coerceAtMost(t.length)).replace('\n', '/') }
                println("${if (isUps) "UPS " else "NOTUPS"} ${f.nameWithoutExtension} sign=[${sign ?: "-"}] ctx=[${ctx ?: ""}] ups=${out.ups.joinToString { it.tracking + (if (it.corrected) "*" else "") + "@" + (it.confidence * 100).toInt() }}")
            }
        }
        println("SIGNCHECK photos ${photos.size}, flagged $flagged, flagged but not in ups.list $falseFlag")
    }
}
