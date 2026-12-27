package com.labelrescue.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.labelrescue.app.ui.LabelRescueApp
import com.labelrescue.app.ui.LabelRescueTheme

class MainActivity : ComponentActivity() {
    // Asked once: lets the "Scanning label…" notification show (Android 13+). The scan keeps
    // running either way; without it the notification is just hidden.
    private val askNotes = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }

    override fun onStart() { super.onStart(); com.labelrescue.app.data.CrashLog.screen(true) }
    override fun onStop() { com.labelrescue.app.data.CrashLog.screen(false); super.onStop() }

    override fun onResume() {
        super.onResume()
        // The helper may have died or been put away while the app was in the background: bind it again before the next scan.
        if (com.labelrescue.app.pipeline.MlKitBarcode.OWN_PROCESS) runCatching { com.labelrescue.app.pipeline.BarcodeProcess.orNull()?.warmUp() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        com.labelrescue.app.data.CrashLog.install(applicationContext)
        com.labelrescue.app.pipeline.ScanSpeed.init(applicationContext)
        // ML Kit's barcode reader runs in a helper process: bind it now so the first read does not wait for it.
        if (com.labelrescue.app.pipeline.MlKitBarcode.OWN_PROCESS) runCatching { com.labelrescue.app.pipeline.BarcodeProcess.get(applicationContext).warmUp() }
        // Exports older than 10 minutes are deleted (in case the scheduled cleanup didn't run).
        Thread { runCatching { com.labelrescue.app.data.ExportCleanup.sweep(applicationContext) } }.start()
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            val prefs = getSharedPreferences("ui", MODE_PRIVATE)
            if (!prefs.getBoolean("asked_notes", false)) {
                prefs.edit().putBoolean("asked_notes", true).apply()
                askNotes.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        setContent { LabelRescueTheme { LabelRescueApp() } }
    }
}
