package com.notifdoctor.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Watches everything that can hold a notification back: Doze, the screen, power saving, the
 * network, and whether Google's push server can be reached. Each change is written down with
 * its time. It deliberately holds nothing awake, so it doesn't change what it's measuring.
 */
object Monitor {
    private var started = false
    /** How to undo everything [start] set up. */
    private val undo = ArrayList<() -> Unit>()
    private lateinit var app: Context

    @Volatile var net = "none"; private set
    @Volatile var netDetail = ""; private set
    /** The real connections under any VPN: "Wi-Fi", "Mobile", "Mobile + Wi-Fi", or "none". */
    @Volatile var under = "none"; private set
    @Volatile var vpn = false; private set
    @Volatile var validated = false; private set
    @Volatile var blocked = false; private set
    @Volatile var lastProbe = ""; private set
    @Volatile var lastProbeAt = 0L; private set

    private val power get() = app.getSystemService(PowerManager::class.java)

    /** 0 = awake, 1 = light idle, 2 = deep idle (Doze). */
    fun idle(): Int = when {
        power.isDeviceIdleMode -> 2
        Build.VERSION.SDK_INT >= 33 && power.isDeviceLightIdleMode -> 1
        else -> 0
    }

    fun screenOn(): Boolean = power.isInteractive
    fun powerSave(): Boolean = power.isPowerSaveMode
    fun charging(): Boolean = app.getSystemService(BatteryManager::class.java).isCharging

    /** Always called when the app starts, so the "right now" readings work even while switched off. */
    fun attach(context: Context) {
        app = context.applicationContext
    }

    @Synchronized
    fun start(context: Context) {
        app = context.applicationContext
        if (started) return
        started = true
        Store.event("monitor", "started (the app was started or restarted by Android)")
        Store.event("doze", when (idle()) { 2 -> "deep on"; 1 -> "light on"; else -> "off" })
        Store.event("screen", if (screenOn()) "on" else "off")
        Store.event("saver", if (powerSave()) "on" else "off")
        Store.event("power", if (charging()) "charging" else "on battery")

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            addAction("android.os.action.LIGHT_DEVICE_IDLE_MODE_CHANGED")
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_SHUTDOWN)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_SCREEN_ON -> Store.event("screen", "on")
                    Intent.ACTION_SCREEN_OFF -> Store.event("screen", "off")
                    PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED, "android.os.action.LIGHT_DEVICE_IDLE_MODE_CHANGED" ->
                        Store.event("doze", when (idle()) { 2 -> "deep on"; 1 -> "light on"; else -> "off" })
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> Store.event("saver", if (powerSave()) "on" else "off")
                    Intent.ACTION_POWER_CONNECTED -> Store.event("power", "charging")
                    Intent.ACTION_POWER_DISCONNECTED -> Store.event("power", "on battery")
                    Intent.ACTION_AIRPLANE_MODE_CHANGED -> Store.event("airplane", if (i.getBooleanExtra("state", false)) "on" else "off")
                    Intent.ACTION_TIME_CHANGED -> Store.event("clock", "the phone's clock was changed")
                    Intent.ACTION_SHUTDOWN -> Store.event("monitor", "phone shutting down")
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            undo += { app.unregisterReceiver(receiver) }
        }
            .onFailure { Store.event("monitor", "couldn't watch the phone's state (${it.message})") }

        val cm = app.getSystemService(ConnectivityManager::class.java)
        Store.event("net", "none")
        runCatching {
            val callback = object : ConnectivityManager.NetworkCallback() {
                private var links = ""

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val kind = when {
                        // A VPN's network also says what it is running over.
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN over " + when {
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile"
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                            else -> under
                        }
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                        else -> "Other"
                    }
                    val ok = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    val wifi = caps.transportInfo as? WifiInfo
                    netDetail = listOfNotNull(
                        wifi?.let { "signal ${it.rssi} dBm, ${if (it.frequency >= 5925) "6 GHz" else if (it.frequency >= 4900) "5 GHz" else "2.4 GHz"}" },
                        links.takeIf { it.isNotEmpty() },
                    ).joinToString(", ")
                    if (kind != net || ok != validated) {
                        net = kind
                        validated = ok
                        Store.event("net", "$kind${if (ok) "" else " (connected, but no working internet)"}${if (netDetail.isEmpty()) "" else " [$netDetail]"}")
                    }
                }

                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                    val v4 = lp.linkAddresses.any { it.address is java.net.Inet4Address }
                    val v6 = lp.linkAddresses.any { it.address is java.net.Inet6Address && !it.address.isLinkLocalAddress }
                    links = listOfNotNull(
                        when { v4 && v6 -> "IPv4+IPv6"; v6 -> "IPv6 only"; v4 -> "IPv4"; else -> null },
                        "private DNS".takeIf { lp.isPrivateDnsActive },
                    ).joinToString(", ")
                }

                override fun onLost(network: Network) {
                    net = "none"
                    validated = false
                    netDetail = ""
                    Store.event("net", "none")
                }

                override fun onBlockedStatusChanged(network: Network, isBlocked: Boolean) {
                    if (isBlocked == blocked) return
                    blocked = isBlocked
                    Store.event("blocked", if (isBlocked) "on (Android is cutting this app off from the network)" else "off")
                }
            }
            cm.registerDefaultNetworkCallback(callback)
            undo += { cm.unregisterNetworkCallback(callback) }
        }.onFailure { Store.event("monitor", "couldn't watch the network (${it.message})") }

        // The VPN itself: when its tunnel comes up and when it drops.
        runCatching {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                private val up = HashSet<Network>()

                override fun onAvailable(network: Network) {
                    synchronized(up) { if (!up.add(network)) return }
                    vpn = true
                    Store.event("vpn", "connected")
                }

                override fun onLost(network: Network) {
                    val none = synchronized(up) { up.remove(network); up.isEmpty() }
                    if (none) vpn = false
                    Store.event("vpn", if (none) "dropped" else "one tunnel dropped, another is still up")
                }
            }
            cm.registerNetworkCallback(request, callback)
            undo += { cm.unregisterNetworkCallback(callback) }
        }.onFailure { Store.event("monitor", "couldn't watch the VPN (${it.message})") }

        // The real connections underneath (Wi-Fi, mobile data), which a VPN otherwise hides.
        runCatching {
            val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            val callback = object : ConnectivityManager.NetworkCallback() {
                private val seen = HashMap<Network, String>()

                private fun changed() {
                    val now = synchronized(seen) { seen.values.distinct().sorted().joinToString(" + ").ifEmpty { "none" } }
                    if (now == under) return
                    under = now
                    Store.event("link", now)
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val kind = when {
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile"
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                        else -> "Other"
                    } + if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "" else " (no working internet)"
                    synchronized(seen) { seen[network] = kind }
                    changed()
                }

                override fun onLost(network: Network) {
                    synchronized(seen) { seen.remove(network) }
                    changed()
                }
            }
            cm.registerNetworkCallback(request, callback)
            undo += { cm.unregisterNetworkCallback(callback) }
        }.onFailure { Store.event("monitor", "couldn't watch Wi-Fi and mobile data (${it.message})") }
    }

    /** Stops watching everything (the big off switch). */
    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        undo.forEach { runCatching(it) }
        undo.clear()
        net = "none"; netDetail = ""; under = "none"; vpn = false; validated = false; blocked = false
    }

    /**
     * Checks that Google's push server (the one every app's notifications come through) can be
     * reached from the current network, on its normal port and its fallback. Takes a few
     * seconds; never call it on the main thread.
     */
    fun probe(why: String): String {
        fun connect(host: String, port: Int): Long? = runCatching {
            val start = System.nanoTime()
            val addr = InetAddress.getByName(host)
            Socket().use { it.connect(InetSocketAddress(addr, port), 6_000) }
            (System.nanoTime() - start) / 1_000_000
        }.getOrNull()

        val main = connect("mtalk.google.com", 5228)
        val result = when {
            main != null -> "ok: push server reached in $main ms"
            else -> {
                val fallback = connect("mtalk.google.com", 443)
                val internet = connect("www.google.com", 443)
                when {
                    fallback != null -> "fail: push port 5228 is blocked on this network (the fallback port works, in $fallback ms)"
                    internet != null -> "fail: push server unreachable, though the internet works"
                    else -> "fail: no working internet"
                }
            }
        }
        val where = "$net${if (blocked) ", blocked by Android" else ""}, ${when (idle()) { 2 -> "deep idle"; 1 -> "light idle"; else -> "awake" }}"
        lastProbe = "$result ($where)"
        lastProbeAt = System.currentTimeMillis()
        Store.event("probe", "$result ($where; $why)")
        return lastProbe
    }
}
