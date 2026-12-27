@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.rammonitor.app.ui

import android.content.Intent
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rammonitor.app.AutoKill
import com.rammonitor.app.Prefs
import com.rammonitor.app.data.Db
import com.rammonitor.app.data.Mem
import com.rammonitor.app.data.fmtKb
import com.rammonitor.app.data.keyPkg
import com.rammonitor.app.data.keyUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.rammonitor.app.Shell
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun keyLabel(ctx: android.content.Context, key: String): String =
    if (key == Db.SYSTEM_KEY) "Android system"
    else Mem.label(ctx.packageManager, keyPkg(key)) + (keyUser(key).let { if (it != 0) " (profile $it)" else "" })

@Composable
fun AutoKillScreen(connected: Boolean, openSetup: () -> Unit) {
    val ctx = LocalContext.current
    var rules by remember { mutableStateOf(Prefs.rules(ctx)) }
    var forced by remember { mutableStateOf(Prefs.forceKeys(ctx)) }
    var skip by remember { mutableStateOf(Prefs.skipPerceptible(ctx)) }
    var picking by remember { mutableStateOf(false) }
    var pickingFreeze by remember { mutableStateOf(false) }
    var presetOpen by remember { mutableStateOf(false) }
    var harshSleep by remember { mutableStateOf(Prefs.harshSleep(ctx)) }
    var asleep by remember { mutableStateOf(Prefs.sleepKeys(ctx)) }
    var harsh by remember { mutableStateOf<Pair<com.rammonitor.app.SystemPreset.Plan, Map<String, com.rammonitor.app.SystemPreset.Mode>>?>(null) }
    var presetNote by remember { mutableStateOf("") }
    var presetKeys by remember { mutableStateOf(Prefs.preset(ctx)) }
    var frozen by remember { mutableStateOf(Prefs.frozen(ctx)) }
    var freezeNote by remember { mutableStateOf("") }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val showSystem = remember { Prefs.showSystem(ctx) }
    fun freezeJob(work: () -> String?) {
        freezeNote = "Working…"
        scope.launch {
            val err = withContext(Dispatchers.IO) { work() }
            freezeNote = err ?: ""
            frozen = Prefs.frozen(ctx)
        }
    }
    var editing by remember { mutableStateOf<String?>(null) }
    val kills = remember(rules) { Prefs.kills(ctx) }
    val timeFmt = remember { SimpleDateFormat("d MMM HH:mm", Locale.getDefault()) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("Auto kill", style = MaterialTheme.typography.headlineSmall)
            Text("Pick apps and a time. Once a picked app has not been on screen for that long, it is cleared from RAM. It is checked about once a minute.")
            Text("Soft clear keeps the app's notifications; if a notification wakes it, it is cleared again. Force stop keeps it out of RAM for good, but it gets no notifications until you open it.", style = MaterialTheme.typography.bodySmall)
        }
        if (!connected || !AutoKill.hasUsageAccess(ctx)) item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Not working yet", fontWeight = FontWeight.Bold)
                    Text("Auto kill needs the one-time connection from the Setup tab.")
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = openSetup) { Text("Open Setup") }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Force stop: spare apps that are doing something", fontWeight = FontWeight.Medium)
                        Text("Don't force stop an app while it plays music, is in a call or navigates. Soft clear always spares them.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(skip, onCheckedChange = { skip = it; Prefs.setSkipPerceptible(ctx, it) })
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Apps", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Button(onClick = { picking = true }) { Text("Add app") }
            }
            if (rules.isEmpty()) Text("No apps picked. Nothing is stopped automatically.")
            else Text("Sleep: for a soft cleared app that keeps coming back. Android then holds back the app's own background work, so it stays out of RAM, while pushed notifications still get through.",
                style = MaterialTheme.typography.bodySmall)
        }
        items(rules.entries.sortedBy { keyLabel(ctx, it.key).lowercase() }, key = { it.key }) { (key, minutes) ->
            Card(Modifier.fillMaxWidth().clickable { editing = key }) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(keyPkg(key))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(keyLabel(ctx, key), fontWeight = FontWeight.Medium)
                        Text((if (key in forced) "Force stopped " else "Soft cleared ") + fmtMinutes(minutes) + " off screen" +
                            if (key in asleep) ", kept asleep" else "", style = MaterialTheme.typography.bodySmall)
                    }
                    if (key !in forced) TextButton(onClick = {
                        val on = key !in asleep
                        Prefs.setSleep(ctx, key, on); asleep = Prefs.sleepKeys(ctx)
                        scope.launch(Dispatchers.IO) { Shell.setAsleep(ctx, keyPkg(key), keyUser(key), on) }
                    }) { Text(if (key in asleep) "Wake" else "Sleep") }
                    TextButton(onClick = {
                        if (key in asleep) { Prefs.setSleep(ctx, key, false); asleep = Prefs.sleepKeys(ctx); scope.launch(Dispatchers.IO) { Shell.setAsleep(ctx, keyPkg(key), keyUser(key), false) } }
                        Prefs.setRule(ctx, key, null); Prefs.setForce(ctx, key, false); rules = Prefs.rules(ctx); forced = Prefs.forceKeys(ctx)
                    }) { Text("Remove") }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Safe system preset", fontWeight = FontWeight.Bold)
                    Text("\"Apply harshest safe\" gives every system app on a checked list the strongest setting it can safely take, and soft clears the apps you installed after 1 minute in the background. Everything the phone depends on stays protected.",
                        style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Also put soft cleared apps to sleep (test)", fontWeight = FontWeight.Medium)
                            Text("On: every app you installed that this button soft clears is also kept asleep. System apps are not put to sleep. Off: pressing the button wakes them again. Takes effect when you press the button.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(harshSleep, onCheckedChange = { harshSleep = it; Prefs.setHarshSleep(ctx, it) })
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = connected, onClick = {
                            presetNote = "Checking your system apps…"
                            scope.launch {
                                val p = withContext(Dispatchers.IO) {
                                    Mem.snapshot(ctx)
                                    com.rammonitor.app.SystemPreset.plan(ctx)?.let { it to com.rammonitor.app.SystemPreset.harshest(ctx, it) }
                                }
                                presetNote = if (p == null) "Not connected. Open Setup first." else ""
                                harsh = p
                            }
                        }) { Text("Apply harshest safe") }
                        TextButton(enabled = connected, onClick = { presetOpen = true }) { Text("Choose per app") }
                        if (presetKeys.isNotEmpty()) TextButton(onClick = {
                            presetNote = "Working…"
                            scope.launch {
                                presetNote = withContext(Dispatchers.IO) { com.rammonitor.app.SystemPreset.undo(ctx) { presetNote = it } }
                                rules = Prefs.rules(ctx); forced = Prefs.forceKeys(ctx); frozen = Prefs.frozen(ctx); presetKeys = Prefs.preset(ctx)
                            }
                        }) { Text("Remove preset (${presetKeys.size})") }
                    }
                    if (presetNote.isNotEmpty()) Text(presetNote, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("Frozen apps", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Button(onClick = { pickingFreeze = true }) { Text("Freeze app") }
            }
            Text("A frozen app is switched off completely until you unfreeze it here: nothing can start it. System apps can't be frozen. If you uninstall Ram Constrictor while it is connected, everything is unfrozen for you within about 6 minutes.",
                style = MaterialTheme.typography.bodySmall)
            if (freezeNote.isNotEmpty()) Text(freezeNote, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (frozen.size > 1) TextButton(onClick = {
                freezeJob { frozen.mapNotNull { Shell.unfreeze(ctx, it) }.firstOrNull() }
            }) { Text("Unfreeze all") }
        }
        items(frozen.sortedBy { keyLabel(ctx, it).lowercase() }, key = { "frozen:$it" }) { key ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(keyPkg(key))
                    Spacer(Modifier.width(12.dp))
                    Text(keyLabel(ctx, key), fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { freezeJob { Shell.unfreeze(ctx, key) } }) { Text("Unfreeze") }
                }
            }
        }
        if (kills.isNotEmpty()) {
            item { Text("Recently stopped", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
            items(kills.take(30)) { k ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                    Text(timeFmt.format(Date(k.ts)), style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(96.dp))
                    Text(keyLabel(ctx, k.pkg) + (if (k.soft) " · soft" else " · force") + if (k.auto) "" else " (by you)", style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f))
                    Text(fmtKb(k.freedKb), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    if (picking) AppPicker(exclude = rules.keys, allowSystem = showSystem, onDismiss = { picking = false }) { pkg -> picking = false; editing = pkg }
    harsh?.let { (p, choice) ->
        val M = com.rammonitor.app.SystemPreset.Mode.entries
        val freeze = p.items.filter { choice[it.pkg] == M[3] && it.current != M[3] }
        val fresh = p.items.filter { it.current == M[0] }.map { choice[it.pkg] }
        val kept = p.items.count { it.current != M[0] }
        AlertDialog(
            onDismissRequest = { harsh = null },
            title = { Text("Apply harshest safe settings?") },
            text = {
                LazyColumn(Modifier.heightIn(max = 460.dp)) {
                    item {
                        Text("Force stop after ${com.rammonitor.app.SystemPreset.HARSH_MINUTES} min in the background: ${fresh.count { it == M[2] }} apps you open yourself.")
                        Text("Soft clear after ${com.rammonitor.app.SystemPreset.HARSH_MINUTES} min: ${fresh.count { it == M[1] }} background apps.")
                        if (kept > 0) Text("$kept system apps already have a setting from you and keep it.")
                        Text("${p.protectedCount} system apps stay protected and untouched.")
                        Text(if (harshSleep) "Sleep test is ON: the installed apps this button soft clears are also kept asleep." else "Sleep test is off: apps this button put to sleep are woken.", fontWeight = FontWeight.Medium)
                        Text("Your own apps: soft clear after ${com.rammonitor.app.SystemPreset.USER_MINUTES} min on ${p.userApps.size} apps. Apps that already have a rule keep it." +
                            if (p.userSkipped.isEmpty()) "" else " Left alone because the phone is using them: " +
                                p.userSkipped.joinToString(", ") { Mem.label(ctx.packageManager, it.first) } + ".",
                            modifier = Modifier.padding(top = 8.dp))
                        if (p.risky.isNotEmpty()) Text("${p.risky.size} risky rules you have now are fixed.")
                        Text(if (freeze.isEmpty()) "Nothing new is frozen." else "Frozen (${freeze.size}), not opened by you in 30 days:",
                            fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                    }
                    items(freeze, key = { it.pkg }) { Text("• ${it.label}: ${it.freezeLoss}", style = MaterialTheme.typography.bodySmall) }
                    item { Text("\"Remove preset\" takes all of it back.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    harsh = null; presetNote = "Applying…"
                    scope.launch {
                        presetNote = withContext(Dispatchers.IO) {
                            com.rammonitor.app.SystemPreset.apply(ctx, p, choice, com.rammonitor.app.SystemPreset.HARSH_MINUTES, true, com.rammonitor.app.SystemPreset.USER_MINUTES, keepExisting = true, sleep = harshSleep) { presetNote = it }
                        }
                        rules = Prefs.rules(ctx); forced = Prefs.forceKeys(ctx); frozen = Prefs.frozen(ctx); presetKeys = Prefs.preset(ctx); asleep = Prefs.sleepKeys(ctx)
                    }
                }) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { harsh = null }) { Text("Cancel") } },
        )
    }
    if (presetOpen) PresetDialog(onDismiss = { presetOpen = false }) { note ->
        presetOpen = false; presetNote = note
        rules = Prefs.rules(ctx); forced = Prefs.forceKeys(ctx); frozen = Prefs.frozen(ctx); presetKeys = Prefs.preset(ctx)
    }
    if (pickingFreeze) AppPicker(exclude = frozen, allowSystem = false, onDismiss = { pickingFreeze = false }) { pkg ->
        pickingFreeze = false
        freezeJob { Shell.freeze(ctx, pkg) }
    }
    editing?.let { key ->
        MinutesDialog(keyLabel(ctx, key), rules[key], key in forced, onDismiss = { editing = null }) { minutes, force ->
            Prefs.setRule(ctx, key, minutes)
            Prefs.setForce(ctx, key, force && minutes != null)
            rules = Prefs.rules(ctx)
            forced = Prefs.forceKeys(ctx)
            editing = null
        }
    }
}

/** Asks how and after how long an app should be cleared. Passing null minutes to [onSet] turns the rule off. */
@Composable
fun MinutesDialog(label: String, current: Int?, currentForce: Boolean, onDismiss: () -> Unit, onSet: (Int?, Boolean) -> Unit) {
    var text by remember { mutableStateOf((current ?: 30).toString()) }
    var force by remember { mutableStateOf(currentForce) }
    val minutes = text.toIntOrNull()?.takeIf { it in 1..100000 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Auto clear $label") },
        text = {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = !force, onClick = { force = false }, label = { Text("Soft clear") })
                    FilterChip(selected = force, onClick = { force = true }, label = { Text("Force stop") })
                }
                Text(
                    if (force) "Stays out of RAM, but no notifications until you open it."
                    else "Keeps its notifications. If one wakes it, it is cleared again.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(12.dp))
                Text("After it has been off screen for:")
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(5 to "5 min", 15 to "15 min", 30 to "30 min", 60 to "1 h", 180 to "3 h", 720 to "12 h").forEach { (m, name) ->
                        FilterChip(selected = minutes == m, onClick = { text = m.toString() }, label = { Text(name) })
                    }
                }
                OutlinedTextField(
                    value = text, onValueChange = { text = it.filter(Char::isDigit).take(6) },
                    label = { Text("Minutes") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = { TextButton(enabled = minutes != null, onClick = { onSet(minutes, force) }) { Text("Save") } },
        dismissButton = {
            Row {
                if (current != null) TextButton(onClick = { onSet(null, false) }) { Text("Turn off") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

private class PickApp(val pkg: String, val label: String, val launchable: Boolean, val system: Boolean)

/** Lists every installed app. System apps (no home screen icon) show when you search or tick the chip. */
@Composable
private fun AppPicker(exclude: Set<String>, allowSystem: Boolean, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val ctx = LocalContext.current
    var apps by remember { mutableStateOf<List<PickApp>?>(null) }
    var query by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val launchable = pm.queryIntentActivities(launch, 0).map { it.activityInfo.packageName }.toSet()
            pm.getInstalledApplications(0).filter { it.packageName != ctx.packageName }
                .map { PickApp(it.packageName, Mem.label(pm, it.packageName), it.packageName in launchable,
                    (it.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) }
                .filter { allowSystem || !it.system }
                .sortedWith(compareBy({ !it.launchable }, { it.label.lowercase() }))
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pick an app") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, label = { Text("Search") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (allowSystem) FilterChip(selected = showSystem, onClick = { showSystem = !showSystem }, label = { Text("Show hidden system apps") })
                val list = apps
                if (list == null) Text("Loading…", Modifier.padding(16.dp))
                else {
                    val q = query.trim()
                    val shown = list.filter {
                        it.pkg !in exclude &&
                            (if (q.isEmpty()) it.launchable || showSystem
                            else it.label.contains(q, ignoreCase = true) || it.pkg.contains(q, ignoreCase = true))
                    }
                    if (shown.isEmpty()) Text("No app found.", Modifier.padding(16.dp))
                    LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(shown, key = { it.pkg }) { app ->
                            Row(Modifier.fillMaxWidth().clickable { onPick(app.pkg) }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                AppIcon(app.pkg)
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(app.label)
                                    if (app.system) Text("System · ${app.pkg}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PresetDialog(onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var plan by remember { mutableStateOf<com.rammonitor.app.SystemPreset.Plan?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var choice by remember { mutableStateOf(mapOf<String, com.rammonitor.app.SystemPreset.Mode>()) }
    var minutes by remember { mutableStateOf(30) }
    var fixRisky by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val p = withContext(Dispatchers.IO) { Mem.snapshot(ctx); com.rammonitor.app.SystemPreset.plan(ctx) }
        plan = p; loaded = true
        // Start from what each app has now; apps with nothing get soft clear, the gentlest setting.
        if (p != null) choice = p.items.associate { it.pkg to (if (it.current == com.rammonitor.app.SystemPreset.Mode.SKIP || (it.current == com.rammonitor.app.SystemPreset.Mode.FORCE && !it.canForce)) com.rammonitor.app.SystemPreset.Mode.SOFT else it.current) }
    }
    AlertDialog(
        onDismissRequest = { if (working.isEmpty()) onDismiss() },
        title = { Text("Safe system preset") },
        text = {
            val p = plan
            if (!loaded) Text("Checking your system apps…")
            else if (p == null) Text("Not connected. Open Setup first.")
            else if (working.isNotEmpty()) Text(working)
            else LazyColumn(Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Text("${p.items.size} system apps can be managed. ${p.protectedCount} are protected and are not offered.", style = MaterialTheme.typography.bodySmall)
                    Text("Clear after this long in the background:", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(10, 30, 60, 180).forEach { m ->
                            FilterChip(selected = minutes == m, onClick = { minutes = m }, label = { Text(fmtMinutes(m)) })
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = { choice = p.items.associate { it.pkg to com.rammonitor.app.SystemPreset.Mode.SOFT } }) { Text("All soft clear") }
                        TextButton(onClick = { choice = p.items.associate { it.pkg to com.rammonitor.app.SystemPreset.Mode.SKIP } }) { Text("All skip") }
                    }
                }
                if (p.risky.isNotEmpty()) item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Fix ${p.risky.size} risky rules you have now", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Switch(fixRisky, onCheckedChange = { fixRisky = it })
                            }
                            p.risky.forEach { (pkg, why) ->
                                Text("${Mem.label(ctx.packageManager, pkg)}: $why", style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Protected apps lose their rule; the others change to soft clear.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                items(p.items, key = { it.pkg }) { item ->
                    val now = choice[item.pkg] ?: com.rammonitor.app.SystemPreset.Mode.SKIP
                    Column(Modifier.fillMaxWidth()) {
                        Row {
                            Text(item.label, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f))
                            if (item.kb > 0) Text(fmtKb(item.kb), style = MaterialTheme.typography.bodySmall)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(now == com.rammonitor.app.SystemPreset.Mode.SKIP, { choice = choice + (item.pkg to com.rammonitor.app.SystemPreset.Mode.SKIP) }, { Text("Skip") })
                            FilterChip(now == com.rammonitor.app.SystemPreset.Mode.SOFT, { choice = choice + (item.pkg to com.rammonitor.app.SystemPreset.Mode.SOFT) }, { Text("Soft") })
                            if (item.canForce) FilterChip(now == com.rammonitor.app.SystemPreset.Mode.FORCE, { choice = choice + (item.pkg to com.rammonitor.app.SystemPreset.Mode.FORCE) }, { Text("Force") })
                            if (item.freezeLoss != null) FilterChip(now == com.rammonitor.app.SystemPreset.Mode.FREEZE, { choice = choice + (item.pkg to com.rammonitor.app.SystemPreset.Mode.FREEZE) }, { Text("Freeze") })
                        }
                        if (now == com.rammonitor.app.SystemPreset.Mode.FREEZE) Text("Frozen, you lose: ${item.freezeLoss}", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            val p = plan
            if (p != null && working.isEmpty()) TextButton(onClick = {
                working = "Applying…"
                scope.launch {
                    val note = withContext(Dispatchers.IO) {
                        com.rammonitor.app.SystemPreset.apply(ctx, p, choice, minutes, fixRisky) { working = it }
                    }
                    onDone(note)
                }
            }) { Text("Apply") }
        },
        dismissButton = { if (working.isEmpty()) TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
