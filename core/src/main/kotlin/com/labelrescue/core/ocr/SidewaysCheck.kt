package com.labelrescue.core.ocr

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect

/**
 * Sideways Label Check (owner, Dec 18): a label photographed sideways has its text lines standing up (tall, thin boxes)
 * instead of lying down. The text detector's boxes on the first photo tell that apart; the line reader then reads the
 * longest standing lines turned both ways (a quarter turn clockwise and counter-clockwise) and the way that reads as
 * text wins. Every photo of the burst is turned the same way before the normal scan runs. LR_NO_SIDEWAYS=1 = off.
 *
 * Upside-Down Label Check (owner, Dec 22: a label photographed upside down confused the whole scan): when the lines lie
 * flat, the widest ones are read as they are and turned half a turn; the photo is turned only when the half-turned
 * reading is clearly the better text. Digits alone can't tell (6 / 9, 0, 1, 8 read both ways), so letters count double.
 * LR_UPSIDE=1 = on (off until its check on real photos passes).
 */
object SidewaysCheck {
    @JvmStatic var ON = System.getenv("LR_NO_SIDEWAYS") == null
    @JvmStatic var UPSIDE = System.getenv("LR_UPSIDE") != null

    /** [turns] = quarter turns clockwise to apply (0, 1 or 3; 2 = upside down); [tall] / [wide] = standing / lying line boxes. */
    data class Verdict(val turns: Int, val tall: Int, val wide: Int, val note: String, val ms: Long)

    const val RATIO = 2.5
    const val MIN_TALL = 4
    const val LINES = 4
    const val MIN_SCORE = 4.0
    const val MARGIN = 1.5

    fun check(img: GrayImage, detect: (GrayImage) -> List<IntRect>, line: TextRecognizer, debug: ((String) -> Unit)? = null): Verdict {
        val t0 = System.currentTimeMillis()
        fun ms() = System.currentTimeMillis() - t0
        val boxes = detect(img)
        val tallBoxes = boxes.filter { it.height >= RATIO * it.width && it.width >= 4 }
        val wide = boxes.count { it.width >= RATIO * it.height }
        val tall = tallBoxes.size
        debug?.invoke("image ${img.width}x${img.height}, boxes: " + boxes.joinToString(" ") { "${it.width}x${it.height}@${it.left},${it.top}" })
        if (tall < MIN_TALL || tall <= 2 * wide) {
            if (!UPSIDE) return Verdict(0, tall, wide, "upright", ms())
            val lying = boxes.filter { it.width >= RATIO * it.height && it.height >= 8 }.sortedByDescending { it.width }.take(UP_LINES)
            var asIs = 0.0; var flipped = 0.0
            for (b in lying) {
                val c = b.intersect(IntRect(0, 0, img.width, img.height))
                if (c.isEmpty) continue
                val crop = img.crop(c)
                val a = line.recognize(crop); val z = line.recognize(crop.rotated90(2).first)
                debug?.invoke("lying box ${b.width}x${b.height}: as is '${a.lines.joinToString("|") { it.text }}' half turn '${z.lines.joinToString("|") { it.text }}'")
                asIs += upScore(a); flipped += upScore(z)
            }
            val note = "%d lying lines read: as taken %.1f, half turn %.1f".format(lying.size, asIs, flipped)
            return if (flipped >= UP_MIN_SCORE && flipped >= UP_MARGIN * asIs) Verdict(2, tall, wide, "upside down: $note", ms())
            else Verdict(0, tall, wide, "upright ($note)", ms())
        }
        val top = tallBoxes.sortedByDescending { it.height }.take(LINES)
        var cw = 0.0; var ccw = 0.0
        for (b in top) {
            val c = b.intersect(IntRect(0, 0, img.width, img.height))
            if (c.isEmpty) continue
            val crop = img.crop(c)
            val a = line.recognize(crop.rotated90(1).first); val z = line.recognize(crop.rotated90(3).first)
            debug?.invoke("box ${b.width}x${b.height}: cw '${a.lines.joinToString("|") { it.text + "/" + "%.2f".format(it.confidence) }}' ccw '${z.lines.joinToString("|") { it.text + "/" + "%.2f".format(it.confidence) }}'")
            cw += score(a); ccw += score(z)
        }
        val turns = when {
            cw >= MIN_SCORE && cw >= MARGIN * ccw -> 1
            ccw >= MIN_SCORE && ccw >= MARGIN * cw -> 3
            else -> 0
        }
        val note = "%d standing lines, %d lying; read turned clockwise %.1f, counter-clockwise %.1f".format(tall, wide, cw, ccw)
        return Verdict(turns, tall, wide, if (turns == 0) "unsure: $note" else note, ms())
    }

    /** Sure letters and digits read: a line turned the wrong way reads as little or nothing. */
    fun score(p: OcrPage): Double = p.lines.sumOf { l -> l.confidence.toDouble() * l.text.count { it.isLetterOrDigit() } }

    /** Upside-down score: sure characters, letters counted double (digits read almost as well upside down). */
    fun upScore(p: OcrPage): Double = p.lines.sumOf { l -> l.confidence.toDouble() * l.text.sumOf { ch -> (if (ch.isLetter()) 2 else if (ch.isDigit()) 1 else 0).toInt() } }
    const val UP_LINES = 5
    const val UP_MIN_SCORE = 12.0
    const val UP_MARGIN = 1.2

    /** Every frame turned by [turns] quarter turns clockwise. */
    fun turn(frames: List<GrayImage>, turns: Int): List<GrayImage> = if (turns % 4 == 0) frames else frames.map { it.rotated90(turns).first }

    /** A box drawn on the photo as taken, on the turned photo (1 = clockwise, 3 = counter-clockwise). */
    fun turn(r: com.labelrescue.core.fusion.NormRect?, turns: Int): com.labelrescue.core.fusion.NormRect? = when {
        r == null -> null
        turns == 1 -> com.labelrescue.core.fusion.NormRect(1f - r.bottom, r.left, 1f - r.top, r.right)
        turns == 3 -> com.labelrescue.core.fusion.NormRect(r.top, 1f - r.right, r.bottom, 1f - r.left)
        turns == 2 -> com.labelrescue.core.fusion.NormRect(1f - r.right, 1f - r.bottom, 1f - r.left, 1f - r.top)
        else -> r
    }
}
