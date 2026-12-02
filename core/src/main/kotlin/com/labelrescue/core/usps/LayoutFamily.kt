package com.labelrescue.core.usps

/**
 * Which label design a number came from, for the "a few labels per layout" limits (learn mode's
 * digit crops, learned barcode positions). Usually the Mailer ID, but some designs are shared by
 * many Mailer IDs: UPS Ground Saver (Mail Innovations) gives nearly every UPS customer their own
 * ID (owner's exports: 21 labels, 16 IDs), and PC Postage vendors use runs of IDs for one design
 * (as the parser splits 94 numbers: EasyPost/Vinted 208000 and 208122, Endicia 899561-899563,
 * Pitney Bowes 106244-106245).
 */
object LayoutFamily {
    const val UPS_MAIL_INNOVATIONS = "upsmi"
    const val EASYPOST = "easypost"
    const val ENDICIA = "endicia"
    const val PITNEY_BOWES = "pitneybowes"
    /** Mailer ID starts shared by one vendor's design (from the owner's exports, checked by eye). */
    private val SAME_DESIGN = listOf("2080" to EASYPOST, "2081" to EASYPOST, "89956" to ENDICIA, "10624" to PITNEY_BOWES)

    /** The design key of [tracking], or null if it isn't a parseable number. */
    fun of(tracking: String): String? {
        val p = ImpbParser.parse(tracking) ?: return null
        if (p.tracking.length == 26 && p.tracking.startsWith("926129")) return UPS_MAIL_INNOVATIONS
        return p.mailerId?.let(::ofMailer)
    }

    /**
     * The design a possibly damaged number line ([digits] as read, maybe incomplete) points to:
     * needs the start through the end of the Mailer ID. Null if that part isn't there.
     */
    fun guess(digits: String): String? {
        var d = digits.filter { it in '0'..'9' }
        if (d.startsWith("420")) d = listOf(d.drop(8), d.drop(12)).firstOrNull { it.take(2) in ImpbParser.CHANNELS } ?: return null
        if (d.take(2) !in ImpbParser.CHANNELS) return null
        if (d.startsWith("926129")) return UPS_MAIL_INNOVATIONS
        val start = if (d.startsWith("94")) 7 else 5
        if (d.length <= start) return null
        val len = if (d[start] == '9') 9 else 6
        return if (d.length < start + len) null else ofMailer(d.substring(start, start + len))
    }

    /** The design key of a stored Mailer ID (older learned positions keep the raw ID). */
    fun ofMailer(mailerId: String): String =
        if (mailerId.length != 6) mailerId else SAME_DESIGN.firstOrNull { mailerId.startsWith(it.first) }?.second ?: mailerId
}
