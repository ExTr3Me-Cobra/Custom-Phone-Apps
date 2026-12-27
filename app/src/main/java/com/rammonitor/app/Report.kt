package com.rammonitor.app

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.rammonitor.app.data.Db
import com.rammonitor.app.data.Mem
import com.rammonitor.app.data.fmtKb
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Builds a plain-text report of every system app and Android's own processes, with what is
 * needed to judge how safely each could be soft cleared, force stopped or frozen: what it is,
 * what role it plays on the phone, how it behaves in memory now and over the last 30 days.
 */
object Report {
    private val ROLES = listOf(
        "HOME", "DIALER", "SMS", "BROWSER", "ASSISTANT", "EMERGENCY", "CALL_SCREENING", "CALL_REDIRECTION",
        "WALLET", "NOTES", "SYSTEM_GALLERY", "COMPANION_DEVICE_WATCH"
    )

    fun build(ctx: Context): String {
        val pm = ctx.packageManager
        val sb = StringBuilder()
        val now = System.currentTimeMillis()
        val connected = Shell.alive(ctx)
        val snap = if (connected) Mem.snapshot(ctx) else null
        val totals = Mem.totals(ctx)

        // --- Facts gathered through the helper (empty when not connected).
        val buckets = HashMap<String, String>()
        val whitelist = HashMap<String, MutableSet<String>>()
        val roles = HashMap<String, MutableSet<String>>()
        var disabledList = emptySet<String>()
        var standbyRaw = ""
        val asked = HashMap<String, String>()
        val asleep = Prefs.sleepKeys(ctx)
        if (connected) {
            Shell.exec(ctx, "am get-standby-bucket", 20000)?.lines()?.forEach {
                val p = it.split(":").map(String::trim)
                if (p.size == 2) buckets[p[0]] = bucketName(p[1])
            }
            Shell.exec(ctx, "dumpsys deviceidle whitelist", 20000)?.lines()?.forEach {
                val p = it.trim().split(",")
                if (p.size >= 2) whitelist.getOrPut(p[1]) { sortedSetOf() }.add(p[0])
            }
            val cmd = ROLES.joinToString("; ") { "echo \"$it=\$(cmd role get-role-holders --user 0 android.app.role.$it 2>/dev/null)\"" }
            Shell.exec(ctx, cmd, 30000)?.lines()?.forEach { line ->
                val role = line.substringBefore('=', "")
                line.substringAfter('=', "").split(Regex("[;,\\s]+")).filter { it.contains('.') }.forEach {
                    roles.getOrPut(it) { sortedSetOf() }.add(role)
                }
            }
            standbyRaw = Shell.exec(ctx,
                "dumpsys usagestats 2>/dev/null | grep -i -m8 -E 'AppIdleEnabled|AllowRestrictedBucket|mIsCharging|mSystemServicesReady'; " +
                    "echo \"app_standby_enabled=\$(settings get global app_standby_enabled)\"; " +
                    "echo \"enable_restricted_bucket=\$(settings get global enable_restricted_bucket)\"; " +
                    "echo 'first lines of am get-standby-bucket:'; am get-standby-bucket 2>&1 | head -4", 30000)?.trim() ?: ""
            // The bulk list has proved unreliable, so every app with a rule is also asked about one by one.
            val ask = (Prefs.rules(ctx).keys + Prefs.sleepKeys(ctx)).map { com.rammonitor.app.data.keyPkg(it) }.distinct()
                .filter { it.matches(Regex("[A-Za-z0-9_.]+")) }
            for (part in ask.chunked(40)) {
                Shell.exec(ctx, part.joinToString("; ") { "echo \"$it=\$(am get-standby-bucket $it 2>&1 | tail -1)\"" }, 60000)?.lines()?.forEach {
                    val p = it.split("=")
                    if (p.size == 2 && p[1].isNotBlank()) asked[p[0].trim()] = bucketName(p[1].trim())
                }
            }
            disabledList = Shell.exec(ctx, "pm list packages -d", 20000)?.lines()
                ?.map { it.removePrefix("package:").trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
        }

        // --- Facts the app can read itself.
        val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.toSet()
        val home = pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        fun secure(name: String) = try { Settings.Secure.getString(ctx.contentResolver, name) } catch (e: Exception) { null } ?: ""
        val ime = secure("default_input_method")
        val accessibility = secure("enabled_accessibility_services")
        val listeners = secure("enabled_notification_listeners")
        val admins = try {
            ctx.getSystemService(DevicePolicyManager::class.java).activeAdmins?.map { it.packageName }?.toSet()
        } catch (e: Exception) { null } ?: emptySet()
        val history = Db.get(ctx).topApps(now - 30 * 86400000L, now, 100000).associateBy { it.key }
        val rules = Prefs.rules(ctx); val force = Prefs.forceKeys(ctx); val frozen = Prefs.frozen(ctx)
        val kills = Prefs.kills(ctx).groupingBy { it.pkg }.eachCount()
        val inRam = snap?.apps?.associateBy { it.pkg } ?: emptyMap()

        val all = try { pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS) } catch (e: Exception) { emptyList() }
        val system = all.filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0 }.sortedBy { it.packageName }

        // --- Header.
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
        sb.appendLine("RAM CONSTRICTOR - SYSTEM APPS REPORT")
        sb.appendLine("generated: ${df.format(Date(now))}")
        sb.appendLine("app version: ${try { pm.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "?" }}")
        sb.appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        sb.appendLine("android: ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT}), build ${Build.DISPLAY}, security patch ${Build.VERSION.SECURITY_PATCH}")
        sb.appendLine("ram: ${fmtKb(totals.usedKb)} used of ${fmtKb(totals.totalKb)}")
        sb.appendLine("helper connected: $connected" + if (!connected) "  (NOT CONNECTED: memory, standby bucket, battery list and role fields are missing)" else "")
        sb.appendLine("packages: ${all.size} installed, ${system.size} system, ${all.size - system.size} user-installed")
        sb.appendLine("default home screen: $home")
        sb.appendLine("default keyboard: $ime")
        sb.appendLine("enabled accessibility services: $accessibility")
        sb.appendLine("enabled notification listeners: $listeners")
        sb.appendLine("active device admins: ${admins.joinToString(", ")}")
        sb.appendLine("apps on screen when generated: ${snap?.resumed?.joinToString(", ") ?: "?"}")
        sb.appendLine("ram constrictor: ${Prefs.rules(ctx).size} rules (${Prefs.forceKeys(ctx).size} force stop), ${asleep.size} kept asleep, " +
            "${Prefs.frozen(ctx).size} frozen, ${Prefs.preset(ctx).size} set by the harshest button, sleep test switch ${if (Prefs.harshSleep(ctx)) "on" else "off"}")
        sb.appendLine("app standby on this phone:")
        standbyRaw.lines().forEach { sb.appendLine("  $it") }
        sb.appendLine()
        sb.appendLine("LEGEND")
        sb.appendLine("flags: SYSTEM came with the phone; UPDATED a newer version was installed over it; PERSISTENT Android keeps it running and restarts it at once;")
        sb.appendLine("       NO_CODE has no program code (a resource/overlay package, never runs); STOPPED is in the force-stopped state now.")
        sb.appendLine("enabled: default/enabled/disabled/disabled-user/disabled-until-used (Android's own setting).")
        sb.appendLine("binds: system roles its components can be bound for (BIND_* permissions with the prefix removed), e.g. INPUT_METHOD, ACCESSIBILITY_SERVICE.")
        sb.appendLine("roles: default-app roles it holds now. standby: Android's usage bucket. battery-list: entries in the battery optimisation exemption list.")
        sb.appendLine("now: memory when generated (PSS). state per process: Persistent, Foreground, Visible, Perceptible, A/B Services, Cached, ...")
        sb.appendLine("30d: average memory over all 5-minute samples of the last 30 days (0 when not running), peak, and share of samples it was in memory.")
        sb.appendLine("cleared: times Ram Constrictor cleared or stopped it (last 60 actions only). rule: auto setting it has now.")
        sb.appendLine()
        sb.appendLine("=== SYSTEM APPS (${system.size}) ===")

        for (ai in system) {
            val pkg = ai.packageName
            val info = try {
                pm.getPackageInfo(pkg, PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS or
                    PackageManager.MATCH_DISABLED_COMPONENTS)
            } catch (e: Throwable) {
                try { pm.getPackageInfo(pkg, 0) } catch (e2: Throwable) { null }
            }
            val flags = buildList {
                add("SYSTEM")
                if ((ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) add("UPDATED")
                if ((ai.flags and ApplicationInfo.FLAG_PERSISTENT) != 0) add("PERSISTENT")
                if ((ai.flags and ApplicationInfo.FLAG_HAS_CODE) == 0) add("NO_CODE")
                if ((ai.flags and ApplicationInfo.FLAG_STOPPED) != 0) add("STOPPED")
            }
            val enabled = when (try { pm.getApplicationEnabledSetting(pkg) } catch (e: Exception) { -1 }) {
                0 -> if (ai.enabled) "default" else "default(off)"; 1 -> "enabled"; 2 -> "disabled"; 3 -> "disabled-user"
                4 -> "disabled-until-used"; else -> "?"
            } + if (pkg in disabledList) " [listed disabled]" else ""
            val binds = sortedSetOf<String>()
            info?.services?.forEach { it.permission?.let { p -> if (p.contains("BIND_")) binds.add(p.substringAfter("BIND_")) } }
            info?.receivers?.forEach { it.permission?.let { p -> if (p.contains("BIND_")) binds.add(p.substringAfter("BIND_")) } }
            val special = buildList {
                if (pkg == home) add("DEFAULT_HOME")
                if (ime.startsWith("$pkg/")) add("DEFAULT_KEYBOARD")
                if (accessibility.split(":").any { it.startsWith("$pkg/") }) add("ACCESSIBILITY_ON")
                if (listeners.split(":").any { it.startsWith("$pkg/") }) add("NOTIFICATION_LISTENER_ON")
                if (pkg in admins) add("DEVICE_ADMIN_ON")
            }
            sb.appendLine()
            sb.appendLine("## $pkg")
            sb.appendLine("label: ${Mem.label(pm, pkg)}")
            sb.appendLine("flags: ${flags.joinToString(" ")}")
            sb.appendLine("enabled: $enabled | launcher icon: ${if (pkg in launchable) "yes" else "no"}")
            sb.appendLine("uid: ${ai.uid}" + (info?.sharedUserId?.let { " shared: $it" } ?: "") + " | path: ${ai.sourceDir}")
            sb.appendLine("version: ${info?.versionName ?: "?"} | target sdk: ${ai.targetSdkVersion}" +
                (info?.let { " | updated: ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(it.lastUpdateTime))}" } ?: ""))
            sb.appendLine("components: services ${info?.services?.size ?: 0}, receivers ${info?.receivers?.size ?: 0}, providers ${info?.providers?.size ?: 0}" +
                (info?.providers?.take(4)?.mapNotNull { it.authority }?.takeIf { it.isNotEmpty() }?.let { " (${it.joinToString(", ")})" } ?: ""))
            if (binds.isNotEmpty()) sb.appendLine("binds: ${binds.joinToString(" ")}")
            if (special.isNotEmpty()) sb.appendLine("active as: ${special.joinToString(" ")}")
            roles[pkg]?.let { sb.appendLine("roles: ${it.joinToString(" ")}") }
            val extra = listOfNotNull((asked[pkg]?.let { "$it (asked directly)" } ?: buckets[pkg])?.let { "standby: $it" }, whitelist[pkg]?.let { "battery-list: ${it.joinToString("+")}" })
            if (extra.isNotEmpty()) sb.appendLine(extra.joinToString(" | "))
            val m = inRam[pkg]
            sb.appendLine(if (m == null) "now: not in memory" else "now: ${fmtKb(m.kb)} in ${m.procs.size} process(es): " +
                m.procs.joinToString("; ") { "${it.name} [${it.state.ifEmpty { "?" }}] ${fmtKb(it.kb)}" })
            history[pkg]?.let { sb.appendLine("30d: avg ${fmtKb(it.avgKb)}, peak ${fmtKb(it.maxKb)}, in memory ${(it.share * 100).toInt().coerceAtMost(100)}% of samples") }
            val mine = listOfNotNull(
                rules[pkg]?.let { "rule: ${if (pkg in force) "force stop" else "soft clear"} after $it min" },
                if (pkg in frozen) "frozen by Ram Constrictor" else null,
                if (pkg in asleep) "kept asleep" else null,
                kills[pkg]?.let { "cleared: $it" },
            )
            if (mine.isNotEmpty()) sb.appendLine(mine.joinToString(" | "))
        }

        sb.appendLine()
        sb.appendLine("=== ANDROID SYSTEM PROCESSES (belong to no app; cannot be stopped) ===")
        if (snap == null) sb.appendLine("(not connected)") else {
            sb.appendLine("total: ${fmtKb(snap.system.sumOf { it.kb })} in ${snap.system.size} processes")
            for (p in snap.system) sb.appendLine("${p.name} | pid ${p.pid} | uid ${p.uid} | ${p.state.ifEmpty { "?" }} | ${fmtKb(p.kb)}" +
                if (p.swapKb > 0) " | swapped ${fmtKb(p.swapKb)}" else "")
            history[Db.SYSTEM_KEY]?.let { sb.appendLine("30d: avg ${fmtKb(it.avgKb)}, peak ${fmtKb(it.maxKb)}") }
        }

        sb.appendLine()
        sb.appendLine("=== USER-INSTALLED APPS WITH A RULE ===")
        sb.appendLine("package | label | rule | asleep | standby (asked directly) | memory now | 30 days")
        val systemPkgs = system.map { it.packageName }.toSet()
        for ((key, minutes) in rules.toSortedMap()) {
            val pkg = com.rammonitor.app.data.keyPkg(key)
            if (pkg in systemPkgs) continue
            val m = snap?.apps?.firstOrNull { it.key == key }
            val h = history[key]
            sb.appendLine("$key | ${Mem.label(pm, pkg)} | ${if (key in force) "force stop" else "soft clear"} after $minutes min | " +
                "${if (key in asleep) "asleep" else "-"} | ${asked[pkg] ?: "?"} | ${if (m == null) "not in memory" else fmtKb(m.kb) + " " + m.state} | " +
                (h?.let { "avg ${fmtKb(it.avgKb)}, peak ${fmtKb(it.maxKb)}, in memory ${(it.share * 100).toInt().coerceAtMost(100)}%" } ?: "-"))
        }
        sb.appendLine()
        sb.appendLine("=== USER-INSTALLED APPS IN MEMORY NOW (for comparison) ===")
        snap?.apps?.filter { !it.system }?.forEach { sb.appendLine("${it.pkg} | ${it.label} | ${it.state} | ${fmtKb(it.kb)}") }
        return sb.toString()
    }

    private fun bucketName(v: String) = when (v.toIntOrNull()) {
        5 -> "exempted"; 10 -> "active"; 20 -> "working_set"; 30 -> "frequent"; 40 -> "rare"; 45 -> "restricted"; 50 -> "never"
        else -> v
    }
}
