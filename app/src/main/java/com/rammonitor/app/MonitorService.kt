package com.rammonitor.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import com.rammonitor.app.data.Db
import com.rammonitor.app.data.Mem
import com.rammonitor.app.ui.MainActivity
import com.rammonitor.app.widget.RamWidget

/**
 * Runs all the time: writes total RAM to the history every minute and per-app RAM every five
 * minutes, refreshes the widget, runs auto kill, and brings the background helper back after a
 * restart.
 */
class MonitorService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var ticks = 0
    private var lastEnsure = 0L
    private var lastPrune = 0L

    private val tick = object : Runnable {
        override fun run() {
            try { doTick() } catch (e: Throwable) { }
            handler.postDelayed(this, 60000)
        }
    }

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // Wi-Fi is back: a good moment to restart the helper if it is gone (after a reboot).
            handler.postDelayed({ try { reconnectIfNeeded(true) } catch (e: Throwable) { } }, 5000)
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = Mem.clearCaches()
    }

    override fun onCreate() {
        super.onCreate()
        Prefs.refreshSoftOnly(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Background monitor", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Needed by Android to keep the monitor running. Safe to turn off."
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Ram Constrictor is running")
            .setContentText("Tap and hold to hide this notification.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

        thread = HandlerThread("monitor").apply { start() }
        handler = Handler(thread.looper)
        handler.post(tick)

        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCallback
        )
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED); addDataScheme("package")
        })
    }

    private fun doTick() {
        val now = System.currentTimeMillis()
        val db = Db.get(this)
        db.addTotal(now, Mem.totals(this))
        RamWidget.updateAll(this)

        val alive = Shell.alive(this)
        if (!alive || ticks % 30 == 0) reconnectIfNeeded(false)     // also replaces a helper from an older version
        if (Shell.connected.value) {
            if (ticks % 5 == 0) Mem.snapshot(this)?.let { db.addApps(it) }
            AutoKill.tick(this)
        }
        if (now - lastPrune > 6 * 3600000L) { lastPrune = now; db.prune() }
        ticks++
    }

    /** Tries to restart the helper, at most every 10 minutes unless [force]. Only once paired. */
    private fun reconnectIfNeeded(force: Boolean) {
        if (!Prefs.paired(this) || (Shell.alive(this) && Shell.helperCurrent(this))) return
        val now = System.currentTimeMillis()
        if (!force && now - lastEnsure < 10 * 60000L) return
        if (!Shell.onWifi(this)) return
        // Without the right to switch wireless debugging on, wait until it is on.
        if (!Shell.wirelessDebuggingOn(this) && !Shell.canWriteSecure(this)) return
        lastEnsure = now
        Shell.ensure(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(wifiCallback) } catch (e: Exception) { }
        try { unregisterReceiver(packageReceiver) } catch (e: Exception) { }
        thread.quitSafely()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "monitor"

        fun start(ctx: Context) {
            try {
                ctx.startForegroundService(Intent(ctx, MonitorService::class.java))
            } catch (e: Exception) {
                // Android can refuse a start from the background; the next app open or restart starts it.
            }
        }
    }
}

/** Starts the monitor after the phone restarts or the app is updated. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = MonitorService.start(ctx)
}
