package com.glowalerts.app

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.max
import android.provider.Settings as AndroidSettings
import android.view.Display
import android.view.RoundedCorner
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap

/**
 * Draws the lighting. It's an accessibility service only because that's the one kind of window
 * Android lets an app draw over the lock screen, the Always On Display and the status bar; it
 * reads nothing from the screen. The window ignores all touches.
 */
class LightService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())

    /**
     * One full-screen window while anything is playing; each notification adds its own layer, so
     * effects overlap. It's made fresh for each alert and removed when the last one ends: a
     * window kept hidden in between sometimes failed to show again once the app had been in the
     * background for a few seconds.
     */
    private var container: FrameLayout? = null

    /** When the last effect was added, to join a flood of notifications into a few effects. */
    private var lastPlayAt = 0L

    /** The tilt sensor only runs while the screen is on. */
    private var screenWatch: BroadcastReceiver? = null

    override fun onServiceConnected() {
        instance = this
        if (screenWatch == null) {
            val watch = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = Tilt.update(context)
            }
            val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
            runCatching { ContextCompat.registerReceiver(this, watch, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
                .onSuccess { screenWatch = watch }
        }
        Tilt.update(this)
        KeepAlive.start(this)
    }

    private fun stopScreenWatch() {
        screenWatch?.let { runCatching { unregisterReceiver(it) } }
        screenWatch = null
    }

    override fun onDestroy() {
        stopScreenWatch()
        detach()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        stopScreenWatch()
        detach()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    /** Adds the (hidden) window if it isn't there. Returns it, or null if Android refused. */
    private fun attach(): FrameLayout? {
        container?.let { return it }
        val box = FrameLayout(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "Glow Alerts lighting"
        }
        return runCatching { getSystemService(WindowManager::class.java).addView(box, lp) }
            .onFailure { Log.add("Lighting: couldn't draw (${it.message})") }
            .map { box.also { container = it } }
            .getOrNull()
    }

    private fun detach() {
        val box = container ?: return
        container = null
        runCatching { getSystemService(WindowManager::class.java).removeView(box) }
    }

    /** Plays one effect on top of any that are already playing. */
    fun play(spec: LightSpec, retry: Boolean = false): Boolean = main.post {
        val box = attach() ?: return@post
        val now = SystemClock.uptimeMillis()
        // Effects still waiting for the screen (it's off, or their first frame hasn't been drawn)
        // are replaced by this one, so a backlog never plays all at once when the screen comes on.
        for (i in box.childCount - 1 downTo 0) {
            if ((box.getChildAt(i) as? EdgeLightView)?.started == false) box.removeViewAt(i)
        }
        // A flood of notifications: one that started a moment ago stands in for this one too.
        if (!retry && box.childCount > 0 && now - lastPlayAt < MIN_GAP_MS) {
            Log.add("Lighting: joined with the one that just started")
            return@post
        }
        lastPlayAt = now
        // Keep it sensible: drop the oldest when lots arrive at once.
        while (box.childCount >= MAX_LAYERS) box.removeViewAt(0)
        lateinit var layer: EdgeLightView
        val safety = Runnable { removeLayer(layer) }
        layer = EdgeLightView(this, spec) {
            main.removeCallbacks(safety)
            removeLayer(layer)
        }
        val playAt = SystemClock.uptimeMillis()
        var nudged = false
        layer.onShown = { shown ->
            BoostActivity.close()
            val ms = SystemClock.uptimeMillis() - playAt
            when {
                !shown -> Log.add("Lighting: Android never showed it${if (nudged) ", even with the app brought to the front" else ""}")
                nudged -> Log.add("Lighting: Android held it back – brought the app to the front (${ms} ms)")
                ms > 400 -> Log.add("Lighting: took ${ms} ms to appear")
            }
        }
        // Android sometimes holds back drawing for apps in the background. If the lighting
        // hasn't reached the screen shortly after the screen is on, open a see-through screen
        // for a moment: that counts as the app being in front and releases it, the same as you
        // opening the app.
        main.postDelayed(object : Runnable {
            var onFor = 0L
            var tries = 0
            override fun run() {
                if (layer.parent !== box || layer.shown || nudged || ++tries > 40) return
                onFor = if (screenVisible(this@LightService) && !onAod(this@LightService)) onFor + STALL_MS else 0L
                if (onFor >= STALL_MS) {
                    nudged = true
                    BoostActivity.open(this@LightService)
                } else {
                    main.postDelayed(this, STALL_MS)
                }
            }
        }, STALL_MS)
        box.addView(layer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // If the screen never lights up, don't leave the layer waiting forever.
        main.postDelayed(safety, spec.durationMs + 20_000)
        // Check it really appeared. Android sometimes leaves a window that was hidden for a while
        // without a working surface: then rebuild the window and play the effect again.
        main.postDelayed(object : Runnable {
            var shownFor = 0L
            override fun run() {
                if (layer.parent !== box || layer.started) return
                // Only judge it while the screen is properly on (it waits while the screen is off).
                shownFor = if (screenVisible(this@LightService) && !onAod(this@LightService)) shownFor + CHECK_MS else 0L
                if (shownFor < CHECK_MS * 2) {
                    main.postDelayed(this, CHECK_MS)
                    return
                }
                main.removeCallbacks(safety)
                removeLayer(layer)
                if (retry) {
                    Log.add("Lighting: still didn't appear after rebuilding the window")
                    return
                }
                Log.add("Lighting: didn't appear – rebuilt the drawing window and played again")
                // Another effect is drawing fine, so the window works: just try again in it.
                val windowWorks = (0 until box.childCount).any { (box.getChildAt(it) as? EdgeLightView)?.started == true }
                if (!windowWorks) detach()
                play(spec, retry = true)
            }
        }, CHECK_MS)
    }

    private fun removeLayer(layer: View) {
        val box = container ?: return
        box.removeView(layer)
        if (box.childCount == 0) detach()
    }

    companion object {
        /** Effects on screen at once. More than a few is a blur of light, and slow to draw. */
        private const val MAX_LAYERS = 3
        /** Notifications closer together than this share one effect. */
        private const val MIN_GAP_MS = 300L
        private const val CHECK_MS = 500L
        private const val STALL_MS = 250L

        @Volatile
        var instance: LightService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val flat = AndroidSettings.Secure.getString(
                context.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val me = ComponentName(context, LightService::class.java)
            return flat.split(":").any { ComponentName.unflattenFromString(it) == me }
        }

        /** The phone's own screen corner radius in pixels (the S26 Ultra reports its real curve). */
        fun screenCornerPx(context: Context): Float? = runCatching {
            val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            listOf(
                RoundedCorner.POSITION_TOP_LEFT, RoundedCorner.POSITION_TOP_RIGHT,
                RoundedCorner.POSITION_BOTTOM_LEFT, RoundedCorner.POSITION_BOTTOM_RIGHT,
            ).mapNotNull { display.getRoundedCorner(it)?.radius }.maxOrNull()?.toFloat()
        }.getOrNull()

        private fun displayState(context: Context): Int =
            context.getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_UNKNOWN

        /** The Always On Display is showing (screen "off" but lit in low-power mode). */
        fun onAod(context: Context): Boolean = displayState(context).let {
            it == Display.STATE_DOZE || it == Display.STATE_DOZE_SUSPEND
        }

        /** Always On Display is switched on in settings (Samsung's switch, or Android's own). */
        fun aodEnabled(context: Context): Boolean {
            val cr = context.contentResolver
            val samsung = runCatching { AndroidSettings.System.getInt(cr, "aod_mode", 0) == 1 }.getOrDefault(false)
            val android = runCatching { AndroidSettings.Secure.getInt(cr, "doze_always_on", 0) == 1 }.getOrDefault(false)
            return samsung || android
        }

        /** Something is on screen: normal use, lock screen or the Always On Display. */
        fun screenVisible(context: Context): Boolean = displayState(context) != Display.STATE_OFF

        fun isLocked(context: Context) = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

        /** Turns the settings into what the drawing needs. [forever] = the in-app preview. */
        fun spec(context: Context, s: Settings, appColor: Int?, forever: Boolean = false): LightSpec {
            val density = context.resources.displayMetrics.density
            val colors = when (s.colorMode) {
                ColorMode.APP -> intArrayOf(appColor ?: s.color1)
                ColorMode.ONE, ColorMode.RAINBOW -> intArrayOf(s.color1)
                ColorMode.TWO -> intArrayOf(s.color1, s.color2)
            }
            val corner = if (s.matchCorners) screenCornerPx(context) ?: (s.cornerDp * density) else s.cornerDp * density
            return LightSpec(
                effect = s.effect,
                colors = colors,
                speed = s.speed,
                thicknessPx = s.thicknessDp * density,
                cornerPx = corner,
                brightness = s.brightness / 100f,
                durationMs = if (forever) 0 else max(100L, (s.seconds * 1000).toLong()),
                glow = s.glow,
                rainbow = s.colorMode == ColorMode.RAINBOW,
                crack = CrackSpec(
                    origin = s.crackOrigin,
                    allAtOnce = s.crackAllAtOnce,
                    lineWidthPx = s.crackLineDp * density,
                    detail = s.crackDetail,
                    flash = s.crackFlash,
                    edgeGlow = s.crackEdgeGlow,
                    jagged = s.crackJagged,
                    branchLength = s.crackBranchLength,
                    count = s.crackCount,
                    shake = s.crackShake,
                    core = s.crackCore,
                    flicker = s.crackFlicker,
                    shimmer = s.crackShimmer,
                    repeats = s.crackRepeats,
                    retract = s.crackRetract,
                    fixedSeed = if (s.crackSamePattern) s.crackSeed else null,
                    flashFull = s.crackFlashFull,
                    landing = if (s.lightningTilt) Tilt.screenLanding(context) else Tilt.BOTTOM,
                    camRing = s.camRing,
                    camDx = s.camOffsetX * density,
                    camDy = s.camOffsetY * density,
                    camDr = s.camSizeAdjust * density,
                    camRingPx = s.camRingDp * density,
                    camRingGlow = s.camRingGlow,
                ),
            )
        }

        /** The notification's own accent colour, or else the main colour of the app's icon. */
        fun appColor(context: Context, color: Int, pkg: String): Int? {
            if (color != 0 && isColourful(color)) return color or 0xFF000000.toInt()
            // Working out an icon's colour means loading the icon: do it once per app.
            synchronized(iconColors) {
                if (iconColors.containsKey(pkg)) return iconColors[pkg]
            }
            val found = runCatching {
                iconColor(context.packageManager.getApplicationIcon(pkg).toBitmap(32, 32, Bitmap.Config.ARGB_8888))
            }.getOrNull()
            synchronized(iconColors) { iconColors[pkg] = found }
            return found
        }

        private val iconColors = HashMap<String, Int?>()

        private fun isColourful(c: Int): Boolean {
            val hsv = FloatArray(3)
            Color.colorToHSV(c, hsv)
            return hsv[1] > 0.25f && hsv[2] > 0.25f
        }

        /** Most common colourful hue in the icon, at full brightness. */
        private fun iconColor(bmp: Bitmap): Int? {
            val buckets = FloatArray(36)
            val hsv = FloatArray(3)
            for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
                val p = bmp.getPixel(x, y)
                if (Color.alpha(p) < 128) continue
                Color.colorToHSV(p, hsv)
                if (hsv[1] < 0.3f || hsv[2] < 0.3f) continue
                buckets[(hsv[0] / 10f).toInt().coerceIn(0, 35)] += hsv[1] * hsv[2]
            }
            val best = buckets.indices.maxByOrNull { buckets[it] } ?: return null
            if (buckets[best] < 3f) return null
            return Color.HSVToColor(floatArrayOf(best * 10f + 5f, 0.85f, 1f))
        }
    }
}
