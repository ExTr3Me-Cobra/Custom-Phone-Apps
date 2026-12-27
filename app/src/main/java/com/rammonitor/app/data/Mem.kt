package com.rammonitor.app.data

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import com.rammonitor.app.Shell
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ConcurrentHashMap

data class Proc(val pid: Int, val name: String, val kb: Long, val swapKb: Long, val uid: Int, val state: String)

data class AppMem(
    val pkg: String,
    val user: Int,
    val label: String,
    val system: Boolean,
    val kb: Long,
    val procs: List<Proc>,
    /** Most important state of its processes, e.g. Foreground, Visible, Services, Cached. */
    val state: String,
) {
    /** Name used in settings and history. Apps in a second profile get "@user" added. */
    val key: String get() = appKey(pkg, user)
}

fun appKey(pkg: String, user: Int) = if (user == 0) pkg else "$pkg@$user"
fun keyPkg(key: String) = key.substringBefore('@')
fun keyUser(key: String) = key.substringAfter('@', "0").toIntOrNull() ?: 0

data class Snapshot(
    val ts: Long,
    val apps: List<AppMem>,
    /** Android itself and low-level processes that belong to no app. */
    val system: List<Proc>,
    /** Packages that are on screen right now. */
    val resumed: Set<String>,
)

data class Totals(val usedKb: Long, val totalKb: Long) {
    val pct: Int get() = if (totalKb == 0L) 0 else ((usedKb * 100) / totalKb).toInt()
}

object Mem {
    /** Newest per-app breakdown, shared between the service and the screens. */
    val latest = MutableStateFlow<Snapshot?>(null)

    /** Order of importance, most important first. Used to pick one state per app. */
    private val STATE_ORDER = listOf(
        "Foreground", "Visible", "Perceptible", "Perceptible Medium", "Perceptible Low", "Persistent",
        "Persistent Service", "Heavy Weight", "Backup", "A Services", "Home", "Previous", "B Services",
        "Cached", "Frozen", "System", "Native"
    )

    fun totals(ctx: Context): Totals {
        val mi = ActivityManager.MemoryInfo()
        ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        return Totals((mi.totalMem - mi.availMem) / 1024, mi.totalMem / 1024)
    }

    private val PROC_LINE =
        Regex("""^\s*([\d,]+)K: (.+?) \(pid (\d+)[^)]*\)(?:.*?\(\s*([\d,]+)K in swap\))?.*$""")
    private val CAT_LINE = Regex("""^\s*([\d,]+)K: ([^(]+?)\s*(?:\(.*)?$""")
    private val RESUMED = Regex(""" u\d+ ([A-Za-z0-9_.]+)/""")

    /** Asks Android for the memory of every process. Takes a few seconds. Null without the helper. */
    fun snapshot(ctx: Context): Snapshot? {
        val out = Shell.exec(
            ctx,
            "dumpsys -t 60 meminfo; echo @@PS@@; ps -A -o PID,UID,NAME; echo @@ACT@@; " +
                "dumpsys activity activities | grep -E 'ResumedActivity|mFocusedApp'",
            90000
        ) ?: return null
        val snap = parse(ctx, out) ?: return null
        latest.value = snap
        return snap
    }

    fun parse(ctx: Context, out: String): Snapshot? {
        val memPart = out.substringBefore("@@PS@@")
        val psPart = out.substringAfter("@@PS@@", "").substringBefore("@@ACT@@")
        val actPart = out.substringAfter("@@ACT@@", "")
        val lines = memPart.lines()

        fun section(title: String): List<String> {
            val i = lines.indexOfFirst { it.trim() == title }
            if (i < 0) return emptyList()
            return lines.drop(i + 1).takeWhile { it.isNotBlank() }
        }

        var procLines = section("Total PSS by process:")
        var oomLines = section("Total PSS by OOM adjustment:")
        if (procLines.isEmpty()) {
            procLines = section("Total RSS by process:")
            oomLines = section("Total RSS by OOM adjustment:")
        }
        if (procLines.isEmpty()) return null

        val stateOf = HashMap<Int, String>()
        var cat = ""
        for (l in oomLines) {
            val m = PROC_LINE.find(l)
            if (m != null) stateOf[m.groupValues[3].toInt()] = cat
            else if (!l.contains("(pid ")) CAT_LINE.find(l)?.let { cat = it.groupValues[2].trim() }
        }

        val uidOf = HashMap<Int, Int>()
        for (l in psPart.lines()) {
            val t = l.trim().split(Regex("\\s+"), 3)
            if (t.size >= 2) {
                val pid = t[0].toIntOrNull() ?: continue
                uidOf[pid] = t[1].toIntOrNull() ?: continue
            }
        }

        val pm = ctx.packageManager
        val groups = LinkedHashMap<String, MutableList<Proc>>()
        val system = ArrayList<Proc>()
        for (l in procLines) {
            val m = PROC_LINE.find(l) ?: continue
            val pid = m.groupValues[3].toInt()
            val uid = uidOf[pid] ?: -1
            val p = Proc(
                pid, m.groupValues[2], num(m.groupValues[1]),
                m.groupValues[4].takeIf { it.isNotEmpty() }?.let { num(it) } ?: 0, uid, stateOf[pid] ?: ""
            )
            val user = if (uid >= 0) uid / 100000 else 0
            val pkg = packageFor(pm, p.name, uid)
            if (pkg == null) system.add(p) else groups.getOrPut(appKey(pkg, user)) { ArrayList() }.add(p)
        }

        val apps = groups.map { (key, procs) ->
            val pkg = keyPkg(key)
            val info = appInfo(pm, pkg)
            AppMem(
                pkg = pkg,
                user = keyUser(key),
                label = label(pm, pkg),
                system = info == null || (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                kb = procs.sumOf { it.kb },
                procs = procs.sortedByDescending { it.kb },
                state = procs.map { it.state }.minByOrNull { s -> STATE_ORDER.indexOf(s).let { if (it < 0) 99 else it } } ?: "",
            )
        }.sortedByDescending { it.kb }

        val resumed = RESUMED.findAll(actPart).map { it.groupValues[1] }.toSet()
        return Snapshot(System.currentTimeMillis(), apps, system.sortedByDescending { it.kb }, resumed)
    }

    private fun num(s: String) = s.replace(",", "").toLongOrNull() ?: 0

    private val pkgOfUid = ConcurrentHashMap<Int, String>()

    private fun packageFor(pm: PackageManager, procName: String, uid: Int): String? {
        // Most processes are named after their app, sometimes with ":something" added.
        val base = procName.substringBefore(':')
        if (base.contains('.') && appInfo(pm, base) != null) return base
        val appId = uid % 100000
        if (uid < 0 || appId < 10000 || appId > 19999) return null
        pkgOfUid[appId]?.let { return it.ifEmpty { null } }
        val found = try { pm.getPackagesForUid(appId)?.firstOrNull() } catch (e: Exception) { null }
        pkgOfUid[appId] = found ?: ""
        return found
    }

    private val infoCache = ConcurrentHashMap<String, Any>()
    private val NONE = Any()

    fun appInfo(pm: PackageManager, pkg: String): ApplicationInfo? {
        val c = infoCache[pkg]
        if (c != null) return c as? ApplicationInfo
        val info = try { pm.getApplicationInfo(pkg, 0) } catch (e: Exception) { null }
        infoCache[pkg] = info ?: NONE
        return info
    }

    private val labels = ConcurrentHashMap<String, String>()

    fun label(pm: PackageManager, pkg: String): String = labels.getOrPut(pkg) {
        appInfo(pm, pkg)?.let { try { it.loadLabel(pm).toString() } catch (e: Exception) { null } } ?: pkg
    }

    private val icons = ConcurrentHashMap<String, Bitmap>()

    fun icon(ctx: Context, pkg: String): Bitmap? {
        icons[pkg]?.let { return it }
        return try {
            val d = ctx.packageManager.getApplicationIcon(pkg)
            val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, 96, 96)
            d.draw(Canvas(bmp))
            icons[pkg] = bmp
            bmp
        } catch (e: Exception) {
            null
        }
    }

    /** Called when apps are installed or removed, so names stay right. */
    fun clearCaches() { infoCache.clear(); labels.clear(); pkgOfUid.clear() }
}

fun fmtKb(kb: Long): String = when {
    kb >= 1024 * 1024 -> String.format("%.2f GB", kb / 1048576.0)
    kb >= 1024 -> String.format("%.0f MB", kb / 1024.0)
    else -> "$kb KB"
}
