package com.notifdoctor.app

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
    }
}

/** Everything the screen shows, read from the database off the main thread. */
private class Snapshot(
    val since: Long = 0L,
    val bursts: List<Burst> = emptyList(),
    val overview: List<String> = emptyList(),
    val phone: List<String> = emptyList(),
    val deep: List<String> = emptyList(),
    val events: List<Ev> = emptyList(),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Screen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes by Store.changes.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        tick++
        KeepAlive.start(context)
    }
    val snap by produceState(Snapshot(), changes, tick) {
        value = withContext(Dispatchers.IO) {
            Snapshot(
                Store.firstRecord(), Store.bursts(20), Diagnosis.overview(context), Diagnosis.phoneState(context),
                Deep.highlights(), Store.recentEvents(150),
            )
        }
    }
    var busy by remember { mutableStateOf("") }

    val listener = remember(tick) { Listener.isEnabled(context) }
    val battery = remember(tick) { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
    val notify = remember(tick) {
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    }
    val usage = remember(tick) { Deep.hasUsageAccess(context) }
    val dump = remember(tick) { Deep.canDump(context) }
    val shizukuInstalled = remember(tick) { Shizuku0.installed(context) }
    val shizukuRunning = remember(tick) { Shizuku0.running() }
    val shizuku = remember(tick) { Shizuku0.allowed() }
    var deepNote by remember { mutableStateOf("") }
    // Refresh when Shizuku connects or the "allow" question is answered.
    DisposableEffect(Unit) {
        val answered = Shizuku.OnRequestPermissionResultListener { _, _ -> tick++ }
        val connected = Shizuku.OnBinderReceivedListener { tick++ }
        runCatching {
            Shizuku.addRequestPermissionResultListener(answered)
            Shizuku.addBinderReceivedListenerSticky(connected)
        }
        onDispose {
            runCatching {
                Shizuku.removeRequestPermissionResultListener(answered)
                Shizuku.removeBinderReceivedListener(connected)
            }
        }
    }
    var probing by remember(tick) { mutableStateOf(ProbeReceiver.enabled(context)) }
    val pkgUri = Uri.parse("package:${context.packageName}")

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Diagnosis.report(context).toByteArray()) } }.isSuccess
            }
            Toast.makeText(context, if (ok) "Report saved" else "Couldn't save the report", Toast.LENGTH_SHORT).show()
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())) {
        Text("Notification Doctor", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(16.dp))
        Note(
            if (!listener) "Not recording yet: finish step 1 below."
            else "Recording since ${if (snap.since > 0) Diagnosis.time(snap.since) else "just now"}. Leave it running and use the phone as normal. " +
                "After the next flood of late notifications, open this and read the verdict.",
        )

        Head("Setup")
        Step("1. Notification access", "Lets it see when each notification arrives. It never stores what they say.", listener) {
            open(context, Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        if (!listener) {
            Note("Switch greyed out (\"Restricted setting\")? Open App info → ⋮ (top right) → Allow restricted settings, then try again.")
            OutlinedButton(onClick = { open(context, Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)) }, modifier = Modifier.padding(horizontal = 16.dp)) { Text("Open App info") }
        }
        Step("2. Unrestricted battery", "So Android doesn't stop the recording.", battery) {
            open(context, Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri))
        }
        Step("3. Allow notifications", "For the small \"recording\" notification that keeps it running.", notify) {
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                (context as? Activity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            } else {
                open(context, Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName))
            }
        }
        Step("4. Usage access (optional)", "Shows which apps Android has marked as little used, which lets it hold their notifications.", usage) {
            open(context, Intent(AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        Head("Deep mode (optional)")
        Note(
            "Reads Android's own internal reports on Doze and the push connection after each flood, and can switch Doze off as a test. " +
                "No computer needed: it's set up once through the free Shizuku app.",
        )
        Step("Deep mode", if (dump) "On for good." else if (shizuku) "Working while Shizuku is running. Tap \"Make it permanent\" below." else "Off.", dump || shizuku) {}
        if (!dump && !shizuku) {
            Note(
                when {
                    !shizukuInstalled -> "1. Install Shizuku from the Play Store.\n2. Open Shizuku and follow its \"Start via Wireless debugging\" steps (it walks you through pairing on the phone itself).\n3. Come back here and tap Connect."
                    !shizukuRunning -> "Shizuku is installed but not started. Open it, start it with \"Start via Wireless debugging\", then come back and tap Connect."
                    else -> "Shizuku is running. Tap Connect and allow Notification Doctor."
                },
            )
        }
        if (deepNote.isNotEmpty()) Note(deepNote)
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!shizukuInstalled) {
                OutlinedButton(onClick = { open(context, Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${Shizuku0.PACKAGE}"))) }) { Text("Get Shizuku") }
            } else if (!shizuku) {
                OutlinedButton(onClick = {
                    context.packageManager.getLaunchIntentForPackage(Shizuku0.PACKAGE)?.let { open(context, it) }
                }) { Text("Open Shizuku") }
                if (shizukuRunning) Button(onClick = { Shizuku0.ask() }) { Text("Connect") }
            }
            if (shizuku && !dump) {
                Button(onClick = {
                    scope.launch {
                        deepNote = withContext(Dispatchers.IO) { Deep.grantSelf(context) }
                        tick++
                    }
                }) { Text("Make it permanent") }
            }
            if (shizuku) {
                OutlinedButton(onClick = {
                    scope.launch {
                        deepNote = "Doze switched off for the whole phone until you switch it back or restart: " + withContext(Dispatchers.IO) { Deep.setDoze(context, false) }
                    }
                }) { Text("Test: switch Doze off") }
                OutlinedButton(onClick = {
                    scope.launch { deepNote = "Doze switched back on: " + withContext(Dispatchers.IO) { Deep.setDoze(context, true) } }
                }) { Text("Switch Doze back on") }
            }
        }
        if (shizuku) {
            Note("The Doze test: switch Doze off and use the phone normally for a day or two. If the floods stop, Doze is what holds your notifications. Costs some battery while off; it switches itself back on when the phone restarts.")
        }
        if (!dump && !shizuku) {
            Note("Or, with a computer:")
            SelectionContainer {
                Text(
                    Deep.grantCommands(context).joinToString("\n"),
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        Head("Floods")
        if (snap.bursts.isEmpty()) Note("None yet. A flood is 4 or more notifications arriving within a few seconds of each other.")
        snap.bursts.forEachIndexed { i, b -> BurstCard(b, open = i == 0) }

        Head("Overall, last 30 days")
        snap.overview.forEach { Note(it) }

        Head("Right now")
        snap.phone.forEach { Note(it) }
        if (busy.isNotEmpty()) Note(busy)
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                busy = "Checking the push server…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) { Monitor.probe("checked by hand") }
                    busy = "Push server: $r"
                    tick++
                }
            }) { Text("Check push server now") }
            if (dump || shizuku) {
                OutlinedButton(onClick = {
                    busy = "Saving Android's reports…"
                    scope.launch {
                        withContext(Dispatchers.IO) { Deep.capture(context, "by hand") }
                        busy = "Android's reports saved (they're in the report)."
                    }
                }) { Text("Capture deep reports now") }
            }
        }
        Row(
            Modifier.fillMaxWidth().clickable { probing = !probing; ProbeReceiver.setEnabled(context, probing) }.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Check the push server every 10 minutes", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Shows whether the server was reachable during a wait. If the floods stop while this is on, switch it off: the check itself may be keeping the connection alive, which would be a finding.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = probing, onCheckedChange = { probing = it; ProbeReceiver.setEnabled(context, it) })
        }

        if (snap.deep.isNotEmpty()) {
            Head("Deep mode findings")
            snap.deep.forEach { Mono(it) }
        }

        Head("Report")
        Note("Everything recorded, as one text file: app names and times, never what a notification said. Share it to get it read.")
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    val uri = withContext(Dispatchers.IO) {
                        runCatching {
                            val dir = File(context.cacheDir, "reports").apply { mkdirs() }
                            val f = File(dir, "notification-doctor-report.txt")
                            f.writeText(Diagnosis.report(context))
                            FileProvider.getUriForFile(context, "${context.packageName}.files", f)
                        }.getOrNull()
                    }
                    if (uri == null) {
                        Toast.makeText(context, "Couldn't make the report", Toast.LENGTH_SHORT).show()
                    } else {
                        open(context, Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                            "Share report",
                        ))
                    }
                }
            }) { Text("Share report") }
            OutlinedButton(onClick = { save.launch("notification-doctor-report.txt") }) { Text("Save to a file") }
            var sure by remember { mutableStateOf(false) }
            OutlinedButton(onClick = {
                if (sure) { Store.clear(); sure = false } else sure = true
            }) { Text(if (sure) "Tap again to erase everything" else "Erase the record") }
        }

        Head("Timeline")
        if (snap.events.isEmpty()) Note("Nothing yet.")
        snap.events.forEach { Mono("${Diagnosis.time(it.t)}  ${it.kind}: ${it.detail}") }
        Spacer(Modifier.size(40.dp))
    }
}

@Composable
private fun BurstCard(b: Burst, open: Boolean) {
    var expanded by rememberSaveable(b.id) { mutableStateOf(open) }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).clickable { expanded = !expanded }.padding(14.dp),
    ) {
        Text("${Diagnosis.time(b.start)} · ${b.count} notifications", style = MaterialTheme.typography.bodySmall)
        Text(b.headline, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (expanded) {
            b.detail.split("\n").forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun Head(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 3.dp))
}

@Composable
private fun Mono(text: String) {
    Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 1.dp))
}

@Composable
private fun Step(title: String, summary: String, done: Boolean, action: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { action() }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (done) "✅" else "⬜", Modifier.padding(end = 12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun open(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }
}
