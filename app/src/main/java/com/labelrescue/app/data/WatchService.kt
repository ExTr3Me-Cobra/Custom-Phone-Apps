package com.labelrescue.app.data

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Halt Watcher (owner's freeze, Dec 22): the whole app process was halted from outside (every thread in a stop-signal
 * state), so Android waited on it for minutes and the app itself could write nothing. This small service runs in its own
 * process, looks at the app's state once a second, and when the app has been halted for [HALT_S] seconds in a row it
 * writes crash_logs/halted-<time>.txt (thread states + the app's last heartbeat: what was running) and closes the app,
 * so it restarts in seconds and the next export names what was in flight. A halt by a debugger (tracing stop) is left alone.
 */
class WatchService : Service() {
    @Volatile private var pid = 0
    private var dir: File? = null
    private var thread: Thread? = null

    override fun onBind(intent: Intent?): IBinder {
        // The app's process id travels in the intent's address as well: extras are not promised to arrive at onBind.
        pid = intent?.getIntExtra(KEY_PID, 0)?.takeIf { it > 0 } ?: intent?.data?.lastPathSegment?.toIntOrNull() ?: 0
        dir = intent?.getStringExtra(KEY_DIR)?.let { File(it) } ?: File(filesDir, "crash_logs")
        say("bound: app process $pid" + if (pid <= 0) " (NO process id arrived: not watching)" else "")
        if (thread?.isAlive != true && pid > 0) thread = Thread({ watch() }, "halt-watcher").apply { isDaemon = true; start() }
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

    private fun watch() {
        var halted = 0; var stopped = 0; var detail = 0
        var last: Char? = '?'; var looks = 0
        val first = state(File("/proc/$pid/stat"))
        say("watching process $pid (first state: ${first ?: "CANNOT BE READ: the watcher cannot see the app's state on this phone"})")
        var woke = System.currentTimeMillis()
        while (File("/proc/$pid").exists()) {
            val st = state(File("/proc/$pid/stat"))
            // T = halted (stop signal); t = tracing stop (a crash dump being taken, or a debugger): given far longer.
            halted = if (st == 'T') halted + 1 else 0
            val isStopped = st == 'T' || st == 't'
            stopped = if (isStopped) stopped + 1 else 0
            if (isStopped != (last == 'T' || last == 't') || (st == null) != (last == null)) { say("app state now ${st ?: "cannot be read"}"); detail = 30 }
            else if (detail > 0) { detail--; say("  state ${st ?: "cannot be read"}") }
            last = st
            if (++looks % 600 == 0) say("still watching (state ${st ?: "cannot be read"})")
            if (halted >= HALT_S || stopped >= TRACED_S) {
                say("app stopped for $stopped s (state $st): writing the record and closing it")
                runCatching { record() }.onFailure { say("record failed: ${it.javaClass.simpleName}: ${it.message}") }
                android.os.Process.killProcess(pid)
                say("closed")
                return
            }
            try { Thread.sleep(1000) } catch (e: InterruptedException) { return }
            // Was the watcher itself held (the whole app's processes stopped together)? Then no look happened meanwhile.
            val now = System.currentTimeMillis()
            if (now - woke > 5_000) say("the watcher itself did not run for ${(now - woke) / 1000} s")
            woke = now
        }
        say("process $pid is gone: watcher ends")
    }

    private fun record() {
        val d = dir ?: return
        val threads = File("/proc/$pid/task").listFiles().orEmpty().mapNotNull { t ->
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
            "APP HALTED FROM OUTSIDE " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now) + " · process $pid\n" +
                "Every look for $HALT_S s found the app stopped (state T); the watcher closed it.\n" +
                "Threads: ${threads.size} ($byState)\nThread names: $names\n\n=== The app's last heartbeat ===\n$beat\n",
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
    }
}
