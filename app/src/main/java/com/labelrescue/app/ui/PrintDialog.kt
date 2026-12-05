package com.labelrescue.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.labelrescue.app.print.BluetoothPrinting
import com.labelrescue.app.print.PairedPrinter

private val Blue = Color(0xFF004B87)

/**
 * Shown only when the Print button can't find the printer: allow Bluetooth if needed, then pick
 * the paired printer. Everything else about printing is built in.
 */
@Composable
fun PrinterPicker(onPick: (PairedPrinter) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    var allowed by remember { mutableStateOf(BluetoothPrinting.hasPermission(ctx)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> allowed = ok; refresh++ }
    val printers = remember(allowed, refresh) { BluetoothPrinting.paired(ctx) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Choose your printer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    !allowed -> {
                        Text("Allow the app to connect to paired Bluetooth devices.")
                        OutlinedButton(onClick = { BluetoothPrinting.permission()?.let { ask.launch(it) } }) { Text("Allow Bluetooth", color = Blue) }
                    }
                    !BluetoothPrinting.bluetoothOn(ctx) -> Text("Bluetooth is off. Turn it on, then tap Refresh.")
                    printers.isEmpty() -> Text("No paired printers. Pair the printer in the phone's Bluetooth settings, then tap Refresh.")
                }
                printers.forEach { p ->
                    Text(p.name, fontSize = 18.sp, color = if (p.looksLikePrinter) Color.Black else Color.DarkGray,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(p) }.padding(vertical = 12.dp))
                }
            }
        },
        confirmButton = { if (allowed) TextButton(onClick = { refresh++ }) { Text("Refresh", color = Blue) } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel", color = Blue) } },
    )
}
