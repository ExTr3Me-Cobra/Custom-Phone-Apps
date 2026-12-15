package com.labelrescue.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps a scan running when the phone is locked or the app is in the background (owner, Dec 11:
 * a scan was lost when Android closed the app). Shows a "Scanning label…" notification while a scan
 * runs and holds a partial wake lock (at most 10 minutes) so the CPU keeps working with the screen off.
 * Started and stopped by AppViewModel; nothing is stored.
 */
class ScanService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopNow(); return START_NOT_STICKY }
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        val ok = runCatching { ServiceCompat.startForeground(this, NOTE_ID, notification(), type) }
            .onFailure { com.labelrescue.app.data.CrashLog.note("scan notification failed: ${it.javaClass.simpleName}") }
            .isSuccess
        if (!ok) { stopSelf(); return START_NOT_STICKY }
        // Renewed on every start: with background Training Passes queued the service can stay up across
        // many scans, and the 10-minute lock from the first start would run out.
        runCatching {
            val w = wake ?: getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LabelRescue:scan")
                .apply { setReferenceCounted(false) }
            wake = w
            w.acquire(10 * 60 * 1000L)
        }
        return START_NOT_STICKY // a scan can't resume after the process dies, so don't restart
    }

    override fun onDestroy() { releaseWake(); super.onDestroy() }

    private fun stopNow() {
        releaseWake()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseWake() { runCatching { wake?.takeIf { it.isHeld }?.release() }; wake = null }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Scanning", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shown while a label scan is running"; setShowBadge(false) })
        }
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_scan_note)
            .setContentTitle("Scanning label…")
            .setContentText("Label Rescue keeps working if you lock the phone.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(0, 0, true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL = "scan"
        private const val NOTE_ID = 4101
        private const val ACTION_STOP = "com.labelrescue.app.STOP_SCAN_NOTE"

        fun start(ctx: Context) {
            runCatching { androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java)) }
                .onFailure { com.labelrescue.app.data.CrashLog.note("scan service not started: ${it.javaClass.simpleName}") }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, ScanService::class.java)) }
        }
    }
}
