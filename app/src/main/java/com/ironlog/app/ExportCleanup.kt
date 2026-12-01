package com.ironlog.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock

/** Deletes exported changes packs from the phone 10 minutes after they were made (also checked when the app opens). */
object ExportCleanup {
    private const val PREFS = "export_cleanup"
    private const val DELAY = 10 * 60 * 1000L

    fun schedule(c: Context, files: List<Uri>) {
        val due = System.currentTimeMillis() + DELAY
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().apply { files.forEach { putLong(it.toString(), due) } }.apply()
        val pi = PendingIntent.getBroadcast(c, 31, Intent(c, ExportCleanupReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        c.getSystemService(AlarmManager::class.java).set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + DELAY + 5_000, pi)
    }

    /** Deletes every pack whose 10 minutes are up. */
    fun run(c: Context) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val done = p.all.filter { (_, v) -> (v as? Long ?: 0L) <= now }.keys
        for (k in done) {
            runCatching { android.provider.DocumentsContract.deleteDocument(c.contentResolver, Uri.parse(k)) }
            p.edit().remove(k).apply()
        }
    }
}

class ExportCleanupReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) = ExportCleanup.run(c)
}
