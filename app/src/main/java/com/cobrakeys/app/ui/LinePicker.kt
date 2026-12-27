package com.cobrakeys.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.cobrakeys.app.data.Settings

/**
 * A small moving picture of the game screen: tiles fall as they do in a song, and the perfect line can be
 * dragged up or down to where it should sit. [share] is the line's place as a share of the screen's height.
 */
@Composable
fun LinePicker(share: Float, approachMs: Int, onChange: (Float) -> Unit, onDone: () -> Unit) {
    var now by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { now = (it - start) / 1_000_000 }
    }
    val current by rememberUpdatedState(share)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier.width(170.dp).height(300.dp).clip(RoundedCornerShape(14.dp))
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { onChange((it.y / size.height).coerceIn(Settings.LINE_MIN, Settings.LINE_MAX)) },
                        onDragEnd = { onDone() },
                    ) { change, _ ->
                        change.consume()
                        onChange((change.position.y / size.height).coerceIn(Settings.LINE_MIN, Settings.LINE_MAX))
                    }
                },
        ) {
            val w = size.width
            val h = size.height
            val laneW = w / 4
            drawRect(Color(0xFF0A0F0C))
            for (l in 0 until 4) drawRect(if (l % 2 == 0) Color(0xFF0E1511) else Color(0xFF0B110E), Offset(l * laneW, 0f), Size(laneW, h))
            val lineY = h * current
            val pxPerMs = lineY / approachMs
            val tileH = minOf(h * 0.12f, laneW * 1.2f)
            // A short tune on a loop: a tile every 400 ms, wandering across the lanes.
            val every = 400
            val first = (now / every).toInt() - 2
            var flash = 0f
            for (k in first..first + approachMs / every + 3) {
                if (k < 0) continue
                val t = k.toLong() * every
                val lane = (k * 7 + k / 3) % 4
                val y = lineY - (t - now) * pxPerMs
                val past = now - t
                if (past in 0..160) flash = maxOf(flash, 1f - past / 160f)
                if (past > 160 || y < -tileH) continue
                val color = if (past >= 0) Color(0xFFF5D547).copy(alpha = 1f - past / 160f) else Color(0xFF2EE86B)
                drawRoundRect(color, Offset(lane * laneW + 3, y - tileH / 2), Size(laneW - 6, tileH), CornerRadius(10f, 10f))
            }
            // The line, brightening as a tile crosses it, and a grip to show it can be moved.
            drawRect(Color(0xFF2EE86B).copy(alpha = 0.55f + 0.45f * flash), Offset(0f, lineY - 2 - 2 * flash), Size(w, 4 + 4 * flash))
            drawRoundRect(Color.White.copy(alpha = 0.9f), Offset(w / 2 - 22, lineY - 9), Size(44f, 18f), CornerRadius(9f, 9f))
            drawRect(Color(0xFF0A0F0C), Offset(w / 2 - 10, lineY - 3), Size(20f, 2f))
            drawRect(Color(0xFF0A0F0C), Offset(w / 2 - 10, lineY + 1), Size(20f, 2f))
        }
    }
}
