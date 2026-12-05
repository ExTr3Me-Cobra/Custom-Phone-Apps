package com.labelrescue.app.data

import android.content.Context

/**
 * The two user-mode versions of the app (owner's plan, Dec 5 2026; DORMANT until [ROLES_ENABLED]):
 * chosen once on first use and then locked; only developer settings can change it.
 * - [CARRIER]: no printing (the barcode screen has Back and Done).
 * - [CLERK]: the barcode screen's Print is the main action.
 * While dormant every screen uses [DEFAULT] (Clerk) and nothing asks or stores a choice.
 */
enum class UserRole(val title: String, val blurb: String) {
    CARRIER("Carrier", "On the route: recover the number and show the barcode to scan. No printing."),
    CLERK("Clerk", "At the counter: recover the number and print a new barcode label.");

    companion object {
        /** Flip to true to turn on the first-run choice and the developer-settings switch. */
        const val ROLES_ENABLED = false
        val DEFAULT = CLERK
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("role", Context.MODE_PRIVATE)

        /** The role in effect. */
        fun current(ctx: Context): UserRole =
            if (!ROLES_ENABLED) DEFAULT else chosen(ctx) ?: DEFAULT

        /** The stored choice, or null if the user hasn't chosen yet (the first-run screen should ask). */
        fun chosen(ctx: Context): UserRole? =
            prefs(ctx).getString("role", null)?.let { n -> entries.firstOrNull { it.name == n } }

        /** Locks in the user's choice (first run) or changes it (developer settings only). */
        fun set(ctx: Context, role: UserRole) { prefs(ctx).edit().putString("role", role.name).apply() }

        /** The first-run screen is due. */
        fun needsChoice(ctx: Context) = ROLES_ENABLED && chosen(ctx) == null
    }
}
