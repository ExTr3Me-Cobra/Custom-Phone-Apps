package com.labelrescue.app.data

import android.content.Context
import android.graphics.Bitmap
import com.labelrescue.app.pipeline.Images
import com.labelrescue.core.fusion.RecoveryOutput
import com.labelrescue.core.image.GrayImage
import java.io.File
import java.io.FileOutputStream

/**
 * Real burst samples (owner, Dec 6; Developer Mode switch "Collect burst samples"): every frame of a
 * scan as the pipeline saw it, so the Burst Test and the Burst Merger can be judged on real frames
 * instead of copies made from one photo. Sorted by scan difficulty and capped:
 * - [DAMAGED_WANT] damaged: the main barcode didn't read and the number was proven another way
 *   (confirmed by the user, or a 2D code);
 * - [PERFECT_WANT] perfect: the barcode read cleanly in the first frames.
 * Kept only once the number is proven. Frames are JPEG ([QUALITY]); the first [LOSSLESS_WANT] kept
 * scans also get lossless PNG copies (to prove the compression costs nothing). When both groups are
 * full the switch turns itself off for good. Exported with the training data (private repo only).
 */
class BurstSamples(private val ctx: Context) {
    val dir = File(ctx.filesDir, "burst_samples").apply { mkdirs() }
    private val prefs = ctx.getSharedPreferences("burst_samples", Context.MODE_PRIVATE)

    val damagedKept get() = prefs.getInt("damaged", 0)
    val perfectKept get() = prefs.getInt("perfect", 0)
    private val losslessKept get() = prefs.getInt("lossless", 0)
    val full get() = damagedKept >= DAMAGED_WANT && perfectKept >= PERFECT_WANT

    /** "damaged", "perfect" or null (neither: not kept). [proven] = the number is known to be right. */
    fun kindOf(out: RecoveryOutput, proven: Boolean): String? = when {
        !proven -> null
        !out.barcodeRead -> "damaged"
        out.fullDecode != null && earlyFrame(out.fullDecodeBy) -> "perfect"
        else -> null
    }

    private fun earlyFrame(by: String?): Boolean {
        val f = Regex("frame (\\d+)").find(by ?: return false)?.groupValues?.get(1)?.toIntOrNull() ?: return false
        return f <= 2
    }

    /** Saves the burst if its group still wants one; returns a short note for the user, or null. */
    @Synchronized
    fun save(scan: String, tracking: String, kind: String, frames: List<GrayImage>, how: String): String? {
        if (frames.isEmpty()) return null
        val want = if (kind == "damaged") DAMAGED_WANT else PERFECT_WANT
        val have = if (kind == "damaged") damagedKept else perfectKept
        if (have >= want) return null
        val d = File(dir, "${kind}_${scan}").apply { mkdirs() }
        if (File(d, "meta.txt").exists()) return null   // already kept (confirm after a 2D-code proof)
        val lossless = losslessKept < LOSSLESS_WANT
        for ((i, f) in frames.withIndex()) {
            val bmp = Images.toBitmap(f)
            try {
                FileOutputStream(File(d, "f%02d.jpg".format(i))).use { bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
                if (lossless) FileOutputStream(File(d, "f%02d.png".format(i))).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally { bmp.recycle() }
        }
        File(d, "meta.txt").writeText(
            "tracking=$tracking\nkind=$kind\nscan=$scan\nhow=${how.replace('\n', ' ')}\njpeg_quality=$QUALITY\nlossless=$lossless\n" +
                "frames=" + frames.joinToString(",") { "${it.width}x${it.height}" } + "\n")
        prefs.edit().putInt(kind, have + 1).putInt("lossless", losslessKept + if (lossless) 1 else 0).apply()
        return "Burst sample kept ($kind ${have + 1} of $want)."
    }

    /** Folders not exported yet, with their files (the export removes them once written). */
    fun pending(): List<File> = dir.listFiles().orEmpty().filter { it.isDirectory && File(it, "meta.txt").exists() }

    fun counts() = "burst samples: damaged $damagedKept/$DAMAGED_WANT, perfect $perfectKept/$PERFECT_WANT"

    companion object {
        const val DAMAGED_WANT = 30
        const val PERFECT_WANT = 10
        const val LOSSLESS_WANT = 5
        const val QUALITY = 93
    }
}
