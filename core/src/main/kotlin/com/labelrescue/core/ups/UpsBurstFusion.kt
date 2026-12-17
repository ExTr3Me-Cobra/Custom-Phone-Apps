package com.labelrescue.core.ups

/**
 * UPS Burst Fusion: the 1Z line read in several frames of one burst, fused position by position.
 * Each frame's read may fail the check digit on a different character; the per-position vote
 * usually doesn't. The fused number must pass the check digit as voted, or with exactly one swap
 * at a contested position (runner-up character) — never a free guess.
 */
object UpsBurstFusion {
    private val RAW = Regex("(?<![A-Z0-9])[1IL]\\s*[Z2](?:\\s*[A-Z0-9]){16}(?![A-Z0-9])")
    const val MIN_READS = 3

    private val RAW_Z = Regex("(?<![A-Z0-9])[1IL]\\s*Z(?:\\s*[A-Z0-9]){16}(?![A-Z0-9])")

    /**
     * 18-character 1Z candidates in OCR text, as read (not check-digit filtered). [literalZ]: only reads whose Z was
     * read as a Z. A "12..." read as "1Z..." is a guess that needs a UPS sign on the label: an eBay "ID 1220835 3672 ..."
     * line gave a USPS-only label three UPS numbers and Developer Mode asked for a UPS confirm (Export Last Label 082620, Dec 17).
     */
    fun rawReads(text: String, literalZ: Boolean = false): List<String> = text.uppercase().lines().flatMap { line ->
        val digits = line.count { it in '0'..'9' }
        if (digits >= 20 && line.count { it in 'A'..'Z' } <= 2) emptyList()
        else (if (literalZ) RAW_Z else RAW).findAll(line).map { "1Z" + it.value.filter { c -> !c.isWhitespace() }.substring(2) }.toList()
    }

    data class Result(val number: String, val reads: Int, val swapped: Boolean) {
        /** Clean vote 0.90, one contested swap 0.80: both under a barcode's 0.99. */
        val confidence: Double get() = if (swapped) 0.80 else 0.90
    }

    fun fuse(reads: List<String>): Result? {
        val rs = reads.filter { it.length == 18 }
        if (rs.size < MIN_READS) return null
        val votes = (0 until 18).map { i -> rs.groupingBy { it[i] }.eachCount().entries.sortedByDescending { it.value } }
        // Each position needs a strict majority of the reads, else the frames disagree too much.
        if (votes.any { it.first().value * 2 <= rs.size }) return null
        val top = String(CharArray(18) { votes[it].first().key })
        if (UpsNumber.isValid(top)) return Result(top, rs.size, false)
        val swaps = (2 until 18).flatMap { i ->
            votes[i].drop(1).filter { it.value >= 1 }.map { top.substring(0, i) + it.key + top.substring(i + 1) }
        }.filter { UpsNumber.isValid(it) }.toSet()
        return if (swaps.size == 1) Result(swaps.first(), rs.size, true) else null
    }
}
