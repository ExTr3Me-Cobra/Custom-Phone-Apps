package com.rammonitor.app

import android.app.WallpaperManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.provider.Settings
import com.rammonitor.app.data.Mem

/**
 * The safe preset for system apps.
 *
 * Only apps on a hand-checked list are ever touched; every other system app is protected.
 * The list was drawn up from a full report of a Galaxy S26 Ultra (492 system apps). On top
 * of the list, an app is protected whenever the phone itself says it matters right now:
 * Android keeps it running, it shares an id with the core system, or it is the current home
 * screen, keyboard, phone, SMS, emergency or wallet app, an active accessibility service,
 * notification listener, device admin or live wallpaper.
 */
object SystemPreset {
    enum class Mode { SKIP, SOFT, FORCE, FREEZE }

    /** Apps that may be soft cleared: Android only removes them while they are idle in the background. */
    private val SOFT = """
        com.android.chrome com.android.vending com.google.android.googlequicksearchbox com.google.android.youtube com.google.android.apps.maps
        com.google.android.apps.photos com.google.android.gm com.google.android.apps.bard com.google.android.apps.tachyon com.google.android.projection.gearhead
        com.google.android.apps.restore com.google.android.apps.turbo com.google.android.partnersetup com.google.android.feedback com.google.ar.core
        com.google.android.tts com.google.android.apps.carrier.carrierwifi com.google.android.documentsui com.google.android.syncadapters.calendar
        com.google.audio.hearing.visualization.accessibility.scribe com.google.android.apps.accessibility.voiceaccess com.google.android.apps.aiwallpapers
        com.facebook.appmanager com.facebook.services com.facebook.system com.microsoft.appmanager com.microsoft.skydrive com.hiya.star
        com.samsung.android.smartsuggestions com.samsung.android.rubin.app com.samsung.android.app.moments com.samsung.android.app.dressroom
        com.samsung.android.game.gametools com.samsung.android.game.gos com.samsung.android.aremoji com.samsung.android.aremojieditor com.samsung.android.stickercenter
        com.sec.android.mimage.avatarstickers com.samsung.android.themestore com.samsung.android.themecenter com.sec.android.app.samsungapps com.sec.android.app.sbrowser
        com.sec.android.app.myfiles com.sec.android.easyMover com.sec.android.easyMover.Agent com.samsung.android.smartswitchassistant com.sec.android.daemonapp
        com.samsung.android.forest com.samsung.android.app.routines com.samsung.android.scloud com.samsung.android.app.omcagent com.samsung.android.app.updatecenter
        com.samsung.android.app.parentalcare com.samsung.android.kidsinstaller com.samsung.android.ipsgeofence com.samsung.android.coldwalletservice com.sec.android.app.billing
        com.samsung.android.app.sketchbook com.samsung.android.app.interpreter com.samsung.android.video com.samsung.app.newtrim com.sec.android.app.vepreload
        com.sec.android.app.ve.vebgm com.sec.android.mimage.photoretouching com.sec.android.gallery3d com.samsung.android.widget.pictureframe com.samsung.storyservice
        com.samsung.mediasearch com.samsung.cmh com.samsung.videoscan com.samsung.petservice com.samsung.android.visionintelligence com.samsung.android.photoremasterservice
        com.samsung.android.globalpostprocmgr com.samsung.android.singletake.service com.samsung.android.motionphoto.app com.samsung.android.app.vex.scanner
        com.samsung.android.service.airviewdictionary com.samsung.android.app.readingglass com.sec.android.app.magnifier com.sec.android.app.quicktool
        com.samsung.android.mdx com.samsung.android.mdx.kit com.samsung.android.inputshare com.samsung.android.mdecservice com.samsung.android.audiomirroring
        com.samsung.android.hwresourceshare com.samsung.android.hwresourceshare.storage com.samsung.android.mydevice com.samsung.android.service.stplatform
        com.samsung.android.easysetup com.samsung.android.app.sharelive com.samsung.android.aware.service com.google.android.mosey com.samsung.android.allshare.service.mediashare
        com.samsung.android.bixby.agent com.samsung.android.bixby.wakeup com.samsung.android.app.smartcapture com.samsung.android.app.clipboardedge com.samsung.android.app.taskedge
        com.samsung.android.service.peoplestripe com.samsung.android.service.tagservice com.samsung.android.privacydashboard com.samsung.android.lool
        com.samsung.android.settingshelper com.android.settings.intelligence com.samsung.android.net.wifi.wifiguider com.samsung.android.dqagent
        com.samsung.android.knox.analytics.uploader com.samsung.gpuwatchapp com.samsung.android.vtcamerasettings com.samsung.android.liveeffectservice
        com.sec.android.app.soundalive com.sec.hearingadjust com.samsung.android.dynamiclock com.samsung.accessory.budsunitemgr com.samsung.android.app.watchmanagerstub
        com.sec.android.widgetapp.easymodecontactswidget com.android.egg com.android.dreams.basic com.android.dreams.phototable com.android.bips com.android.printspooler
        com.google.android.printservice.recommendation com.samsung.android.mcfds com.samsung.android.mcfserver com.samsung.android.beaconmanager
        com.samsung.android.intellivoiceservice com.samsung.SMT com.sec.android.app.camera com.samsung.android.app.contacts com.samsung.android.samsungpass
        com.samsung.android.mobileservice com.samsung.android.scs com.samsung.android.scpm com.samsung.android.app.aodservice
        com.samsung.android.honeyboard
    """.split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

    /** Apps you open yourself: a force stop costs nothing but their background work and notifications. */
    private val FORCE = """
        com.android.chrome com.google.android.youtube com.google.android.apps.maps com.google.android.apps.photos com.google.android.apps.bard
        com.google.android.projection.gearhead com.sec.android.app.sbrowser com.sec.android.app.samsungapps com.sec.android.app.myfiles com.sec.android.easyMover
        com.google.android.documentsui com.samsung.android.themestore com.sec.android.gallery3d com.samsung.android.video com.samsung.android.app.sketchbook
        com.sec.android.app.vepreload com.samsung.app.newtrim com.sec.android.mimage.photoretouching com.samsung.android.app.interpreter com.sec.android.app.camera
        com.facebook.appmanager com.facebook.services com.facebook.system com.samsung.android.game.gametools com.samsung.android.forest
    """.split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

    /** Extras that nothing else on the phone needs, with what you give up while they are frozen. */
    val FREEZE: Map<String, String> = mapOf(
        "com.facebook.appmanager" to "Updates for Facebook, Instagram and Messenger then come only from the Play Store",
        "com.facebook.services" to "Background support for Meta apps",
        "com.facebook.system" to "Meta's own app installer",
        "com.microsoft.appmanager" to "Link to Windows (phone on your PC)",
        "com.microsoft.skydrive" to "OneDrive, and Gallery sync to it",
        "com.samsung.android.mdx" to "Link to Windows service",
        "com.samsung.android.aremoji" to "Galaxy Avatar",
        "com.samsung.android.aremojieditor" to "Avatar editor",
        "com.sec.android.mimage.avatarstickers" to "Avatar stickers",
        "com.samsung.android.kidsinstaller" to "Samsung Kids",
        "com.samsung.android.app.parentalcare" to "Samsung parental controls",
        "com.samsung.android.coldwalletservice" to "Samsung Blockchain Keystore (crypto keys)",
        "com.samsung.android.game.gametools" to "Game Booster panel in games",
        "com.samsung.android.game.gos" to "Samsung's game performance tuning",
        "com.samsung.android.bixby.agent" to "Bixby",
        "com.sec.android.easyMover" to "Smart Switch (moving data to a new phone)",
        "com.sec.android.easyMover.Agent" to "Smart Switch agent",
        "com.samsung.android.honeyboard" to "Samsung Keyboard (only offered while another keyboard is your default)",
        "com.android.egg" to "Android Easter egg",
        "com.android.dreams.basic" to "Basic screen savers",
        "com.android.dreams.phototable" to "Photo screen savers",
        "com.google.android.apps.tachyon" to "Google Meet",
        "com.google.android.apps.bard" to "Gemini app",
        "com.samsung.android.themestore" to "Galaxy Themes store (your current theme stays)",
        "com.sec.android.app.sbrowser" to "Samsung Internet browser",
        "com.google.ar.core" to "AR features in camera and Maps",
        "com.google.android.feedback" to "Sending feedback to Google",
        "com.samsung.gpuwatchapp" to "GPUWatch developer tool",
        "com.sec.android.widgetapp.easymodecontactswidget" to "Easy mode contacts widget",
        "com.samsung.android.app.watchmanagerstub" to "Galaxy Wearable installer stub",
    )

    class Item(val pkg: String, val label: String, val kb: Long, val canForce: Boolean, val freezeLoss: String?, val current: Mode)

    /** [risky]: rules you already have that the preset would not allow (app key to why). */
    class Plan(
        val items: List<Item>, val protectedCount: Int, val risky: List<Pair<String, String>>,
        /** Apps you installed that have no rule yet and that a soft clear can't break. */
        val userApps: List<String> = emptyList(),
        /** Apps you installed that are left alone, with why. */
        val userSkipped: List<Pair<String, String>> = emptyList(),
    )

    /** Why the phone needs this app right now, or null. Checked fresh every time. */
    private class Live(ctx: Context) {
        val roles = HashSet<String>()
        val ime: String
        val services: String
        val admins: Set<String>
        val wallpaper: String?

        init {
            val names = listOf("HOME", "DIALER", "SMS", "EMERGENCY", "CALL_SCREENING", "CALL_REDIRECTION", "WALLET")
            val cmd = names.joinToString("; ") { "cmd role get-role-holders --user 0 android.app.role.$it 2>/dev/null" }
            Shell.exec(ctx, cmd, 30000)?.split(Regex("[;,\\s]+"))?.filter { it.contains('.') }?.let { roles.addAll(it) }
            fun secure(n: String) = try { Settings.Secure.getString(ctx.contentResolver, n) } catch (e: Exception) { null } ?: ""
            ime = secure("default_input_method").substringBefore('/')
            services = ":" + secure("enabled_accessibility_services") + ":" + secure("enabled_notification_listeners") + ":"
            admins = try {
                ctx.getSystemService(DevicePolicyManager::class.java).activeAdmins?.map { it.packageName }?.toSet()
            } catch (e: Exception) { null } ?: emptySet()
            wallpaper = try { WallpaperManager.getInstance(ctx).wallpaperInfo?.packageName } catch (e: Exception) { null }
        }

        fun reason(ai: ApplicationInfo): String? = when {
            (ai.flags and ApplicationInfo.FLAG_PERSISTENT) != 0 -> "Android keeps it running"
            (ai.flags and ApplicationInfo.FLAG_HAS_CODE) == 0 -> "has nothing to run"
            ai.uid % 100000 < 10000 -> "part of the core system"
            ai.packageName in roles -> "a default app for calls, texts, home or payments"
            ai.packageName == ime -> "your keyboard"
            services.contains(":" + ai.packageName + "/") -> "an active accessibility or notification service"
            ai.packageName in admins -> "a device admin"
            ai.packageName == wallpaper -> "your wallpaper"
            else -> null
        }
    }

    private fun isSystem(ai: ApplicationInfo) = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0

    fun plan(ctx: Context): Plan? {
        if (!Shell.alive(ctx)) return null
        val pm = ctx.packageManager
        val live = Live(ctx)
        val rules = Prefs.rules(ctx); val force = Prefs.forceKeys(ctx); val frozen = Prefs.frozen(ctx)
        val inRam = Mem.latest.value?.apps?.associate { it.pkg to it.kb } ?: emptyMap()
        val items = ArrayList<Item>(); val risky = ArrayList<Pair<String, String>>()
        var protectedCount = 0
        val userApps = ArrayList<String>(); val userSkipped = ArrayList<Pair<String, String>>()
        for (ai in pm.getInstalledApplications(0)) {
            val pkg = ai.packageName
            if (!isSystem(ai)) {
                // Your own apps: soft clear only removes an app Android itself counts as idle, so the
                // only ones left out are those the phone is leaning on right now, and ones you already set up.
                if (pkg == ctx.packageName || !ai.enabled || pkg in rules || pkg in frozen) continue
                val why = live.reason(ai)
                if (why != null) userSkipped.add(pkg to why) else userApps.add(pkg)
                continue
            }
            val why = if (pkg !in SOFT) "not on the safe list" else live.reason(ai)
            if (why != null) {
                protectedCount++
                if (pkg in rules) risky.add(pkg to "protected ($why)")
                continue
            }
            val current = when {
                pkg in frozen -> Mode.FREEZE
                pkg in rules -> if (pkg in force) Mode.FORCE else Mode.SOFT
                else -> Mode.SKIP
            }
            if (current == Mode.FORCE && pkg !in FORCE) risky.add(pkg to "force stop breaks its background work; soft clear is the safe choice")
            if (!ai.enabled && current != Mode.FREEZE) continue                  // already switched off in Settings
            items.add(Item(pkg, Mem.label(pm, pkg), inRam[pkg] ?: 0, pkg in FORCE, FREEZE[pkg], current))
        }
        return Plan(items.sortedWith(compareByDescending<Item> { it.kb }.thenBy { it.label.lowercase() }), protectedCount, risky, userApps, userSkipped)
    }

    /**
     * The harshest setting each app can safely take: freeze where allowed, else force stop where
     * allowed, else soft clear. An app you opened in the last 30 days is never frozen (it would
     * vanish from the phone); without usage access nothing is frozen at all.
     */
    fun harshest(ctx: Context, plan: Plan): Map<String, Mode> {
        val used: Map<String, Long>? = try {
            val now = System.currentTimeMillis()
            ctx.getSystemService(android.app.usage.UsageStatsManager::class.java)
                .queryAndAggregateUsageStats(now - 30 * 86400000L, now)
                .takeIf { it.isNotEmpty() && AutoKill.hasUsageAccess(ctx) }?.mapValues { it.value.totalTimeInForeground }
        } catch (e: Exception) { null }
        return plan.items.associate { item ->
            val unused = used != null && (used[item.pkg] ?: 0L) < 1000L
            item.pkg to when {
                // Whatever you already set is kept; only a force stop the app can't safely take becomes soft clear.
                item.current == Mode.FORCE && !item.canForce -> Mode.SOFT
                item.current != Mode.SKIP -> item.current
                item.freezeLoss != null && unused -> Mode.FREEZE
                item.canForce -> Mode.FORCE
                else -> Mode.SOFT
            }
        }
    }

    const val HARSH_MINUTES = 5
    const val USER_MINUTES = 1

    /** Whether [pkg] may be frozen although it is a system app. */
    fun mayFreeze(ctx: Context, pkg: String): Boolean {
        if (pkg !in FREEZE) return false
        val ai = try { ctx.packageManager.getApplicationInfo(pkg, 0) } catch (e: Exception) { return false }
        return Live(ctx).reason(ai) == null
    }

    /**
     * Applies the choices. Returns a short account of what was done.
     * Everything set here is remembered, so [undo] can take it all back.
     */
    fun apply(
        ctx: Context, plan: Plan, choice: Map<String, Mode>, minutes: Int, fixRisky: Boolean,
        userSoftMinutes: Int? = null, keepExisting: Boolean = false, sleep: Boolean? = null, progress: (String) -> Unit,
    ): String {
        val mine = Prefs.preset(ctx).toMutableSet()
        var soft = 0; var hard = 0; var froze = 0; var fixed = 0
        val failed = ArrayList<String>()
        if (fixRisky) for ((pkg, _) in plan.risky) {
            if (plan.items.none { it.pkg == pkg }) { Prefs.setRule(ctx, pkg, null); Prefs.setForce(ctx, pkg, false); fixed++ }
        }
        for (item in plan.items) {
            val pkg = item.pkg
            var mode = choice[pkg] ?: Mode.SKIP
            if (mode == Mode.FORCE && !item.canForce) mode = Mode.SOFT
            if (mode == Mode.FREEZE && item.freezeLoss == null) mode = Mode.SOFT
            when (mode) {
                Mode.SKIP -> if (fixRisky && item.current == Mode.FORCE && !item.canForce) {
                    Prefs.setForce(ctx, pkg, false); fixed++
                }
                Mode.SOFT, Mode.FORCE -> if (keepExisting && item.current == mode) {
                    // already set by you: its time stays as it is
                } else if (keepExisting && item.current == Mode.FORCE) {
                    Prefs.setForce(ctx, pkg, false); fixed++                 // risky force stop: same time, now soft clear
                } else {
                    if (item.current == Mode.FREEZE) { progress("Unfreezing ${item.label}"); Shell.unfreeze(ctx, pkg) }
                    Prefs.setRule(ctx, pkg, minutes); Prefs.setForce(ctx, pkg, mode == Mode.FORCE)
                    mine.add(pkg); if (mode == Mode.FORCE) hard++ else soft++
                }
                Mode.FREEZE -> if (item.current != Mode.FREEZE) {
                    progress("Freezing ${item.label}")
                    val err = Shell.freeze(ctx, pkg, allowSystem = true)
                    if (err == null) { Prefs.setRule(ctx, pkg, null); Prefs.setForce(ctx, pkg, false); mine.add(pkg); froze++ }
                    else failed.add("${item.label}: $err")
                }
            }
        }
        var own = 0
        if (userSoftMinutes != null) for (pkg in plan.userApps) {
            Prefs.setRule(ctx, pkg, userSoftMinutes); Prefs.setForce(ctx, pkg, false); mine.add(pkg); own++
        }
        Prefs.setPreset(ctx, mine)
        var slept = 0; var woken = 0
        if (sleep != null) {
            // Everything the preset soft clears, from this press or an earlier one.
            val rulesNow = Prefs.rules(ctx); val forceNow = Prefs.forceKeys(ctx); val asleep = Prefs.sleepKeys(ctx)
            if (sleep) {
                // Only apps you installed. System apps on the list do jobs for the rest of the phone
                // (calendar sync, app updates, weather), which sleep would hold back.
                val pm = ctx.packageManager
                fun system(pkg: String) = try { isSystem(pm.getApplicationInfo(pkg, 0)) } catch (e: Exception) { true }
                for (pkg in mine) if (pkg in rulesNow && pkg !in forceNow && pkg !in asleep && !system(pkg)) { Prefs.setSleep(ctx, pkg, true); slept++ }
                woken = wake(ctx, mine.filter { it in asleep && system(it) }, progress)
            } else {
                woken = wake(ctx, mine.filter { it in asleep }, progress)
            }
        }
        return buildString {
            if (slept > 0) append("Put to sleep: $slept. ")
            if (woken > 0) append("Woken: $woken. ")
            if (own > 0) append("Your apps: soft clear on $own. System apps: ")
            append("Soft clear $soft, force stop $hard, frozen $froze")
            if (fixed > 0) append(", $fixed risky rules fixed")
            append(".")
            if (failed.isNotEmpty()) append(" Not frozen: ${failed.joinToString("; ")}")
        }
    }

    /** Takes apps out of sleep and tells Android to treat them normally again. */
    private fun wake(ctx: Context, pkgs: List<String>, progress: (String) -> Unit): Int {
        if (pkgs.isEmpty()) return 0
        progress("Waking ${pkgs.size} apps")
        for (pkg in pkgs) Prefs.setSleep(ctx, pkg, false)
        for (part in pkgs.chunked(30)) {
            Shell.exec(ctx, part.joinToString("; ") { "am set-standby-bucket --user 0 $it active" }, 60000)
        }
        return pkgs.size
    }

    /** Takes back everything the preset set: its rules are removed and its frozen apps unfrozen. */
    fun undo(ctx: Context, progress: (String) -> Unit): String {
        val mine = Prefs.preset(ctx)
        val frozen = Prefs.frozen(ctx)
        wake(ctx, mine.filter { it in Prefs.sleepKeys(ctx) }, progress)
        var n = 0
        val failed = ArrayList<String>()
        for (pkg in mine) {
            if (pkg in frozen) {
                progress("Unfreezing ${Mem.label(ctx.packageManager, pkg)}")
                val err = Shell.unfreeze(ctx, pkg)
                if (err != null) { failed.add(pkg); continue }
            }
            Prefs.setRule(ctx, pkg, null); Prefs.setForce(ctx, pkg, false); n++
        }
        Prefs.setPreset(ctx, failed.toSet())
        return "Removed the preset from $n apps." + if (failed.isNotEmpty()) " Could not unfreeze: ${failed.joinToString(", ")}" else ""
    }
}
