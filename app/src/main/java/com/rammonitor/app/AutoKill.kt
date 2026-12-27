package com.rammonitor.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import com.rammonitor.app.data.Mem
import com.rammonitor.app.data.keyPkg
import com.rammonitor.app.data.keyUser

/**
 * Auto kill: clears the apps you picked from RAM once they have not been on screen for the time
 * you set. Each app is either soft cleared (keeps its notifications; cleared again if something
 * wakes it) or force stopped. Apps on screen are never touched; with force stop, apps doing
 * something you can notice (music, a call, navigation) are skipped unless you turn that off.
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

    // Soft clear pacing: an app that keeps coming back (it has a background service) is cleared
    // less and less often, so the phone does not spend its battery restarting it all day.
    private val nextSoft = HashMap<String, Long>()
    private val waitMin = HashMap<String, Int>()
    private val lastSoftAt = HashMap<String, Long>()

    /** Called about once a minute by the monitor. */
    private val sleptAt = HashMap<String, Long>()

    fun tick(ctx: Context) {
        val rules = Prefs.rules(ctx)
        if (rules.isEmpty()) return
        val la = updateLastActive(ctx)
        val now = System.currentTimeMillis()
        val lastOf = { key: String -> maxOf(la[key] ?: 0, la[keyPkg(key)] ?: 0) }
        val due = rules.filter { (key, minutes) ->
            // Second-profile apps have no usage record here; their countdown runs from the last time they were seen on screen.
            val last = lastOf(key)
            if (last == 0L) { la[key] = now; false } else now - last >= minutes * 60000L
        }.keys
        if (due.isEmpty()) { Prefs.setLastActive(ctx, la); return }

        // Apps kept asleep: renewed every 10 minutes while idle, since opening the app wakes it fully again.
        for (key in Prefs.sleepKeys(ctx)) {
            if (key in due && now - (sleptAt[key] ?: 0) > 10 * 60000L && Shell.setAsleep(ctx, keyPkg(key), keyUser(key), true)) sleptAt[key] = now
        }

        // A quick look at what is running; most of the time none of the due apps are.
        val names = Shell.processNames(ctx)
        val running = if (names == null) emptyList() else due.filter { Shell.isRunning(names, keyPkg(it)) && keyPkg(it) != ctx.packageName }
        if (running.isEmpty()) { Prefs.setLastActive(ctx, la); return }
        val force = Prefs.forceKeys(ctx)

        // Soft clear.
        val soft = running.filter { it !in force }.filter { key ->
            if (lastOf(key) > (lastSoftAt[key] ?: 0)) waitMin.remove(key)      // used on screen since: start over
            now >= (nextSoft[key] ?: 0)
        }
        if (soft.isNotEmpty()) {
            for (key in soft) Shell.softClear(ctx, keyPkg(key), keyUser(key))
            Thread.sleep(1500)
            val after = Shell.processNames(ctx) ?: emptySet()
            val known = Mem.latest.value
            for (key in soft) {
                val wait = minOf((waitMin[key] ?: 1) * 2, 60).coerceAtLeast(3)
                waitMin[key] = wait; nextSoft[key] = now + wait * 60000L; lastSoftAt[key] = now
                if (!Shell.isRunning(after, keyPkg(key))) {
                    Prefs.addKill(ctx, Prefs.Kill(now, key, known?.apps?.firstOrNull { it.key == key }?.kb ?: 0, true, soft = true))
                }
            }
        }

        // Force stop: first a full look at what is on screen, so nothing in use is stopped.
        val hard = running.filter { it in force }
        if (hard.isNotEmpty()) {
            val snap = Mem.latest.value?.takeIf { now - it.ts < 20000 } ?: Mem.snapshot(ctx)
            if (snap != null) {
                val skipPerceptible = Prefs.skipPerceptible(ctx)
                for (key in hard) {
                    val app = snap.apps.firstOrNull { it.key == key } ?: continue
                    val onScreen = app.pkg in snap.resumed || app.procs.any { it.state == "Foreground" || it.state == "Visible" }
                    if (onScreen) { la[key] = now; continue }
                    if (skipPerceptible && app.procs.any { it.state.startsWith("Perceptible") }) continue
                    if (Shell.forceStop(ctx, app.pkg, app.user)) Prefs.addKill(ctx, Prefs.Kill(now, key, app.kb, true))
                }
            }
        }
        Prefs.setLastActive(ctx, la)
    }
}
