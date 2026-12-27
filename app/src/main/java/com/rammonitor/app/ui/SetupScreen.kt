package com.rammonitor.app.ui

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rammonitor.app.AutoKill
import com.rammonitor.app.MonitorService
import com.rammonitor.app.Shell
import com.rammonitor.app.adb.Pairing
import com.rammonitor.app.widget.RamWidget
import kotlinx.coroutines.delay
import kotlin.concurrent.thread

private fun open(ctx: Context, intent: Intent) {
    try { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
}

@Composable
fun SetupScreen(connected: Boolean) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val status by Shell.status.collectAsState()
    val pairPort by Pairing.port.collectAsState()
    var code by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var showSystem by remember { mutableStateOf(com.rammonitor.app.Prefs.showSystem(ctx)) }
    var helperOld by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exportNote by remember { mutableStateOf("") }
    var report by remember { mutableStateOf("") }
    val saveReport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            exportNote = try {
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(report.toByteArray()) }
                "Saved (${report.length / 1024} KB)."
            } catch (e: Exception) { "Could not save: ${e.message}" }
        }
    }
    LaunchedEffect(connected) { helperOld = connected && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { !Shell.helperCurrent(ctx) } }
    var refresh by remember { mutableIntStateOf(0) }

    // Re-check the ticks whenever you come back to this screen.
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { refresh++; delay(2000) }
        }
    }
    val startPairing = { Pairing.start(ctx) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { startPairing() }

    @Suppress("UNUSED_EXPRESSION") refresh
    val usage = AutoKill.hasUsageAccess(ctx)
    val battery = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    val debugOn = Shell.wirelessDebuggingOn(ctx)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Setup", style = MaterialTheme.typography.headlineSmall)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(if (connected) "✅ Connected. Everything works." else "❌ Not connected", fontWeight = FontWeight.Bold)
                if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
                if (helperOld) Text("⚠️ The helper is from an older version. Tap Connect (step 3) once while on Wi-Fi to update it; Freeze needs that.")
                Text((if (usage) "✅" else "❌") + " Can see when apps were last on screen (auto kill)")
                Text((if (battery) "✅" else "❌") + " Protected from battery saving")
                Text((if (Shell.canWriteSecure(ctx)) "✅" else "❌") + " Reconnects by itself after a restart")
                if (!connected) Text(
                    "Total RAM, its history and the widget already work. Seeing each app's RAM and force stopping apps needs the steps below, once.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Step("1. Turn on Wireless debugging", debugOn) {
            Text("Connect to Wi-Fi. If you have no Developer options yet: Settings > About phone > Software information, tap Build number 7 times.")
            Text("Then open Developer options and switch on Wireless debugging. Tick \"Always allow on this network\" when asked.")
            Button(onClick = { open(ctx, Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }) { Text("Open Developer options") }
        }

        Step("2. Pair", connected) {
            Text("Tap Start pairing. Then in Developer options tap the words \"Wireless debugging\", then \"Pair device with pairing code\". A notification from Ram Constrictor asks for the code: pull it down, tap Enter code and type the 6 digits. Don't leave the Settings screen while the code is showing.")
            Button(onClick = {
                if (ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) startPairing()
                else askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }) { Text("Start pairing") }
            Text("Or use split screen with Settings and type it here:", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("Code") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    port, { port = it.filter(Char::isDigit).take(5) },
                    label = { Text(if (pairPort > 0) "Port ($pairPort found)" else "Port") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f)
                )
            }
            OutlinedButton(enabled = code.length == 6 && !working, onClick = {
                working = true
                Pairing.pairAndConnect(ctx, code, port.toIntOrNull() ?: -1) { working = false }
            }) { Text(if (working) "Working…" else "Pair with this code") }
        }

        Step("3. Connect", connected) {
            Text("Happens by itself after pairing. Use this button if it shows Not connected, for example after a restart while away from Wi-Fi.")
            Button(enabled = !working, onClick = {
                working = true
                thread { Shell.ensure(ctx); working = false }
            }) { Text(if (working) "Working…" else "Connect") }
        }

        Step("4. Hide the notification", null) {
            Text("Android makes every always-running app show a notification. Switch \"Background monitor\" off on the next screen and it is gone; the monitor keeps running.")
            Button(onClick = {
                MonitorService.start(ctx)
                open(ctx, Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                    .putExtra(Settings.EXTRA_CHANNEL_ID, MonitorService.CHANNEL))
            }) { Text("Open notification setting") }
        }

        Step("5. Widget", null) {
            Text("A circle that fills with the RAM in use. Tapping it opens this app.")
            Button(onClick = {
                try {
                    AppWidgetManager.getInstance(ctx).requestPinAppWidget(ComponentName(ctx, RamWidget::class.java), null, null)
                } catch (e: Exception) { }
            }) { Text("Add widget to home screen") }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Good to know", fontWeight = FontWeight.Bold)
                Text("• After the phone restarts, the app reconnects by itself the first time it is on a Wi-Fi network where you ticked \"Always allow\". Until then only total RAM is recorded.")
                Text("• Once connected it keeps working without Wi-Fi.")
                Text("• Turning off USB debugging or Developer options disconnects it.")
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Show system apps", fontWeight = FontWeight.Bold)
                    Text("On: apps that came with the phone are listed one by one and can be cleared, stopped or given an auto setting. Off: they show as one protected \"System apps\" entry that can't be changed. Auto settings you already gave them keep running; remove those on the Auto kill tab. System apps can never be frozen.",
                        style = MaterialTheme.typography.bodySmall)
                }
                androidx.compose.material3.Switch(showSystem, onCheckedChange = { showSystem = it; com.rammonitor.app.Prefs.setShowSystem(ctx, it) })
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Export system apps report", fontWeight = FontWeight.Bold)
                Text("Saves a text file listing every system app and Android process: what it is, what it does on the phone, and how it has used memory. It holds app names and settings, no personal content. Best made while connected, after the app has run for a few days.",
                    style = MaterialTheme.typography.bodySmall)
                Button(enabled = !exporting, onClick = {
                    exporting = true
                    thread {
                        report = try { com.rammonitor.app.Report.build(ctx) } catch (e: Throwable) { "Report failed: $e" }
                        exporting = false
                        try { saveReport.launch("ram-constrictor-system-apps.txt") } catch (e: Exception) { }
                    }
                }) { Text(if (exporting) "Building report…" else "Export") }
                if (exportNote.isNotEmpty()) Text(exportNote, style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Step(title: String, done: Boolean?, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row {
                Text(title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (done != null) { Spacer(Modifier.width(8.dp)); Text(if (done) "✅" else "") }
            }
            content()
        }
    }
}
