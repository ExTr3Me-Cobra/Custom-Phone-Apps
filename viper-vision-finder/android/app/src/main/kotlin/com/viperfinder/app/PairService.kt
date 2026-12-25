package com.viperfinder.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Shows a notification that takes the pairing code. Settings closes its code box (and changes the
 * code) as soon as you leave it, so the code has to be typed without switching apps.
 */
class PairService : Service() {
    private var watch: Job? = null
    private var busy = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Pairing code", NotificationManager.IMPORTANCE_HIGH)
        )
        show("Waiting for the pairing code box", STEPS, first = true)
        Link.start(this)
        val code = intent?.let(RemoteInput::getResultsFromIntent)?.getCharSequence(CODE)?.filter(Char::isDigit)?.toString()
        if (code != null) pair(code)
        if (watch == null) watch = Link.scope.launch {
            combine(Link.pairingPort, Link.connected) { port, connected -> port to connected }.collect { (port, connected) ->
                when {
                    connected -> finish()
                    busy -> Unit
                    port != null -> show("Type the 6-digit pairing code", "Tap Enter code below. Leave the code box open.", askCode = true)
                    else -> show("Waiting for the pairing code box", STEPS)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun pair(code: String) {
        busy = true
        show("Pairing…", "One moment.")
        Link.scope.launch {
            val problem = Link.pair(null, code)
            busy = false
            if (problem != null) show("Not connected", problem, askCode = Link.pairingPort.value != null)
        }
    }

    private fun finish() {
        watch?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).notify(
            DONE, builder("Connected", "Tap to see what Viper Vision left behind.").setAutoCancel(true).build()
        )
        stopSelf()
    }

    override fun onDestroy() {
        watch?.cancel()
        super.onDestroy()
    }

    private fun show(title: String, text: String, askCode: Boolean = false, first: Boolean = false) {
        val builder = builder(title, text).setOngoing(true).setOnlyAlertOnce(!askCode)
        if (askCode) {
            val reply = PendingIntent.getForegroundService(
                this, 1, Intent(this, PairService::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            builder.addAction(
                Notification.Action.Builder(null, "Enter code", reply)
                    .addRemoteInput(RemoteInput.Builder(CODE).setLabel("6-digit code").build()).build()
            )
        }
        if (!first) return getSystemService(NotificationManager::class.java).notify(WAITING, builder.build())
        if (Build.VERSION.SDK_INT >= 34) startForeground(WAITING, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(WAITING, builder.build())
    }

    private fun builder(title: String, text: String) = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_search).setContentTitle(title).setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))

    companion object {
        private const val CHANNEL = "pairing"
        private const val CODE = "code"
        private const val WAITING = 1
        private const val DONE = 2
        private const val STEPS = "Turn on Wireless debugging, tap its name, then tap \"Pair device with pairing code\"."

        fun start(context: Context) {
            context.startForegroundService(Intent(context, PairService::class.java))
        }
    }
}
