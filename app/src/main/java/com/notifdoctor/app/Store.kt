package com.notifdoctor.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow

/** Something that happened to the phone: Doze on/off, network change, screen, a server check… */
data class Ev(val t: Long, val kind: String, val detail: String)

/** One notification's timing. What it said is never stored. */
data class Notif(
    /** When Android put it on the phone. */
    val post: Long,
    /** When this monitor was told about it. */
    val recv: Long,
    /** When the sender says it was sent; 0 = the app didn't say. */
    val sent: Long,
    /** Where [sent] came from: "message" (a chat message's own time) or "stamp" (the notification's time). */
    val sentSrc: String,
    val pkg: String,
    val category: String,
    val importance: Int,
    /** The same notification shown again with nothing new in it. */
    val repost: Boolean,
    /** 0 = awake, 1 = light idle, 2 = deep idle (Doze), when it arrived. */
    val idle: Int,
    val screenOn: Boolean,
    /** "Wi-Fi", "Mobile", "none"… when it arrived. */
    val net: String,
) {
    /** How long it took to reach the phone, or -1 when the app gave no send time. */
    val delayMs: Long get() = if (sent <= 0) -1 else (post - sent).coerceAtLeast(0)
}

/** A flood: several notifications arriving together, with what the monitor made of it. */
data class Burst(
    val id: Long, val start: Long, val end: Long, val count: Int,
    /** When the late ones started waiting; 0 = nothing in it was late. */
    val hold: Long,
    val headline: String, val detail: String,
)

/** Everything recorded, in a small database on the phone. Kept for 90 days. */
object Store {
    private const val KEEP_MS = 90L * 24 * 3600 * 1000
    private var prunedAt = 0L
    private lateinit var db: SQLiteDatabase

    /** Goes up whenever something new is recorded, so the screen refreshes. */
    val changes = MutableStateFlow(0)

    @Synchronized
    fun init(context: Context) {
        if (::db.isInitialized) return
        db = object : SQLiteOpenHelper(context.applicationContext, "doctor.db", null, 2) {
            override fun onCreate(d: SQLiteDatabase) {
                d.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY, t INTEGER, kind TEXT, detail TEXT)")
                d.execSQL("CREATE INDEX events_t ON events(t)")
                d.execSQL(
                    "CREATE TABLE notifs(id INTEGER PRIMARY KEY, post INTEGER, recv INTEGER, sent INTEGER, src TEXT, " +
                        "pkg TEXT, cat TEXT, imp INTEGER, repost INTEGER, idle INTEGER, screen INTEGER, net TEXT)",
                )
                d.execSQL("CREATE INDEX notifs_recv ON notifs(recv)")
                d.execSQL("CREATE TABLE bursts(id INTEGER PRIMARY KEY, start INTEGER, fin INTEGER, n INTEGER, headline TEXT, detail TEXT, hold INTEGER DEFAULT 0)")
                d.execSQL("CREATE TABLE dumps(id INTEGER PRIMARY KEY, t INTEGER, name TEXT, body TEXT)")
            }

            override fun onUpgrade(d: SQLiteDatabase, old: Int, new: Int) {
                if (old < 2) d.execSQL("ALTER TABLE bursts ADD COLUMN hold INTEGER DEFAULT 0")
            }
        }.writableDatabase
        prune()
    }

    /** Drops what's older than 90 days. Runs at most once a day. */
    fun prune() {
        val now = System.currentTimeMillis()
        if (now - prunedAt < 24L * 3600 * 1000) return
        prunedAt = now
        val cutoff = now - KEEP_MS
        runCatching {
            db.delete("events", "t < ?", arrayOf(cutoff.toString()))
            db.delete("notifs", "recv < ?", arrayOf(cutoff.toString()))
            db.delete("bursts", "start < ?", arrayOf(cutoff.toString()))
            db.delete("dumps", "t < ?", arrayOf(cutoff.toString()))
        }
    }

    private fun bump() {
        changes.value = changes.value + 1
    }

    fun event(kind: String, detail: String, t: Long = System.currentTimeMillis()) {
        runCatching {
            db.insert("events", null, ContentValues().apply { put("t", t); put("kind", kind); put("detail", detail) })
        }
        bump()
    }

    fun notif(n: Notif) {
        runCatching {
            db.insert("notifs", null, ContentValues().apply {
                put("post", n.post); put("recv", n.recv); put("sent", n.sent); put("src", n.sentSrc)
                put("pkg", n.pkg); put("cat", n.category); put("imp", n.importance)
                put("repost", if (n.repost) 1 else 0); put("idle", n.idle)
                put("screen", if (n.screenOn) 1 else 0); put("net", n.net)
            })
        }
        bump()
    }

    fun burst(start: Long, end: Long, count: Int, hold: Long, headline: String, detail: String) {
        runCatching {
            db.insert("bursts", null, ContentValues().apply {
                put("start", start); put("fin", end); put("n", count); put("hold", hold); put("headline", headline); put("detail", detail)
            })
        }
        bump()
    }

    fun dump(name: String, body: String) {
        runCatching {
            db.insert("dumps", null, ContentValues().apply { put("t", System.currentTimeMillis()); put("name", name); put("body", body) })
            // Only the newest few of each kind are worth keeping: they're big.
            db.execSQL(
                "DELETE FROM dumps WHERE name = ? AND id NOT IN (SELECT id FROM dumps WHERE name = ? ORDER BY id DESC LIMIT 4)",
                arrayOf(name, name),
            )
        }
        bump()
    }

    /** Events between two times, oldest first. */
    fun events(from: Long, to: Long): List<Ev> = query(
        "SELECT t, kind, detail FROM events WHERE t >= ? AND t <= ? ORDER BY t, id", arrayOf(from.toString(), to.toString()),
    ) { Ev(it.getLong(0), it.getString(1), it.getString(2)) }

    /** The newest events, newest first. */
    fun recentEvents(limit: Int): List<Ev> = query(
        "SELECT t, kind, detail FROM events ORDER BY t DESC, id DESC LIMIT $limit", emptyArray(),
    ) { Ev(it.getLong(0), it.getString(1), it.getString(2)) }

    /** The last event of one kind before a time: what state the phone was in then. */
    fun lastBefore(kind: String, t: Long): Ev? = query(
        "SELECT t, kind, detail FROM events WHERE kind = ? AND t < ? ORDER BY t DESC, id DESC LIMIT 1", arrayOf(kind, t.toString()),
    ) { Ev(it.getLong(0), it.getString(1), it.getString(2)) }.firstOrNull()

    /** Notifications received between two times, oldest first. */
    fun notifs(since: Long, until: Long = Long.MAX_VALUE): List<Notif> = query(
        "SELECT post, recv, sent, src, pkg, cat, imp, repost, idle, screen, net FROM notifs WHERE recv >= ? AND recv <= ? ORDER BY recv, id",
        arrayOf(since.toString(), until.toString()),
    ) {
        Notif(
            it.getLong(0), it.getLong(1), it.getLong(2), it.getString(3), it.getString(4), it.getString(5),
            it.getInt(6), it.getInt(7) != 0, it.getInt(8), it.getInt(9) != 0, it.getString(10),
        )
    }

    /** Floods, newest first. */
    fun bursts(limit: Int): List<Burst> = query(
        "SELECT id, start, fin, n, hold, headline, detail FROM bursts ORDER BY start DESC LIMIT $limit", emptyArray(),
    ) { Burst(it.getLong(0), it.getLong(1), it.getLong(2), it.getInt(3), it.getLong(4), it.getString(5), it.getString(6)) }

    /** Saved system reports (deep mode), newest first: time, name, text. */
    fun dumps(): List<Triple<Long, String, String>> = query(
        "SELECT t, name, body FROM dumps ORDER BY id DESC", emptyArray(),
    ) { Triple(it.getLong(0), it.getString(1), it.getString(2)) }

    fun firstRecord(): Long = query("SELECT MIN(t) FROM events", emptyArray()) { it.getLong(0) }.firstOrNull() ?: 0L

    fun clear() {
        runCatching { for (t in arrayOf("events", "notifs", "bursts", "dumps")) db.delete(t, null, null) }
        bump()
    }

    private fun <T> query(sql: String, args: Array<String>, row: (android.database.Cursor) -> T): List<T> = runCatching {
        db.rawQuery(sql, args).use { c ->
            val out = ArrayList<T>()
            while (c.moveToNext()) out += row(c)
            out
        }
    }.getOrDefault(emptyList())
}
