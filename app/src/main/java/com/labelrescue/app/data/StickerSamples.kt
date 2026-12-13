package com.labelrescue.app.data

import android.content.Context
import android.graphics.Bitmap
import com.labelrescue.app.pipeline.Images
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ml.CharCrop
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * UPS sticker samples (owner, Dec 13; Developer Mode "Collect UPS stickers"): one folder per sticker with
 * everything that could teach or judge the sticker reader:
 * - photo.jpg: the photo exactly as the camera saved it (colour, full resolution; rotation in meta.txt)
 * - reader_input.jpg: the grey, upright image the sticker reader read
 * - reads_turnN.txt: every image variant's whole read (lines, boxes, per-character confidences, 1Z numbers)
 * - live/fNN.jpg + live.txt: the last preview frames and what UPS Live Confirm read on each
 * - chars/<pos>_<char>.png: UPS Character Crops of the checked number
 * - meta.txt: the checked number and how, the reader's and live answers, the owner's tags and note, camera
 *   and phone details, timings
 * Full photos: private repo only. Sent with the next export, then removed from the phone.
 */
class StickerSamples(private val ctx: Context) {
    val dir = File(ctx.filesDir, "sticker_samples").apply { mkdirs() }
    private val prefs = ctx.getSharedPreferences("sticker_samples", Context.MODE_PRIVATE)

    /** Stickers kept since the app was installed (exported ones included). */
    val kept get() = prefs.getInt("kept", 0)

    class Sample(
        val jpeg: ByteArray?, val jpegRotation: Int,
        val readerInput: GrayImage?,
        val reads: List<Pair<Int, String>>,
        val live: List<Pair<GrayImage, String>>, val liveLog: String,
        val crops: List<Pair<Int, FloatArray>>,
        val truth: String,
        val meta: List<Pair<String, String>>,
    )

    /** Writes one sample; returns its folder name. */
    @Synchronized
    fun save(s: Sample): String {
        val id = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + "_" + (s.truth.ifBlank { "unknown" })
        val d = File(dir, id).apply { mkdirs() }
        s.jpeg?.let { File(d, "photo.jpg").writeBytes(it) }
        s.readerInput?.let { jpg(it, File(d, "reader_input.jpg"), 95) }
        for ((turn, text) in s.reads) File(d, "reads_turn$turn.txt").writeText(text)
        if (s.live.isNotEmpty()) {
            val ld = File(d, "live").apply { mkdirs() }
            s.live.forEachIndexed { i, (img, _) -> jpg(img, File(ld, "f%02d.jpg".format(i)), 92) }
        }
        File(d, "live.txt").writeText(s.liveLog + s.live.withIndex().joinToString("") { (i, f) -> "f%02d: ${f.second}\n".format(i) })
        if (s.crops.isNotEmpty()) {
            val cd = File(d, "chars").apply { mkdirs() }
            for ((pos, crop) in s.crops) {
                val ch = s.truth.getOrNull(pos) ?: continue
                val px = IntArray(crop.size) { i -> val v = 255 - (crop[i] * 255).roundToInt().coerceIn(0, 255); (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
                val bmp = Bitmap.createBitmap(px, CharCrop.SIZE, CharCrop.SIZE, Bitmap.Config.ARGB_8888)
                try { FileOutputStream(File(cd, "%02d_%c.png".format(pos, ch))).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { bmp.recycle() }
            }
        }
        // meta.txt last: a folder without it is unfinished and isn't exported.
        File(d, "meta.txt").writeText(s.meta.joinToString("") { (k, v) -> "$k=${v.replace('\n', ' ')}\n" })
        prefs.edit().putInt("kept", kept + 1).apply()
        return id
    }

    private fun jpg(img: GrayImage, f: File, q: Int) {
        val bmp = Images.toBitmap(img)
        try { FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, q, it) } } finally { bmp.recycle() }
    }

    /** Finished folders not exported yet (the export removes them once written). */
    fun pending(): List<File> = dir.listFiles().orEmpty().filter { it.isDirectory && File(it, "meta.txt").exists() }
}
