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
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.cobrakeys.app.R
import androidx.core.content.edit
import com.cobrakeys.app.data.Importer
import com.cobrakeys.app.data.Library
import com.cobrakeys.app.data.Settings
import com.cobrakeys.app.data.Song
import com.cobrakeys.app.data.Spotify
import com.cobrakeys.app.game.GameActivity
import com.cobrakeys.app.level.Difficulty
import com.cobrakeys.app.level.Parts
import com.cobrakeys.app.data.Forge
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Library.init(applicationContext)
        Settings.measuredDefaults(applicationContext)
        enableEdgeToEdge()
        setContent { CobraTheme { App() } }
        if (savedInstanceState == null) handle(intent)
        offerInShareMenu()
    }

    /** Asks Android to suggest "Add to Cobra Keys" at the top of the Share menu (in Spotify and elsewhere). */
    private fun offerInShareMenu() {
        try {
            val shortcut = ShortcutInfoCompat.Builder(this, "add-song")
                .setShortLabel("Add to Cobra Keys")
                .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
                .setCategories(setOf("com.cobrakeys.app.category.ADD_SONG"))
                .setLongLived(true)
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(this, shortcut)
        } catch (_: Exception) {
        }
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
                    else if (Importer.looksLikeYouTube(text)) Importer.youtube(this, text)
                    else Importer.message.value = "That wasn't a Spotify or YouTube link. In Spotify or YouTube, tap Share on a song, then Cobra Keys."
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
    var showSync by remember { mutableStateOf(false) }
    // A song that was just added or rebuilt goes to the top of the list, and the list scrolls up to show it.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val topped = Library.topped.intValue
    androidx.compose.runtime.LaunchedEffect(topped) { if (topped > 0) listState.animateScrollToItem(0) }
    // Looked at again whenever the screen comes back (earbuds may have connected) or a setting changed.
    var looks by remember { mutableStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { looks++; onPauseOrDispose { } }
    // The tap-along is offered once each time the app is opened, and again whenever the sound moves to another output.
    val syncKnown = remember(looks) { Settings.offeredFor == Settings.offsetKey(context) }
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
                    ) { Text("Add from Spotify or YouTube", fontSize = 15.sp, fontWeight = FontWeight.Bold) }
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
            // Sound reaches the ear later on some outputs (Bluetooth most of all). Until the output in use
            // has been measured once, offer the ten-second tap-along that measures it.
            if (Library.songs.isNotEmpty() && !syncKnown) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp)).background(Card).padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Sound is on " + Settings.outputName(context) + ", timing " + Settings.baseOffset(context) + " ms. " +
                            "Tap along for 10 seconds to check it, or skip to keep it.",
                        fontSize = 13.sp, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { showSync = true }) { Text("Sync") }
                    TextButton(onClick = { Settings.offeredFor = Settings.offsetKey(context); looks++ }) { Text("Skip") }
                }
            }
            if (Library.songs.isEmpty()) Empty()
            else LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(Library.songs, key = { it.id }) { song -> SongRow(song) { opened = song.id } }
            }
        }
    }

    if (showSpotify) SpotifyDialog { showSpotify = false }
    if (showSettings) SettingsSheet(sync = { showSettings = false; showSync = true }) { showSettings = false; looks++ }
    if (showSync) SyncSound { showSync = false; Settings.offeredFor = Settings.offsetKey(context); looks++ }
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
                    song.stems.isEmpty() || !SHOW_PARTS -> "Full song · " + length(song.durationMs)
                    else -> "Full song · " + length(song.durationMs) + " · ${song.stems.size} instruments"
                },
                fontSize = 12.sp, color = if (song.ready) MaterialTheme.colorScheme.onSurfaceVariant else Gold,
            )
        }
        // Worked out from the saved accuracy, so scores from when there were three stars show out of five too.
        val stars = song.best.values.maxOfOrNull { com.cobrakeys.app.game.GameEngine.starsFor(it.accuracy) } ?: 0
        if (stars > 0) Row {
            for (k in 1..5) Icon(
                Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(15.dp),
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
    var confirmRebuild by remember { mutableStateOf(false) }
    var micCheck by remember { mutableStateOf(false) }
    var packing by remember { mutableStateOf(false) }
    val keys = if (SHOW_PARTS) Parts.keysFor(song.stems) else listOf("ALL")
    var chosen by remember { mutableStateOf(Settings.part(context)) }
    val part = if (chosen in keys) chosen else "ALL"
    val pcReady = Forge.isSetUp(context)
    var songSpeed by remember { mutableStateOf(Settings.songSpeed(context)) }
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
                if (keys.size > 1) Text("Tiles follow", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (keys.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (key in keys) FilterChip(
                        selected = part == key,
                        onClick = { chosen = key; Settings.prefs(context).edit { putString("part", key) } },
                        label = { Text(Parts.label(key), fontSize = 13.sp, maxLines = 1) },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Song speed", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    for ((v, name) in listOf(100 to "Normal", 150 to "1.5x")) FilterChip(
                        selected = songSpeed == v,
                        onClick = { songSpeed = v; Settings.prefs(context).edit { putInt("songSpeed", v) } },
                        label = { Text(name, fontSize = 13.sp, maxLines = 1) },
                    )
                }
                for (d in Difficulty.entries) {
                    val best = song.best[Parts.scoreKey(part, d) + if (songSpeed == 100) "" else "_x$songSpeed"]
                    Button(
                        onClick = {
                            close()
                            context.startActivity(
                                Intent(context, GameActivity::class.java).putExtra("song", song.id).putExtra("difficulty", d.name).putExtra("part", part)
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
            if (song.preview && song.source == "spotify") {
                if (song.ready) Text(
                    if (pcReady) "This is Spotify's 30 second clip. Your PC can fetch the whole song."
                    else "This is Spotify's 30 second clip. For whole songs, set up the PC helper in Settings, or add the song as a music file.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (pcReady) Button(
                    onClick = { Importer.upgradeOnPc(context, song.id); close() },
                    modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(14.dp),
                ) { Text("Get the full song from my PC") }
            } else if (SHOW_PARTS && song.ready && song.stems.isEmpty() && pcReady) {
                OutlinedButton(
                    onClick = { Importer.upgradeOnPc(context, song.id); close() },
                    modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(14.dp),
                ) { Text("Split into instruments on my PC") }
            }
            if (song.preview) {
                OutlinedButton(
                    onClick = { pickFull.launch(arrayOf("audio/*")) },
                    modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(14.dp),
                ) { Text("Use a music file of the full song") }
            }
            if (song.ready) TextButton(onClick = { confirmRebuild = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Rebuild this song's levels")
            }
            // One file with the levels and the sound, for the web player on another phone.
            if (song.ready) TextButton(
                enabled = !packing,
                onClick = {
                    packing = true
                    Thread {
                        val file = try { com.cobrakeys.app.data.Pack.make(context.applicationContext, song) } catch (_: Throwable) { null }
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            packing = false
                            if (file == null) android.widget.Toast.makeText(context, "This song could not be made into a file.", android.widget.Toast.LENGTH_LONG).show()
                            else try {
                                val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".share", file)
                                val send = Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM, uri)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                send.clipData = android.content.ClipData.newRawUri(file.name, uri)
                                context.startActivity(Intent.createChooser(send, "Share song"))
                            } catch (_: Throwable) {
                                android.widget.Toast.makeText(context, "The song file could not be shared.", android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    }.start()
                },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) { Text(if (packing) "Getting the song file ready..." else "Share song (for the web player)") }
            if (song.ready) TextButton(onClick = { micCheck = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Check timing with the microphone")
            }
            TextButton(onClick = { confirmDelete = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text("Remove from my songs", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (micCheck) MicCheckDialog(song) { micCheck = false }
    if (confirmRebuild) AlertDialog(
        onDismissRequest = { confirmRebuild = false },
        title = { Text("Rebuild the levels?") },
        text = {
            Text(
                "This song's levels are saved and never change by themselves. Rebuilding listens to the song again and makes them " +
                    "afresh with this version of the app, and clears the song's best scores, since they were set on the old levels.",
            )
        },
        confirmButton = {
            TextButton(onClick = {
                confirmRebuild = false
                close()
                Importer.relisten(context, song.id)
            }) { Text("Rebuild") }
        },
        dismissButton = { TextButton(onClick = { confirmRebuild = false }) { Text("Cancel") } },
    )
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
        mutableStateOf(if (clip != null && (Spotify.looksLikeSpotify(clip) || Importer.looksLikeYouTube(clip))) clip.trim() else "")
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Add from Spotify or YouTube") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Easiest: in Spotify or YouTube, tap Share and pick Cobra Keys.\n\n" +
                        "Or paste a Spotify or YouTube link here. A YouTube link needs the PC helper. " +
                        "Songs longer than 10 minutes are not taken."
                )
                OutlinedTextField(
                    value = link, onValueChange = { link = it }, singleLine = true,
                    placeholder = { Text("Spotify or YouTube link") }, modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (Forge.isSetUp(context)) "With your PC on and the phone on your home Wi-Fi, the PC fetches the whole song. " +
                        "Otherwise you get Spotify's 30 second clip, which you can upgrade later."
                    else "Spotify only gives other apps a 30 second clip of each song, so that is what you play, three times over " +
                        "and faster each time. For whole songs, set up the PC helper in Settings.",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = link.isNotBlank(), onClick = {
                if (Spotify.looksLikeSpotify(link)) Importer.spotify(context, link)
                else if (Importer.looksLikeYouTube(link)) Importer.youtube(context, link)
                else Importer.message.value = "That doesn't look like a Spotify or YouTube link."
                close()
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(sync: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Settings.prefs(context) }
    var speed by remember { mutableFloatStateOf(Settings.speed(context).toFloat()) }
    var offset by remember { mutableFloatStateOf(Settings.baseOffset(context).toFloat()) }
    var buzz by remember { mutableStateOf(Settings.buzz(context)) }
    var line by remember { mutableFloatStateOf(Settings.line(context)) }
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

            Spacer(Modifier.height(6.dp))
            Text("Perfect line: ${(line * 100).roundToInt()}% of the way down", fontWeight = FontWeight.SemiBold)
            Text(
                "Opens the game screen with tiles falling, where you drag the line to where you want to tap. " +
                    "Higher gives your thumbs more room below it; tiles still take the same time to reach it.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val moved = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
            ) { line = Settings.line(context) }
            OutlinedButton(onClick = { moved.launch(Intent(context, LineActivity::class.java)) }) { Text("Move the perfect line") }

            Spacer(Modifier.height(6.dp))
            Text("Levels", fontWeight = FontWeight.SemiBold)
            Text(
                "Levels are saved and never change by themselves. After an update that changes how levels are made, " +
                    "this makes every song's levels afresh. It clears all best scores, since they were set on the old levels.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            var confirmAll by remember { mutableStateOf(false) }
            OutlinedButton(enabled = Library.songs.any { it.ready }, onClick = { confirmAll = true }) { Text("Rebuild all songs") }
            if (confirmAll) AlertDialog(
                onDismissRequest = { confirmAll = false },
                title = { Text("Rebuild all songs?") },
                text = { Text("Every song's levels are made afresh with this version of the app, and all best scores are cleared.") },
                confirmButton = { TextButton(onClick = { confirmAll = false; close(); Importer.rebuildAll(context) }) { Text("Rebuild all") } },
                dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } },
            )

            val ms = offset.roundToInt()
            Text(
                "Sound timing (" + Settings.outputName(context) + "): " + if (ms == 0) "no change" else if (ms > 0) "tiles $ms ms later" else "tiles ${-ms} ms earlier",
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "If tiles reach the line before you hear the note (common with Bluetooth earbuds), slide right. " +
                    "If they arrive after it, slide left. The phone's speaker and each Bluetooth device keep their own value, " +
                    "kept when the app closes or updates. Saved now: " + Settings.savedOffsets(context),
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = offset, onValueChange = { offset = (it / 10).roundToInt() * 10f }, valueRange = -300f..400f,
                onValueChangeFinished = { Settings.setOffset(context, offset.roundToInt()) },
            )
            OutlinedButton(onClick = sync, shape = RoundedCornerShape(14.dp)) { Text("Set it by tapping along to clicks") }

            PcHelper()

            Toggle("Repeat short clips", "Plays a 30 second clip three times, a little faster each time.", loop) {
                loop = it; prefs.edit { putBoolean("loopClips", it) }
            }
            Toggle("Buzz on a mistake", "A short vibration when you miss.", buzz) {
                buzz = it; prefs.edit { putBoolean("buzz", it) }
            }
        }
    }
}

/** Whether a song offers levels that follow one instrument besides the whole song. Goes with the PC's splitting. */
private const val SHOW_PARTS = Forge.SPLIT

/** Settings for Cobra Keys Forge, the helper program on the player's PC. */
@Composable
private fun PcHelper() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf(Forge.host(context)) }
    var name by remember { mutableStateOf(Forge.name(context)) }
    var code by remember { mutableStateOf(Forge.code(context)) }
    var busy by remember { mutableStateOf(false) }
    var note by remember {
        mutableStateOf(if (Forge.isSetUp(context)) "Set up with $name. Songs from Spotify arrive whole while the PC is on." else "")
    }

    fun check(entered: String) = scope.launch {
        busy = true
        val pc = withContext(Dispatchers.IO) { Forge.hello(host, entered) }
        busy = false
        if (pc == null) note = "The PC stopped answering. Tap Find my PC again."
        else if (!pc.paired) note = "That code isn't the one on the PC's page. Check it and type it again."
        else {
            Forge.save(context, host, pc.name, entered)
            note = "Connected to ${pc.name}."
        }
    }

    Text("PC helper", fontWeight = FontWeight.SemiBold)
    Text(
        "Cobra Keys Forge on your Windows PC fetches the whole song. Install it on the PC first (the README has the one line to paste), then:",
        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(enabled = !busy, shape = RoundedCornerShape(14.dp), onClick = {
            scope.launch {
                busy = true
                note = "Looking on your Wi-Fi…"
                val found = withContext(Dispatchers.IO) { Forge.discover() }
                busy = false
                if (found == null) note = "No PC answered. Check that Cobra Keys Forge is running on the PC and the phone is on the same Wi-Fi."
                else {
                    host = found.first
                    name = found.second
                    Forge.save(context, host, name)
                    if (code.length == 6) check(code) else note = "Found ${found.second}. Now type the 6-digit code shown on the PC."
                }
            }
        }) { Text("Find my PC") }
        OutlinedTextField(
            value = code, singleLine = true, enabled = host.isNotEmpty() && !busy,
            onValueChange = { v ->
                code = v.filter { it.isDigit() }.take(6)
                if (code.length == 6) check(code)
            },
            label = { Text("Code") }, modifier = Modifier.width(130.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
    if (note.isNotEmpty()) Text(note, fontSize = 13.sp, color = Green)
    if (Forge.isSetUp(context) || host.isNotEmpty()) TextButton(onClick = {
        Forge.forget(context); host = ""; name = ""; code = ""; note = "PC helper switched off."
    }) { Text("Stop using a PC") }
    Spacer(Modifier.height(6.dp))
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
