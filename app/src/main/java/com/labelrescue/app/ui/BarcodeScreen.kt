package com.labelrescue.app.ui

import android.app.Activity
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.common.BitMatrix
import com.labelrescue.core.usps.BarcodeImages
import com.labelrescue.core.usps.TrackingFormat

/**
 * The confirmed number as scannable USPS barcodes on a white screen: the square GS1 DataMatrix
 * (IMmb) at the top and the bottom, the IMpb barcode with the printed number in the middle, the
 * three equally spaced (an international number: its long barcode alone). Full brightness while shown, so a scanner reads it off the phone. Back
 * returns to the results, Print prints the barcode label (no DataMatrix), Done to the start screen.
 */
@Composable
fun BarcodeScreen(
    tracking: String, zip: String?, onBack: () -> Unit, onDone: () -> Unit,
    /** Carrier: no Print. Clerk: Print is the big animated main action. (Roles are dormant: Clerk.) */
    role: com.labelrescue.app.data.UserRole = com.labelrescue.app.data.UserRole.DEFAULT,
    /** UPS named this USPS number but USPS doesn't know it: big red warning (screen only; the print is unchanged). */
    badBarcode: Boolean = false,
) {
    val ctx = LocalContext.current
    DisposableEffect(Unit) {
        val w = (ctx as? Activity)?.window
        val before = w?.attributes?.screenBrightness
        w?.attributes = w?.attributes?.apply { screenBrightness = 1f }
        w?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            w?.attributes = w?.attributes?.apply { screenBrightness = before ?: -1f }
            w?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    var picking by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var printStatus by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var printBusy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val printScope = androidx.compose.runtime.rememberCoroutineScope()
    // Print: the built-in label on the saved/named printer; if it can't be found, ask which printer.
    fun print(chosen: com.labelrescue.app.print.PairedPrinter? = null) {
        printBusy = true; printStatus = "Printing..."
        printScope.launch {
            val result: String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val settings = com.labelrescue.app.data.Settings(ctx.applicationContext)
                var prof = settings.printProfile
                if (chosen != null) { prof = prof.copy(printerAddress = chosen.address, printerName = chosen.name); settings.printProfile = prof }
                if (com.labelrescue.app.print.QuickPrint.resolve(ctx, prof) == null) "PICK"
                else try { com.labelrescue.app.print.QuickPrint.print(ctx, prof, tracking, zip) ?: "OK" } catch (e: Exception) { "Error, check printer. ${e.message ?: ""}" }
            }
            printBusy = false
            when (result) {
                "PICK" -> { printStatus = null; picking = true }
                "OK" -> printStatus = "Printed."
                else -> printStatus = result
            }
        }
    }
    if (picking) PrinterPicker(onPick = { picking = false; print(it) }, onClose = { picking = false })
    // A UPS 1Z number (UPS Only Label): the same screen with UPS's own barcode and a plain Data Matrix of the number.
    val ups = BarcodeImages.isUps(tracking)
    val impb = remember(tracking, zip) { bitmap(BarcodeImages.linear(tracking, zip)) }
    val immb = remember(tracking, zip) { BarcodeImages.square(tracking, zip)?.let { bitmap(it) } }
    Column(Modifier.fillMaxSize().background(Color.White).padding(horizontal = 16.dp, vertical = 12.dp)) {
        if (badBarcode) Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Bad Barcode", color = Color(0xFFD50000), fontWeight = FontWeight.Black, fontSize = 40.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Text("Arrive at Unit with blue scanner", color = Color(0xFFD50000), fontWeight = FontWeight.Bold, fontSize = 22.sp,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.SpaceEvenly, horizontalAlignment = Alignment.CenterHorizontally) {
            immb?.let { Matrix(it) }   // none for an international number: the long barcode alone
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (ups) "UPS TRACKING #" else "USPS TRACKING #", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Crisp(impb, (if (ups) "UPS" else "USPS") + " barcode for $tracking", maxHeight = 120.dp, stretchHeight = true)
                // One line always: long numbers (e.g. 26-digit) shrink the font instead of wrapping.
                BasicText(if (ups) BarcodeImages.upsGrouped(tracking) else TrackingFormat.grouped(tracking), maxLines = 1, softWrap = false,
                    style = TextStyle(color = Color.Black, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                    autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 18.sp, stepSize = 0.5.sp),
                    modifier = Modifier.padding(horizontal = 4.dp))
            }
            immb?.let { Matrix(it) }   // none for an international number: the long barcode alone
        }
        printStatus?.let { Text(it, color = if (it == "Printed." || it == "Printing...") Color(0xFF1B5E20) else Color(0xFFB00020), fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val side = Modifier.heightIn(min = 56.dp).widthIn(min = 96.dp)
            OutlinedButton(onClick = onBack, modifier = side) { Text("Back", color = Color(0xFF004B87), fontSize = 18.sp) }
            if (role == com.labelrescue.app.data.UserRole.CLERK) PrintButton(busy = printBusy, onClick = { print() }, modifier = Modifier.weight(1f))
            else androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = onDone, modifier = side) { Text("Done", color = Color(0xFF004B87), fontSize = 18.sp) }
        }
    }
}

/** Clerk mode's main action: big postal-blue Print, gently pulsing with a sweeping shine. */
@Composable
private fun PrintButton(busy: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "print")
    val pulse by t.animateFloat(
        1f, 1.05f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(800), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "pulse",
    )
    val shine by t.animateFloat(
        -0.3f, 1.3f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(2000, easing = androidx.compose.animation.core.LinearEasing)),
        label = "shine",
    )
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(36.dp)
    androidx.compose.foundation.layout.Box(
        modifier.heightIn(min = 72.dp)
            .graphicsLayer { val k = if (busy) 1f else pulse; scaleX = k; scaleY = k }
            .clip(shape)
            .background(if (busy) Color(0xFF6B8FB3) else Color(0xFF004B87))
            .drawWithContent {
                drawContent()
                if (!busy) {
                    val x = size.width * shine
                    drawRect(androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(Color.Transparent, Color(0x6680B4FF), Color.Transparent),
                        start = androidx.compose.ui.geometry.Offset(x - 120f, 0f), end = androidx.compose.ui.geometry.Offset(x + 120f, size.height),
                    ))
                }
            }
            .clickable(enabled = !busy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(if (busy) "Printing…" else "PRINT", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold) }
}

@Composable
private fun Matrix(b: Bitmap) = Crisp(b, "2D barcode", maxHeight = 150.dp, stretchHeight = false)

/**
 * A barcode drawn at a whole number of screen pixels per module (as wide as fits), so every bar
 * and space keeps its exact width: scanners need the widths to be true multiples of a module.
 * [stretchHeight]: a 1D code is one row high, drawn [maxHeight] tall.
 */
@Composable
private fun Crisp(b: Bitmap, description: String, maxHeight: androidx.compose.ui.unit.Dp, stretchHeight: Boolean) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val maxW = with(density) { maxWidth.roundToPx() }
        val maxH = with(density) { maxHeight.roundToPx() }
        val k = maxOf(1, if (stretchHeight) maxW / b.width else minOf(maxW / b.width, maxH / b.height))
        val wPx = b.width * k
        val hPx = if (stretchHeight) maxH else b.height * k
        val scaled = remember(b, k, hPx) { Bitmap.createScaledBitmap(b, wPx, hPx, false) }
        Image(
            scaled.asImageBitmap(), description,
            Modifier.androidxSize(with(density) { wPx.toDp() }, with(density) { hPx.toDp() }),
            contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.None,
        )
    }
}

private fun Modifier.androidxSize(w: androidx.compose.ui.unit.Dp, h: androidx.compose.ui.unit.Dp) =
    this.then(Modifier.size(w, h))

/** One pixel per module; drawn scaled up without smoothing, so the edges stay sharp. */
private fun bitmap(m: BitMatrix): Bitmap {
    val px = IntArray(m.width * m.height) { i -> if (m.get(i % m.width, i / m.width)) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)
}
