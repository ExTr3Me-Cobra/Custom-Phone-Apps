package com.cobrakeys.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

/** Brings songs in (from a Spotify link or a music file) and builds their levels, in the background. */
object Importer {
    /** What is being worked on right now, or null. */
    val status = mutableStateOf<String?>(null)
    /** A finished/failed note for the player to read, or null. */
    val message = mutableStateOf<String?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val oneAtATime = Mutex()
    private val main = Handler(Looper.getMainLooper())

    private fun ui(block: () -> Unit) = main.post(block)
    private fun say(text: String?) = ui { status.value = text }
    private fun done(text: String?) = ui { status.value = null; if (text != null) message.value = text }

    fun spotify(context: Context, text: String) {
        val app = context.applicationContext
        scope.launch {
            oneAtATime.withLock {
                try {
                    say("Looking it up on Spotify…")
                    val ref = Spotify.resolve(text)
                    if (ref == null) {
                        done("That doesn't look like a Spotify song, album or playlist link.")
                        return@withLock
                    }
                    val tracks = Spotify.fetch(ref)
                    if (tracks.isEmpty()) {
                        done("Spotify didn't share any songs for that link. It may be private, or Spotify changed its page.")
                        return@withLock
                    }
                    say("Looking for your PC…")
                    val pc = Forge.connect(app)
                    var added = 0
                    var full = 0
                    var noClip = 0
                    var already = 0
                    var failed = 0
                    var tooLong = 0
                    var pcProblem: String? = null
                    for ((n, t) in tracks.withIndex()) {
                        if (t.durationMs > MAX_MS) { tooLong++; continue }
                        val old = onMain { Library.findSpotify(t.id) }
                        // A song that is already here as a 30 second clip is upgraded when the PC can be reached.
                        if (old != null && !(pc != null && old.preview)) { already++; continue }
                        val label = if (tracks.size > 1) "${n + 1} of ${tracks.size}: ${t.title}" else t.title
                        val id = old?.id ?: UUID.randomUUID().toString()
                        try {
                            say("Getting $label")
                            if (old == null) {
                                if (tracks.size > 1 || t.coverUrl == null) Spotify.coverFor(t.id)?.let { t.coverUrl = it }
                                t.coverUrl?.let { url -> try { Spotify.download(url, Library.cover(id)) } catch (_: Exception) {} }
                            }
                            val base = old ?: Song(id, t.title, t.artist, "spotify", t.id, true, t.durationMs, false)
                            if (pc != null) {
                                try {
                                    val job = Forge.startJob(pc, Forge.code(app), t.title, t.artist, t.durationMs / 1000.0, t.id)
                                    val song = fromPc(app, pc, job, base, label, fetchSong = true)
                                    ui { Library.putOnTop(song) }
                                    full++
                                    continue
                                } catch (e: Exception) {
                                    pcProblem = e.message ?: e.javaClass.simpleName
                                }
                            }
                            if (old != null) continue      // the clip that is already here stays
                            var ready = false
                            var ms = t.durationMs
                            if (t.previewUrl != null) {
                                Spotify.download(t.previewUrl, Library.audio(id))
                                say("Building the level for $label")
                                val r = Decoder.analyze(Library.audio(id).path)
                                Library.saveAnalysis(id, r.analysis)
                                ms = r.durationMs
                                ready = true
                                added++
                            } else noClip++
                            val song = base.copy(durationMs = ms, ready = ready)
                            ui { Library.putOnTop(song) }
                        } catch (e: Exception) {
                            failed++
                            if (old == null) { Library.audio(id).delete(); Library.cover(id).delete() }
                        }
                    }
                    val parts = ArrayList<String>()
                    if (full > 0) parts += if (full == 1) "1 full song is ready." else "$full full songs are ready."
                    if (added > 0) parts += if (added == 1) "1 song is ready as a 30 second clip." else "$added songs are ready as 30 second clips."
                    if (pcProblem != null) parts += "Your PC couldn't do ${if (tracks.size == 1) "it" else "some"}: $pcProblem"
                    else if (pc == null && Forge.isSetUp(app) && added > 0) parts += "Your PC wasn't reachable, so no full songs this time. Open a song later and tap \"Get the full song from my PC\"."
                    if (noClip > 0) parts += "$noClip had no preview clip on Spotify; tap one to give it a music file."
                    if (already > 0) parts += "$already already in your list."
                    if (failed > 0) parts += "$failed could not be downloaded."
                    if (tooLong > 0) parts += if (tracks.size == 1) "That song is longer than 10 minutes, so it wasn't added." else "$tooLong longer than 10 minutes were left out."
                    val quiet = tracks.size == 1 && pcProblem == null && (full == 1 || (added == 1 && !Forge.isSetUp(app)))
                    done(if (quiet) null else parts.joinToString(" "))
                } catch (e: Exception) {
                    done("Couldn't get that from Spotify: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    /** No song longer than this is taken in. */
    const val MAX_MS = 10 * 60 * 1000
    private const val TOO_LONG = "it is longer than 10 minutes"

    /** A file's length in ms as its own header states it; 0 when it doesn't say. */
    private fun statedLength(file: File): Int = try {
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(file.path)
            r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toIntOrNull() ?: 0
        } finally { r.release() }
    } catch (_: Exception) { 0 }

    private val YOUTUBE = Regex("""https?://(?:www\.|m\.|music\.)?(?:youtube\.com/(?:watch\?[^\s]*v=|shorts/|live/|embed/)|youtu\.be/)([\w-]{6,20})[^\s]*""")
    fun looksLikeYouTube(text: String) = YOUTUBE.containsMatchIn(text)

    /** A YouTube link: the PC fetches that video, and it becomes a song here. */
    fun youtube(context: Context, text: String) {
        val app = context.applicationContext
        scope.launch {
            oneAtATime.withLock {
                val id = UUID.randomUUID().toString()
                try {
                    val found = YOUTUBE.find(text)
                    if (found == null) { done("That doesn't look like a link to a YouTube video."); return@withLock }
                    say("Looking for your PC…")
                    val pc = Forge.connect(app)
                    if (pc == null) {
                        done("A YouTube link needs your PC: it fetches the song. Is Cobra Keys Forge running, and is the phone on the same Wi-Fi?")
                        return@withLock
                    }
                    val code = Forge.code(app)
                    val video = found.groupValues[1]
                    val job = Forge.startUrl(pc, code, "https://www.youtube.com/watch?v=$video")
                    val base = Song(id, "YouTube song", "", "file", null, false, 0, false)
                    val song = fromPc(app, pc, job, base, "YouTube song", fetchSong = true)
                    val named = Forge.poll(pc, code, job.id)
                    try { Spotify.download("https://i.ytimg.com/vi/$video/hqdefault.jpg", Library.cover(id)) } catch (_: Exception) {}
                    ui { Library.putOnTop(song.copy(title = named.title.ifEmpty { "YouTube song" }, artist = named.artist)) }
                    done(null)
                } catch (e: Exception) {
                    Library.audio(id).delete(); Library.cover(id).delete()
                    done("Your PC couldn't get that video: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    fun files(context: Context, uris: List<Uri>) {
        val app = context.applicationContext
        scope.launch {
            oneAtATime.withLock {
                var failed = 0
                var lastError = ""
                for ((n, uri) in uris.withIndex()) {
                    val id = UUID.randomUUID().toString()
                    try {
                        val name = displayName(app, uri)
                        val label = if (uris.size > 1) "${n + 1} of ${uris.size}: $name" else name
                        say("Copying $label")
                        copy(app, uri, Library.audio(id))
                        if (statedLength(Library.audio(id)) > MAX_MS) throw java.io.IOException(TOO_LONG)
                        val meta = readTags(Library.audio(id), id)
                        say("Building the level for $label")
                        val r = Decoder.analyze(Library.audio(id).path) { p -> say("Building the level for $label (${(p * 100).toInt()}%)") }
                        if (r.durationMs > MAX_MS) throw java.io.IOException(TOO_LONG)
                        Library.saveAnalysis(id, r.analysis)
                        val song = Song(id, meta.first ?: name, meta.second ?: "", "file", null, false, r.durationMs, true)
                        ui { Library.putOnTop(song) }
                    } catch (e: Exception) {
                        failed++
                        lastError = e.message ?: e.javaClass.simpleName
                        Library.audio(id).delete(); Library.cover(id).delete()
                    }
                }
                done(if (failed > 0) "Couldn't use ${if (failed == 1) "that file" else "$failed of the files"}: $lastError" else null)
            }
        }
    }

    /**
     * Waits for the PC to finish a song, then fetches it: the song itself (when [fetchSong]) and each
     * instrument. Every one is listened to here to find its notes; the instrument files are not kept.
     * Returns the song as it should now be saved.
     */
    private fun fromPc(app: Context, pc: Forge.Pc, first: Forge.Status, song: Song, label: String, fetchSong: Boolean): Song {
        val code = Forge.code(app)
        var job = first
        val started = System.currentTimeMillis()
        while (job.state != "done") {
            if (job.state == "error") throw java.io.IOException(job.message.ifEmpty { "it could not make this song" })
            if (System.currentTimeMillis() - started > 30 * 60 * 1000) throw java.io.IOException("it took too long")
            val pct = job.progress?.let { " (${(it * 100).toInt()}%)" } ?: ""
            say("$label\nPC: ${job.message}$pct")
            Thread.sleep(700)
            job = Forge.poll(pc, code, job.id)
        }
        val temp = File(app.cacheDir, "from-pc.audio")
        try {
            var ms = song.durationMs
            if (fetchSong) {
                say("$label\nFetching the song from your PC")
                Forge.fetch(pc, code, job.id, job.song ?: throw java.io.IOException("it sent no song"), temp)
                say("$label\nBuilding the levels")
                if (statedLength(temp) > MAX_MS) throw java.io.IOException(TOO_LONG)
                val r = Decoder.analyze(temp.path)
                if (r.durationMs > MAX_MS) throw java.io.IOException(TOO_LONG)
                temp.copyTo(Library.audio(song.id), overwrite = true)
                Library.saveAnalysis(song.id, r.analysis)
                ms = r.durationMs
            }
            val stems = ArrayList<String>()
            for ((n, stem) in job.stems.withIndex()) {
                if (!Regex("[a-z]{2,12}").matches(stem.name)) continue
                say("$label\nBuilding the ${stem.name} levels (${n + 1} of ${job.stems.size})")
                try {
                    Forge.fetch(pc, code, job.id, stem.file, temp)
                    Library.saveAnalysis(song.id, Decoder.analyze(temp.path).analysis, stem.name)
                    stems += stem.name
                } catch (_: Exception) {
                    // One instrument failing doesn't spoil the song.
                }
            }
            // Scores for the 30 second clip were for a different level.
            val best = if (fetchSong && song.preview) emptyMap() else song.best
            return song.copy(preview = if (fetchSong) false else song.preview, ready = true, durationMs = ms, stems = stems, best = best)
        } finally {
            temp.delete()
        }
    }

    /**
     * For a song already in the list: has the PC fetch the full song (a Spotify song that is only a clip)
     * or split the song's own file into instruments (a music file).
     */
    fun upgradeOnPc(context: Context, songId: String) {
        val app = context.applicationContext
        scope.launch {
            oneAtATime.withLock {
                try {
                    val song = onMain { Library.find(songId) } ?: return@withLock
                    say("Looking for your PC…")
                    val pc = Forge.connect(app)
                    if (pc == null) {
                        done("Couldn't reach your PC. Is Cobra Keys Forge running, and is the phone on the same Wi-Fi?")
                        return@withLock
                    }
                    val code = Forge.code(app)
                    val fromYouTube = song.source == "spotify" && song.preview
                    val job = if (fromYouTube) {
                        // The song's real length (the clip here is only 30 seconds) helps pick the right match.
                        val seconds = try {
                            Spotify.fetch(Spotify.Ref("track", song.spotifyId ?: "")).firstOrNull()?.durationMs?.div(1000.0) ?: 0.0
                        } catch (_: Exception) { 0.0 }
                        Forge.startJob(pc, code, song.title, song.artist, seconds, song.spotifyId ?: song.id)
                    }
                    else {
                        say("${song.title}\nSending the song to your PC")
                        Forge.upload(pc, code, Library.audio(song.id), song.title)
                    }
                    val updated = fromPc(app, pc, job, song, song.title, fetchSong = fromYouTube)
                    ui { Library.putOnTop(updated) }
                    done(if (Forge.SPLIT && updated.stems.isEmpty()) "Your PC finished, but found no separate instruments in this song." else null)
                } catch (e: Exception) {
                    done("Your PC couldn't do it: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    /** Listens to a song's own sound again and makes its levels afresh; its best scores go, since the levels change. */
    fun relisten(context: Context, songId: String) {
        scope.launch {
            oneAtATime.withLock {
                try {
                    val song = onMain { Library.find(songId) } ?: return@withLock
                    val r = Decoder.analyze(Library.audio(songId).path) { p -> say("Rebuilding the levels for ${song.title} (${(p * 100).toInt()}%)") }
                    Library.saveAnalysis(songId, r.analysis)
                    Library.levels(song)
                    ui { Library.putOnTop(song.copy(durationMs = r.durationMs, best = emptyMap())) }
                    done(null)
                } catch (e: Exception) {
                    done("Couldn't rebuild that song: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * Makes every song's levels afresh with the level maker this app has now, one song after another. A song's
     * saved listening is used when it is there (the sound hasn't changed), so this is quick; best scores go,
     * since the levels change. The list keeps its order.
     */
    fun rebuildAll(context: Context) {
        scope.launch {
            oneAtATime.withLock {
                val all = onMain { Library.songs.filter { it.ready } }
                var made = 0
                var failed = 0
                for ((n, song) in all.withIndex().reversed()) {
                    try {
                        say("Rebuilding levels: ${all.size - n} of ${all.size}\n${song.title}")
                        var ms = song.durationMs
                        if (Library.loadAnalysis(song.id) == null) {
                            val r = Decoder.analyze(Library.audio(song.id).path)
                            Library.saveAnalysis(song.id, r.analysis)
                            ms = r.durationMs
                        } else Library.forgetLevels(song.id)
                        if (Library.levels(song) == null) throw java.io.IOException("no levels")
                        ui { Library.putOnTop(song.copy(durationMs = ms, best = emptyMap())) }
                        made++
                    } catch (_: Exception) {
                        failed++
                    }
                }
                done((if (made == 1) "1 song was rebuilt." else "$made songs were rebuilt.") + if (failed > 0) " $failed could not be." else "")
            }
        }
    }

    /** Swaps a song's sound for a music file of the whole song. */
    fun attach(context: Context, songId: String, uri: Uri) {
        val app = context.applicationContext
        scope.launch {
            oneAtATime.withLock {
                val temp = File(app.cacheDir, "attach.audio")
                try {
                    val song = onMain { Library.find(songId) } ?: return@withLock
                    say("Copying the file for ${song.title}")
                    copy(app, uri, temp)
                    if (statedLength(temp) > MAX_MS) throw java.io.IOException(TOO_LONG)
                    val r = Decoder.analyze(temp.path) { p -> say("Building the level for ${song.title} (${(p * 100).toInt()}%)") }
                    if (r.durationMs > MAX_MS) throw java.io.IOException(TOO_LONG)
                    temp.copyTo(Library.audio(songId), overwrite = true)
                    Library.saveAnalysis(songId, r.analysis)
                    if (!Library.cover(songId).exists()) readTags(Library.audio(songId), songId)
                    // The old scores were for a different (shorter) level.
                    ui { Library.putOnTop(song.copy(preview = false, ready = true, durationMs = r.durationMs, best = emptyMap(), stems = emptyList())) }
                    done(null)
                } catch (e: Exception) {
                    done("Couldn't use that file: ${e.message ?: e.javaClass.simpleName}")
                } finally {
                    temp.delete()
                }
            }
        }
    }

    private suspend fun <T> onMain(block: () -> T): T = kotlinx.coroutines.withContext(Dispatchers.Main) { block() }

    private fun copy(context: Context, uri: Uri, to: File) {
        val input = context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("The file could not be opened.")
        input.use { inp -> to.outputStream().use { inp.copyTo(it) } }
    }

    private fun displayName(context: Context, uri: Uri): String {
        var name: String? = null
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        } catch (_: Exception) {
        }
        return (name ?: uri.lastPathSegment ?: "Song").substringBeforeLast('.')
    }

    /** Title and artist stored inside the file; also saves its cover picture if it has one. */
    private fun readTags(file: File, id: String): Pair<String?, String?> {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.path)
            val title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()?.ifEmpty { null }
            val artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()?.ifEmpty { null }
            r.embeddedPicture?.let { bytes ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
                var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (bmp != null) {
                    if (bmp.width > 400) bmp = Bitmap.createScaledBitmap(bmp, 400, 400 * bmp.height / bmp.width, true)
                    Library.cover(id).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                }
            }
            return title to artist
        } catch (_: Exception) {
            return null to null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }
}
