package com.rammonitor.app.daemon

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import kotlin.system.exitProcess

/**
 * The background helper. It is started once through wireless debugging and then keeps running
 * with "shell" rights (the same rights a computer gets over ADB) until the phone restarts, even
 * when Wi-Fi and wireless debugging are off.
 *
 * It only listens on the phone itself (127.0.0.1) and only runs commands that come with the
 * app's secret token.
 */
object Daemon {
    private const val PKG = "com.rammonitor.app"
    const val VERSION = 2
    const val FROZEN_FILE = "/data/local/tmp/ramd_frozen"

    @JvmStatic
    fun main(args: Array<String>) {
        val token = System.getenv("RAMD_TOKEN") ?: run { System.err.println("ramd: no token"); exitProcess(1) }
        val port = System.getenv("RAMD_PORT")?.toIntOrNull() ?: run { System.err.println("ramd: no port"); exitProcess(1) }
        val server = try {
            ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
        } catch (e: Exception) {
            System.err.println("ramd: cannot listen on $port: $e")
            exitProcess(2)
        }
        System.err.println("ramd: listening on $port")
        leaveAdbGroup()
        // Once the app is uninstalled: unfreeze everything it froze, then stop.
        Thread {
            var misses = 0
            while (true) {
                Thread.sleep(2 * 60 * 1000L)
                val out = try { run("pm path $PKG") } catch (e: Exception) { "package:" }
                misses = if (out.contains("package:")) 0 else misses + 1
                if (misses >= 3) {
                    try { unfreezeAll() } catch (e: Throwable) { }
                    exitProcess(0)
                }
            }
        }.apply { isDaemon = true }.start()

        while (true) {
            val s = try { server.accept() } catch (e: Exception) { continue }
            Thread { try { handle(s, token) } catch (e: Throwable) { } finally { try { s.close() } catch (e: Exception) { } } }.start()
        }
    }

    /**
     * Android stops everything in the debugging service's process group when that service is
     * restarted, which can happen when Wi-Fi drops or wireless debugging switches off. Moving to
     * the top-level group keeps the helper alive through that.
     */
    private fun leaveAdbGroup() {
        val pid = try { java.io.File("/proc/self").canonicalFile.name.toInt() } catch (e: Exception) { return }
        for (dir in listOf("/acct", "/dev/cg2_bpf", "/sys/fs/cgroup", "/dev/memcg/apps")) {
            try {
                java.io.File(dir, "cgroup.procs").appendText("$pid\n")
                System.err.println("ramd: moved to $dir")
                return
            } catch (e: Exception) {
            }
        }
        System.err.println("ramd: could not leave the debugging group")
    }

    /** The safety net: the app keeps a list of what it froze in [FROZEN_FILE], one "user package" per line. */
    private fun unfreezeAll() {
        val f = java.io.File(FROZEN_FILE)
        if (!f.exists()) return
        for (line in f.readLines()) {
            val parts = line.trim().split(" ")
            if (parts.size != 2 || parts[0].toIntOrNull() == null || !parts[1].matches(Regex("[A-Za-z0-9_.]+"))) continue
            run("pm enable --user ${parts[0]} ${parts[1]}")
        }
        f.delete()
    }

    private fun handle(s: Socket, token: String) {
        s.soTimeout = 5000
        val input = DataInputStream(s.getInputStream())
        val got = input.readUTF()
        val cmd = input.readUTF()
        if (!MessageDigest.isEqual(got.toByteArray(), token.toByteArray())) return
        if (cmd == "__exit__") exitProcess(0)
        if (cmd == "__version__") { s.getOutputStream().write("ramd $VERSION".toByteArray()); return }
        s.soTimeout = 0
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        try {
            p.outputStream.close()
            val out = s.getOutputStream()
            val buf = ByteArray(16384)
            val pin = p.inputStream
            while (true) {
                val n = pin.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.flush()
        } finally {
            p.destroy()
        }
    }

    private fun run(cmd: String): String {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        return text
    }
}
