package com.rammonitor.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import com.rammonitor.app.data.Mem
import com.rammonitor.app.data.keyPkg

/**
 * Auto kill: force stops the apps you picked once they have not been on screen for the time you
 * set. Apps on screen are never stopped; apps doing something you can notice (music, a call,
 * navigation) are skipped unless you turn that protection off.
 */
object AutoKill {
    fun hasUsageAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    /** Reads which apps were opened or closed since the last look and notes the time. */
    private fun updateLastActive(ctx: Context): MutableMap<String, Long> {
        val la = Prefs.lastActive(ctx).toMutableMap()
        if (!hasUsageAccess(ctx)) return la
        val now = System.currentTimeMillis()
        val from = Prefs.lastUsageQuery(ctx).let { if (it == 0L || now - it > 7 * 86400000L) now - 86400000L else it }
        try {
            val events = ctx.getSystemService(UsageStatsManager::class.java).queryEvents(from - 1000, now)
            val e = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                when (e.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED, UsageEvents.Event.ACTIVITY_PAUSED,
                    UsageEvents.Event.ACTIVITY_STOPPED -> {
                        val p = e.packageName ?: continue
                        if (e.timeStamp > (la[p] ?: 0)) la[p] = e.timeStamp
                    }
                }
            }
            Prefs.setLastUsageQuery(ctx, now)
        } catch (ex: Exception) {
        }
        return la
    }

    /** Called about once a minute by the monitor. */
    fun tick(ctx: Context) {
        val rules = Prefs.rules(ctx)
        if (rules.isEmpty()) return
        val la = updateLastActive(ctx)
        val now = System.currentTimeMillis()
        val due = rules.filter { (key, minutes) ->
            // Second-profile apps have no usage record here; their countdown runs from the last time they were seen on screen.
            val last = maxOf(la[key] ?: 0, la[keyPkg(key)] ?: 0)
            if (last == 0L) { la[key] = now; false } else now - last >= minutes * 60000L
        }
        if (due.isEmpty()) { Prefs.setLastActive(ctx, la); return }

        // Something may be due: take a fresh look at what is running and what is on screen.
        val snap = Mem.latest.value?.takeIf { now - it.ts < 20000 } ?: Mem.snapshot(ctx)
        if (snap == null) { Prefs.setLastActive(ctx, la); return }
        val skipPerceptible = Prefs.skipPerceptible(ctx)
        for ((key, _) in due) {
            val app = snap.apps.firstOrNull { it.key == key } ?: continue   // not in RAM: nothing to do
            if (app.pkg == ctx.packageName) continue
            val onScreen = app.pkg in snap.resumed || app.procs.any { it.state == "Foreground" || it.state == "Visible" }
            if (onScreen) { la[key] = now; continue }
            if (skipPerceptible && app.procs.any { it.state.startsWith("Perceptible") }) continue
            if (Shell.forceStop(ctx, app.pkg, app.user)) {
                Prefs.addKill(ctx, Prefs.Kill(now, key, app.kb, true))
            }
        }
        Prefs.setLastActive(ctx, la)
    }
}
