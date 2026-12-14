package com.labelrescue.core.fusion

/**
 * What the scan has read so far, for the live scan view (owner, Dec 14): the most likely digit and its
 * sureness per printed-number position, where each digit was seen (frame + box), and the leading numbers.
 */
class LiveDigits(
    /** Frames read so far. */
    val frames: Int,
    /** Routing digits (420 + ZIP) at the start of [digits]; the printed number's positions follow. */
    val routing: Int,
    /** Most likely digit per position of the whole number. */
    val digits: String,
    /** Its sureness (0..1) per position. */
    val sure: DoubleArray,
    /** Where each printed digit was seen (key = printed position: digits[key + routing]; as RecoveryOutput.locations). */
    val locations: Map<Int, Location>,
    /** The leading valid number and its share, once ranked (null on quick snapshots). */
    val top: String?,
    val confidence: Double,
    /** Up to 3 leading numbers with their shares (empty on quick snapshots). */
    val leaders: List<Pair<String, Double>>,
)

/**
 * Step 2 for the live view (owner, Dec 14): which barcode area and which image cleanup the barcode readers are
 * on, with that cleaned-up copy (small, for showing). [area] counts the frame's barcode areas, [cleanup] the
 * cleanups tried on it (both from 1).
 */
class Step2View(
    val frame: Int,
    val area: Int,
    val areas: Int,
    val cleanup: Int,
    val cleanups: Int,
    /** Plain words: "contrast boost", "black and white", "turned 3°", ... */
    val name: String,
    val image: com.labelrescue.core.image.GrayImage,
    /** True for a Data Matrix tile (2D codes), false for a barcode area. */
    val twoD: Boolean = false,
)

/**
 * Live view of UPS digit gathering (owner, Dec 14): every 1Z line read so far (as read, check digit not yet
 * tested), the per-position vote across them, and a 1Z number already proven by a barcode, if any.
 */
class UpsLive(val reads: List<String>, val vote: String, val agree: DoubleArray, val barcode: String?)
