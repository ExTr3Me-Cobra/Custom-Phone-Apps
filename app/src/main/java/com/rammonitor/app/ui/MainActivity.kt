package com.rammonitor.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.rammonitor.app.MonitorService
import com.rammonitor.app.Prefs
import com.rammonitor.app.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        com.rammonitor.app.Prefs.refreshSoftOnly(this)
        MonitorService.start(this)
        setContent { App() }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    MaterialTheme(colorScheme = colors) {
        // First run opens on Setup, afterwards on Live.
        var tab by rememberSaveable { mutableIntStateOf(if (Prefs.paired(ctx)) 0 else 3) }
        val connected by Shell.connected.collectAsState()
        LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Shell.alive(ctx) } }
        Scaffold(
            bottomBar = {
                NavigationBar {
                    val items = listOf(
                        "Live" to Icons.Filled.Home,
                        "History" to Icons.Filled.DateRange,
                        "Auto kill" to Icons.Filled.Delete,
                        "Setup" to Icons.Filled.Settings,
                    )
                    items.forEachIndexed { i, (name, icon) ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = { Icon(icon, contentDescription = name) },
                            label = { Text(name) },
                        )
                    }
                }
            }
        ) { pad ->
            Box(Modifier.fillMaxSize().padding(pad)) {
                when (tab) {
                    0 -> LiveScreen(connected, openSetup = { tab = 3 })
                    1 -> HistoryScreen()
                    2 -> AutoKillScreen(connected, openSetup = { tab = 3 })
                    else -> SetupScreen(connected)
                }
            }
        }
    }
}
