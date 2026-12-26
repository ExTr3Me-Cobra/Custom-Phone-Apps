package com.rammonitor.app.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rammonitor.app.R
import com.rammonitor.app.Shell
import io.github.muntashirakon.adb.android.AdbMdns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.concurrent.thread

/**
 * Pairing with the phone's own wireless debugging.
 *
 * Android only shows the pairing code while its pairing window is open, and closes that window
 * as soon as you switch apps. So the code is typed into a notification, which works on top of
 * the Settings screen.
 */
object Pairing {
    const val CHANNEL = "pairing"
    const val KEY_CODE = "code"
    private const val NOTE_ID = 2

    /** Pairing port Android is offering right now, or -1. Found automatically. */
    val port = MutableStateFlow(-1)
    @Volatile var host: String = "127.0.0.1"
    private var mdns: AdbMdns? = null

    @Synchronized
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (mdns == null) {
            mdns = AdbMdns(app, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { address, p ->
                if (address != null && p > 0) host = address.hostAddress ?: "127.0.0.1"
                port.value = p
                if (p > 0) notify(app, "Type the pairing code", "Tap \"Enter code\" and type the 6 digits shown in Settings.", true)
            }.also { it.start() }
        }
        notify(app, "Waiting for the pairing code", "In Wireless debugging, tap \"Pair device with pairing code\".", true)
    }

    @Synchronized
    fun stop() {
        try { mdns?.stop() } catch (e: Exception) { }
        mdns = null
        port.value = -1
    }

    fun notify(ctx: Context, title: String, text: String, withInput: Boolean, done: Boolean = false) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH))
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(false)
        if (withInput) {
            val pi = PendingIntent.getBroadcast(
                ctx, 0, Intent(ctx, PairReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val input = RemoteInput.Builder(KEY_CODE).setLabel("6-digit pairing code").build()
            b.addAction(Notification.Action.Builder(null, "Enter code", pi).addRemoteInput(input).build())
        }
        if (done) b.setTimeoutAfter(8000)
        try { nm.notify(NOTE_ID, b.build()) } catch (e: Exception) { }
    }

    /** Pairs, then connects and starts the helper. Reports progress in the notification. */
    fun pairAndConnect(ctx: Context, code: String, manualPort: Int = -1, onDone: (Boolean) -> Unit = {}) {
        val app = ctx.applicationContext
        thread {
            val p = if (manualPort > 0) manualPort else port.value
            if (p <= 0) {
                Shell.status.value = "Pairing window not found. Open \"Pair device with pairing code\" first."
                notify(app, "Pairing window not found", "Open \"Pair device with pairing code\" in Wireless debugging, then enter the code here.", true)
                onDone(false)
                return@thread
            }
            Shell.status.value = "Pairing…"
            notify(app, "Pairing…", "One moment.", false)
            var err = Shell.pair(app, host, p, code)
            if (err != null && host != "127.0.0.1") err = Shell.pair(app, "127.0.0.1", p, code)
            if (err != null) {
                Shell.status.value = "Pairing failed: $err"
                notify(app, "Pairing failed", "Check the code and try again. ($err)", true)
                onDone(false)
                return@thread
            }
            notify(app, "Paired. Connecting…", "One moment.", false)
            Thread.sleep(1500)
            val ok = Shell.ensure(app)
            if (ok) {
                notify(app, "Ram Constrictor is connected", "All set. You can go back to the app.", false, done = true)
                stop()
            } else {
                notify(app, "Paired, but not connected yet", "Go back to Ram Constrictor and tap Connect. (${Shell.status.value})", false, done = true)
            }
            onDone(ok)
        }
    }
}

/** Receives the code typed into the notification. */
class PairReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Pairing.KEY_CODE)?.toString()?.filter { it.isDigit() }
        if (code.isNullOrEmpty()) {
            Pairing.notify(ctx, "Type the pairing code", "The code is 6 digits.", true)
            return
        }
        Pairing.pairAndConnect(ctx, code)
    }
}
