package com.notifdoctor.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings as AndroidSettings
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.android.AdbMdns
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * The phone's own "Wireless debugging", used from inside this app: it pairs with the phone the
 * way a computer would, then runs the handful of commands deep mode needs. Nothing leaves the
 * phone; the connection is from the app to the phone itself.
 */
object Adb {
    private class Manager(val key: PrivateKey, val cert: Certificate) : AbsAdbConnectionManager() {
        init {
            setApi(Build.VERSION.SDK_INT)
            setHostAddress("127.0.0.1")
            setTimeout(10, TimeUnit.SECONDS)
        }

        override fun getPrivateKey() = key
        override fun getCertificate() = cert
        override fun getDeviceName() = "Notification Doctor"
    }

    private var manager: Manager? = null
    private const val DONE = "__doctor_done__"

    /** This app's own identity for pairing, made once and kept in its private storage. */
    @Synchronized
    private fun manager(context: Context): Manager {
        manager?.let { return it }
        val dir = context.applicationContext.filesDir
        val keyFile = File(dir, "adb_key.der")
        val certFile = File(dir, "adb_cert.der")
        val loaded = runCatching {
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certFile.readBytes()))
            Manager(key, cert)
        }.getOrNull()
        if (loaded != null) return loaded.also { manager = it }
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val who = X500Name("CN=Notification Doctor")
        val now = System.currentTimeMillis()
        val day = 24L * 3600 * 1000
        val holder = JcaX509v3CertificateBuilder(who, BigInteger.valueOf(now), Date(now - day), Date(now + 30 * 365 * day), who, pair.public)
            .build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
        val cert = JcaX509CertificateConverter().getCertificate(holder)
        keyFile.writeBytes(pair.private.encoded)
        certFile.writeBytes(cert.encoded)
        setPaired(context, false)
        return Manager(pair.private, cert).also { manager = it }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** The phone has accepted this app's pairing before (it's remembered until revoked in Developer options). */
    fun paired(context: Context) = prefs(context).getBoolean("paired", false)

    private fun setPaired(context: Context, on: Boolean) = prefs(context).edit().putBoolean("paired", on).apply()

    fun wirelessOn(context: Context): Boolean =
        runCatching { AndroidSettings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1 }.getOrDefault(false)

    fun developerOn(context: Context): Boolean =
        runCatching { AndroidSettings.Global.getInt(context.contentResolver, AndroidSettings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1 }.getOrDefault(false)

    /** Given during setup, so the app can switch Wireless debugging on by itself later. */
    fun canSwitchWireless(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun setWireless(context: Context, on: Boolean) = runCatching {
        AndroidSettings.Global.putInt(context.contentResolver, "adb_wifi_enabled", if (on) 1 else 0)
    }.isSuccess

    /** Pairs with the phone using the 6-digit code on its pairing screen. Returns null on success, or what went wrong. */
    fun pair(context: Context, port: Int, code: String): String? = runCatching {
        manager(context).pair("127.0.0.1", port, code.trim())
        setPaired(context, true)
        Store.event("monitor", "paired with the phone's Wireless debugging")
        null
    }.getOrElse { "${it.javaClass.simpleName}: ${it.message ?: "pairing was refused (wrong or expired code?)"}" }

    /**
     * Connects (finding the port by itself), switching Wireless debugging on first if the app is
     * allowed to. Returns null when connected, or what the person needs to do.
     */
    @Synchronized
    private fun connect(context: Context): String? {
        val m = manager(context)
        if (runCatching { m.isConnected }.getOrDefault(false)) return null
        if (!wirelessOn(context)) {
            if (!canSwitchWireless(context) || !setWireless(context, true)) {
                return "Wireless debugging is off. Turn it on in Developer options (Wi-Fi must be connected), then try again."
            }
            Thread.sleep(1_500)
            if (!wirelessOn(context)) return "Wireless debugging wouldn't switch on. It needs Wi-Fi to be connected."
        }
        var problem = "Couldn't find the phone's Wireless debugging. Check it's on and Wi-Fi is connected."
        repeat(2) {
            val ok = runCatching { m.connectTls(context.applicationContext, 8_000) }
                .onFailure { problem = if (it.javaClass.simpleName.contains("Pairing")) "The phone no longer accepts this app's pairing. Pair again." else "${it.javaClass.simpleName}: ${it.message}" }
                .getOrDefault(false)
            if (ok) return null
        }
        return problem
    }

    /** The result of running commands: [error] is null when they ran. */
    class Result(val output: List<String>, val error: String?)

    /**
     * Runs commands as the phone's shell (what a computer's "adb shell" gives). If the app
     * switched Wireless debugging on for this, it switches it off again after. Slow; never call
     * it on the main thread.
     */
    @Synchronized
    fun shell(context: Context, vararg commands: String, maxChars: Int = 120_000): Result {
        val wasOn = wirelessOn(context)
        connect(context)?.let {
            if (!wasOn && canSwitchWireless(context)) setWireless(context, false)
            return Result(emptyList(), it)
        }
        val m = manager(context)
        val out = ArrayList<String>()
        var error: String? = null
        for (command in commands) {
            val text = StringBuilder()
            val worker = Thread {
                // The marker at the end proves the command ran to its finish, even when it prints nothing.
                val stream = runCatching { m.openStream("shell:$command 2>&1; echo $DONE") }
                    .getOrElse { error = "${it.javaClass.simpleName}: ${it.message}"; return@Thread }
                // The library reports the normal end of a command as "Stream closed", so reading just stops there.
                runCatching {
                    val input = stream.openInputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        synchronized(text) { if (text.length < maxChars + 64) text.append(String(buf, 0, n)) }
                    }
                }
                runCatching { stream.close() }
            }
            worker.start()
            worker.join(25_000)
            if (worker.isAlive) worker.interrupt()
            val got = synchronized(text) { text.toString() }
            if (error == null && DONE !in got && got.length < maxChars) {
                error = "The command didn't finish (${got.trim().takeLast(120).ifEmpty { "no answer from the phone" }})."
            }
            out += got.replace(DONE, "").trimEnd().take(maxChars)
        }
        runCatching { m.disconnect() }
        if (!wasOn && canSwitchWireless(context)) setWireless(context, false)
        return Result(out, error)
    }
}

/**
 * The pairing step. The phone only shows its pairing code while its "Pair device with pairing
 * code" box is open, so the code is typed into a notification without leaving that box (the
 * same way other apps do it). The port is found automatically.
 */
object Pairing {
    private const val CHANNEL = "pairing"
    private const val ID = 0x5041
    private const val KEY_CODE = "code"
    const val ACTION = "com.notifdoctor.app.PAIR_CODE"

    @Volatile var port = 0; private set
    @Volatile var status = ""; private set
    private var mdns: AdbMdns? = null

    private fun say(text: String) {
        status = text
        Store.changes.value = Store.changes.value + 1
    }

    /** Starts looking for the phone's pairing box and puts up the "enter the code" notification. */
    @Synchronized
    fun start(context: Context) {
        val app = context.applicationContext
        stop()
        port = 0
        say("Waiting for the phone's pairing box. Open Developer options → Wireless debugging → Pair device with pairing code.")
        mdns = AdbMdns(app, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { _, found ->
            if (found > 0 && found != port) {
                port = found
                say("Found the pairing box. Pull down the notifications and type the 6-digit code into \"Enter the pairing code\".")
                notify(app, "Pairing box found. Type the 6-digit code here.", withReply = true)
            }
        }.also { runCatching { it.start() } }
        notify(app, "Open Wireless debugging → Pair device with pairing code. Then type the code here.", withReply = true)
    }

    @Synchronized
    fun stop() {
        mdns?.let { runCatching { it.stop() } }
        mdns = null
    }

    private fun notify(app: Context, text: String, withReply: Boolean) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Pairing", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "For typing in the Wireless debugging pairing code."
                setSound(null, null)
            },
        )
        val b = Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Enter the pairing code")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
        if (withReply) {
            val pi = PendingIntent.getBroadcast(
                app, 1, Intent(app, PairReceiver::class.java).setAction(ACTION),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val input = RemoteInput.Builder(KEY_CODE).setLabel("6-digit code").build()
            b.addAction(Notification.Action.Builder(null, "Type the code", pi).addRemoteInput(input).build())
        }
        runCatching { nm.notify(ID, b.build()) }
    }

    /** Pairs, then gives the app deep mode for good. Used by the notification and by the fields in the app. */
    fun finish(context: Context, code: String, portOverride: Int = 0) {
        val app = context.applicationContext
        val usePort = if (portOverride > 0) portOverride else port
        Thread {
            if (usePort <= 0) {
                say("The pairing box hasn't been found yet. Keep \"Pair device with pairing code\" open, or type its port into the app.")
                notify(app, "Pairing box not found yet. Keep it open and try again.", withReply = true)
                return@Thread
            }
            say("Pairing…")
            val problem = Adb.pair(app, usePort, code.filter { it.isDigit() })
            if (problem != null) {
                say("Pairing didn't work ($problem). The code changes each time the box is opened: try again with the new one.")
                notify(app, "Didn't work. Check the code and try again.", withReply = true)
                return@Thread
            }
            stop()
            say("Paired. Switching deep mode on…")
            notify(app, "Paired. Setting up deep mode…", withReply = false)
            val result = Deep.grantSelf(app)
            say(result)
            notify(app, result, withReply = false)
        }.start()
    }
}

/** Receives the code typed into the pairing notification. */
class PairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence("code")?.toString().orEmpty()
        Pairing.finish(context, code)
    }
}
