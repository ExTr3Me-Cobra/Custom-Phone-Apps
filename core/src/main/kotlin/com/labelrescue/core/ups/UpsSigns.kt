package com.labelrescue.core.ups

/**
 * Signs that a label is a UPS one even when no whole 1Z number was read: "UPS SurePost",
 * "Ground Saver", "Mail Innovations", "UPS", or the start of a 1Z number (a torn label showed
 * "UPS SUREPOST" and "1Z X25 4W5" and nothing else, and the sticker question never came).
 */
object UpsSigns {
    private val WORDS = Regex("gr[o0]und\\s*saver|sure\\s*p[o0]st|mail\\s*innovations|(?<![a-z])ups(?![a-z])")
    /** "1Z" then at least 4 more letters/digits (spaces allowed): a partial UPS number. */
    private val PARTIAL_1Z = Regex("(?<![a-z0-9])[1l]z(?:\\s?[a-z0-9]){4,}")

    fun present(labelText: String): Boolean {
        val t = labelText.lowercase()
        return WORDS.containsMatchIn(t) || PARTIAL_1Z.containsMatchIn(t)
    }
}
