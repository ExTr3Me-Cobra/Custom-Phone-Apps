package com.cobrakeys.app.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cobrakeys.app.data.Settings
import kotlin.math.roundToInt

/**
 * Moving the perfect line, on the whole screen: the window is set up exactly as the game's is, so the line
 * lies where it will lie in a song.
 */
class LineActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val approach = intArrayOf(1700, 1400, 1150, 950, 780)[Settings.speed(this).coerceIn(1, 5) - 1]
        setContent {
            CobraTheme {
                var line by remember { mutableFloatStateOf(Settings.line(this)) }
                Box(Modifier.fillMaxSize()) {
                    LinePicker(
                        line, approach,
                        onChange = { line = (it * 100).roundToInt() / 100f }, onDone = { Settings.setLine(this@LineActivity, line) },
                    )
                    Column(
                        Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Drag the line to where you want to tap", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text("${(line * 100).roundToInt()}% of the way down", color = Color(0xFFB8D8C6), fontSize = 14.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if ((line * 100).roundToInt() != 80) {
                                OutlinedButton(onClick = { line = 0.8f; Settings.setLine(this@LineActivity, 0.8f) }) { Text("Put it back") }
                            }
                            Button(onClick = { Settings.setLine(this@LineActivity, line); finish() }) { Text("Done") }
                        }
                    }
                }
            }
        }
    }
}
