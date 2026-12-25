package com.labelrescue.core.usps

import com.labelrescue.core.candidates.RankingPrior
import kotlin.math.ln

/**
 * What the owner's UPS Ground Saver labels say about their USPS number (26 digits starting 9261 29), by count on the
 * archive's TRAINING packages only (tools/ground_saver_table.py prints the tables; the exam packages stay unseen):
 *  - Fixed Digits: digit 15 is always 5, digit 16 is 4, 5, 7 or 8, digit 17 is almost always 1.
 *  - Known Starts: the first 17 digits are one block per shipper; a start seen before is likelier than a new one.
 *  - Shipper Match: the UPS shipper number (characters 3-8 of the label's 1Z) always goes with the same start, so a 1Z
 *    read from the UPS barcode names 12 of the USPS digits for a known shipper.
 * Each part has its own switch and Report Card test.
 */
object GroundSaver {
    @JvmStatic var FIXED_DIGITS = System.getenv("LR_NO_GS_DIGITS") == null
    @JvmStatic var KNOWN_STARTS = System.getenv("LR_NO_GS_STARTS") == null
    @JvmStatic var SHIPPER_MATCH = System.getenv("LR_NO_SHIPPER_MATCH") == null
    const val START = "926129"

    // 71 training numbers, 47 starts; 41 training pairs, 39 shippers
    val STARTS = setOf(
        "92612901002139581", "92612901003027541", "92612902653066541", "92612902803998581", "92612903039351541",
        "92612903039387571", "92612903102478541", "92612903104583553", "92612903298416541", "92612903301345541",
        "92612903301782581", "92612903366197551", "92612903367497581", "92612903368622541", "92612903439198541",
        "92612903536283541", "92612903617224581", "92612903618033541", "92612903618446551", "92612903771014541",
        "92612904099179571", "92612904851068571", "92612909815672581", "92612909815790581", "92612909815791581",
        "92612909836294571", "92612909838531581", "92612909857622581", "92612909886922581", "92612909888022571",
        "92612909888642571", "92612909889656571", "92612965080869581", "92612965080919581", "92612968995521571",
        "92612995356341581", "92612995358076571", "92612999931429581", "92612999934104571", "92612999935246581",
        "92612999940562541", "92612999944005581", "92612999944006581", "92612999944007581", "92612999965169581",
        "92612999965824581", "92612999967577581",
    )
    val SHIPPERS = mapOf(
        "0368FH" to "92612903771014541", "09RV19" to "92612904099179571", "0F48X2" to "92612909857622581",
        "1969JF" to "92612901003027541", "1A1T81" to "92612968995521571", "1BR491" to "92612999935246581",
        "1BR496" to "92612909838531581", "1W14X8" to "92612903617224581", "1Y2E47" to "92612999965824581",
        "201266" to "92612909888642571", "22X54J" to "92612903439198541", "2K1W60" to "92612903102478541",
        "2K2880" to "92612903298416541", "2V8757" to "92612999965169581", "30008R" to "92612999944007581",
        "3004X4" to "92612909815790581", "3004Y3" to "92612909815790581", "300F89" to "92612909815790581",
        "516V2Y" to "92612909815790581", "596A4F" to "92612909889656571", "7Y39V8" to "92612909888022571",
        "804EA0" to "92612995356341581", "8126VR" to "92612909836294571", "8WY430" to "92612904851068571",
        "92EY53" to "92612909886922581", "971V0R" to "92612909815791581", "A8G638" to "92612903301782581",
        "B37G65" to "92612903366197551", "C1G606" to "92612901002139581", "G1937F" to "92612903367497581",
        "H5A091" to "92612903618446551", "K6B764" to "92612999967577581", "R23950" to "92612909815790581",
        "X327V9" to "92612902803998581", "X33954" to "92612999931429581", "Y64289" to "92612995358076571",
        "Y8F919" to "92612999944005581", "Y8F962" to "92612999944005581", "Y8R011" to "92612999944005581",
    )


    /** The start a clearly read 1Z names, or null (unknown shipper, switch off). */
    fun startFor(shippers: Collection<String>): String? =
        if (!SHIPPER_MATCH) null else shippers.mapNotNull { SHIPPERS[it] }.distinct().singleOrNull()

    /** Log-prior of a 26-digit tracking number [t]; 0 for anything that is not a 9261 29 number. */
    fun logPrior(t: String, shippers: Collection<String>): Double {
        if (t.length != 26 || !t.startsWith(START)) return 0.0
        var lp = 0.0
        if (FIXED_DIGITS) {
            if (t[14] != '5') lp += ln(0.05)
            if (t[15] !in "4578") lp += ln(0.1)
            if (t[16] != '1') lp += ln(0.3)
        }
        if (KNOWN_STARTS && t.substring(0, 17) in STARTS) lp += ln(6.0)
        startFor(shippers)?.let { lp += if (t.startsWith(it)) ln(30.0) else ln(0.3) }
        return lp
    }

    /** Starts worth trying whatever the digits say: the one the 1Z names; on a Ground Saver label also every known one. */
    fun suggestions(shippers: Collection<String>, groundSaverLabel: Boolean): List<String> {
        val named = startFor(shippers)
        return listOfNotNull(named) + if (KNOWN_STARTS && groundSaverLabel && named == null) STARTS.toList() else emptyList()
    }

    class Prior(private val shippers: Collection<String>, private val groundSaverLabel: Boolean) : RankingPrior {
        override fun logPrior(number: String, format: com.labelrescue.core.usps.TrackingFormat): Double =
            if (format.trackingFormat == TrackingFormat.IMPB_26) GroundSaver.logPrior(number.substring(format.routingLength), shippers) else 0.0

        override fun suggestions(format: com.labelrescue.core.usps.TrackingFormat): List<Map<Int, Char>> =
            if (format.trackingFormat != TrackingFormat.IMPB_26) emptyList()
            else GroundSaver.suggestions(shippers, groundSaverLabel).map { s -> s.withIndex().associate { (i, c) -> format.routingLength + i to c } }
    }
}
