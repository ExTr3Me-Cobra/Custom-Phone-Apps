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
import androidx.compose.ui.draw.scale
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
    var on by remember(tick) { mutableStateOf(Master.on(context)) }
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
    val developer = remember(tick) { Adb.developerOn(context) }
    val paired = remember(tick, changes) { Adb.paired(context) }
    val pairingStatus = remember(tick, changes) { Pairing.status }
    var deepNote by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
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
        Surface(
            color = if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
        ) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (on) "On" else "Off", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        if (on) "Recording. Switch off to stop Notification Doctor completely."
                        else "Nothing is running or being recorded. What was recorded is kept.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Switch(
                    checked = on,
                    onCheckedChange = {
                        on = it
                        Master.set(context, it)
                        tick++
                    },
                    modifier = Modifier.scale(1.4f).padding(start = 20.dp, end = 8.dp),
                )
            }
        }
        Note(
            if (!on) "Switched off. Flip the switch above to start recording again."
            else if (!listener) "Not recording yet: finish step 1 below."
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
                "Set up once, on the phone, through its own Wireless debugging. No computer or other app.",
        )
        Step("Deep mode", if (dump) "On for good." else "Off.", dump) {}
        if (!dump) {
            Note(
                (if (developer) "1. Developer options are on.\n" else "1. Turn on Developer options: Settings → About phone → Software information → tap \"Build number\" 7 times.\n") +
                    "2. Connect to Wi-Fi, then in Developer options turn on \"Wireless debugging\".\n" +
                    "3. Tap \"Start pairing\" below.\n" +
                    "4. In Developer options tap the words \"Wireless debugging\", then \"Pair device with pairing code\". Leave that box open.\n" +
                    "5. Pull down the notifications and type the 6-digit code into \"Enter the pairing code\".",
            )
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!developer) OutlinedButton(onClick = { open(context, Intent(AndroidSettings.ACTION_DEVICE_INFO_SETTINGS)) }) { Text("Open About phone") }
                OutlinedButton(onClick = { open(context, Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }) { Text("Open Developer options") }
                Button(onClick = {
                    if (!notify) (context as? Activity)?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                    Pairing.start(context)
                }) { Text("Start pairing") }
            }
            if (pairingStatus.isNotEmpty()) Note(pairingStatus)
            Note("If the notification doesn't appear: open this app and Settings side by side (split screen) and type the code and the port shown in the pairing box here.")
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(code, { v -> code = v.filter { it.isDigit() }.take(6) }, label = { Text("Code") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(port, { v -> port = v.filter { it.isDigit() }.take(5) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { Pairing.finish(context, code, port.toIntOrNull() ?: 0) }, enabled = code.length == 6) { Text("Pair") }
            }
            Note("With a computer instead:")
            SelectionContainer {
                Text(
                    Deep.grantCommands(context).joinToString("\n"),
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        } else {
            if (pairingStatus.isNotEmpty()) Note(pairingStatus)
            Note(
                "The Doze test: switch Doze off and use the phone normally for a day or two. If the floods stop, Doze is what holds your notifications. " +
                    "Costs some battery while off; it switches itself back on when the phone restarts." +
                    if (paired) "" else " (Needs the pairing above; this phone was set up from a computer, so pair first.)",
            )
            if (deepNote.isNotEmpty()) Note(deepNote)
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    deepNote = "Switching Doze off… (needs Wi-Fi connected)"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { Deep.setDoze(context, false) }
                        deepNote = "Switch Doze off: $r"
                    }
                }) { Text("Test: switch Doze off") }
                OutlinedButton(onClick = {
                    deepNote = "Switching Doze back on…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { Deep.setDoze(context, true) }
                        deepNote = "Switch Doze back on: $r"
                    }
                }) { Text("Switch Doze back on") }
                if (!paired) Button(onClick = { Pairing.start(context) }) { Text("Start pairing") }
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
            if (dump) {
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
