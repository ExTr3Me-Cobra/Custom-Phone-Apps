package com.notifdoctor.app

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/**
 * Shizuku is a free app that, once started from the phone's own Wireless debugging setting, lets
 * other apps run the commands a computer could. No computer needed. Notification Doctor uses it
 * once to give itself deep mode for good, and for the "Doze off" test.
 */
object Shizuku0 {
    const val PACKAGE = "moe.shizuku.privileged.api"

    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(PACKAGE, 0); true }.getOrDefault(false)

    /** Shizuku has been started (it has to be started again after each phone restart). */
    fun running(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** Started, and this app has been allowed to use it. */
    fun allowed(): Boolean =
        running() && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    fun ask() {
        runCatching { Shizuku.requestPermission(1) }
    }

    /** Runs a command the way a computer would. Null if Shizuku can't be used. */
    fun process(command: String): java.lang.Process? = runCatching {
        // Shizuku keeps this call private; it's the simplest way to run a single command.
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
        )
        m.isAccessible = true
        m.invoke(null, arrayOf("sh", "-c", command), null, null) as java.lang.Process
    }.getOrNull()
}

/**
 * The extras that need more than an ordinary permission: "Usage access" (which apps Android
 * treats as little used), and deep mode (Android's own internal reports on Doze and the push
 * connection, and switching Doze off as a test). Deep mode is set up through Shizuku on the
 * phone, or with one command from a computer.
 */
object Deep {
    fun grantCommands(context: Context) = listOf(
        "adb shell pm grant ${context.packageName} android.permission.DUMP",
        "adb shell pm grant ${context.packageName} android.permission.PACKAGE_USAGE_STATS",
    )

    /** Deep mode has been given for good (stays after Shizuku stops and after restarts). */
    fun canDump(context: Context) =
        context.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED

    /** Android's reports can be read right now, one way or the other. */
    fun available(context: Context) = canDump(context) || Shizuku0.allowed()

    /**
     * With Shizuku connected: gives this app deep mode and usage access for good, so Shizuku is
     * only needed this once. Returns what happened, for the screen.
     */
    fun grantSelf(context: Context): String {
        if (!Shizuku0.allowed()) return "Shizuku isn't connected."
        val pkg = context.packageName
        val a = run(context, "pm grant $pkg android.permission.DUMP 2>&1")
        run(context, "pm grant $pkg android.permission.PACKAGE_USAGE_STATS 2>&1")
        run(context, "appops set $pkg GET_USAGE_STATS allow 2>&1")
        return if (canDump(context)) {
            Store.event("monitor", "deep mode switched on through Shizuku")
            "Deep mode is on for good. Shizuku is only needed again for the Doze test."
        } else {
            "Android didn't give deep mode (${a.trim().take(160).ifEmpty { "no reason given" }}). Reports still work while Shizuku is running."
        }
    }

    /** The Doze test: switches Doze off (or back on) for the whole phone until the next restart. */
    fun setDoze(context: Context, on: Boolean): String {
        if (!Shizuku0.allowed()) return "Shizuku isn't connected."
        val out = run(context, "dumpsys deviceidle ${if (on) "enable" else "disable"} 2>&1").trim()
        Store.event("test", if (on) "Doze switched back ON by the test button" else "Doze switched OFF by the test button (until switched back or the phone restarts)")
        return out.lineSequence().joinToString("; ").take(200).ifEmpty { "Done." }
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

    private fun run(context: Context, command: String, maxChars: Int = 60_000): String = runCatching {
        // Through Shizuku when it's connected (it can see more); otherwise as this app itself.
        val p = (if (Shizuku0.allowed()) Shizuku0.process("$command 2>&1") else null)
            ?: ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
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
        if (!available(context)) return false
        Store.dump("Doze state ($why)", run(context, "dumpsys deviceidle"))
        Store.dump("Push connection ($why)", run(context, "dumpsys activity service GcmService", 120_000))
        Store.dump("Network rules ($why)", run(context, "dumpsys netpolicy", 40_000))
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
