package com.cobrakeys.app.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.IntentCompat
import androidx.core.content.edit
import com.cobrakeys.app.data.Importer
import com.cobrakeys.app.data.Library
import com.cobrakeys.app.data.Settings
import com.cobrakeys.app.data.Song
import com.cobrakeys.app.data.Spotify
import com.cobrakeys.app.game.GameActivity
import com.cobrakeys.app.level.Difficulty
import com.cobrakeys.app.level.Part
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Library.init(applicationContext)
        enableEdgeToEdge()
        setContent { CobraTheme { App() } }
        if (savedInstanceState == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** Something was shared to the game: a Spotify link, or music files. */
    private fun handle(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                if (uri != null) Importer.files(this, listOf(uri))
                else if (text != null) {
                    if (Spotify.looksLikeSpotify(text)) Importer.spotify(this, text)
                    else Importer.message.value = "That wasn't a Spotify link. In Spotify, open a song's ⋮ menu, tap Share, then Cobra Keys."
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (!uris.isNullOrEmpty()) Importer.files(this, uris)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App() {
    val context = LocalContext.current
    var showSpotify by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<String?>(null) }
    val status by Importer.status
    val message by Importer.message

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) Importer.files(context, uris)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cobra Keys", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Background),
            )
        },
        bottomBar = {
            Surface(color = Background) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { showSpotify = true }, modifier = Modifier.weight(1f).height(54.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) { Text("Add from Spotify", fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = { pickFiles.launch(arrayOf("audio/*")) }, modifier = Modifier.weight(1f).height(54.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) { Text("Add music file", fontSize = 15.sp) }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (status != null) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp)).background(Card).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(status ?: "", maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (Library.songs.isEmpty()) Empty()
            else LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(Library.songs, key = { it.id }) { song -> SongRow(song) { opened = song.id } }
            }
        }
    }

    if (showSpotify) SpotifyDialog { showSpotify = false }
    if (showSettings) SettingsSheet { showSettings = false }
    opened?.let { id ->
        val song = Library.songs.firstOrNull { it.id == id }
        if (song == null) opened = null else SongSheet(song) { opened = null }
    }
    message?.let { text ->
        AlertDialog(
            onDismissRequest = { Importer.message.value = null },
            confirmButton = { TextButton(onClick = { Importer.message.value = null }) { Text("OK") } },
            text = { Text(text) },
        )
    }
}

@Composable
private fun Empty() {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("No songs yet", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text(
            "In Spotify, open a song, album or playlist, tap Share and pick Cobra Keys. " +
                "Or use the buttons below. The game listens to each song and builds the tiles for it.",
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Cover(song: Song, size: Int) {
    val file = Library.cover(song.id)
    val bitmap = remember(song.id, file.lastModified()) {
        if (file.exists()) try { BitmapFactory.decodeFile(file.path)?.asImageBitmap() } catch (_: Exception) { null } else null
    }
    val shape = RoundedCornerShape(10.dp)
    if (bitmap != null) Image(
        bitmap, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(size.dp).clip(shape),
    ) else Box(
        Modifier.size(size.dp).clip(shape).background(Color(0xFF1E2A23)), contentAlignment = Alignment.Center,
    ) { Text("♪", fontSize = (size / 2.4f).sp, color = Green) }
}

private fun length(ms: Int): String {
    val s = ms / 1000
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

@Composable
private fun SongRow(song: Song, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card).clickable(onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(song, 56)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (song.artist.isNotEmpty()) Text(
                song.artist, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    !song.ready -> "Needs a music file"
                    song.preview -> "30 second clip"
                    else -> "Full song · " + length(song.durationMs)
                },
                fontSize = 12.sp, color = if (song.ready) MaterialTheme.colorScheme.onSurfaceVariant else Gold,
            )
        }
        val stars = song.best.values.maxOfOrNull { it.stars } ?: 0
        if (stars > 0) Row {
            for (k in 1..3) Icon(
                Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(18.dp),
                tint = if (k <= stars) Gold else Color(0xFF2A3630),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SongSheet(song: Song, close: () -> Unit) {
    val context = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }
    var part by remember { mutableStateOf(Part.entries.firstOrNull { it.name == Settings.part(context) } ?: Part.ALL) }
    val pickFull = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            Importer.attach(context, song.id, uri)
            close()
        }
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = Card) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Cover(song, 72)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(song.title, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (song.artist.isNotEmpty()) Text(song.artist, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (song.ready) {
                Text("Tiles follow", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (p in Part.entries) FilterChip(
                        selected = part == p,
                        onClick = { part = p; Settings.prefs(context).edit { putString("part", p.name) } },
                        label = { Text(p.label, fontSize = 13.sp, maxLines = 1) },
                    )
                }
                for (d in Difficulty.entries) {
                    val best = song.best[if (part == Part.ALL) d.name else part.name + "_" + d.name]
                    Button(
                        onClick = {
                            close()
                            context.startActivity(
                                Intent(context, GameActivity::class.java).putExtra("song", song.id).putExtra("difficulty", d.name).putExtra("part", part.name)
                            )
                        },
                        modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(d.label, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        if (best != null) Text("Best ${best.score} · ${best.accuracy}%", fontSize = 13.sp)
                    }
                }
            } else Text(
                "Spotify has no preview clip for this song, so there is nothing to play yet. " +
                    "Give it a music file of the song and the game will build its level.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (song.preview) {
                if (song.ready) Text(
                    "This is Spotify's 30 second clip. Have the song as a music file? Add it to play the whole thing.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { pickFull.launch(arrayOf("audio/*")) },
                    modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(14.dp),
                ) { Text("Use a music file of the full song") }
            }
            TextButton(onClick = { confirmDelete = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Remove from my songs", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Remove this song?") },
        text = { Text("\"${song.title}\" and its scores will be removed from Cobra Keys.") },
        confirmButton = {
            TextButton(onClick = { confirmDelete = false; close(); Library.delete(song.id) }) {
                Text("Remove", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Keep") } },
    )
}

@Composable
private fun SpotifyDialog(close: () -> Unit) {
    val context = LocalContext.current
    var link by remember {
        // If a Spotify link was just copied, it is filled in already.
        val clip = try {
            context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
        } catch (_: Exception) { null }
        mutableStateOf(if (clip != null && Spotify.looksLikeSpotify(clip)) clip.trim() else "")
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Add from Spotify") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Easiest: in Spotify, tap Share on a song, album or playlist and pick Cobra Keys.\n\n" +
                        "Or paste a Spotify link here:"
                )
                OutlinedTextField(
                    value = link, onValueChange = { link = it }, singleLine = true,
                    placeholder = { Text("https://open.spotify.com/…") }, modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Spotify only gives other apps a 30 second clip of each song, so that is what you play. " +
                        "The game repeats the clip three times, faster each time.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = link.isNotBlank(), onClick = {
                if (Spotify.looksLikeSpotify(link)) Importer.spotify(context, link)
                else Importer.message.value = "That doesn't look like a Spotify link."
                close()
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(close: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Settings.prefs(context) }
    var speed by remember { mutableFloatStateOf(Settings.speed(context).toFloat()) }
    var offset by remember { mutableFloatStateOf(Settings.offset(context).toFloat()) }
    var noFail by remember { mutableStateOf(Settings.noFail(context)) }
    var buzz by remember { mutableStateOf(Settings.buzz(context)) }
    var loop by remember { mutableStateOf(Settings.loopClips(context)) }

    ModalBottomSheet(onDismissRequest = close, containerColor = Card) {
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Settings", fontSize = 20.sp, fontWeight = FontWeight.Bold)

            Spacer(Modifier.height(6.dp))
            Text("Tile speed: " + listOf("Slowest", "Slow", "Medium", "Fast", "Fastest")[speed.roundToInt() - 1], fontWeight = FontWeight.SemiBold)
            Text("How fast tiles fall. The song itself doesn't change.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(
                value = speed, onValueChange = { speed = it.roundToInt().toFloat() }, valueRange = 1f..5f, steps = 3,
                onValueChangeFinished = { prefs.edit { putInt("speed", speed.roundToInt()) } },
            )

            val ms = offset.roundToInt()
            Text(
                "Sound timing: " + if (ms == 0) "no change" else if (ms > 0) "tiles $ms ms later" else "tiles ${-ms} ms earlier",
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "If tiles reach the line before you hear the note (common with Bluetooth earbuds), slide right. " +
                    "If they arrive after it, slide left.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = offset, onValueChange = { offset = (it / 10).roundToInt() * 10f }, valueRange = -300f..400f,
                onValueChangeFinished = { prefs.edit { putInt("offset", offset.roundToInt()) } },
            )

            Toggle("Practice mode", "No hearts, so the song never ends early. Scores aren't saved.", noFail) {
                noFail = it; prefs.edit { putBoolean("noFail", it) }
            }
            Toggle("Repeat short clips", "Plays a 30 second clip three times, a little faster each time.", loop) {
                loop = it; prefs.edit { putBoolean("loopClips", it) }
            }
            Toggle("Buzz on a mistake", "A short vibration when you miss.", buzz) {
                buzz = it; prefs.edit { putBoolean("buzz", it) }
            }
        }
    }
}

@Composable
private fun Toggle(title: String, detail: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(detail, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = value, onCheckedChange = set)
    }
}
