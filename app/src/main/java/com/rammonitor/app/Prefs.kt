package com.rammonitor.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/** Small saved settings. */
object Prefs {
    const val DAEMON_PORT = 47816

    private fun sp(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences("ram", Context.MODE_PRIVATE)

    /** Secret shared with the background helper, so no other app can use it. */
    fun token(ctx: Context): String {
        val s = sp(ctx)
        s.getString("token", null)?.let { return it }
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val t = bytes.joinToString("") { "%02x".format(it) }
        s.edit().putString("token", t).apply()
        return t
    }

    fun paired(ctx: Context) = sp(ctx).getBoolean("paired", false)
    fun setPaired(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("paired", v).apply()

    fun skipPerceptible(ctx: Context) = sp(ctx).getBoolean("skipPerceptible", true)
    fun setSkipPerceptible(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("skipPerceptible", v).apply()

    /** Auto kill rules: app key ("package" or "package@user") to minutes. */
    fun rules(ctx: Context): Map<String, Int> = readMap(ctx, "rules").mapValues { it.value.toInt() }

    fun setRule(ctx: Context, key: String, minutes: Int?) {
        val m = readMap(ctx, "rules").toMutableMap()
        if (minutes == null) m.remove(key) else m[key] = minutes.toLong()
        writeMap(ctx, "rules", m)
        if (minutes != null) {
            // The countdown starts now unless we already know when the app was last used.
            val la = lastActive(ctx).toMutableMap()
            if (key !in la) { la[key] = System.currentTimeMillis(); setLastActive(ctx, la) }
        }
    }

    /** Rules that force stop. All other rules soft clear (free the RAM, keep notifications). */
    /**
     * Apps that are only ever soft cleared. A force stop makes Android switch off an app's
     * accessibility service (and cuts off a notification listener), which breaks apps built on one.
     * The named apps are always covered; [refreshSoftOnly] adds every other installed app that
     * has an accessibility service, switched on or not.
     */
    @Volatile private var softOnlyPkgs = setOf(
        "com.vipervision.app", "com.vibrateonly.app", "com.motiondots.app", "com.screentint.app",
        "com.glowalerts.app", "com.notifdoctor.app",
    )
    fun softOnly(keyOrPkg: String) = keyOrPkg.substringBefore('@') in softOnlyPkgs

    fun refreshSoftOnly(ctx: Context) {
        try {
            val found = ctx.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                .installedAccessibilityServiceList.mapNotNull { it.resolveInfo?.serviceInfo }
                .filter { (it.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 }
                .map { it.packageName }
            softOnlyPkgs = softOnlyPkgs + found
        } catch (e: Exception) { }
    }

    fun forceKeys(ctx: Context): Set<String> = readMap(ctx, "force").keys.filterNot { softOnly(it) }.toSet()

    fun setForce(ctx: Context, key: String, force: Boolean) {
        val m = readMap(ctx, "force").toMutableMap()
        if (force && !softOnly(key)) m[key] = 1 else m.remove(key)
        writeMap(ctx, "force", m)
    }

    /**
     * Apps kept asleep: besides being cleared, Android is told to hold back their own background
     * work (jobs, alarms, syncs), which is what brings them straight back. Push notifications still arrive.
     */
    fun sleepKeys(ctx: Context): Set<String> = readMap(ctx, "sleep").keys

    fun setSleep(ctx: Context, key: String, on: Boolean) {
        val m = readMap(ctx, "sleep").toMutableMap()
        if (on) m[key] = 1 else m.remove(key)
        writeMap(ctx, "sleep", m)
    }

    /** Test switch: whether "Apply harshest safe" also puts the apps it soft clears to sleep. */
    fun harshSleep(ctx: Context) = sp(ctx).getBoolean("harshSleep", false)
    fun setHarshSleep(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("harshSleep", v).apply()

    /** Apps this app froze (switched off until unfrozen). */
    fun frozen(ctx: Context): Set<String> = readMap(ctx, "frozen").keys

    fun setFrozen(ctx: Context, key: String, on: Boolean) {
        val m = readMap(ctx, "frozen").toMutableMap()
        if (on) m[key] = 1 else m.remove(key)
        writeMap(ctx, "frozen", m)
    }

    /** Apps whose rule or freeze came from the safe system preset. */
    fun preset(ctx: Context): Set<String> = readMap(ctx, "preset").keys
    fun setPreset(ctx: Context, keys: Set<String>) = writeMap(ctx, "preset", keys.associateWith { 1L })

    /** Whether system apps are listed one by one (and can be cleared) or shown as one read-only bundle. */
    fun showSystem(ctx: Context) = sp(ctx).getBoolean("showSystem", true)
    fun setShowSystem(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("showSystem", v).apply()

    fun lastActive(ctx: Context): Map<String, Long> = readMap(ctx, "lastActive")
    fun setLastActive(ctx: Context, m: Map<String, Long>) = writeMap(ctx, "lastActive", m)

    fun lastUsageQuery(ctx: Context) = sp(ctx).getLong("lastUsageQuery", 0)
    fun setLastUsageQuery(ctx: Context, v: Long) = sp(ctx).edit().putLong("lastUsageQuery", v).apply()

    data class Kill(val ts: Long, val pkg: String, val freedKb: Long, val auto: Boolean, val soft: Boolean = false)

    fun kills(ctx: Context): List<Kill> = try {
        val a = JSONArray(sp(ctx).getString("kills", "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Kill(o.getLong("t"), o.getString("p"), o.getLong("k"), o.optBoolean("a", true), o.optBoolean("s", false))
        }
    } catch (e: Exception) { emptyList() }

    fun addKill(ctx: Context, k: Kill) {
        val list = (listOf(k) + kills(ctx)).take(60)
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("t", it.ts).put("p", it.pkg).put("k", it.freedKb).put("a", it.auto).put("s", it.soft)) }
        sp(ctx).edit().putString("kills", a.toString()).apply()
    }

    private fun readMap(ctx: Context, name: String): Map<String, Long> = try {
        val o = JSONObject(sp(ctx).getString(name, "{}")!!)
        o.keys().asSequence().associateWith { o.getLong(it) }
    } catch (e: Exception) { emptyMap() }

    private fun writeMap(ctx: Context, name: String, m: Map<String, Long>) {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, v) }
        sp(ctx).edit().putString(name, o.toString()).apply()
    }
}
