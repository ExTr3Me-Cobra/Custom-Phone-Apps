package com.cobrakeys.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Reads a shared Spotify link. Spotify does not hand full songs to other apps, so what comes back
 * is what its own "embed" player shows the public: title, artist, cover, and a 30 second preview clip.
 */
object Spotify {
    class Ref(val type: String, val id: String)
    class Track(val id: String, val title: String, val artist: String, val previewUrl: String?, var coverUrl: String?, val durationMs: Int)

    private val LINK = Regex("(?:open\\.spotify\\.com/(?:intl-[A-Za-z-]+/)?(?:embed/)?|spotify:)(track|playlist|album)[/:]([A-Za-z0-9]{22})")
    private val SHORT = Regex("https?://(?:spotify\\.link|spotify\\.app\\.link)/[A-Za-z0-9_-]+")
    private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"

    fun findRef(text: String): Ref? = LINK.find(text)?.let { Ref(it.groupValues[1], it.groupValues[2]) }

    fun looksLikeSpotify(text: String) = findRef(text) != null || SHORT.containsMatchIn(text)

    /** Finds the song, album or playlist a piece of shared text points at. Short links are followed. */
    fun resolve(text: String): Ref? {
        findRef(text)?.let { return it }
        val short = SHORT.find(text)?.value ?: return null
        val (finalUrl, body) = get(short)
        return findRef(finalUrl) ?: findRef(body)
    }

    fun fetch(ref: Ref): List<Track> {
        val (_, html) = get("https://open.spotify.com/embed/${ref.type}/${ref.id}")
        val tracks = parseEmbed(html, ref)
        if (tracks.isEmpty() && ref.type == "track") {
            // The page changed shape. The title at least comes from Spotify's official link-preview service.
            val o = oembed(ref.id) ?: return emptyList()
            return listOf(Track(ref.id, o.optString("title", "Spotify song"), "", null, o.optString("thumbnail_url").ifEmpty { null }, 0))
        }
        return tracks
    }

    fun coverFor(trackId: String): String? = oembed(trackId)?.optString("thumbnail_url")?.ifEmpty { null }

    private fun oembed(trackId: String): JSONObject? = try {
        val url = URLEncoder.encode("https://open.spotify.com/track/$trackId", "UTF-8")
        JSONObject(get("https://open.spotify.com/oembed?url=$url").second)
    } catch (_: Exception) {
        null
    }

    /** Pulls the songs out of an embed page. Written to cope with the page being rearranged. */
    fun parseEmbed(html: String, ref: Ref): List<Track> {
        val roots = ArrayList<Any>()
        val scripts = Regex("<script[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
        for (m in scripts.findAll(html)) {
            val body = m.groupValues[1].trim()
            if (body.length < 50) continue
            if (body.startsWith("{") || body.startsWith("[")) {
                try { roots += if (body.startsWith("{")) JSONObject(body) else JSONArray(body) } catch (_: Exception) {}
            } else if (!body.contains(' ') && !body.contains('(')) {
                // Some Spotify pages wrap their data in base64.
                try {
                    val text = String(java.util.Base64.getDecoder().decode(body))
                    if (text.startsWith("{")) roots += JSONObject(text)
                } catch (_: Exception) {}
            }
        }

        var fallbackCover: String? = null
        for (root in roots) {
            val list = findObject(root) { it.optJSONArray("trackList") != null }
            if (list != null) {
                fallbackCover = cover(list)
                val arr = list.getJSONArray("trackList")
                val out = ArrayList<Track>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    track(o, null, fallbackCover)?.let { out += it }
                }
                if (out.isNotEmpty()) return out
            }
        }
        if (ref.type == "track") {
            for (root in roots) {
                val o = findObject(root) { it.has("audioPreview") && (it.has("title") || it.has("name")) }
                    ?: findObject(root) { it.optString("uri") == "spotify:track:${ref.id}" && (it.has("title") || it.has("name")) }
                if (o != null) track(o, ref.id, null)?.let { return listOf(it) }
            }
            // Last resort: look for the clip's address anywhere in the page.
            val m = Regex("\"audioPreview\"\\s*:\\s*\\{[^}]*?\"url\"\\s*:\\s*\"([^\"]+)\"").find(html)
            if (m != null) {
                val url = m.groupValues[1].replace("\\u002F", "/").replace("\\/", "/")
                val title = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)?.trim() ?: "Spotify song"
                return listOf(Track(ref.id, title, "", url, null, 0))
            }
        }
        return emptyList()
    }

    private fun track(o: JSONObject, knownId: String?, fallbackCover: String?): Track? {
        val uri = o.optString("uri")
        val id = Regex("spotify:track:([A-Za-z0-9]{22})").find(uri)?.groupValues?.get(1) ?: knownId ?: return null
        val title = o.optString("title").ifEmpty { o.optString("name") }.ifEmpty { return null }
        var artist = o.optString("subtitle")
        if (artist.isEmpty()) {
            val artists = o.optJSONArray("artists")
            if (artists != null) {
                val names = ArrayList<String>()
                for (i in 0 until artists.length()) artists.optJSONObject(i)?.optString("name")?.takeIf { it.isNotEmpty() }?.let { names += it }
                artist = names.joinToString(", ")
            }
        }
        val preview = o.optJSONObject("audioPreview")?.optString("url")?.takeIf { it.startsWith("http") }
        return Track(id, title, artist.replace('\u00a0', ' '), preview, cover(o) ?: fallbackCover, o.optInt("duration"))
    }

    /** The cover picture closest to 300 pixels wide. */
    private fun cover(o: JSONObject): String? {
        val lists = listOf(
            o.optJSONObject("visualIdentity")?.optJSONArray("image"),
            o.optJSONObject("coverArt")?.optJSONArray("sources"),
            o.optJSONArray("images"),
        )
        for (arr in lists) {
            if (arr == null || arr.length() == 0) continue
            var best: String? = null
            var bestDist = Int.MAX_VALUE
            for (i in 0 until arr.length()) {
                val img = arr.optJSONObject(i) ?: continue
                val url = img.optString("url").takeIf { it.startsWith("http") } ?: continue
                val w = img.optInt("maxWidth", img.optInt("width", 300))
                val dist = kotlin.math.abs(w - 300)
                if (dist < bestDist) { bestDist = dist; best = url }
            }
            if (best != null) return best
        }
        return null
    }

    private fun findObject(node: Any?, depth: Int = 0, test: (JSONObject) -> Boolean): JSONObject? {
        if (depth > 12) return null
        if (node is JSONObject) {
            if (test(node)) return node
            for (k in node.keys()) findObject(node.opt(k), depth + 1, test)?.let { return it }
        } else if (node is JSONArray) {
            for (i in 0 until minOf(node.length(), 200)) findObject(node.opt(i), depth + 1, test)?.let { return it }
        }
        return null
    }

    /** Returns the address the request ended up at, and the page. */
    fun get(address: String): Pair<String, String> {
        var url = address
        repeat(6) {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 15000
                c.readTimeout = 20000
                c.setRequestProperty("User-Agent", AGENT)
                c.setRequestProperty("Accept-Language", "en")
                val code = c.responseCode
                if (code in 300..399) {
                    val next = c.getHeaderField("Location") ?: throw java.io.IOException("Spotify sent an empty redirect.")
                    url = URL(URL(url), next).toString()
                    return@repeat
                }
                if (code !in 200..299) throw java.io.IOException("Spotify answered with error $code.")
                return url to c.inputStream.bufferedReader().use { it.readText() }
            } finally {
                c.disconnect()
            }
        }
        throw java.io.IOException("Too many redirects.")
    }

    fun download(address: String, to: File) {
        val c = URL(address).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15000
            c.readTimeout = 30000
            c.setRequestProperty("User-Agent", AGENT)
            if (c.responseCode !in 200..299) throw java.io.IOException("Download failed with error ${c.responseCode}.")
            c.inputStream.use { inp -> to.outputStream().use { inp.copyTo(it) } }
        } finally {
            c.disconnect()
        }
    }
}
