package com.labelrescue.core.ups

/**
 * Signs that a label is a UPS one even when no whole 1Z number was read: "UPS SurePost",
 * "Ground Saver", "Mail Innovations", "UPS", or the start of a 1Z number (a torn label showed
 * "UPS SUREPOST" and "1Z X25 4W5" and nothing else, and the sticker question never came).
 */
object UpsSigns {
    private val WORDS = Regex("gr[o0]und\\s*saver|sure\\s*p[o0]st|mail\\s*innovations")
    /** A bare "UPS": the text reader also reads "USPS" as "UPS" (Dec 14 export: "UPS GROUND ADVANTAGE" and a lone
     *  "UPS" on a plain USPS Ground Advantage label), so it counts only when no USPS service name was read. */
    private val BARE_UPS = Regex("(?<![a-z])ups(?![a-z])")
    private val USPS_SERVICE = Regex("gr[o0]und\\s*advantage|pri[o0]rity\\s*mail|first[\\s-]*class|parcel\\s*select|media\\s*mail|library\\s*mail|retail\\s*gr[o0]und|usps\\s*tracking")
    /** "1Z" then at least 4 more letters/digits (spaces allowed): a partial UPS number. */
    private val PARTIAL_1Z = Regex("(?<![a-z0-9])[1l]z(?:\\s?[a-z0-9]){4,}")

    fun present(labelText: String): Boolean = which(labelText) != null

    /** The text that counted as a UPS sign (for the scan log), or null. */
    fun which(labelText: String): String? {
        val t = labelText.lowercase()
        return (WORDS.find(t) ?: PARTIAL_1Z.find(t) ?: BARE_UPS.find(t)?.takeIf { !USPS_SERVICE.containsMatchIn(t) })?.value
    }
}
