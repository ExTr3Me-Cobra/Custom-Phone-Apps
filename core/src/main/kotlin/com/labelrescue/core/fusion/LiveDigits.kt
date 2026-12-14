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
