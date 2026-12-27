package com.rammonitor.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import com.rammonitor.app.adb.AdbManager
import com.rammonitor.app.data.keyPkg
import com.rammonitor.app.data.keyUser
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Runs commands with "shell" rights through the background helper (see daemon/Daemon.kt), and
 * (re)starts that helper over wireless debugging when it is not running.
 */
object Shell {
    /** True while the helper answers. Screens watch this. */
    val connected = MutableStateFlow(false)
    /** Last thing that happened while connecting, shown on the Setup screen. */
    val status = MutableStateFlow("")

    /** Runs a command. Returns null when the helper is not running. */
    fun exec(ctx: Context, cmd: String, timeoutMs: Int = 60000): String? {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", Prefs.DAEMON_PORT), 1500)
                s.soTimeout = timeoutMs
                val out = DataOutputStream(s.getOutputStream())
                out.writeUTF(Prefs.token(ctx))
                out.writeUTF(cmd)
                out.flush()
                s.getInputStream().readBytes().toString(Charsets.UTF_8)
            }
        } catch (e: Exception) {
            null
        }
    }

    fun alive(ctx: Context): Boolean {
        val ok = exec(ctx, "echo ramd-ok", 4000)?.contains("ramd-ok") == true
        connected.value = ok
        return ok
    }

    fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.any {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    fun canWriteSecure(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun wirelessDebuggingOn(ctx: Context) =
        Settings.Global.getInt(ctx.contentResolver, "adb_wifi_enabled", 0) == 1

    /**
     * Makes sure the helper is running. If it is not, connects to wireless debugging (turning it
     * on first when the app is allowed to) and starts the helper. Returns true when it runs.
     */
    @Synchronized
    fun ensure(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (alive(app) && helperCurrent(app)) return true      // an older helper is replaced below
        if (!onWifi(app)) {
            status.value = "Not on Wi-Fi. Wireless debugging only works on Wi-Fi."
            return false
        }
        if (!wirelessDebuggingOn(app)) {
            if (canWriteSecure(app)) {
                try {
                    Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 1)
                    Thread.sleep(2500)
                } catch (e: Exception) {
                }
            }
            if (!wirelessDebuggingOn(app)) {
                status.value = "Wireless debugging is off. Turn it on in Developer options."
                return false
            }
        }
        val adb = AdbManager.get(app)
        try {
            status.value = "Connecting to wireless debugging…"
            if (!adb.isConnected) {
                try { adb.disconnect() } catch (e: Exception) { }
                adb.connectTls(app, 12000)
            }
            if (!adb.isConnected) {
                status.value = "Could not connect. Pair first (step 2)."
                return false
            }
            Prefs.setPaired(app, true)
            status.value = "Starting the background helper…"
            val apk = app.applicationInfo.sourceDir
            // Stop an older helper first. (It is found by its short name "ramd". Searching by the
            // long class name would also match, and kill, the very command that starts the new one.)
            exec(app, "__exit__", 2000)
            val log = "/data/local/tmp/ramd.log"
            val start = "pkill -x ramd; sleep 0.5; " +
                "export CLASSPATH='$apk'; export RAMD_TOKEN=${Prefs.token(app)}; export RAMD_PORT=${Prefs.DAEMON_PORT}; " +
                "S=; command -v setsid >/dev/null 2>&1 && S=setsid; " +
                "\$S app_process /system/bin --nice-name=ramd com.rammonitor.app.daemon.Daemon </dev/null >$log 2>&1 & " +
                "sleep 1; echo started"
            adb.shell(start, 8000)
            var ok = false
            for (i in 0 until 16) {
                if (alive(app)) { ok = true; break }
                Thread.sleep(500)
            }
            if (!ok) {
                // Show what the helper itself said, so the cause is visible.
                val why = try { adb.shell("tail -n 6 $log; echo; ps -A | grep -c ramd", 5000).trim().takeLast(400) } catch (e: Throwable) { "" }
                status.value = "The helper did not start." + if (why.isNotEmpty()) "\n$why" else ""
                return false
            }
            grantSelf(app)
            status.value = "Connected."
            return true
        } catch (e: Throwable) {
            val msg = e.message ?: e.javaClass.simpleName
            status.value = if (e is io.github.muntashirakon.adb.AdbPairingRequiredException || !Prefs.paired(app))
                "Not paired yet. Do step 2." else "Could not connect: $msg"
            return false
        } finally {
            try { adb.disconnect() } catch (e: Exception) { }
        }
    }

    /** One-time rights the app gives itself once it has shell access. */
    private fun grantSelf(ctx: Context) {
        val p = ctx.packageName
        exec(
            ctx,
            "pm grant $p android.permission.WRITE_SECURE_SETTINGS; " +   // lets the app turn wireless debugging back on after a restart
                "pm grant $p android.permission.PACKAGE_USAGE_STATS; " + // when each app was last on screen (for auto kill)
                "appops set $p GET_USAGE_STATS allow; " +
                "cmd deviceidle whitelist +$p; " +                       // don't let battery saving stop the monitor
                "settings put global adb_allowed_connection_time 0",     // keep the pairing from expiring after 7 days
            15000
        )
    }

    /** Pairs with the phone's wireless debugging. Returns null on success, else what went wrong. */
    fun pair(ctx: Context, host: String, port: Int, code: String): String? {
        return try {
            AdbManager.get(ctx).pair(host, port, code.trim())
            Prefs.setPaired(ctx, true)
            null
        } catch (e: Throwable) {
            e.message ?: e.javaClass.simpleName
        }
    }

    /**
     * Soft clear: asks Android to drop the app's idle background processes, as it does by itself
     * when memory is short. The app keeps its notifications and alarms. Android leaves the app
     * alone while it is on screen or busy (music, a call).
     */
    fun softClear(ctx: Context, pkg: String, user: Int): Boolean =
        exec(ctx, "am kill --user $user $pkg", 15000) != null

    /** Names of all running processes (a quick look, unlike the full memory report). */
    fun processNames(ctx: Context): Set<String>? =
        exec(ctx, "ps -A -o NAME", 15000)?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()

    fun isRunning(names: Set<String>, pkg: String) = names.any { it == pkg || it.startsWith("$pkg:") }

    /** False when the running helper is from an older version of the app (it lacks the freeze safety net). */
    fun helperCurrent(ctx: Context): Boolean =
        exec(ctx, "__version__", 4000)?.trim() == "ramd ${com.rammonitor.app.daemon.Daemon.VERSION}"

    /** Writes the list of frozen apps where the helper can read it after the app is uninstalled. */
    private fun syncFrozen(ctx: Context) {
        val lines = Prefs.frozen(ctx).joinToString("\\n") { "${keyUser(it)} ${keyPkg(it)}" }
        val f = com.rammonitor.app.daemon.Daemon.FROZEN_FILE
        exec(ctx, if (lines.isEmpty()) "rm -f $f" else "printf '$lines\\n' > $f", 8000)
    }

    /**
     * Freeze: switches an app off completely until it is unfrozen. Nothing can start it.
     * System apps are refused. Returns null on success, else why not.
     */
    fun freeze(ctx: Context, key: String, allowSystem: Boolean = false): String? {
        val pkg = keyPkg(key)
        val info = try { ctx.packageManager.getApplicationInfo(pkg, 0) } catch (e: Exception) { return "App not found." }
        if ((info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) {
            // Only the hand-checked extras of the safe preset, and only while the phone isn't relying on them.
            if (!allowSystem || keyUser(key) != 0 || !SystemPreset.mayFreeze(ctx, pkg)) return "System apps can't be frozen."
        }
        if (pkg == ctx.packageName) return "That's this app."
        if (!alive(ctx)) return "Not connected. Open Setup."
        if (!helperCurrent(ctx)) return "The helper is from an older version. Tap Connect in Setup once (on Wi-Fi), then try again."
        // The list is saved first, so the safety net knows about the app even if something fails after.
        Prefs.setFrozen(ctx, key, true)
        syncFrozen(ctx)
        val out = exec(ctx, "pm disable-user --user ${keyUser(key)} $pkg", 20000)
        if (out == null || !out.contains("disabled")) {
            Prefs.setFrozen(ctx, key, false); syncFrozen(ctx)
            return "Android refused: ${out?.trim()?.take(120) ?: "no answer"}"
        }
        return null
    }

    fun unfreeze(ctx: Context, key: String): String? {
        if (!alive(ctx)) return "Not connected. Open Setup."
        val out = exec(ctx, "pm enable --user ${keyUser(key)} ${keyPkg(key)}", 20000)
        if (out == null || !(out.contains("enabled") || out.contains("Unknown package") || out.contains("not found"))) {
            return "Android refused: ${out?.trim()?.take(120) ?: "no answer"}"
        }
        Prefs.setFrozen(ctx, key, false)
        syncFrozen(ctx)
        return null
    }

    /**
     * Puts an app in Android's "restricted" usage bucket (asleep = true) or back to normal.
     * Restricted apps get about one background job and one alarm a day; pushed notifications still wake them.
     * Android lifts it by itself whenever you open the app, so it is set again while the app is idle.
     */
    fun setAsleep(ctx: Context, pkg: String, user: Int, asleep: Boolean): Boolean =
        exec(ctx, "am set-standby-bucket --user $user $pkg ${if (asleep) "restricted" else "active"}", 15000) != null

    fun forceStop(ctx: Context, pkg: String, user: Int): Boolean =
        if (Prefs.softOnly(pkg)) softClear(ctx, pkg, user)        // never force stopped, whatever asked for it
        else exec(ctx, "am force-stop --user $user $pkg", 15000) != null
}
