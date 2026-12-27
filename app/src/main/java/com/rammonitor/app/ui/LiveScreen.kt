@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.rammonitor.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.rammonitor.app.Prefs
import com.rammonitor.app.Shell
import com.rammonitor.app.data.AppMem
import com.rammonitor.app.data.Mem
import com.rammonitor.app.data.Proc
import com.rammonitor.app.data.fmtKb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Force stops an app, notes it in the log and refreshes the list. Call off the main thread. */
fun stopNow(ctx: Context, app: AppMem): Boolean {
    val ok = Shell.forceStop(ctx, app.pkg, app.user)
    if (ok) {
        Prefs.addKill(ctx, Prefs.Kill(System.currentTimeMillis(), app.key, app.kb, false))
        Thread.sleep(700)
        Mem.snapshot(ctx)
    }
    return ok
}

/**
 * Soft clears an app: frees its RAM but keeps its notifications. Returns false when Android kept
 * it running (it is on screen or busy). Call off the main thread.
 */
fun softNow(ctx: Context, app: AppMem): Boolean {
    if (!Shell.softClear(ctx, app.pkg, app.user)) return false
    Thread.sleep(900)
    val names = Shell.processNames(ctx) ?: return false
    val gone = !Shell.isRunning(names, app.pkg)
    if (gone) Prefs.addKill(ctx, Prefs.Kill(System.currentTimeMillis(), app.key, app.kb, false, soft = true))
    Mem.snapshot(ctx)
    return gone
}

@Composable
fun LiveScreen(connected: Boolean, openSetup: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var totals by remember { mutableStateOf(Mem.totals(ctx)) }
    val live = remember { mutableStateListOf<ChartPoint>() }
    val snap by Mem.latest.collectAsState()
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<AppMem?>(null) }
    var ruleFor by remember { mutableStateOf<AppMem?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var rules by remember { mutableStateOf(Prefs.rules(ctx)) }
    var forced by remember { mutableStateOf(Prefs.forceKeys(ctx)) }
    var note by remember { mutableStateOf<Pair<String, String>?>(null) }

    // Total RAM every second while the screen is showing.
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                totals = Mem.totals(ctx)
                live.add(ChartPoint(System.currentTimeMillis(), totals.usedKb.toFloat()))
                while (live.size > 120) live.removeAt(0)
                delay(1000)
            }
        }
    }
    // Per-app breakdown: each look takes Android a few seconds, so it repeats with a short rest.
    LaunchedEffect(owner, connected) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                withContext(Dispatchers.IO) { if (Shell.alive(ctx)) Mem.snapshot(ctx) }
                delay(5000)
            }
        }
    }

    fun doStop(app: AppMem) {
        busy = app.key
        scope.launch {
            withContext(Dispatchers.IO) { stopNow(ctx, app) }
            busy = null
        }
    }

    fun doSoft(app: AppMem) {
        busy = app.key
        note = null
        scope.launch {
            val gone = withContext(Dispatchers.IO) { softNow(ctx, app) }
            if (!gone) note = app.key to "Android kept it running: it is in use or has a background task. Force stop clears it for sure."
            busy = null
        }
    }

    // Bulk mode: pick one auto setting, then tap apps to give it to them (and clear them right away).
    var bulk by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }      // minutes, force stop?
    var bulkAsk by remember { mutableStateOf(false) }
    var freezeAsk by remember { mutableStateOf<AppMem?>(null) }
    val showSystem = remember { Prefs.showSystem(ctx) }
    var frozen by remember { mutableStateOf<com.rammonitor.app.data.Snapshot?>(null) }
    var picked by remember { mutableStateOf(setOf<String>()) }

    fun bulkTap(app: AppMem) {
        val (minutes, force) = bulk ?: return
        if (app.pkg == ctx.packageName) return
        if (app.key in picked) {            // tap again to take the setting back off
            Prefs.setRule(ctx, app.key, null); Prefs.setForce(ctx, app.key, false)
            picked = picked - app.key
        } else {
            Prefs.setRule(ctx, app.key, minutes); Prefs.setForce(ctx, app.key, force)
            picked = picked + app.key
            scope.launch(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                if (force) {
                    if (Shell.forceStop(ctx, app.pkg, app.user)) Prefs.addKill(ctx, Prefs.Kill(now, app.key, app.kb, false))
                } else if (Shell.softClear(ctx, app.pkg, app.user)) {
                    Thread.sleep(900)
                    val names = Shell.processNames(ctx)
                    if (names != null && !Shell.isRunning(names, app.pkg)) Prefs.addKill(ctx, Prefs.Kill(now, app.key, app.kb, false, soft = true))
                }
            }
        }
        rules = Prefs.rules(ctx); forced = Prefs.forceKeys(ctx)
    }

    // While picking, the list stands still so apps don't move under your finger.
    val s = frozen ?: snap
    // With system apps hidden (Setup), they are shown as one read-only bundle.
    val listed = s?.apps?.filter { showSystem || !it.system } ?: emptyList()
    val bundled = s?.apps?.filter { !showSystem && it.system } ?: emptyList()
    val biggest = listed.firstOrNull()?.kb ?: 1L
    Column(Modifier.fillMaxSize()) {
    bulk?.let { (minutes, force) ->
        Card(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp),
            colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Bulk: ${if (force) "force stop" else "soft clear"} ${fmtMinutes(minutes)}", fontWeight = FontWeight.Bold)
                    Text("Tap each app to give it this setting. It is ${if (force) "stopped" else "cleared"} right away. ${picked.size} picked.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Button(onClick = {
                    bulk = null; frozen = null; picked = emptySet()
                    scope.launch(Dispatchers.IO) { Mem.snapshot(ctx) }
                }) { Text("Done") }
            }
        }
    }
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Gauge(totals.pct, Modifier.size(120.dp))
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text("RAM in use", style = MaterialTheme.typography.labelLarge)
                            Text(fmtKb(totals.usedKb), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                            Text("of ${fmtKb(totals.totalKb)}  ·  ${fmtKb(totals.totalKb - totals.usedKb)} free",
                                style = MaterialTheme.typography.bodyMedium)
                            if (s != null) Text(
                                "Apps ${fmtKb(s.apps.sumOf { it.kb })}  ·  Android ${fmtKb(s.system.sumOf { it.kb })}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Last 2 minutes", style = MaterialTheme.typography.labelSmall)
                    val now = live.lastOrNull()?.ts ?: System.currentTimeMillis()
                    TimeChart(
                        live.toList(), now - 120000, now, totals.totalKb.toFloat(),
                        { String.format("%.0f GB", it / 1048576f) },
                        Modifier.fillMaxWidth().height(110.dp), levelColor(totals.pct)
                    )
                }
            }
        }
        if (!connected) item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Per-app breakdown is not connected", fontWeight = FontWeight.Bold)
                    Text("Android only shows which apps use RAM, and only allows a force stop, through wireless debugging. Finish the one-time setup to switch it on.")
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = openSetup) { Text("Open Setup") }
                }
            }
        } else if (s == null) item {
            Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) {
                CircularProgressIndicator()
            }
        }
        if (s != null) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp, start = 4.dp)) {
                    Text("${listed.size} apps in RAM, biggest first", style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f))
                    if (bulk == null) OutlinedButton(onClick = { bulkAsk = true }) { Text("Bulk auto") }
                }
            }
            items(listed, key = { it.key }) { app ->
                AppRow(
                    app, biggest, expanded == app.key, busy == app.key, rules[app.key], app.key in forced,
                    note = note?.takeIf { it.first == app.key }?.second,
                    isSelf = app.pkg == ctx.packageName,
                    onSoft = { doSoft(app) }, onFreeze = { freezeAsk = app },
                    picked = app.key in picked, bulkMode = bulk != null,
                    onToggle = { if (bulk != null) bulkTap(app) else expanded = if (expanded == app.key) null else app.key },
                    onStop = { if (app.system) confirm = app else doStop(app) },
                    onRule = { ruleFor = app },
                )
            }
            if (bundled.isNotEmpty()) item {
                val open = expanded == "(system apps)"
                Card(Modifier.fillMaxWidth().clickable { expanded = if (open) null else "(system apps)" }) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("System apps", fontWeight = FontWeight.Medium)
                                Text("${bundled.size} apps that came with the phone. Protected: turn on \"Show system apps\" in Setup to manage them.",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Text(fmtKb(bundled.sumOf { it.kb }), fontWeight = FontWeight.Bold)
                        }
                        if (open) bundled.forEach { a ->
                            HorizontalDivider(Modifier.padding(vertical = 4.dp))
                            Row {
                                Text(a.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(fmtKb(a.kb), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
            item {
                val open = expanded == "(system)"
                Card(Modifier.fillMaxWidth().clickable { expanded = if (open) null else "(system)" }) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Android system", fontWeight = FontWeight.Medium)
                                Text("${s.system.size} processes that belong to no app. They cannot be stopped.",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Text(fmtKb(s.system.sumOf { it.kb }), fontWeight = FontWeight.Bold)
                        }
                        if (open) s.system.forEach { ProcRow(it) }
                    }
                }
            }
        }
    }
    }

    if (bulkAsk) MinutesDialog("the apps you tap", null, false, onDismiss = { bulkAsk = false }) { minutes, force ->
        bulkAsk = false
        if (minutes != null) { expanded = null; picked = emptySet(); frozen = snap; bulk = minutes to force }
    }

    freezeAsk?.let { app ->
        AlertDialog(
            onDismissRequest = { freezeAsk = null },
            title = { Text("Freeze ${app.label}?") },
            text = { Text("It is switched off completely: nothing can start it, it gets no notifications, and its icon disappears until you unfreeze it on the Auto kill tab. Its data is kept. After unfreezing you may need to put its icon back on the home screen.") },
            confirmButton = {
                TextButton(onClick = {
                    freezeAsk = null
                    busy = app.key; note = null
                    scope.launch {
                        val err = withContext(Dispatchers.IO) {
                            Shell.freeze(ctx, app.key).also { if (it == null) { Thread.sleep(700); Mem.snapshot(ctx) } }
                        }
                        if (err != null) note = app.key to err
                        busy = null
                    }
                }) { Text("Freeze") }
            },
            dismissButton = { TextButton(onClick = { freezeAsk = null }) { Text("Cancel") } },
        )
    }

    confirm?.let { app ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Force stop ${app.label}?") },
            text = { Text("This is a system app. Stopping it can make part of the phone misbehave until it starts again by itself or the phone restarts.") },
            confirmButton = { TextButton(onClick = { confirm = null; doStop(app) }) { Text("Force stop") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
    ruleFor?.let { app ->
        MinutesDialog(app.label, rules[app.key], app.key in forced, onDismiss = { ruleFor = null }) { minutes, force ->
            Prefs.setRule(ctx, app.key, minutes)
            Prefs.setForce(ctx, app.key, force && minutes != null)
            rules = Prefs.rules(ctx)
            forced = Prefs.forceKeys(ctx)
            ruleFor = null
        }
    }
}

@Composable
private fun AppRow(
    app: AppMem, biggest: Long, open: Boolean, busy: Boolean, rule: Int?, ruleForce: Boolean, note: String?, isSelf: Boolean,
    picked: Boolean, bulkMode: Boolean,
    onSoft: () -> Unit, onFreeze: () -> Unit, onToggle: () -> Unit, onStop: () -> Unit, onRule: () -> Unit,
) {
    val ctx = LocalContext.current
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onToggle),
        colors = if (picked) androidx.compose.material3.CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        else androidx.compose.material3.CardDefaults.cardColors(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (bulkMode) { Text(if (picked) "☑" else "☐", fontSize = 22.sp); Spacer(Modifier.width(8.dp)) }
                AppIcon(app.pkg)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(app.label + if (app.user != 0) " (profile ${app.user})" else "",
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val bits = listOfNotNull(
                        stateText(app.state),
                        if (app.procs.size > 1) "${app.procs.size} processes" else null,
                        rule?.let { (if (ruleForce) "auto stop " else "auto clear ") + fmtMinutes(it) },
                    )
                    Text(bits.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                Text(fmtKb(app.kb), fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { (app.kb.toFloat() / biggest).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                drawStopIndicator = {},
            )
            if (open) {
                Spacer(Modifier.height(6.dp))
                Text(app.pkg, style = MaterialTheme.typography.bodySmall)
                app.procs.forEach { ProcRow(it) }
                Spacer(Modifier.height(8.dp))
                if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!isSelf) {
                        Button(onClick = onSoft, enabled = !busy) { Text(if (busy) "Working…" else "Soft clear") }
                        if (!Prefs.softOnly(app.pkg)) Button(
                            onClick = onStop, enabled = !busy,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        ) { Text("Force stop") }
                        OutlinedButton(onClick = onRule) { Text("Auto") }
                        if (!app.system) OutlinedButton(onClick = onFreeze, enabled = !busy) { Text("Freeze") }
                    }
                    TextButton(onClick = {
                        try {
                            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}")))
                        } catch (e: Exception) { }
                    }) { Text("App info") }
                }
            }
        }
    }
}

@Composable
private fun ProcRow(p: Proc) {
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "pid ${p.pid}" + (if (p.state.isNotEmpty()) "  ·  ${p.state}" else "") +
                    (if (p.swapKb > 0) "  ·  ${fmtKb(p.swapKb)} swapped" else ""),
                style = MaterialTheme.typography.bodySmall
            )
        }
        Text(fmtKb(p.kb), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Plain words for Android's process states. */
fun stateText(state: String): String = when {
    state == "Foreground" -> "On screen"
    state == "Visible" -> "Visible"
    state.startsWith("Perceptible") -> "Active in background (music, call…)"
    state.startsWith("Persistent") -> "Always running"
    state.endsWith("Services") -> "Background service"
    state == "Home" -> "Home screen"
    state == "Previous" -> "Previous app"
    state == "Cached" || state == "Frozen" -> "Idle in memory"
    state.isEmpty() -> "Running"
    else -> state
}

fun fmtMinutes(m: Int): String = when {
    m < 60 -> "after $m min"
    m % 60 == 0 -> "after ${m / 60} h"
    else -> "after ${m / 60} h ${m % 60} min"
}
