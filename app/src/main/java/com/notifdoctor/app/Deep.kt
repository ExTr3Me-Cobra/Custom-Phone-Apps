package com.notifdoctor.app

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import java.util.concurrent.TimeUnit

/**
 * The extras that need more than an ordinary permission: "Usage access" (which apps Android
 * treats as little used), and deep mode (Android's own internal reports on Doze and the push
 * connection, and switching Doze off as a test). Deep mode is set up once through the phone's
 * own Wireless debugging, from inside this app (see [Adb]); no computer or other app needed.
 */
object Deep {
    fun grantCommands(context: Context) = listOf(
        "adb shell pm grant ${context.packageName} android.permission.DUMP",
        "adb shell pm grant ${context.packageName} android.permission.PACKAGE_USAGE_STATS",
        "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS",
    )

    /** Deep mode has been given for good (stays after restarts, with Wireless debugging off). */
    fun canDump(context: Context) =
        context.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED

    /**
     * Right after pairing: gives this app deep mode, usage access, and the ability to switch
     * Wireless debugging on by itself, all for good. Returns what happened, for the screen.
     */
    fun grantSelf(context: Context): String {
        val pkg = context.packageName
        val r = Adb.shell(
            context,
            "pm grant $pkg android.permission.DUMP",
            "pm grant $pkg android.permission.PACKAGE_USAGE_STATS",
            "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS",
            "appops set $pkg GET_USAGE_STATS allow",
        )
        if (r.error != null) return "Paired, but couldn't finish: ${r.error}"
        return if (canDump(context)) {
            Store.event("monitor", "deep mode switched on")
            "Deep mode is on for good. You can turn Wireless debugging off again" +
                if (Adb.canSwitchWireless(context)) "; the app switches it on by itself for the Doze test." else "."
        } else {
            "Paired, but Android didn't give deep mode (${r.output.firstOrNull()?.trim()?.take(160).orEmpty().ifEmpty { "no reason given" }})."
        }
    }

    /** The Doze test: switches Doze off (or back on) for the whole phone until the next restart. */
    fun setDoze(context: Context, on: Boolean): String {
        val r = Adb.shell(context, "dumpsys deviceidle ${if (on) "enable" else "disable"}")
        if (r.error != null) return r.error
        Store.event("test", if (on) "Doze switched back ON by the test button" else "Doze switched OFF by the test button (until switched back or the phone restarts)")
        return r.output.firstOrNull().orEmpty().trim().lineSequence().joinToString("; ").take(200)
            .ifEmpty { if (on) "Done. Doze is on." else "Done. Doze is off." }
    }

    /** What tests were run and when, for the report. */
    fun testNotes(): List<String> =
        Store.events(0, Long.MAX_VALUE).filter { it.kind == "test" }.takeLast(40).map { "${Diagnosis.time(it.t)}  ${it.detail}" }

    fun hasUsageAccess(context: Context): Boolean = runCatching {
        context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /**
     * The "how often is this app used" group Android last put each app in (needs Usage access).
     * Apps in the rare or restricted groups get their background work and some notifications held.
     */
    fun buckets(context: Context): Map<String, Int> {
        if (!hasUsageAccess(context)) return emptyMap()
        return runCatching {
            val usm = context.getSystemService(UsageStatsManager::class.java)
            val now = System.currentTimeMillis()
            val events = usm.queryEvents(now - 7L * 24 * 3600 * 1000, now)
            val out = HashMap<String, Int>()
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.eventType == UsageEvents.Event.STANDBY_BUCKET_CHANGED) out[e.packageName] = e.appStandbyBucket
            }
            out
        }.getOrDefault(emptyMap())
    }

    fun bucketName(b: Int) = when {
        b >= 45 -> "restricted"
        b >= 40 -> "rarely used"
        b >= 30 -> "used sometimes"
        b >= 20 -> "used regularly"
        else -> "in active use"
    }

    private fun run(command: String, maxChars: Int = 60_000): String = runCatching {
        val p = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val text = StringBuilder()
        val reader = Thread {
            runCatching {
                p.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(8192)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        if (text.length < maxChars) text.append(buf, 0, n)
                    }
                }
            }
        }
        reader.start()
        if (!p.waitFor(15, TimeUnit.SECONDS)) p.destroyForcibly()
        reader.join(2_000)
        text.toString().take(maxChars)
    }.getOrElse { "failed: ${it.message}" }

    /**
     * Saves Android's own reports on Doze and on the push connection (deep mode only). Called
     * right after a flood, when they're most telling, and from the "Capture now" button. Takes
     * a few seconds; never call it on the main thread.
     */
    fun capture(context: Context, why: String): Boolean {
        if (!canDump(context)) return false
        Store.dump("Doze state ($why)", run("dumpsys deviceidle"))
        Store.dump("Push connection ($why)", run("dumpsys activity service GcmService", 120_000))
        Store.dump("Network rules ($why)", run("dumpsys netpolicy", 40_000))
        return true
    }

    /** The few lines of the saved reports that matter most, for the screen. */
    fun highlights(): List<String> {
        val out = ArrayList<String>()
        val dumps = Store.dumps()
        dumps.firstOrNull { it.second.startsWith("Doze state") }?.let { (_, _, body) ->
            if (body.contains("Permission Denial") || body.startsWith("failed")) {
                out += "Doze report: Android refused it (${body.lineSequence().firstOrNull().orEmpty().take(120)})"
            } else {
                body.lineSequence().map { it.trim() }.filter {
                    it.startsWith("mState=") || it.startsWith("mLightState=") || it.startsWith("mDeepEnabled=") || it.startsWith("mLightEnabled=")
                }.take(4).forEach { out += "Doze: $it" }
                if (body.contains("mDeepEnabled=false") || body.contains("mLightEnabled=false")) {
                    out += "Doze is currently switched OFF (the test button, or a command). It comes back on at the next restart."
                }
                out += if (body.contains("com.google.android.gms")) {
                    "Google Play services is on Doze's allowed list (normal)."
                } else {
                    "Google Play services is NOT on Doze's allowed list. That would hold every app's notifications while idle."
                }
            }
        }
        dumps.firstOrNull { it.second.startsWith("Push connection") }?.let { (_, _, body) ->
            if (body.contains("Permission Denial") || body.startsWith("failed") || body.isBlank()) {
                out += "Push connection report: not available (${body.lineSequence().firstOrNull().orEmpty().take(120)})"
            } else {
                val wanted = Regex("(?i)heartbeat|connected|disconnect|last connect|network|reconnect")
                body.lineSequence().map { it.trim() }.filter { it.length in 4..160 && wanted.containsMatchIn(it) }
                    .take(14).forEach { out += "Push: $it" }
            }
        }
        return out
    }
}
