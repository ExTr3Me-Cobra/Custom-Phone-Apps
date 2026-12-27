package com.cobrakeys.app.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/**
 * Talks to Cobra Keys Forge, the helper program on the player's PC. The PC finds a song on YouTube,
 * downloads it and splits it into instruments; the phone fetches the results over the home Wi-Fi.
 */
object Forge {
    const val PORT = 47707

    class Pc(val host: String, val name: String, val paired: Boolean, val device: String?)
    class Stem(val name: String, val file: String)
    class Status(
        val id: String, val state: String, val message: String, val progress: Double?,
        val song: String?, val stems: List<Stem>, val matchTitle: String?,
        val title: String = "", val artist: String = "",
    )

    fun host(c: Context): String = Settings.prefs(c).getString("forgeHost", "") ?: ""
    fun code(c: Context): String = Settings.prefs(c).getString("forgeCode", "") ?: ""
    fun name(c: Context): String = Settings.prefs(c).getString("forgeName", "") ?: ""
    fun isSetUp(c: Context) = code(c).length == 6

    fun save(c: Context, host: String, name: String, code: String? = null) = Settings.prefs(c).edit {
        putString("forgeHost", host)
        putString("forgeName", name)
        if (code != null) putString("forgeCode", code)
    }

    fun forget(c: Context) = Settings.prefs(c).edit { remove("forgeHost"); remove("forgeName"); remove("forgeCode") }

    /** Shouts "is there a Cobra Keys PC here?" on the Wi-Fi and returns the address of the one that answers. */
    fun discover(): Pair<String, String>? {
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 700
                val ask = "COBRA_KEYS_FIND".toByteArray()
                val targets = HashSet<InetAddress>()
                targets += InetAddress.getByName("255.255.255.255")
                try {
                    for (nic in NetworkInterface.getNetworkInterfaces()) {
                        if (!nic.isUp || nic.isLoopback) continue
                        for (a in nic.interfaceAddresses) a.broadcast?.let { targets += it }
                    }
                } catch (_: Exception) {
                }
                val buf = ByteArray(512)
                repeat(3) {
                    for (t in targets) try { socket.send(DatagramPacket(ask, ask.size, t, PORT)) } catch (_: Exception) {}
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val doc = JSONObject(String(packet.data, 0, packet.length))
                        if (doc.optString("app") == "cobra-keys-forge") {
                            return packet.address.hostAddress!! to doc.optString("name", "PC")
                        }
                    } catch (_: SocketTimeoutException) {
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    /** Asks the PC at [host] who it is and whether [code] is right. Null if nothing answers there. */
    fun hello(host: String, code: String): Pc? = try {
        val doc = JSONObject(String(request("GET", host, code, "/hello", timeout = 2500)))
        if (doc.optString("app") != "cobra-keys-forge") null
        else Pc(host, doc.optString("name", "PC"), doc.optBoolean("paired"), doc.optString("device").ifEmpty { null })
    } catch (_: Exception) {
        null
    }

    /**
     * The PC, ready to use, or null when it can't be reached (off, or the phone is away from home).
     * A PC whose address changed since last time is found again by itself.
     */
    fun connect(c: Context): Pc? {
        if (!isSetUp(c)) return null
        val code = code(c)
        val saved = host(c)
        if (saved.isNotEmpty()) hello(saved, code)?.let { if (it.paired) return it }
        val found = discover() ?: return null
        val pc = hello(found.first, code) ?: return null
        if (!pc.paired) return null
        save(c, pc.host, pc.name)
        return pc
    }

    /**
     * Whether the PC splits songs into instruments, for levels that follow one instrument. Off for now:
     * the PC only fetches the whole song, which is quicker, and every level follows the whole song.
     */
    const val SPLIT = false

    fun startJob(pc: Pc, code: String, title: String, artist: String, seconds: Double, key: String): Status {
        val body = JSONObject().put("title", title).put("artist", artist).put("seconds", seconds).put("key", key).put("split", SPLIT)
        return status(JSONObject(String(request("POST", pc.host, code, "/jobs", body.toString().toByteArray()))))
    }

    /** Has the PC fetch one YouTube video, named by its link. */
    fun startUrl(pc: Pc, code: String, url: String): Status {
        val body = JSONObject().put("url", url).put("split", SPLIT)
        return status(JSONObject(String(request("POST", pc.host, code, "/jobs", body.toString().toByteArray()))))
    }

    fun upload(pc: Pc, code: String, file: File, title: String): Status {
        val path = "/upload?title=" + URLEncoder.encode(title, "UTF-8") + "&ext=audio"
        val c = open("POST", pc.host, code, path, 600000)
        try {
            c.doOutput = true
            c.setFixedLengthStreamingMode(file.length())
            c.setRequestProperty("Content-Type", "application/octet-stream")
            file.inputStream().use { inp -> c.outputStream.use { inp.copyTo(it, 64 * 1024) } }
            if (c.responseCode !in 200..299) throw java.io.IOException("The PC answered with error ${c.responseCode}.")
            return status(JSONObject(c.inputStream.bufferedReader().use { it.readText() }))
        } finally {
            c.disconnect()
        }
    }

    fun poll(pc: Pc, code: String, id: String) = status(JSONObject(String(request("GET", pc.host, code, "/jobs/$id"))))

    fun fetch(pc: Pc, code: String, id: String, name: String, to: File) {
        val c = open("GET", pc.host, code, "/jobs/$id/file/$name", 120000)
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("The PC answered with error ${c.responseCode}.")
            c.inputStream.use { inp -> to.outputStream().use { inp.copyTo(it, 64 * 1024) } }
        } finally {
            c.disconnect()
        }
    }

    private fun status(o: JSONObject): Status {
        val stems = ArrayList<Stem>()
        o.optJSONArray("stems")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { stems += Stem(it.optString("name"), it.optString("file")) }
        }
        return Status(
            o.optString("id"), o.optString("state"), o.optString("message"),
            if (o.isNull("progress")) null else o.optDouble("progress"),
            o.optString("song").ifEmpty { null }, stems,
            o.optJSONObject("match")?.optString("title")?.ifEmpty { null },
            o.optString("title"), o.optString("artist"),
        )
    }

    private fun open(method: String, host: String, code: String, path: String, timeout: Int): HttpURLConnection {
        val c = URL("http://$host:$PORT$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = minOf(timeout, 4000)
        c.readTimeout = timeout
        c.setRequestProperty("X-Cobra-Code", code)
        return c
    }

    private fun request(method: String, host: String, code: String, path: String, body: ByteArray? = null, timeout: Int = 20000): ByteArray {
        val c = open(method, host, code, path, timeout)
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body) }
            }
            val code2 = c.responseCode
            if (code2 == 401) throw java.io.IOException("The PC says the code is wrong.")
            if (code2 !in 200..299) throw java.io.IOException("The PC answered with error $code2.")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}
