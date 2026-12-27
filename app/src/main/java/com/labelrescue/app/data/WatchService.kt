package com.labelrescue.app.data

import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.labelrescue.core.diag.HaltJudge
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Halt Watcher (owner's freeze, Dec 22): the whole app process was halted from outside (every thread in a stop-signal
 * state), so Android waited on it for minutes and the app itself could write nothing. This small service runs in its own
 * process and looks at the app once a second: at its signs of life (Dec 27: the owner's phone hides the app's state from this
 * process, which is why the watcher never acted; see [HaltJudge]) and, where a phone shows it, at its state. When the app is halted it
 * writes crash_logs/halted-<time>.txt (thread states + the app's last heartbeat: what was running) and closes the app,
 * so the owner can open it again at once instead of waiting minutes, and the next export names what was in flight. A halt by a debugger (tracing stop) is left alone.
 */
class WatchService : Service() {
    @Volatile private var pid = 0
    private var dir: File? = null

    override fun onBind(intent: Intent?): IBinder {
        // The app's process id travels in the intent's address as well: extras are not promised to arrive at onBind.
        pid = intent?.getIntExtra(KEY_PID, 0)?.takeIf { it > 0 } ?: intent?.data?.lastPathSegment?.toIntOrNull() ?: 0
        dir = intent?.getStringExtra(KEY_DIR)?.let { File(it) } ?: File(filesDir, "crash_logs")
        say("bound: app process $pid" + if (pid <= 0) " (NO process id arrived: not watching)" else "")
        // A new app process gets a new watch at once: the old one sees that the process id has changed and ends.
        val p = pid
        if (p > 0) Thread({ watch(p) }, "halt-watcher").apply { isDaemon = true; start() }
        return Binder()
    }

    /** The watcher's own diary (crash_logs/watcher.txt, exported): the Dec 24 freeze lasted 47 s and the watcher wrote
     *  nothing, so nobody could tell whether it ran, what state it saw, or why it did not act. */
    private fun say(what: String) {
        val d = dir ?: return
        runCatching {
            d.mkdirs()
            val f = File(d, WATCHER)
            if (f.length() > 40_000) f.writeText(f.readLines().takeLast(150).joinToString("\n") + "\n")
            f.appendText(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + " " + what + "\n")
        }
    }

    /** Is the process gone? Signal 0 asks the kernel without touching it (/proc hides the app from this process on the owner's phone). */
    private fun gone(p: Int): Boolean = try { Os.kill(p, 0); false } catch (e: ErrnoException) { e.errno == OsConstants.ESRCH }

    /** The app's last sign of life ([ALIVE]: "pid count screen"), null when there is none from this process. */
    private fun alive(p: Int): List<String>? =
        runCatching { File(dir, ALIVE).readText().trim().split(" ") }.getOrNull()?.takeIf { it.size == 3 && it[0] == "$p" }

    private fun watch(p: Int) {
        var halted = 0; var stopped = 0
        var looks = 0; var seen = false; var quietSaid = false
        val judge = HaltJudge()
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0   // a breakpoint looks like a halt
        val first = state(File("/proc/$p/stat"))
        say("watching process $p by its signs of life" + if (first != null) " and its state ($first)" else " (its state is hidden on this phone)")
        while (pid == p && !gone(p)) {
            val st = state(File("/proc/$p/stat"))
            // T = halted (stop signal); t = tracing stop (a crash dump being taken, or a debugger): given far longer.
            halted = if (st == 'T') halted + 1 else 0
            stopped = if (st == 'T' || st == 't') stopped + 1 else 0
            val a = alive(p)
            val showing = a?.get(2) == SHOWING
            // Both threads' signs count: only a process that is stopped as a whole goes quiet on both.
            val quiet = judge.look(SystemClock.uptimeMillis(), a?.get(1) to File(dir, HEARTBEAT).lastModified(), showing)
            if (!seen && a != null) { seen = true; say("first sign of life") }
            if (showing && judge.silentMs >= 10_000 && !quietSaid) { quietSaid = true; say("no sign of life for ${judge.silentMs / 1000} s, screen showing") }
            else if (quietSaid && judge.silentMs < 5_000) { quietSaid = false; say("signs of life are back") }
            if (++looks % 600 == 0) say("still watching (last sign of life ${judge.silentMs / 1000} s ago, screen ${if (showing) "showing" else "not showing"})")
            if (!debuggable && (quiet || halted >= HALT_S || stopped >= TRACED_S)) {
                val why = if (quiet) "no sign of life for ${judge.silentMs / 1000} s with its screen showing" else "stopped for $stopped s (state $st)"
                say("app halted: $why: writing the record and closing it")
                runCatching { record(p, why) }.onFailure { say("record failed: ${it.javaClass.simpleName}: ${it.message}") }
                android.os.Process.killProcess(p)
                runCatching { Thread.sleep(2000) }
                say(if (gone(p)) "closed" else "still there 2 s after closing it")
                return
            }
            try { Thread.sleep(1000) } catch (e: InterruptedException) { return }
        }
        say("process $p is gone: watcher ends")
    }

    private fun record(p: Int, why: String) {
        val d = dir ?: return
        val threads = File("/proc/$p/task").listFiles().orEmpty().mapNotNull { t ->
            val st = state(File(t, "stat")) ?: return@mapNotNull null
            val name = runCatching { File(t, "comm").readText().trim() }.getOrDefault("?")
            st to name
        }
        val byState = threads.groupBy { it.first }.entries.joinToString(", ") { "${it.value.size} in state ${it.key}" }
        val names = threads.groupBy { it.second.trimEnd { c -> c.isDigit() || c == '-' } }.entries.sortedByDescending { it.value.size }
            .joinToString(", ") { "${it.key} x${it.value.size}" }
        val beat = runCatching { File(d, HEARTBEAT).readText() }.getOrDefault("(no heartbeat file)")
        val now = Date()
        File(d, "halted-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(now) + ".txt").writeText(
            "APP HALTED FROM OUTSIDE " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now) + " · process $p\n" +
                "Why: $why; the watcher closed it.\n" +
                (if (threads.isEmpty()) "Threads: hidden on this phone\n" else "Threads: ${threads.size} ($byState)\nThread names: $names\n") + "\n=== The app's last heartbeat ===\n$beat\n",
        )
        d.listFiles { f -> f.name.startsWith("halted-") }?.sortedByDescending { it.name }?.drop(5)?.forEach { it.delete() }
    }

    /** The state letter of a /proc stat file (after the name in brackets); null when it cannot be read. */
    private fun state(f: File): Char? = runCatching { val s = f.readText(); s[s.lastIndexOf(')') + 2] }.getOrNull()

    companion object {
        const val KEY_PID = "pid"; const val KEY_DIR = "dir"
        const val HALT_S = 6
        const val TRACED_S = 20
        const val WATCHER = "watcher.txt"
        const val HEARTBEAT = "heartbeat.txt"
        const val ALIVE = "alive.txt"
        const val SHOWING = "showing"
    }
}
