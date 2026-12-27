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
                    var added = 0
                    var noClip = 0
                    var already = 0
                    var failed = 0
                    for ((n, t) in tracks.withIndex()) {
                        if (onMain { Library.findSpotify(t.id) } != null) { already++; continue }
                        val label = if (tracks.size > 1) "${n + 1} of ${tracks.size}: ${t.title}" else t.title
                        val id = UUID.randomUUID().toString()
                        try {
                            say("Getting $label")
                            if (tracks.size > 1 || t.coverUrl == null) Spotify.coverFor(t.id)?.let { t.coverUrl = it }
                            t.coverUrl?.let { url -> try { Spotify.download(url, Library.cover(id)) } catch (_: Exception) {} }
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
                            val song = Song(id, t.title, t.artist, "spotify", t.id, true, ms, ready)
                            ui { Library.put(song) }
                        } catch (e: Exception) {
                            failed++
                            Library.audio(id).delete(); Library.cover(id).delete()
                        }
                    }
                    val parts = ArrayList<String>()
                    if (added > 0) parts += if (added == 1) "1 song is ready to play." else "$added songs are ready to play."
                    if (noClip > 0) parts += "$noClip had no preview clip on Spotify; tap one to give it a music file."
                    if (already > 0) parts += "$already already in your list."
                    if (failed > 0) parts += "$failed could not be downloaded."
                    done(if (tracks.size == 1 && added == 1) null else parts.joinToString(" "))
                } catch (e: Exception) {
                    done("Couldn't get that from Spotify: ${e.message ?: e.javaClass.simpleName}")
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
                        val meta = readTags(Library.audio(id), id)
                        say("Building the level for $label")
                        val r = Decoder.analyze(Library.audio(id).path) { p -> say("Building the level for $label (${(p * 100).toInt()}%)") }
                        Library.saveAnalysis(id, r.analysis)
                        val song = Song(id, meta.first ?: name, meta.second ?: "", "file", null, false, r.durationMs, true)
                        ui { Library.put(song) }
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
                    val r = Decoder.analyze(temp.path) { p -> say("Building the level for ${song.title} (${(p * 100).toInt()}%)") }
                    temp.copyTo(Library.audio(songId), overwrite = true)
                    Library.saveAnalysis(songId, r.analysis)
                    if (!Library.cover(songId).exists()) readTags(Library.audio(songId), songId)
                    // The old scores were for a different (shorter) level.
                    ui { Library.put(song.copy(preview = false, ready = true, durationMs = r.durationMs, best = emptyMap())) }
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
