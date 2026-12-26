@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.rammonitor.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rammonitor.app.data.Db
import com.rammonitor.app.data.Mem
import com.rammonitor.app.data.fmtKb
import com.rammonitor.app.data.keyPkg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val RANGES = listOf("1 h" to 3600000L, "6 h" to 6 * 3600000L, "24 h" to 86400000L, "7 d" to 7 * 86400000L, "30 d" to 30 * 86400000L)

private class HistoryData(
    val from: Long, val to: Long,
    val total: List<Db.Point>, val apps: List<Db.AppStat>,
    val appKey: String?, val app: List<Db.Point>,
)

@Composable
fun HistoryScreen() {
    val ctx = LocalContext.current
    var range by rememberSaveable { mutableIntStateOf(2) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var data by remember { mutableStateOf<HistoryData?>(null) }
    val totalKb = remember { Mem.totals(ctx).totalKb }

    LaunchedEffect(range, selected) {
        while (true) {
            data = withContext(Dispatchers.IO) {
                val db = Db.get(ctx)
                val to = System.currentTimeMillis()
                val from = to - RANGES[range].second
                HistoryData(from, to, db.totalSeries(from, to), db.topApps(from, to), selected,
                    selected?.let { db.appSeries(it, from, to) } ?: emptyList())
            }
            delay(60000)
        }
    }

    val d = data
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RANGES.forEachIndexed { i, (name, _) ->
                    FilterChip(selected = range == i, onClick = { range = i }, label = { Text(name) })
                }
            }
        }
        if (d == null) return@LazyColumn
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Total RAM in use", style = MaterialTheme.typography.titleMedium)
                    if (d.total.isEmpty()) {
                        Text("No history for this period yet. A point is saved every minute while the monitor runs.")
                    } else {
                        val avg = d.total.map { it.avgKb }.average().toLong()
                        val peak = d.total.maxOf { it.maxKb }
                        val low = d.total.minOf { it.avgKb }
                        Text("Average ${fmtKb(avg)}  ·  Peak ${fmtKb(peak)}  ·  Lowest ${fmtKb(low)}",
                            style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(8.dp))
                        TimeChart(
                            d.total.map { ChartPoint(it.ts, it.avgKb.toFloat()) }, d.from, d.to, totalKb.toFloat(),
                            { String.format("%.0f GB", it / 1048576f) }, Modifier.fillMaxWidth().height(200.dp)
                        )
                    }
                }
            }
        }
        if (d.appKey != null && d.appKey == selected) item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(keyLabel(ctx, d.appKey), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { selected = null }) { Text("Close") }
                    }
                    if (d.app.isEmpty()) Text("No data for this period.") else {
                        val top = d.app.maxOf { it.maxKb }.toFloat() * 1.15f
                        TimeChart(
                            d.app.map { ChartPoint(it.ts, it.avgKb.toFloat()) }, d.from, d.to, top,
                            { if (top >= 2 * 1048576f) String.format("%.1f GB", it / 1048576f) else String.format("%.0f MB", it / 1024f) },
                            Modifier.fillMaxWidth().height(180.dp), MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }
        }
        item {
            Text("Biggest users in this period", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            Text(
                if (d.apps.isEmpty()) "No per-app history yet. It is saved every 5 minutes once Setup is done."
                else "Average over the whole period. Tap one for its chart.",
                style = MaterialTheme.typography.bodySmall
            )
        }
        items(d.apps, key = { it.key }) { a ->
            Card(Modifier.fillMaxWidth().clickable { selected = a.key }) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(keyPkg(a.key))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(keyLabel(ctx, a.key), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Peak ${fmtKb(a.maxKb)}  ·  in RAM ${(a.share * 100).toInt().coerceAtMost(100)}% of the time",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Text(fmtKb(a.avgKb), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
