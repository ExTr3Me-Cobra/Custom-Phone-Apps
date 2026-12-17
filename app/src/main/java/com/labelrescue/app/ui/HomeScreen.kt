package com.labelrescue.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** The owner's Digit Crop review page (private to the owner's claude.ai account; opens in the browser). */
private const val REVIEW_PAGE = "https://claude.ai/artifact/6WqoGuY6xvu7Y7hSzZ5zqh"

@Composable
fun HomeScreen(
    onScan: (() -> Unit)?,
    onImport: (() -> Unit)?,
    onManual: () -> Unit,
    /** Developer Mode: read a UPS Sticker on its own (owner, Dec 14). */
    onUpsSticker: (() -> Unit)? = null,
    onHistory: (() -> Unit)?,
    onSettings: (() -> Unit)?,
    /** Developer Mode: scans whose Training Pass is queued or running in the background. */
    trainingScans: Int = 0,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Label Rescue", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Recover USPS tracking numbers from damaged, smudged or torn labels. Everything runs on this phone, offline; only USPS / UPS lookups go online.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.size(4.dp))
        TrainingIndicator(trainingScans)
        onScan?.let { BigButton("Scan label (burst)", AppIcons.CameraAlt, primary = true, onClick = it) }
        onUpsSticker?.let { BigButton("UPS Sticker", AppIcons.CameraAlt, onClick = it) }
        onImport?.let { BigButton("Import photos", AppIcons.PhotoLibrary, onClick = it) }
        BigButton("Type digits", AppIcons.Keyboard, onClick = onManual)
        // Developer Mode only (this screen): the owner's web page for reviewing every new Digit Crop by eye (owner, Dec 17).
        val ctx = androidx.compose.ui.platform.LocalContext.current
        BigButton("Review Digit Crops", AppIcons.PhotoLibrary) {
            // A browser tab inside the app (keeps the browser's claude.ai sign-in); the plain browser if that fails.
            val uri = android.net.Uri.parse(REVIEW_PAGE)
            runCatching { androidx.browser.customtabs.CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(ctx, uri) }
                .onFailure { runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            onHistory?.let { BigButton("History", AppIcons.History, Modifier.weight(1f), onClick = it) }
            onSettings?.let { BigButton("Settings", AppIcons.Settings, Modifier.weight(1f), onClick = it) }
        }
    }
}

/**
 * Developer Mode Background Training Pass (owner, Dec 15): shown while older scans' training data is still being
 * collected. A moving bar while it works; it fades out when the queue is empty. A new scan pauses it.
 */
@Composable
private fun TrainingIndicator(count: Int) {
    var last by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(count) }
    if (count > 0) last = count
    androidx.compose.animation.AnimatedVisibility(
        visible = count > 0,
        enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(),
        exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically(),
    ) {
        androidx.compose.material3.Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (last == 1) "Collecting training data from the last label in the background"
                    else "Collecting training data from $last labels in the background (oldest first)",
                    style = MaterialTheme.typography.bodyMedium,
                )
                androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("You can scan the next label: it goes first, this waits.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun BigButton(label: String, icon: ImageVector, modifier: Modifier = Modifier.fillMaxWidth(), primary: Boolean = false, onClick: () -> Unit) {
    val content: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(28.dp)); Spacer(Modifier.width(12.dp))
            Text(label, style = MaterialTheme.typography.titleMedium)
        }
    }
    if (primary) Button(onClick = onClick, modifier = modifier.heightIn(min = 72.dp)) { content() }
    else FilledTonalButton(onClick = onClick, modifier = modifier.heightIn(min = 64.dp)) { content() }
}

/**
 * User mode's start screen: the logo at the top, one animated Scan button, nothing else. Twenty
 * taps in the bottom-left corner (none more than 2 s apart) switch developer mode on.
 */
@Composable
fun UserHomeScreen(onScan: () -> Unit, onDeveloperMode: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var taps by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var lastTap by androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        // The logo as big as the screen's width allows (at most 62% of the height, for short
        // screens), at the top; the Scan button exactly halfway between the logo's bottom and
        // the bottom of the screen.
        val logo = androidx.compose.ui.res.painterResource(com.labelrescue.app.R.drawable.home_logo)
        val ratio = logo.intrinsicSize.width / logo.intrinsicSize.height
        val logoWidth = minOf(maxWidth - 16.dp, maxHeight * 0.62f * ratio)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.foundation.Image(
                logo, "Label Rescue",
                Modifier.padding(top = 8.dp).width(logoWidth).height(logoWidth / ratio),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            )
            androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                ScanButton(onScan)
            }
        }
        // The hidden corner (no ripple, nothing shown until the last few taps).
        androidx.compose.foundation.layout.Box(
            Modifier.align(Alignment.BottomStart).size(96.dp)
                .clickable(interactionSource = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {
                    val now = System.currentTimeMillis()
                    taps = if (now - lastTap > 2000) 1 else taps + 1
                    lastTap = now
                    when {
                        taps >= DEV_TAPS -> { taps = 0; onDeveloperMode() }
                        taps >= DEV_TAPS - 5 -> android.widget.Toast.makeText(ctx, "${DEV_TAPS - taps} more", android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
        )
    }
}

private const val DEV_TAPS = 20

/** The big Scan button: postal blue with a red edge, gently pulsing, a shine sweeping across. */
@Composable
private fun ScanButton(onClick: () -> Unit) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "scan")
    val pulse by t.animateFloat(
        1f, 1.05f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1000), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "pulse",
    )
    val shine by t.animateFloat(
        -0.3f, 1.3f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(2200, easing = androidx.compose.animation.core.LinearEasing)),
        label = "shine",
    )
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp)
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxWidth(0.85f).height(84.dp)
            .graphicsLayer { scaleX = pulse; scaleY = pulse }
            .clip(shape)
            .background(androidx.compose.ui.graphics.Color(0xFF004B87))
            .drawWithContent {
                drawContent()
                val x = size.width * shine
                drawRect(
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(androidx.compose.ui.graphics.Color.Transparent, androidx.compose.ui.graphics.Color(0x6680B4FF), androidx.compose.ui.graphics.Color.Transparent),
                        start = androidx.compose.ui.geometry.Offset(x - 140f, 0f), end = androidx.compose.ui.geometry.Offset(x + 140f, size.height),
                    ),
                )
            }
            .border(2.dp, androidx.compose.ui.graphics.Color(0xFFE71921), shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.CameraAlt, null, Modifier.size(34.dp), tint = androidx.compose.ui.graphics.Color.White)
            Spacer(Modifier.width(14.dp))
            Text("SCAN", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Black)
        }
    }
}
