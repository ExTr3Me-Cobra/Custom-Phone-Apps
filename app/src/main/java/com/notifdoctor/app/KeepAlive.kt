package com.notifdoctor.app

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Monitor.attach(this)
        if (Master.on(this)) {
            Monitor.start(this)
            ProbeReceiver.schedule(this)
        }
    }
}

/** The big on/off switch at the top of the app. Off means nothing runs and nothing is recorded. */
object Master {
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun on(context: Context) = prefs(context).getBoolean("on", true)

    fun set(context: Context, on: Boolean) {
        val app = context.applicationContext
        if (on == on(app)) return
        prefs(app).edit().putBoolean("on", on).apply()
        if (on) {
            Store.event("monitor", "switched ON in the app")
            Monitor.start(app)
            ProbeReceiver.schedule(app)
            Listener.rebind(app)
            KeepAlive.start(app)
        } else {
            Diagnosis.flush()
            Pairing.stop()
            ProbeReceiver.cancel(app)
            Monitor.stop()
            Listener.unbind()
            runCatching { app.stopService(Intent(app, KeepAlive::class.java)) }
            Store.event("monitor", "switched OFF in the app (nothing is recorded until it's switched back on)")
        }
    }
}

/** A small silent notification that keeps the monitor running. */
class KeepAlive : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Master.on(this)) {
            // Android needs the notification shown once before the service may stop.
            runCatching { startForeground(ID, quiet(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Monitoring", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shows that Notification Doctor is recording."
                setShowBadge(false)
            },
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Notification Doctor is recording")
            .setContentText("Watching when notifications arrive")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        runCatching { startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
            .onFailure { Store.event("monitor", "couldn't show the recording notification (${it.message})") }
        return START_STICKY
    }

    private fun quiet(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Monitoring", NotificationManager.IMPORTANCE_MIN))
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat).setContentTitle("Notification Doctor").build()
    }

    companion object {
        private const val CHANNEL = "monitoring"
        private const val ID = 0x4E44

        fun start(context: Context) {
            val app = context.applicationContext
            if (!Master.on(app)) return
            runCatching { app.startForegroundService(Intent(app, KeepAlive::class.java)) }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Master.on(context)) return
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) Store.event("monitor", "the phone was restarted")
        KeepAlive.start(context)
        ProbeReceiver.schedule(context)
    }
}

/**
 * Every 10 minutes (when Android allows, less often in Doze): checks the push server can be
 * reached and closes off any flood that has finished. Can be switched off in the app, in case
 * the check itself is suspected of keeping the connection alive.
 */
class ProbeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Master.on(context)) return
        val result = goAsync()
        Thread {
            runCatching {
                Diagnosis.flush()
                Store.prune()
                if (enabled(context)) Monitor.probe("regular check")
            }
            schedule(context)
            result.finish()
        }.start()
    }

    companion object {
        private const val EVERY_MS = 10 * 60_000L

        fun enabled(context: Context) =
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("probe", true)

        fun setEnabled(context: Context, on: Boolean) {
            context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean("probe", on).apply()
            Store.event("monitor", "regular push server check switched ${if (on) "on" else "off"}")
        }

        fun cancel(context: Context) {
            val app = context.applicationContext
            val pi = PendingIntent.getBroadcast(
                app, 0, Intent(app, ProbeReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            runCatching { app.getSystemService(AlarmManager::class.java).cancel(pi) }
        }

        fun schedule(context: Context) {
            val app = context.applicationContext
            if (!Master.on(app)) return
            val pi = PendingIntent.getBroadcast(
                app, 0, Intent(app, ProbeReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            runCatching {
                app.getSystemService(AlarmManager::class.java)
                    .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + EVERY_MS, pi)
            }
        }
    }
}
