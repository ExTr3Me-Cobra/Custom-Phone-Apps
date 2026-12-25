package com.notifdoctor.app

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Spots floods (several notifications arriving together), works out how long each one had been
 * waiting, and looks back over what the phone was doing during the wait to say what held them.
 * The push connection itself can't be seen by any app, so every verdict is drawn from timing.
 */
object Diagnosis {
    /** Notifications closer together than this belong to the same flood. */
    private const val GAP_MS = 8_000L
    /** This many together count as a flood. */
    private const val FLOOD = 4
    /** Arriving this long after being sent counts as late. */
    const val LATE_MS = 120_000L
    private const val DAY = 24L * 3600 * 1000

    private val main = Handler(Looper.getMainLooper())
    private val pending = ArrayList<Notif>()
    private var app: Context? = null
    private val closer = Runnable { flush() }

    private val clock = SimpleDateFormat("MMM d HH:mm:ss", Locale.US)
    fun time(t: Long): String = synchronized(clock) { clock.format(Date(t)) }

    fun span(ms: Long): String = when {
        ms < 0 -> "?"
        ms < 90_000 -> "${ms / 1000} s"
        ms < 2 * 3600_000 -> "${ms / 60_000} min"
        else -> "${ms / 3600_000} h ${(ms % 3600_000) / 60_000} min"
    }

    @Synchronized
    fun onNotif(context: Context, n: Notif) {
        app = context.applicationContext
        if (pending.isNotEmpty() && n.recv - pending.last().recv > GAP_MS) close()
        pending += n
        main.removeCallbacks(closer)
        main.postDelayed(closer, GAP_MS)
    }

    /** Closes a flood that has finished arriving. Also called from the regular server check. */
    @Synchronized
    fun flush() {
        if (pending.isNotEmpty() && System.currentTimeMillis() - pending.last().recv >= GAP_MS) close()
    }

    private fun close() {
        val list = ArrayList(pending)
        pending.clear()
        val context = app ?: return
        if (list.size < FLOOD) return
        Thread {
            runCatching {
                val (hold, headline, detail) = analyse(context, list)
                Store.burst(list.first().recv, list.last().recv, list.size, hold, headline, detail)
                Deep.capture(context, "after a flood")
            }
        }.start()
    }

    /** How long a kind of state was "on" between two times. */
    private fun onFor(kind: String, from: Long, to: Long, events: List<Ev>, on: (String) -> Boolean): Long {
        var state = Store.lastBefore(kind, from)?.let { on(it.detail) } ?: false
        var t = from
        var total = 0L
        for (e in events) {
            if (e.kind != kind || e.t < from || e.t > to) continue
            if (state) total += e.t - t
            t = e.t
            state = on(e.detail)
        }
        if (state) total += to - t
        return total
    }

    private fun percent(part: Long, whole: Long) = if (whole <= 0) 0 else (part * 100 / whole).toInt()

    /** Returns when the wait began (0 = nothing was late), the verdict, and the evidence. */
    private fun analyse(context: Context, list: List<Notif>): Triple<Long, String, String> {
        val start = list.first().recv
        val end = list.last().recv
        val fresh = list.filter { !it.repost }
        val timed = fresh.filter { it.sent > 0 && it.delayMs < DAY }
        val late = timed.filter { it.delayMs >= LATE_MS }
        val lines = ArrayList<String>()
        val apps = list.groupingBy { Names.of(context, it.pkg) }.eachCount().entries.sortedByDescending { it.value }
        lines += "${list.size} notifications in ${span(end - start)}: " + apps.joinToString(", ") { "${it.key} ×${it.value}" }
        val reposts = list.count { it.repost }
        if (reposts > 0) lines += "$reposts were notifications already on the phone, shown again with nothing new."
        val lag = list.maxOf { it.recv - it.post }
        if (lag > 5_000) lines += "This monitor was told up to ${span(lag)} after Android had them."

        if (reposts * 2 >= list.size) {
            lines += "What it means: an app (or Android) put its existing notifications back up, which looks like a flood but isn't new mail arriving. Common right after an app updates or restarts."
            return Triple(0L, "Mostly old notifications shown again", lines.joinToString("\n"))
        }
        if (late.isEmpty()) {
            return when {
                lag > 60_000 -> {
                    lines += "What it means: Android had these on time; only this monitor was told late. They were not held back."
                    Triple(0L, "On time (only the monitor was late)", lines.joinToString("\n"))
                }
                timed.isEmpty() -> {
                    lines += "None of these apps said when they were sent, so there's no way to tell how long they waited."
                    Triple(0L, "Can't tell: no send times", lines.joinToString("\n"))
                }
                else -> {
                    lines += "All ${timed.size} with a send time were sent within the last ${span(LATE_MS)}. A busy moment, not a hold."
                    Triple(0L, "Not held: these were just sent", lines.joinToString("\n"))
                }
            }
        }

        // What the phone was doing while the late ones were waiting.
        val holdStart = late.minOf { it.sent }.coerceAtLeast(start - 12 * 3600_000L)
        val hold = start - holdStart
        val events = Store.events(holdStart, end + 3_000)
        val delays = late.map { it.delayMs }.sorted()
        lines += "${late.size} of ${timed.size} with a send time were late: typically ${span(delays[delays.size / 2])}, longest ${span(delays.last())}."
        lines += "Waiting from about ${time(holdStart)} until ${time(start)} (${span(hold)})."
        lines += "Late apps: " + late.groupingBy { Names.of(context, it.pkg) }.eachCount().entries.joinToString(", ") { "${it.key} ×${it.value}" }

        val deep = onFor("doze", holdStart, start, events) { it == "deep on" }
        val light = onFor("doze", holdStart, start, events) { it == "light on" }
        val offline = onFor("net", holdStart, start, events) { it == "none" || it.contains("no working internet") }
        val blocked = onFor("blocked", holdStart, start, events) { it.startsWith("on") }
        val screenOff = onFor("screen", holdStart, start, events) { it == "off" }
        val saver = onFor("saver", holdStart, start, events) { it == "on" }
        val charging = onFor("power", holdStart, start, events) { it == "charging" }
        lines += "During the wait: deep idle (Doze) ${percent(deep, hold)} %, light idle ${percent(light, hold)} %, screen off ${percent(screenOff, hold)} %, " +
            "charging ${percent(charging, hold)} %, power saving ${percent(saver, hold)} %."
        val nets = (listOfNotNull(Store.lastBefore("net", holdStart)) + events.filter { it.kind == "net" && it.t <= start })
            .map { it.detail.substringBefore(" [").substringBefore(" (") }.distinct()
        lines += "Network during the wait: ${nets.joinToString(" → ").ifEmpty { "unknown" }}; no working internet for ${percent(offline, hold)} % of it."
        val vpnUsed = nets.any { it.startsWith("VPN") } || events.any { it.kind == "vpn" && it.t <= start }
        val vpnDrops = events.count { it.kind == "vpn" && it.detail == "dropped" && it.t <= start }
        if (vpnUsed) lines += "A VPN was in use during the wait; its tunnel dropped $vpnDrops time${if (vpnDrops == 1) "" else "s"}."
        val links = (listOfNotNull(Store.lastBefore("link", holdStart)) + events.filter { it.kind == "link" && it.t <= start }).map { it.detail }.distinct()
        if (links.isNotEmpty()) lines += "Underneath (Wi-Fi / mobile data) during the wait: ${links.joinToString(" → ")}."
        if (blocked > 0) lines += "Android was cutting this monitor off from the network for ${percent(blocked, hold)} % of the wait."
        val probes = events.filter { it.kind == "probe" && it.t <= start }
        val probesOk = probes.count { it.detail.startsWith("ok") }
        val probesBad = probes.size - probesOk
        if (probes.isNotEmpty()) {
            lines += "Push server checks during the wait: $probesOk reached it, $probesBad failed." +
                (probes.firstOrNull { !it.detail.startsWith("ok") }?.let { " First failure ${time(it.t)}: ${it.detail}" } ?: "")
        } else {
            lines += "No push server check happened to run during the wait."
        }
        if (events.any { it.kind == "monitor" && it.detail.startsWith("started") && it.t in (holdStart + 1) until start }) {
            lines += "Note: Android restarted this monitor during the wait, so its record of that time has a hole in it."
        }

        // What happened just before they were let through.
        val triggers = ArrayList<String>()
        var netTrigger = false
        var wakeTrigger = false
        var vpnTrigger = false
        for (e in events) {
            if (e.t < start - 120_000 || e.t > start + 3_000) continue
            val ago = "${((start - e.t) / 1000).coerceAtLeast(0)} s before"
            when {
                e.kind == "doze" && e.detail == "off" -> { triggers += "the phone came out of idle ($ago)"; wakeTrigger = true }
                e.kind == "screen" && e.detail == "on" -> { triggers += "the screen turned on ($ago)"; wakeTrigger = true }
                e.kind == "net" && e.detail != "none" -> { triggers += "the network connected or changed to ${e.detail.substringBefore(" [")} ($ago)"; netTrigger = true }
                e.kind == "vpn" && e.detail == "connected" -> { triggers += "the VPN reconnected ($ago)"; netTrigger = true; vpnTrigger = true }
                e.kind == "vpn" && e.detail == "dropped" -> { triggers += "the VPN dropped ($ago)"; netTrigger = true; vpnTrigger = true }
                e.kind == "link" && e.detail != "none" -> triggers += "Wi-Fi / mobile data changed to ${e.detail} ($ago)"
                e.kind == "power" && e.detail == "charging" -> triggers += "the charger was plugged in ($ago)"
                e.kind == "blocked" && e.detail == "off" -> triggers += "Android stopped blocking the network ($ago)"
            }
        }
        lines += if (triggers.isEmpty()) "Nothing changed on the phone in the 2 minutes before they came through." else "Just before they came through: ${triggers.joinToString("; ")}."

        val chat = late.any { it.sentSrc == "message" || it.category == "msg" || it.category == "call" }
        val onePkg = late.map { it.pkg }.distinct().singleOrNull()
        val headline: String
        when {
            offline * 2 > hold -> {
                headline = "Held because the phone had no working internet"
                lines += "What it means: for most of the wait the phone was offline, or connected to a network with no working internet. Look at the Wi-Fi or signal at that place and time."
            }
            probes.isNotEmpty() && probesOk == 0 -> {
                headline = "Held because Google's push server couldn't be reached"
                lines += "What it means: the phone looked connected, but the server every app's notifications come through didn't answer from that network. Routers, VPNs, private DNS and ad blockers can cause this."
            }
            deep * 2 > hold -> {
                headline = if (wakeTrigger) "Held while the phone was in deep idle (Doze), let through when it woke" else "Held while the phone was in deep idle (Doze)"
                lines += if (chat) {
                    "What it means: these include chat messages, which senders mark urgent so they get through Doze. For them to be held too, the push connection itself went quiet while the phone was idle. " +
                        "The battery settings for each app don't control that. Switching Doze off (from a computer) is the test."
                } else {
                    "What it means: these weren't marked urgent by their senders, and Android holds non-urgent ones until the phone next wakes. That's Doze working as designed; the per-app battery settings don't change it."
                }
            }
            (deep + light) * 2 > hold -> {
                headline = "Held while the phone was idle (light idle)"
                lines += "What it means: the phone was sitting with the screen off and Android was letting the network through only in short windows. Notifications not marked urgent wait for the next window."
            }
            netTrigger -> {
                headline = "Let through the moment the network reconnected"
                lines += "What it means: the phone was awake and looked online, but nothing arrived until the connection changed. The old connection had gone dead without the phone noticing, which is typical of " +
                    when {
                        vpnTrigger -> "a VPN tunnel that stalled and then reconnected. Try a day or two with the VPN off (or its always-on setting off) to confirm."
                        vpnUsed -> "a router, carrier or VPN dropping idle connections. A day or two with the VPN off would show whether it's the VPN."
                        else -> "a router or carrier dropping idle connections."
                    }
            }
            onePkg != null -> {
                headline = "Only ${Names.of(context, onePkg)} was late"
                lines += "What it means: the phone was awake and online, and only one app's notifications were held. That points at that app's own service or its sync settings, not the phone."
            }
            else -> {
                headline = "Held although the phone was awake and online"
                lines += "What it means: nothing on the phone explains the wait. Either the push connection had silently died (the phone only notices at its next check-in, up to about half an hour on Wi-Fi), or the senders delivered late." +
                    if (vpnUsed) " A VPN was on, and VPNs are a common reason for a push connection dying quietly: a day or two with it off is a worthwhile test." else ""
            }
        }
        return Triple(holdStart, headline, lines.joinToString("\n"))
    }

    /** The overall picture from the last 30 days. */
    fun overview(context: Context): List<String> {
        val since = System.currentTimeMillis() - 30 * DAY
        val all = Store.notifs(since).filter { !it.repost }
        val out = ArrayList<String>()
        if (all.isEmpty()) return listOf("Nothing recorded yet. Leave it running; it needs at least one flood to say anything.")
        val timed = all.filter { it.sent > 0 && it.delayMs < DAY }
        val late = timed.filter { it.delayMs >= LATE_MS }
        out += "${all.size} notifications recorded in the last 30 days; ${timed.size} said when they were sent."
        if (timed.isEmpty()) return out
        out += "${late.size} of those (${percent(late.size.toLong(), timed.size.toLong())} %) reached the phone more than 2 minutes after being sent" +
            (late.maxByOrNull { it.delayMs }?.let { "; the longest wait was ${span(it.delayMs)} (${Names.of(context, it.pkg)}, ${time(it.post)})." } ?: ".")

        fun split(title: String, key: (Notif) -> String) {
            val groups = timed.groupBy(key).filter { it.value.size >= 5 }
            if (groups.size < 2) return
            out += "$title: " + groups.entries.sortedByDescending { it.value.size }.joinToString("; ") { (k, v) ->
                "$k ${percent(v.count { it.delayMs >= LATE_MS }.toLong(), v.size.toLong())} % late (of ${v.size})"
            }
        }
        split("By connection when they arrived") { it.net }
        split("By phone state when they arrived") { when (it.idle) { 2 -> "just out of deep idle"; 1 -> "light idle"; else -> "awake" } }
        split("By screen") { if (it.screenOn) "screen on" else "screen off" }

        val byApp = timed.groupBy { it.pkg }.mapValues { (_, v) -> v.count { it.delayMs >= LATE_MS } to v.size }
            .filter { it.value.first > 0 }.entries.sortedByDescending { it.value.first }.take(8)
        if (byApp.isNotEmpty()) {
            out += "Late most often: " + byApp.joinToString(", ") { "${Names.of(context, it.key)} ${it.value.first} of ${it.value.second}" }
        }
        val buckets = Deep.buckets(context)
        byApp.mapNotNull { e -> buckets[e.key]?.takeIf { it >= 40 }?.let { "${Names.of(context, e.key)} (${Deep.bucketName(it)})" } }
            .takeIf { it.isNotEmpty() }?.let {
                out += "Android has these late apps marked as little used, which lets it hold their notifications: ${it.joinToString(", ")}."
            }
        val restarts = Store.events(since, System.currentTimeMillis()).count { it.kind == "monitor" && it.detail.startsWith("started") }
        if (restarts > 3) out += "Android restarted this monitor $restarts times in that period, so there are holes in the record."
        return out
    }

    /** The phone's settings and state right now that bear on delayed notifications. */
    fun phoneState(context: Context): List<String> {
        val out = ArrayList<String>()
        val pm = context.getSystemService(PowerManager::class.java)
        val cm = context.getSystemService(ConnectivityManager::class.java)
        out += "Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (${Build.DISPLAY})"
        out += "Right now: ${when (Monitor.idle()) { 2 -> "deep idle"; 1 -> "light idle"; else -> "awake" }}, screen ${if (Monitor.screenOn()) "on" else "off"}, " +
            "${if (Monitor.charging()) "charging" else "on battery"}, power saving ${if (Monitor.powerSave()) "ON" else "off"}"
        out += "Connection: ${Monitor.net}${if (Monitor.validated) "" else " (no working internet)"}${if (Monitor.netDetail.isEmpty()) "" else ", ${Monitor.netDetail}"}" +
            (if (Monitor.vpn || Monitor.net.startsWith("VPN")) "; underneath: ${Monitor.under}" else "") +
            if (Monitor.blocked) " – Android is blocking this app's network" else ""
        out += "Data saver: " + when (cm.restrictBackgroundStatus) {
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> "ON (background data is restricted)"
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> "on, but this app is allowed"
            else -> "off"
        }
        out += "This monitor's battery setting: ${if (pm.isIgnoringBatteryOptimizations(context.packageName)) "unrestricted" else "RESTRICTED (set it to unrestricted, or the record will have holes)"}"
        if (Monitor.lastProbeAt > 0) out += "Last push server check (${time(Monitor.lastProbeAt)}): ${Monitor.lastProbe}"
        val cr = context.contentResolver
        for (key in listOf("adaptive_battery_management_enabled", "app_standby_enabled", "device_idle_constants", "low_power", "private_dns_mode", "airplane_mode_on")) {
            runCatching { AndroidSettings.Global.getString(cr, key) }.getOrNull()?.let { out += "Setting $key = $it" }
        }
        return out
    }

    /** One notification's timing, as a line of the report. */
    private fun line(context: Context, n: Notif): String =
        "${time(n.post)}  ${Names.of(context, n.pkg)}  " + when {
            n.repost -> "shown again, nothing new"
            n.sent <= 0 -> "no send time given"
            n.delayMs >= DAY -> "stamped ${time(n.sent)} (over a day old, ignored)"
            else -> "sent ${time(n.sent)}, waited ${span(n.delayMs)} (${n.sentSrc} time)"
        } + "  [${n.net}, ${when (n.idle) { 2 -> "deep idle"; 1 -> "light idle"; else -> "awake" }}, screen ${if (n.screenOn) "on" else "off"}, " +
            "importance ${n.importance}${if (n.category.isEmpty()) "" else ", ${n.category}"}]"

    /** Everything, as text, to save or send. Holds app names and times; never what a notification said. */
    fun report(context: Context): String {
        val now = System.currentTimeMillis()
        val b = StringBuilder()
        b.append("NOTIFICATION DOCTOR REPORT – ${time(now)}\n")
        b.append("Recording since ${Store.firstRecord().takeIf { it > 0 }?.let { time(it) } ?: "just now"}\n\n")
        b.append("== PHONE ==\n").append(phoneState(context).joinToString("\n")).append("\n\n")
        b.append("== OVERALL (30 days) ==\n").append(overview(context).joinToString("\n")).append("\n\n")
        Deep.testNotes().takeIf { it.isNotEmpty() }?.let { b.append("== TESTS ==\n").append(it.joinToString("\n")).append("\n\n") }
        b.append("== FLOODS (newest first; each with everything recorded around it) ==\n")
        Store.bursts(60).forEach { f ->
            b.append("\n--- ${time(f.start)}: ${f.headline}\n${f.detail}\n")
            b.append("Each notification in it:\n")
            Store.notifs(f.start, f.end).forEach { b.append("  ").append(line(context, it)).append('\n') }
            // From 10 minutes before the wait began until 2 minutes after the flood.
            val from = (if (f.hold > 0) f.hold else f.start) - 10 * 60_000
            val to = f.end + 2 * 60_000
            val around = Store.events(from, to)
            b.append("Timeline ${time(from)} to ${time(to)}:\n")
            if (around.isEmpty()) b.append("  (nothing recorded in that time)\n")
            around.take(3000).forEach { b.append("  ${time(it.t)}  ${it.kind}: ${it.detail}\n") }
            if (around.size > 3000) b.append("  (${around.size - 3000} more entries left out)\n")
            val others = Store.notifs(from, f.start - 1)
            if (others.isNotEmpty()) {
                b.append("Other notifications that arrived during that time:\n")
                others.takeLast(300).forEach { b.append("  ").append(line(context, it)).append('\n') }
            }
        }
        b.append("\n== LATE NOTIFICATIONS, 90 days (newest first) ==\n")
        Store.notifs(now - 90 * DAY).filter { !it.repost && it.sent > 0 && it.delayMs in LATE_MS until DAY }.takeLast(500).reversed().forEach {
            b.append(line(context, it)).append('\n')
        }
        b.append("\n== APPS ANDROID TREATS AS LITTLE USED ==\n")
        if (!Deep.hasUsageAccess(context)) {
            b.append("Not known: usage access hasn't been given.\n")
        } else {
            val buckets = Deep.buckets(context)
            val few = buckets.filter { it.value >= 40 }
            few.forEach { b.append("${Names.of(context, it.key)} (${it.key}): ${Deep.bucketName(it.value)}\n") }
            if (few.isEmpty()) {
                b.append(
                    if (buckets.isEmpty()) "Android reported no changes to any app's group in the last 7 days, so none can be listed (this list only sees changes).\n"
                    else "None: of the ${buckets.size} apps whose group changed in the last 7 days, none is in a held-back group.\n",
                )
            }
        }
        b.append("\n== LATEST TIMELINE (newest first) ==\n")
        Store.recentEvents(600).forEach { b.append("${time(it.t)}  ${it.kind}: ${it.detail}\n") }
        val dumps = Store.dumps()
        if (dumps.isNotEmpty()) {
            b.append("\n== DEEP MODE: ANDROID'S OWN REPORTS ==\n")
            dumps.forEach { (t, name, body) -> b.append("##### $name – ${time(t)}\n$body\n\n") }
        }
        return b.toString()
    }
}
