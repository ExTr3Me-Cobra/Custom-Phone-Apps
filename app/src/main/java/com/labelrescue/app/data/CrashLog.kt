package com.labelrescue.app.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.labelrescue.core.fusion.DiagnosticLog
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Everything for finding bugs and crashes, kept apart from the training export:
 *  - a crash in the app's own code writes crash-<time>.txt (the error, its stack, and the end of
 *    the scan's log at that moment) before the app dies;
 *  - during a scan its log is saved every couple of seconds (scan_in_progress.txt), so even a
 *    native crash (camera, ML Kit, LiteRT), which kills the app without warning, leaves a trace;
 *  - Android's own record of why the app last stopped (ApplicationExitInfo, Android 11+), with
 *    the native tombstone or ANR trace when there is one.
 * [report] puts it all in one text for "Copy bug report" (Developer Mode settings).
 */
object CrashLog {
    @Volatile private var dir: File? = null
    @Volatile private var app: Context? = null
    /** The scan running now (null between scans). */
    @Volatile var current: DiagnosticLog? = null
    /** User Mode: the in-progress copy hides names and addresses, like the problem-scan logs (audit A16). */
    @Volatile var redactProgress = true
    /** Kept in every mode, User Mode included (owner, Dec 14): crash/hang logs must be exportable. */
    private fun scanText(max: Int) = current?.text()?.takeLast(max).orEmpty()
    private val crumbs = ArrayDeque<String>()
    private val stamp get() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    fun install(ctx: Context) {
        val d = File(ctx.filesDir, "crash_logs").apply { mkdirs() }
        dir = d
        app = ctx.applicationContext
        ScanHistory.markLeftovers(ctx)
        runCatching { saveExitTraces(ctx, d) }
        // A training_pass_native.txt still here at start (and not just written by another process of the app) is from a
        // process that died inside an ML Kit barcode read: kept under a dated name (the next read would overwrite it and
        // the next finished Training Pass delete it: Developer Mode audit, Dec 23). Newest 5.
        runCatching {
            val f = File(d, "training_pass_native.txt")
            if (f.exists() && System.currentTimeMillis() - f.lastModified() > 5_000) {
                f.renameTo(File(d, "native-read-died-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(f.lastModified())) + ".txt"))
                d.listFiles { x -> x.name.startsWith("native-read-died-") }?.sortedByDescending { it.name }?.drop(5)?.forEach { it.delete() }
            }
        }
        runCatching { startHaltWatcher(ctx.applicationContext, d) }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
                val scan = scanText(120_000)
                File(d, "crash-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt").writeText(
                    "CRASH $stamp on thread ${t.name}\n${header(ctx)}\n${runCatching { memory() }.getOrDefault("")}\n\n$sw\nRecent app events:\n${crumbsText()}\n\nScan log at the crash (end):\n$scan\n",
                )
                // Keep the newest few.
                d.listFiles { f -> f.name.startsWith("crash-") }?.sortedByDescending { it.name }?.drop(5)?.forEach { it.delete() }
            }
            previous?.uncaughtException(t, e)
        }
    }

    @Volatile private var watcherOn = false
    private val watcherLink = object : android.content.ServiceConnection {
        override fun onServiceConnected(n: android.content.ComponentName?, b: android.os.IBinder?) {}
        override fun onServiceDisconnected(n: android.content.ComponentName?) {}
    }

    /** Halt Watcher (see [WatchService]) + the heartbeat it reads: what the app was doing, saved every 2 s while a native
     *  call runs or the camera is open, else every 15 s. */
    private fun startHaltWatcher(ctx: Context, d: File) {
        followScreens(ctx)
        startSigns(d)   // before the bind: a bind that fails must not cost the heartbeat
        if (watcherOn) return
        watcherOn = ctx.bindService(
            android.content.Intent(ctx, WatchService::class.java).setData(android.net.Uri.parse("labelrescue://watch/" + android.os.Process.myPid())).putExtra(WatchService.KEY_PID, android.os.Process.myPid()).putExtra(WatchService.KEY_DIR, d.path),
            watcherLink, Context.BIND_AUTO_CREATE,
        )
        if (!watcherOn) note("Halt Watcher could not be started (tried again at the next start of the app's screen)")
    }

    private var signsOn = false
    private fun startSigns(d: File) {
        if (signsOn) return
        signsOn = true
        Thread({
            var last = 0L
            while (true) {
                runCatching {
                    val native = NativeWatch.snapshot()
                    val busy = "  running " in native || com.labelrescue.app.CameraHold.openSince > 0
                    val now = System.currentTimeMillis()
                    if (busy || now - last >= 15_000) {
                        last = now
                        val tmp = File(d, WatchService.HEARTBEAT + ".tmp")
                        tmp.writeText("heartbeat $stamp · camera ${if (com.labelrescue.app.CameraHold.openSince > 0) "open" else "closed"}\n${memory()}\n$native\n\nRecent app events:\n${crumbsText()}\n")
                        tmp.renameTo(File(d, WatchService.HEARTBEAT))
                    }
                }
                try { Thread.sleep(2000) } catch (e: InterruptedException) { return@Thread }
            }
        }, "heartbeat").apply { isDaemon = true; start() }
        // The plain sign of life, from a thread that does nothing else (the heartbeat above can wait on a native snapshot).
        Thread({
            while (true) {
                if (screenShowing) signOfLife()
                try { Thread.sleep(2000) } catch (e: InterruptedException) { return@Thread }
            }
        }, "sign-of-life").apply { isDaemon = true; start() }
    }

    @Volatile private var screenShowing = false
    private var signs = 0L
    private val signLock = Any()

    private var shown = 0
    private var following = false

    /** Counts the app's own screens (all of them, not only the main one) as they come up and go away. The Halt Watcher is told
     *  at once, before Android may freeze the app in the background. */
    private fun followScreens(ctx: Context) {
        if (following) return
        val a = ctx.applicationContext as? android.app.Application ?: return
        following = true
        a.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: android.app.Activity) { shown++; tell() }
            override fun onActivityStopped(activity: android.app.Activity) { if (shown > 0) shown--; tell() }
            private fun tell() { screenShowing = shown > 0; signOfLife() }
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {}
            override fun onActivityResumed(activity: android.app.Activity) {}
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, out: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        })
    }

    private fun signOfLife() = synchronized(signLock) {
        val d = dir ?: return@synchronized
        val written = runCatching {
            val tmp = File(d, WatchService.ALIVE + ".tmp")
            tmp.writeText("${android.os.Process.myPid()} ${++signs} ${if (screenShowing) WatchService.SHOWING else "hidden"}")
            tmp.renameTo(File(d, WatchService.ALIVE))
        }.getOrDefault(false)
        // Storage full: an old "showing" left behind would look like a halted app. No file = the watcher does nothing.
        if (!written) runCatching { File(d, WatchService.ALIVE).delete() }
    }

    /** An error the app caught and survived (the scan failed): recorded like a crash. */
    fun caught(ctx: Context, e: Throwable) {
        val d = dir ?: return
        runCatching {
            val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
            File(d, "crash-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-caught.txt").writeText(
                "ERROR (caught, the scan failed) $stamp\n${header(ctx)}\n${runCatching { memory() }.getOrDefault("")}\n\n$sw\nRecent app events:\n${crumbsText()}\n\nScan log (end):\n${scanText(120_000)}\n",
            )
        }
    }

    /** A short app event (screen, scan start/end) for context in a crash report. */
    fun note(s: String) { synchronized(crumbs) { crumbs.addLast("$stamp $s"); while (crumbs.size > 60) crumbs.removeFirst() } }

    private fun crumbsText() = synchronized(crumbs) { crumbs.joinToString("\n") }
    /** The recent app events (last 60), for the scan history. */
    fun events() = crumbsText()

    /** Saves the running scan's log (called every couple of seconds during a scan). */
    fun saveProgress() {
        val d = dir ?: return
        val log = current ?: return
        runCatching { File(d, "scan_in_progress.txt").writeText("SCAN IN PROGRESS, saved $stamp\n${memory()}\n${NativeWatch.snapshot()}\nRecent app events:\n${crumbsText()}\n\n" + log.text(redactProgress).takeLast(200_000)) }
    }

    @Volatile private var passNativeAt = 0L
    /** A background Training Pass is about to call ML Kit's barcode reader: what is in flight, at most every 300 ms
     *  (crash_logs/training_pass_native.txt, exported; removed when the pass ends). After a native crash it names the call. */
    fun passNative(scan: String) {
        val d = dir ?: return
        val now = System.currentTimeMillis()
        if (now - passNativeAt < 300) return
        passNativeAt = now
        runCatching { File(d, "training_pass_native.txt").writeText("ML Kit barcode read in flight (scan / pass: $scan), saved $stamp\n${memory()}\n${NativeWatch.snapshot()}\n") }
    }
    fun passEnded() { dir?.let { File(it, "training_pass_native.txt").delete() } }

    /**
     * The in-progress file, shortened: its header (memory, native calls, events) and the scan
     * log's last lines without the per-character and label-text dumps.
     */
    private fun shortScan(text: String): String {
        val head = text.substringBefore("\n\n", text)
        val log = text.substringAfter("\n\n", "")
        return head + "\n\nLast lines of the scan log:\n" + importantLines(log).takeLast(40).joinToString("\n")
    }

    /** Scan log lines worth reading in a bug report (no OCR character dumps, no label text). */
    private fun importantLines(log: String): List<String> {
        var inLabelText = false
        return log.lines().filter { l ->
            if (l.endsWith("label text:")) { inLabelText = true; return@filter false }
            if (inLabelText) { if (l.startsWith("[")) inLabelText = false else return@filter false }
            val body = l.substringAfter("] ", l).trimStart()
            !(body.contains("  chars ") || body.startsWith("chars ") || body.contains("  line \"") || body.contains("OCR ML Kit") && body.contains(" lines,"))
        }
    }

    /** This process's own Android log (LiteRT and ML Kit write their warnings there). */
    private fun logcat(): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-t", "60", "--pid=${android.os.Process.myPid()}", "*:W").redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { it.readText() }.also { p.waitFor() }.takeLast(12_000).ifBlank { "(none)" }
    }.getOrElse { "(unavailable: ${it.message})" }

    /** Java heap and native memory (LiteRT, ML Kit and image buffers live in native memory). */
    fun memory(): String {
        val rt = Runtime.getRuntime()
        return "memory: Java ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576} of ${rt.maxMemory() / 1_048_576} MB, native ${android.os.Debug.getNativeHeapAllocatedSize() / 1_048_576} MB" +
            (app?.let { ", " + com.labelrescue.app.pipeline.DeviceState.battery(it) } ?: "")
    }

    /** The scan finished normally: its in-progress log is no longer a crash clue. */
    fun scanEnded() { current = null; dir?.let { File(it, "scan_in_progress.txt").delete() } }

    fun header(ctx: Context): String {
        val v = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
        val rt = Runtime.getRuntime()
        return "app $v · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
            "memory used ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576} of ${rt.maxMemory() / 1_048_576} MB"
    }

    /** Everything for a bug report, newest first, at most [limit] characters. */
    fun report(ctx: Context, lastScanLog: String?, limit: Int = 60_000): String {
        val d = dir ?: File(ctx.filesDir, "crash_logs")
        val sb = StringBuilder()
        sb.append("Label Rescue bug report, $stamp\n${header(ctx)}\n\n")
        sb.append("=== Why the app last stopped (Android's record) ===\n").append(exitReasons(ctx)).append('\n')
        val crashes = d.listFiles { f -> f.name.startsWith("crash-") }?.sortedByDescending { it.name }.orEmpty()
        sb.append("=== Crashes in the app's code: ${crashes.size} ===\n")
        for (f in crashes.take(2)) sb.append("--- ${f.name}\n").append(f.readText().take(15_000)).append('\n')
        val halts = d.listFiles { f -> f.name.startsWith("halted-") }?.sortedByDescending { it.name }.orEmpty()
        sb.append("=== App halted from outside (Halt Watcher closed it): ${halts.size} ===\n")
        for (f in halts.take(2)) sb.append("--- ${f.name}\n").append(f.readText().take(6_000)).append('\n')
        File(d, "scan_in_progress.txt").takeIf { it.exists() }?.let {
            sb.append("=== A scan that never finished (the app stopped during it) ===\n").append(shortScan(it.readText())).append('\n')
        }
        sb.append("=== Last ${ScanHistory.KEEP} problem scans (full logs in the export's crash_logs/scans/, or scan_logs/ in Developer Mode) ===\n").append(ScanHistory.summary(ctx)).append("\n\n")
        sb.append("=== Recent app events ===\n").append(crumbsText().lines().takeLast(25).joinToString("\n")).append("\n").append(memory()).append("\n\n")
        sb.append("=== Warnings and errors in Android's log since the app started ===\n").append(logcat()).append("\n\n")
        com.labelrescue.app.WebTestLog.text(ctx).takeIf { it.isNotBlank() }?.let {
            sb.append("=== In-app browser test (last 60 lines) ===\n").append(it.lines().takeLast(61).joinToString("\n")).append('\n')
        }
        lastScanLog?.let { sb.append("=== Last finished scan (summary) ===\n").append(importantLines(it).takeLast(40).joinToString("\n")).append('\n') }
        return if (sb.length > limit) sb.substring(0, limit) + "\n[cut at $limit characters]" else sb.toString()
    }

    /**
     * Android's own record of every freeze (ANR) and native crash, saved whole into crash_logs/ at app start
     * (Dec 22: a freeze's record in the bug report was only its first 12,000 characters, all of it system queue
     * lines, none of the app's threads; and only the newest 5 stops were looked at). One file per record
     * (freeze-<time>.txt = every thread's stack, native-crash-<time>.txt = the decoded crash record); a record
     * already saved or already exported is not saved again.
     */
    private fun saveExitTraces(ctx: Context, d: File) {
        if (Build.VERSION.SDK_INT < 30) return
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return
        val prefs = ctx.getSharedPreferences("crash_log", Context.MODE_PRIVATE)
        val done = prefs.getStringSet("exit_saved", emptySet()).orEmpty().toMutableSet()
        val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        var changed = false
        for (x in runCatching { am.getHistoricalProcessExitReasons(ctx.packageName, 0, 0) }.getOrNull().orEmpty()) {
            val kind = when (x.reason) { ApplicationExitInfo.REASON_ANR -> "freeze"; ApplicationExitInfo.REASON_CRASH_NATIVE -> "native-crash"; else -> continue }
            val key = "$kind-${x.timestamp}"
            if (key in done) continue
            val body = runCatching {
                if (x.reason == ApplicationExitInfo.REASON_ANR) x.traceInputStream?.bufferedReader()?.use { r -> CharArray(3_000_000).let { buf -> var n = 0; while (n < buf.size) { val k = r.read(buf, n, buf.size - n); if (k < 0) break; n += k }; String(buf, 0, n) } }
                else x.traceInputStream?.use { it.readBytes() }?.let { b -> runCatching { com.labelrescue.core.diag.Tombstone.decode(b) }.getOrElse { "(couldn't decode the crash record: ${it.message})" } }
            }.getOrNull() ?: continue
            File(d, "$kind-${fmt.format(Date(x.timestamp))}.txt").writeText(
                "${if (kind == "freeze") "FREEZE (ANR)" else "NATIVE CRASH"} ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(x.timestamp))} · process ${x.processName}\n" +
                    "${x.description ?: ""}\n${header(ctx)}\n\n" + (if (kind == "freeze") "=== The app's main thread ===\n${mainThread(body)}\n\n=== Whole record ===\n" else "") + body + "\n")
            done += key; changed = true
        }
        if (changed) prefs.edit().putStringSet("exit_saved", done.toList().takeLast(64).toSet()).apply()
    }

    /** The main thread's block of an ANR record (from its `"main"` line to the next blank line); empty when not found. */
    internal fun mainThread(trace: String): String {
        val i = trace.indexOf("\n\"main\" ").takeIf { it >= 0 } ?: return "(not in the record)"
        val end = trace.indexOf("\n\n", i + 1).let { if (it < 0) trace.length else it }
        return trace.substring(i + 1, end).take(8_000)
    }

    private fun exitReasons(ctx: Context): String {
        if (Build.VERSION.SDK_INT < 30) return "(needs Android 11+)\n"
        val am = ctx.getSystemService(ActivityManager::class.java) ?: return "(unavailable)\n"
        val list = runCatching { am.getHistoricalProcessExitReasons(ctx.packageName, 0, 30) }.getOrNull().orEmpty()
        if (list.isEmpty()) return "(none recorded)\n"
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        var detailed = false
        return list.joinToString("\n") { x ->
            val reason = when (x.reason) {
                ApplicationExitInfo.REASON_CRASH -> "crash (app code)"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE CRASH (camera, ML Kit, LiteRT...)"
                ApplicationExitInfo.REASON_ANR -> "ANR (app froze)"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "killed: low memory"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "killed: too much CPU/memory"
                ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by the user"
                ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
                ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
                ApplicationExitInfo.REASON_EXIT_SELF -> "app exited itself"
                ApplicationExitInfo.REASON_OTHER -> "other"
                else -> "reason ${x.reason}"
            }
            val trace = when (x.reason) {
                // Native crash records are binary (protobuf): decoded into readable lines.
                ApplicationExitInfo.REASON_CRASH_NATIVE -> if (detailed) "" else runCatching { x.traceInputStream?.use { it.readBytes() } }.getOrNull()?.let { b ->
                    runCatching { com.labelrescue.core.diag.Tombstone.decode(b) }.getOrElse { "(couldn't decode the crash record: ${it.message})" }.take(15_000)
                }?.let { detailed = true; "\n  crash record (process ${x.processName}):\n$it" } ?: ""
                ApplicationExitInfo.REASON_ANR -> if (detailed) "" else runCatching { detailed = true; x.traceInputStream?.bufferedReader()?.use { it.readText().take(3_000_000) } }.getOrNull()?.let { "\n  main thread at the freeze (whole record: crash_logs/freeze-*.txt):\n${mainThread(it)}" } ?: ""
                else -> ""
            }
            "${fmt.format(Date(x.timestamp))}: $reason · ${x.description ?: ""} · status ${x.status} · memory ${x.pss / 1024} MB$trace"
        } + "\n"
    }

    fun clear(ctx: Context) { ScanHistory.clear(ctx); File(ctx.filesDir, "crash_logs").listFiles()?.forEach { if (it.isFile) it.delete() } }

    /** Every crash/hang file for the export: crash-*.txt, an unfinished scan, the last scans. */
    fun files(ctx: Context): List<Pair<String, File>> {
        val d = dir ?: File(ctx.filesDir, "crash_logs")
        val dev = ScanHistory.devFiles(ctx)
        val devNames = dev.mapTo(HashSet()) { it.name }
        // A Developer Mode problem scan is kept in both folders; export it once, as the full unredacted
        // scan_logs/ copy (it starts with the same PROBLEMS line). A successful export then wipes both.
        return d.listFiles()?.filter { it.isFile }.orEmpty().map { "crash_logs/${it.name}" to it } +
            ScanHistory.files(ctx).filter { it.name !in devNames }.map { "crash_logs/scans/${it.name}" to it } +
            dev.map { "scan_logs/${it.name}" to it }
    }
}
