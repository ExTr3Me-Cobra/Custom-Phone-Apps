package com.viperfinder.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.OkioFilePrivateKeyStore
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.Path.Companion.toOkioPath

/** The app's connection to this same phone's Wireless debugging. */
@SuppressLint("StaticFieldLeak") // Only ever holds the application context.
object Link {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** The port of the "Pair with code" box while it's open in Settings, else null. */
    val pairingPort = MutableStateFlow<Int?>(null)
    val connected = MutableStateFlow(false)

    private var nsd: NsdManager? = null
    private val connectPorts = mutableListOf<Int>()
    private var kadb: Kadb? = null
    private var settings: SharedPreferences? = null
    private val connecting = Mutex()

    fun start(context: Context) {
        if (nsd != null) return
        val app = context.applicationContext
        KadbCert.configure(OkioFilePrivateKeyStore(File(app.filesDir, "adbkey").toOkioPath()))
        nsd = app.getSystemService(NsdManager::class.java)
        // Android 11 stops announcing Wireless debugging once this app has been closed, so try the last port too.
        settings = app.getSharedPreferences("link", Context.MODE_PRIVATE)
        settings!!.getInt("port", 0).takeIf { it > 0 }?.let { connectPorts.add(it); scope.launch { connect() } }
        watch("_adb-tls-pairing._tcp", onFound = { pairingPort.value = it }, onLost = { pairingPort.value = null })
        watch("_adb-tls-connect._tcp", onFound = {
            connectPorts.remove(it)
            connectPorts.add(0, it)
            scope.launch { connect() } // Works without pairing if this app was paired before.
        }, onLost = {})
    }

    /** Watches for this phone announcing [type] on the Wi-Fi. Callbacks run on the main thread. */
    private fun watch(type: String, onFound: (Int) -> Unit, onLost: () -> Unit) {
        val manager = nsd ?: return
        var current: String? = null
        manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) = resolve(service, 20)

            private fun resolve(service: NsdServiceInfo, tries: Int) {
                @Suppress("DEPRECATION") // The replacement needs Android 14.
                manager.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host ?: return
                        scope.launch {
                            // Other phones on the Wi-Fi may announce themselves too: keep only this one.
                            if (!withContext(Dispatchers.IO) { runCatching { NetworkInterface.getByInetAddress(host) != null }.getOrDefault(false) }) return@launch
                            // Closed code boxes stay announced for a while, with a port nobody answers on.
                            if (!listening(info.port)) return@launch
                            current = info.serviceName
                            onFound(info.port)
                        }
                    }

                    // Android resolves one service at a time and refuses the rest, so ask again shortly.
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        Log.i(TAG, "Resolving $type failed: $errorCode")
                        if (tries > 0) scope.launch { delay(500); resolve(service, tries - 1) }
                    }
                })
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                scope.launch { if (service.serviceName == current) onLost() }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { Log.w(TAG, "Discovery of $type failed: $errorCode") }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
        })
    }

    /** Whether something on this phone holds [port]. Doesn't connect, as that could use up a pairing try. */
    private suspend fun listening(port: Int) = withContext(Dispatchers.IO) {
        runCatching { ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).close() }.isFailure
    }

    /** The code box that's open right now. It may have just been reopened, with its new port still on its way. */
    private suspend fun openBox(): Int? = withTimeoutOrNull(15_000) {
        var port = pairingPort.value
        while (port == null || !listening(port)) { delay(300); port = pairingPort.value }
        port
    }

    /** Pairs with the 6-digit code, then connects. Returns null, or what went wrong. */
    suspend fun pair(typedPort: Int?, code: String): String? {
        val port = typedPort ?: openBox() ?: return "The code box in Settings was closed. Open it again and type the new code."
        val paired = withContext(Dispatchers.IO) {
            runCatching { withTimeoutOrNull(20_000) { Kadb.pair("127.0.0.1", port, code, "Viper Finder") } ?: error("Timed out") }
        }
        paired.exceptionOrNull()?.let {
            Log.w(TAG, "Pairing failed", it)
            return "That code didn't work. Open \"Pair device with pairing code\" again and type the new code."
        }
        Log.i(TAG, "Paired")
        repeat(30) {
            if (connect()) return null
            delay(1000)
        }
        return "Paired, but couldn't connect. Turn Wireless debugging off and on, then open Viper Finder again."
    }

    suspend fun connect(): Boolean = connecting.withLock {
        withContext(Dispatchers.IO) {
            if (kadb != null && alive(kadb!!)) return@withContext true
            drop()
            for (port in withContext(Dispatchers.Main) { connectPorts.toList() }) {
                val candidate = Kadb.create("127.0.0.1", port, 5_000, 0)
                if (alive(candidate)) {
                    kadb = candidate
                    connected.value = true
                    settings?.edit()?.putInt("port", port)?.apply()
                    return@withContext true
                }
                runCatching { candidate.close() }
            }
            false
        }
    }

    private fun alive(link: Kadb) = runCatching { link.shell("echo connected").output.trim() == "connected" }
        .onFailure { Log.i(TAG, "Not connected: $it") }.getOrDefault(false)

    private fun drop() {
        runCatching { kadb?.close() }
        kadb = null
        connected.value = false
    }

    suspend fun <T> withFinder(work: (Finder) -> T): Result<T> = withContext(Dispatchers.IO) {
        runCatching {
            val link = kadb ?: error("Not connected to Wireless debugging.")
            work(Finder { link.shell(it).output })
        }.onFailure {
            Log.w(TAG, "Shell failed", it)
            if (kadb?.let(::alive) != true) drop()
        }
    }

    private const val TAG = "ViperFinder"
}
