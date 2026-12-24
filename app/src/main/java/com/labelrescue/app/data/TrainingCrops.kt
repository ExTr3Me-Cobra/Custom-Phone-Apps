package com.labelrescue.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.labelrescue.core.fusion.RecoveryOutput
import com.labelrescue.core.fusion.Source
import com.labelrescue.core.fusion.TrainingCropFilter
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ml.CharCrop
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/**
 * Optional (off by default): when the user confirms a number from a photo, save digit crops
 * with their now-known digit, for retraining the digit classifier
 * (training/train_digits.py --extra). Stays on the phone; exported only when the user asks.
 *
 * Safety:
 * - only positions where OCR located the character on the label;
 * - only crops where at least one reader agreed with the confirmed digit
 *   ([TrainingCropFilter]), which drops misaligned crops and most wrong confirmations;
 * - crops from an intact label (its barcode proved the number) are marked trusted;
 * - the user can review and delete crops before exporting.
 */
class TrainingCrops(ctx: Context) {
    /**
     * Digit Looks (Dec 23; the picture-based damaged-digit check): 8 looks of clean print per digit, built from the
     * approved Digit Crops of training packages (training/digit_looks.py -> assets/digit_looks.bin, int8, mean removed).
     * A Digit Crop whose best match among its digit's looks is under [ODD_LIMIT] is odd-looking: damaged, badly cut or
     * very blurred. The readers alone miss these (they read most damaged digits at high percentages). Check of Dec 23:
     * 0 of 2,710 training Digit Crops, 11 of 1,457 on photo-exam packages, 29 of 582 on the damaged exam.
     */
    private val looks: Array<Array<FloatArray>>? by lazy {
        runCatching {
            val b = ctx.applicationContext.assets.open("digit_looks.bin").use { it.readBytes() }
            val n = CharCrop.SIZE * CharCrop.SIZE; val per = b.size / (10 * n)
            Array(10) { d -> Array(per) { k ->
                val v = FloatArray(n) { b[(d * per + k) * n + it].toFloat() }
                val len = kotlin.math.sqrt(v.sumOf { (it * it).toDouble() }).toFloat().coerceAtLeast(1e-6f)
                for (i in v.indices) v[i] /= len
                v
            } }
        }.getOrNull()
    }
    /** How much [crop] looks like clean print of [digit] (cosine with its best look, 1 = the same picture); null if unknown. */
    fun lookScore(crop: FloatArray, digit: Char): Float? {
        val l = looks?.getOrNull(digit - '0') ?: return null
        val mean = crop.average().toFloat()
        var len = 0.0; for (v in crop) len += (v - mean) * (v - mean)
        if (len <= 0.0) return 0f
        val inv = (1.0 / kotlin.math.sqrt(len)).toFloat()
        return l.maxOf { p -> var s = 0f; for (i in crop.indices) s += p[i] * (crop[i] - mean); s * inv }
    }

    companion object {
        const val EASY_P = 0.99
        /** A reader below this on the true digit (or reading another digit) makes the position a troubled one. */
        const val TROUBLE_P = 0.90
        /** This many troubled positions = the number line looks damaged: all of its Digit Crops are kept. */
        const val DAMAGED_MIN = 3
        /** A Digit Crop matching its digit's clean looks worse than this is odd-looking (training/digit_looks.py --check). */
        const val ODD_LIMIT = 0.75f
    }
    val dir = File(ctx.filesDir, "training_crops").apply { mkdirs() }
    /** Every label crops were ever saved from (kept when the crops are cleared after an export). */
    private val history = File(ctx.filesDir, "learned_labels.txt")
    private val labels = File(dir, "labels.csv")
    /** UPS Character Crops (learn mode, barcode/MaxiCode-proven 1Z numbers only): <1Z>_<pos>_<char>.png. */
    val upsDir = File(ctx.filesDir, "ups_crops").apply { mkdirs() }

    /** Saves one UPS Character Crop per character of [number] from the text reader's 1Z lines; returns how many. */
    fun saveUps(number: String, out: RecoveryOutput, frames: List<GrayImage>): Int = saveUps(number, out.upsLines, frames)

    /** True when UPS Character Crops of [number] are already kept (an earlier scan of the same package). */
    fun hasUps(number: String): Boolean = number.isNotEmpty() && File(upsDir, "${number}_0_${number[0]}.png").exists()

    fun saveUps(number: String, lines: List<com.labelrescue.core.ups.UpsLine>, frames: List<GrayImage>): Int {
        val r = com.labelrescue.core.ups.UpsCharacterCropper.fromLines(frames, lines, number) ?: return 0
        r.crops.forEachIndexed { pos, crop ->
            val px = IntArray(crop.size) { i -> val v = 255 - (crop[i] * 255).roundToInt().coerceIn(0, 255); (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
            val bmp = Bitmap.createBitmap(px, CharCrop.SIZE, CharCrop.SIZE, Bitmap.Config.ARGB_8888)
            FileOutputStream(File(upsDir, "${number}_${pos}_${number[pos]}.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        // Where each Character Crop was cut (Developer Mode audit, Dec 23: the export could not say): the frame's size and
        // the character's cell in that frame's pixels, so the review page can show it on the picture.
        runCatching {
            File(upsDir, "${number}_boxes.csv").writeText("number,pos,char,frame_w,frame_h,left,top,right,bottom,how\n" +
                r.parts.withIndex().joinToString("") { (pos, p) -> "$number,$pos,${number[pos]},${p.first.width},${p.first.height},${p.second.left},${p.second.top},${p.second.right},${p.second.bottom},${r.how.replace(',', ';')}\n" })
        }
        return r.crops.size
    }

    data class Item(val file: File, val digit: Char, val trusted: Boolean, val agreedBy: String, val tracking: String)

    /** [easy]: clean digits left out because every reader was already sure of them (see [isEasy]). */
    /** [odd]: positions whose Digit Crop looks unlike clean print of its digit (picture-based check, [lookScore]). */
    data class SaveResult(val saved: Int, val skipped: Int, val easy: Int = 0, val damagedLine: Boolean = false, val odd: Int = 0)

    /**
     * An easy digit teaches the Digit Reader nothing new (owner, Dec 12: enough clean Digit Crops):
     * every reader at this position read [digit] at 99%+, and it isn't a 5 or 7 (the scarcest digits).
     */
    private fun isEasy(out: RecoveryOutput, pos: Int, digit: Char): Boolean {
        if (digit == '5' || digit == '7') return false
        val reads = out.perSource.values.mapNotNull { it.getOrNull(pos) }
        return reads.isNotEmpty() && reads.all { it.best == digit && it.bestP >= EASY_P }
    }

    /** A reader misread this position or was under [TROUBLE_P] on the true digit. */
    private fun isTroubled(out: RecoveryOutput, pos: Int, digit: Char): Boolean {
        val reads = out.perSource.values.mapNotNull { it.getOrNull(pos) }
        return reads.any { it.best != digit || it.bestP < TROUBLE_P }
    }

    /** Every reader was sure of the true digit (no exception for 5 and 7). */
    private fun isSure(out: RecoveryOutput, pos: Int, digit: Char): Boolean {
        val reads = out.perSource.values.mapNotNull { it.getOrNull(pos) }
        return reads.isNotEmpty() && reads.all { it.best == digit && it.bestP >= EASY_P }
    }

    /**
     * Saves the Digit Crops of [tracking]; with [keepEasy] false, easy ones ([isEasy]) are left out.
     * A number line that looks damaged ([DAMAGED_MIN] troubled positions) is always kept whole (owner, Dec 19: damaged labels
     * must not arrive with holes). [hardOnly] (a label past the shipper limit): only digits a reader was not sure of are
     * saved, so real damage with a proven number is never thrown away; a damaged-looking line is still kept whole.
     */
    fun save(tracking: String, out: RecoveryOutput, frames: List<GrayImage>, trusted: Boolean, keepEasy: Boolean = true, hardOnly: Boolean = false): SaveResult {
        migrate()
        var saved = 0; var skipped = 0; var easy = 0
        // Troubled for a reader, or odd-looking as a picture (Dec 23: the readers are sure of most damaged digits).
        var odd = 0
        val damagedLine = out.locations.count { (pos, loc) ->
            if (loc.source != Source.OCR || loc.estimated || loc.blank || pos >= tracking.length) return@count false
            val looksOdd = frames.getOrNull(loc.frame)?.let { f -> runCatching { lookScore(CharCrop.extract(f, loc.box), tracking[pos]) }.getOrNull() }?.let { it < ODD_LIMIT } == true
            if (looksOdd) odd++
            looksOdd || isTroubled(out, pos, tracking[pos])
        } >= DAMAGED_MIN
        for ((pos, loc) in out.locations) {
            if (loc.source != Source.OCR || loc.estimated || loc.blank || pos >= tracking.length) continue
            val digit = tracking[pos]
            val agree = TrainingCropFilter.agreeing(out.perSource, pos, digit)
            // No reader agreed with the digit: normally a mis-cut crop or a wrong confirmation, so it is left out. On a
            // barcode-proven number ([trusted]) it is kept (owner, Dec 19): the most damaged digits are exactly these.
            // Marked agreed_by NONE, so intake opens every one by eye (tools/crop_sheets.py flag NO-READER).
            if (agree.isEmpty() && !trusted) { skipped++; continue }
            if (!damagedLine && hardOnly && isSure(out, pos, digit)) { easy++; continue }
            if (!damagedLine && !keepEasy && isEasy(out, pos, digit)) { easy++; continue }
            val frame = frames.getOrNull(loc.frame) ?: continue
            val crop = CharCrop.extract(frame, loc.box)
            val px = IntArray(crop.size) { i -> val v = 255 - (crop[i] * 255).roundToInt().coerceIn(0, 255); (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
            val bmp = Bitmap.createBitmap(px, CharCrop.SIZE, CharCrop.SIZE, Bitmap.Config.ARGB_8888)
            val name = "${tracking}_${pos}_$digit.png"
            FileOutputStream(File(dir, name)).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            // Re-confirming the same label replaces its rows.
            val rows = readRows().filter { it[0] != name }
            writeRows(rows + listOf(listOf(name, digit.toString(), if (trusted) "1" else "0", if (agree.isEmpty()) "NONE" else agree.joinToString("+") { it.name }, tracking)))
            saved++
        }
        if (saved > 0 && history.readLinesOrEmpty().none { it == tracking }) history.appendText(tracking + "\n")
        return SaveResult(saved, skipped, easy, damagedLine, odd)
    }

    /** Marks every crop of [tracking] as trusted (e.g. USPS confirmed it after it was saved). */
    fun markTrusted(tracking: String) {
        val rows = readRows()
        if (rows.none { it.getOrNull(4) == tracking }) return
        writeRows(rows.map { if (it.getOrNull(4) == tracking) it.toMutableList().also { r -> r[2] = "1" } else it })
    }

    fun items(): List<Item> = readRows().mapNotNull { r ->
        val f = File(dir, r[0])
        if (!f.exists()) null else Item(f, r[1].firstOrNull() ?: '?', r.getOrNull(2) == "1", r.getOrNull(3).orEmpty(), r.getOrNull(4).orEmpty())
    }

    fun thumbnail(item: Item): Bitmap? = BitmapFactory.decodeFile(item.file.path)

    fun delete(item: Item) {
        item.file.delete()
        writeRows(readRows().filter { it[0] != item.file.name })
    }

    fun deleteUntrusted() { for (i in items()) if (!i.trusted) delete(i) }

    /** Forgets every crop saved from [tracking] (a discarded scan). */
    fun removeTracking(tracking: String) { for (i in items()) if (i.tracking == tracking) delete(i) }

    fun count(): Int = items().size

    /**
     * How many different labels of the same layout family ([com.labelrescue.core.usps.LayoutFamily]) are already saved. Same family
     * means the same printer, font and layout, so a few labels of it are enough.
     */
    fun labelsFromSameShipper(tracking: String): Int {
        val mid = shipperKey(tracking) ?: return 0
        // Including labels whose crops were already exported and cleared.
        return (readRows().mapNotNull { it.getOrNull(4) } + history.readLinesOrEmpty()).distinct().count { it != tracking && shipperKey(it) == mid }
    }

    private fun File.readLinesOrEmpty(): List<String> = if (exists()) readLines().filter { it.isNotBlank() } else emptyList()

    private fun shipperKey(t: String): String? = com.labelrescue.core.usps.LayoutFamily.of(t)

    /** Digit crops in training_crops/, plus [extra] files (e.g. damaged-barcode examples) under their folder name. */
    fun exportZip(ctx: Context, uri: Uri, extra: Map<String, List<File>> = emptyMap()) {
        ctx.contentResolver.openOutputStream(uri, "wt")!!.use { os ->
            ZipOutputStream(os).use { zip ->
                for (f in dir.listFiles().orEmpty()) {
                    zip.putNextEntry(ZipEntry("training_crops/${f.name}"))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                for (f in upsDir.listFiles().orEmpty()) {
                    zip.putNextEntry(ZipEntry("ups_crops/${f.name}"))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                for ((folder, files) in extra) for (f in files) {
                    zip.putNextEntry(ZipEntry("$folder/${f.name}"))
                    f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }

    fun clear() { dir.listFiles()?.forEach { it.delete() }; upsDir.listFiles()?.forEach { it.delete() } }

    private val header = "file,digit,trusted,agreed_by,tracking"

    private fun readRows(): List<List<String>> =
        if (!labels.exists()) emptyList() else labels.readLines().drop(1).filter { it.isNotBlank() }.map { it.split(',') }

    private fun writeRows(rows: List<List<String>>) {
        labels.writeText(header + "\n" + rows.joinToString("") { it.joinToString(",") + "\n" })
    }

    /** Older saves had only "file,digit": keep them, as untrusted with unknown agreement. */
    private fun migrate() {
        if (!labels.exists()) return
        val first = labels.readLines().firstOrNull() ?: return
        if (first == header) return
        val rows = labels.readLines().drop(1).filter { it.isNotBlank() }.map { line ->
            val p = line.split(','); listOf(p[0], p.getOrElse(1) { "?" }, "0", "unknown", p[0].substringBefore('_'))
        }
        writeRows(rows)
    }
}
