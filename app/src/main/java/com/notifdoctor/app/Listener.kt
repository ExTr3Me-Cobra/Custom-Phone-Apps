package com.notifdoctor.app

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Notes when each notification reaches the phone and when its sender says it was sent. It never
 * reads or stores what a notification says, and never hides, changes or dismisses one.
 */
class Listener : NotificationListenerService() {
    /** The send time last seen for each notification, to spot ones shown again with nothing new. */
    private val seen = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 800
    }

    override fun onListenerConnected() {
        instance = this
        if (!Master.on(this)) {
            runCatching { requestUnbind() }
            return
        }
        runCatching { activeNotifications?.forEach { seen[it.key] = sentTime(it).first } }
        Store.event("listener", "connected")
        KeepAlive.start(this)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        if (!Master.on(this)) return
        Store.event("listener", "disconnected (Android cut off notification access for a moment)")
        runCatching { requestRebind(ComponentName(this, Listener::class.java)) }
    }

    /** When the sender says it was sent, and where that came from. 0 = not given. */
    private fun sentTime(sbn: StatusBarNotification): Pair<Long, String> {
        val n = sbn.notification
        val ex = n.extras
        // Chat apps attach each message with its own time: the newest one is the truest send time.
        @Suppress("DEPRECATION")
        val newest = runCatching {
            ex.getParcelableArray(Notification.EXTRA_MESSAGES)?.mapNotNull { (it as? Bundle)?.getLong("time", 0L) }?.maxOrNull()
        }.getOrNull() ?: 0L
        if (newest > 0) return newest to "message"
        if (n.`when` > 0 && ex.getBoolean(Notification.EXTRA_SHOW_WHEN, true)) return n.`when` to "stamp"
        return 0L to ""
    }

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap) {
        if (!Master.on(this)) return
        val recv = System.currentTimeMillis()
        val n = sbn.notification
        if (sbn.packageName == packageName) return
        // Ongoing ones (music, navigation, downloads) and group headers aren't arrivals.
        if (sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val (sent, src) = sentTime(sbn)
        val before = seen.put(sbn.key, sent)
        val repost = before != null && (before == sent || n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        val ranking = Ranking().takeIf { rankingMap.getRanking(sbn.key, it) }
        val record = Notif(
            post = sbn.postTime, recv = recv, sent = sent, sentSrc = src, pkg = sbn.packageName,
            category = n.category.orEmpty(), importance = ranking?.importance ?: -1, repost = repost,
            idle = Monitor.idle(), screenOn = Monitor.screenOn(), net = if (Monitor.validated) Monitor.net else "${Monitor.net} (not working)",
        )
        Store.notif(record)
        Diagnosis.onNotif(this, record)
    }

    companion object {
        @Volatile
        var instance: Listener? = null
            private set

        /** Off switch: tells Android to stop sending this app notifications at all. */
        fun unbind() {
            runCatching { instance?.requestUnbind() }
        }

        fun rebind(context: Context) {
            runCatching { requestRebind(ComponentName(context, Listener::class.java)) }
        }

        fun isEnabled(context: Context): Boolean {
            val flat = AndroidSettings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            val me = ComponentName(context, Listener::class.java)
            return flat.split(":").any { ComponentName.unflattenFromString(it) == me }
        }
    }
}

/** App names as shown on the phone. */
object Names {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun of(context: Context, pkg: String): String = cache[pkg] ?: runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().also { cache[pkg] = it }
    }.getOrDefault(pkg)
}
