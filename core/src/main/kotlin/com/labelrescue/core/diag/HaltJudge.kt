package com.labelrescue.core.diag

/**
 * Halt Watcher's decision (Dec 27). On the owner's phone the watcher process cannot see the app under /proc at all, so the
 * app's state letter is no use there. Instead the app gives signs of life from two threads of its own; a halted process
 * gives none. The app is called halted only when
 *  - a sign of life was seen since watching began (the channel works on this phone),
 *  - the app's screen was showing at the last sign (Android may lawfully freeze an app in the background),
 *  - nothing at all has changed for [limitMs], and the watcher itself kept looking all that time.
 */
class HaltJudge(private val limitMs: Long = 25_000, private val gapMs: Long = 5_000) {
    private var last: Any? = null
    private var lastChange = 0L
    private var lastLook = -1L
    private var alive = false

    /** How long there has been no sign of life (ms), as of the last look. */
    var silentMs = 0L; private set

    /** One look, about once a second. [now] = a clock that stands still while the phone sleeps; [signs] = whatever changes with every sign of life. */
    fun look(now: Long, signs: Any?, screenShowing: Boolean): Boolean {
        val held = lastLook >= 0 && now - lastLook > gapMs   // the watcher was held too: that time proves nothing
        val changed = lastLook >= 0 && signs != last
        if (lastLook < 0 || held || changed) lastChange = now
        if (changed) alive = true
        last = signs; lastLook = now
        silentMs = now - lastChange
        return alive && screenShowing && silentMs >= limitMs
    }
}
