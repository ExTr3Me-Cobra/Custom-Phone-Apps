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

    /** "1Z" then at least 10 more letters/digits: most of a printed UPS number. */
    private val LONG_1Z = Regex("(?<![a-z0-9])[1l]z(?:\\s?[a-z0-9]){10,}")

    /**
     * A printed 1Z number on a label that also carries a USPS number = UPS SurePost / Ground Saver, whose USPS number
     * has been 26 digits on every label in the owner's photos (export 20261221-1911, photo 182842: the service words
     * were never read, the 1Z line was, and the scan settled on 22 digits of a 26-digit number at 93%).
     */
    fun printedOneZ(labelText: String): Boolean = LONG_1Z.containsMatchIn(labelText.lowercase())

    /**
     * The USPS number itself as a dual-label sign (owner, Dec 16): every UPS SurePost / Ground Saver label in the
     * owner's photos carries a 26-digit USPS number starting 9261 29 (training/postage_eye_notes.txt), so that start
     * says "UPS label" even when the UPS barcode, the 1Z line and the service words are all gone. Watched in every
     * export (tools/intake.py: 9261 29 numbers without a UPS sign, and UPS labels with another start).
     */
    fun uspsStart(tracking: String?): Boolean {
        val d = tracking?.filter { it.isDigit() } ?: return false
        return d.length == 26 && d.startsWith(DUAL_START)
    }
    const val DUAL_START = "926129"

    /**
     * UPS Mail Innovations (export Dec 17, a Gap returns label): a 9261 29 number, "UPS MAIL INNOVATIONS" in the postage
     * box, and no 1Z anywhere (no UPS header, MaxiCode or 1Z barcode by design). Such a label is not a dual label: there
     * is no UPS number to confirm. True only when those words were read and no other UPS sign (service word, 1Z start) was.
     */
    fun mailInnovationsOnly(labelText: String?): Boolean {
        val t = labelText?.lowercase() ?: return false
        return MAIL_INNOVATIONS.containsMatchIn(t) && !DUAL_WORDS.containsMatchIn(t) && !PARTIAL_1Z.containsMatchIn(t)
    }
    private val MAIL_INNOVATIONS = Regex("mail\\s*inn[o0]vati[o0]ns|(?<![a-z])upsm[i1l](?![a-z])")   // "UPSMI" alone at the top (export Dec 18, photo 100846)
    private val DUAL_WORDS = Regex("gr[o0]und\\s*saver|sure\\s*p[o0]st")

    /**
     * UPS Only Label (export 20261222-1655, photo 161316: a plain UPS Ground label took 21 s and showed a junk USPS number
     * at 1%): "UPS GROUND" without SAVER read on at least two photos, most of a printed 1Z, no USPS word anywhere (USPS,
     * postage, Parcel Select, eVS, SurePost, Ground Saver, Mail Innovations, Deliver To ...) and no 1Z read with the
     * dual-label service letters (every SurePost / Ground Saver 1Z in the owner's photos has Y there: 63 of 63).
     * [frames] = the text read on each photo.
     */
    fun upsOnly(frames: List<String>): Boolean {
        val t = frames.map { it.lowercase() }
        val all = t.joinToString("\n")
        return t.count { PLAIN_GROUND.containsMatchIn(it) } >= 2 && LONG_1Z.containsMatchIn(all) &&
            !USPS_WORDS.containsMatchIn(all) && !DUAL_1Z.containsMatchIn(all)
    }
    private val PLAIN_GROUND = Regex("(?<![a-z])ups\\s*g[rf][il1]?[o0]und(?!\\s*(?:saver|advantage|s[a-z]{2,4}r(?![a-z])))")
    private val USPS_WORDS = Regex("usps|p[o0]stage|p[o0]stal|parcel\\s*select|(?<![a-z])e\\s?vs(?![a-z])|sure\\s*p[o0]st|saver|inn[o0]vati[o0]ns|" +
        "deliver\\s*t[o0]|advantage|pri[o0]rity\\s*mail|first[\\s-]*class|media\\s*mail|carrier|return\\s*service")
    private val DUAL_1Z = Regex("(?<![a-z0-9])[1l]z(?:\\s?[a-z0-9]){6}\\s?[yv]\\s?[wvnp]")

    /** The text that counted as a UPS sign (for the scan log), or null. */
    fun which(labelText: String): String? {
        val t = labelText.lowercase()
        return (WORDS.find(t) ?: PARTIAL_1Z.find(t) ?: BARE_UPS.find(t)?.takeIf { !USPS_SERVICE.containsMatchIn(t) })?.value
    }
}
