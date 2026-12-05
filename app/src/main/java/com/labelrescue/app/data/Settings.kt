package com.labelrescue.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** App settings, in EncryptedSharedPreferences (key held in the Android Keystore). */
@Suppress("DEPRECATION")
class Settings(ctx: Context) {
    private val prefs: SharedPreferences = try {
        open(ctx)
    } catch (e: Exception) {
        // Keystore trouble (rare, e.g. after a device restore): start fresh rather than crash.
        ctx.deleteSharedPreferences(FILE)
        open(ctx)
    }

    private fun open(ctx: Context): SharedPreferences {
        val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        return EncryptedSharedPreferences.create(
            ctx, FILE, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    init {
        // The app no longer has online lookups: wipe any USPS or UPS keys and tokens an earlier
        // version saved, so none linger on the phone.
        val old = listOf(
            "verify_enabled", "usps_client_id", "usps_client_secret", "auto_verify", "requests_per_hour",
            "oauth_token", "oauth_expires", "tracking_endpoint",
            "ups_enabled", "ups_client_id", "ups_client_secret", "ups_oauth_token", "ups_oauth_expires",
        )
        if (old.any { prefs.contains(it) }) prefs.edit().apply { old.forEach { remove(it) } }.apply()
    }

    /** Save digit crops of confirmed photo labels for retraining (local only, off by default). */
    var saveTrainingCrops: Boolean
        get() = prefs.getBoolean("save_training_crops", false)
        set(v) = prefs.edit().putBoolean("save_training_crops", v).apply()

    /** Learn from intact labels: on a clean barcode read, save the printed digits as trusted crops. */
    var learnFromIntact: Boolean
        get() = prefs.getBoolean("learn_intact", false)
        set(v) = prefs.edit().putBoolean("learn_intact", v).apply()

    /** Quick scan: stop reading burst frames once the answer is settled (off = always use every frame). */
    var quickScan: Boolean
        get() = prefs.getBoolean("quick_scan", true)
        set(v) = prefs.edit().putBoolean("quick_scan", v).apply()

    /** Developer mode: training, logs, exports and every detail. Off: the simple user mode, which stores nothing. */
    var devMode: Boolean
        get() = prefs.getBoolean("dev_mode", false)
        set(v) = prefs.edit().putBoolean("dev_mode", v).apply()

    // Label printing (the barcode screen's Print button). Printer choice and label stock only; no scan data.
    var printerAddress: String?
        get() = prefs.getString("print_printer", null)
        set(v) = prefs.edit().putString("print_printer", v).apply()
    var printLabel: String?
        get() = prefs.getString("print_label", null)
        set(v) = prefs.edit().putString("print_label", v).apply()
    var printCustomAcrossMm: Float
        get() = prefs.getFloat("print_custom_across", 28.6f)
        set(v) = prefs.edit().putFloat("print_custom_across", v).apply()
    var printCustomAlongMm: Float
        get() = prefs.getFloat("print_custom_along", 88.9f)
        set(v) = prefs.edit().putFloat("print_custom_along", v).apply()
    var printLanguage: String
        get() = prefs.getString("print_language", "TSPL") ?: "TSPL"
        set(v) = prefs.edit().putString("print_language", v).apply()
    var printDpi: Int
        get() = prefs.getInt("print_dpi", 203)
        set(v) = prefs.edit().putInt("print_dpi", v).apply()
    var printGapMm: Float
        get() = prefs.getFloat("print_gap", 3f)
        set(v) = prefs.edit().putFloat("print_gap", v).apply()
    var printShiftMm: Float
        get() = prefs.getFloat("print_shift", 0f)
        set(v) = prefs.edit().putFloat("print_shift", v).apply()
    var printAlongMm: Float
        get() = prefs.getFloat("print_along", 0f)
        set(v) = prefs.edit().putFloat("print_along", v).apply()
    var printInvert: Boolean
        get() = prefs.getBoolean("print_invert", false)
        set(v) = prefs.edit().putBoolean("print_invert", v).apply()

    /**
     * The Print button's whole setup (core PrintProfile text). Before the first save: built from
     * the older separate settings if this phone has any, else the built-in default.
     */
    var printProfile: com.labelrescue.core.print.PrintProfile
        get() {
            prefs.getString("print_profile", null)?.let { com.labelrescue.core.print.PrintProfile.decode(it) }?.let { return it }
            val d = com.labelrescue.core.print.PrintProfile.DEFAULT
            if (!prefs.contains("print_printer")) return d
            val custom = com.labelrescue.core.print.LabelSize("Custom", printCustomAcrossMm.toDouble(), printCustomAlongMm.toDouble())
            val label = com.labelrescue.core.print.LabelSize.PRESETS.firstOrNull { it.name == printLabel } ?: if (printLabel == "custom") custom else d.label
            return d.copy(
                printerAddress = printerAddress?.takeIf { it != "system" }, system = printerAddress == "system",
                printerName = if (printerAddress == "system") null else d.printerName, label = label,
                options = com.labelrescue.core.print.PrintOptions(
                    language = runCatching { com.labelrescue.core.print.PrinterLanguage.valueOf(printLanguage) }.getOrDefault(d.options.language),
                    dpi = printDpi, gapMm = printGapMm.toDouble(), shiftMm = printShiftMm.toDouble(), alongMm = printAlongMm.toDouble(), invert = printInvert,
                ),
            )
        }
        set(v) = prefs.edit().putString("print_profile", v.encode()).apply()

    private companion object {
        const val FILE = "secure_settings"
    }
}
