package com.rammonitor.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** History: total RAM once a minute and per-app RAM every five minutes, kept for 30 days. */
class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "history.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE total(ts INTEGER PRIMARY KEY, used INTEGER, total INTEGER)")
        db.execSQL("CREATE TABLE app(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT UNIQUE)")
        db.execSQL("CREATE TABLE appmem(ts INTEGER, app INTEGER, kb INTEGER)")
        db.execSQL("CREATE INDEX appmem_app ON appmem(app, ts)")
        db.execSQL("CREATE INDEX appmem_ts ON appmem(ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    fun addTotal(ts: Long, t: Totals) {
        val cv = ContentValues().apply { put("ts", ts); put("used", t.usedKb); put("total", t.totalKb) }
        writableDatabase.insertWithOnConflict("total", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private val ids = HashMap<String, Long>()

    private fun appId(db: SQLiteDatabase, key: String): Long = ids.getOrPut(key) {
        db.rawQuery("SELECT id FROM app WHERE pkg=?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) return@getOrPut c.getLong(0)
        }
        db.insert("app", null, ContentValues().apply { put("pkg", key) })
    }

    @Synchronized
    fun addApps(snap: Snapshot) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val st = db.compileStatement("INSERT INTO appmem(ts, app, kb) VALUES(?,?,?)")
            // Tiny apps are skipped to keep the history small.
            for (a in snap.apps) if (a.kb >= 5 * 1024) {
                st.bindLong(1, snap.ts); st.bindLong(2, appId(db, a.key)); st.bindLong(3, a.kb)
                st.executeInsert()
            }
            val sys = snap.system.sumOf { it.kb }
            st.bindLong(1, snap.ts); st.bindLong(2, appId(db, SYSTEM_KEY)); st.bindLong(3, sys)
            st.executeInsert()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun prune(days: Int = 30) {
        val cut = System.currentTimeMillis() - days * 86400000L
        writableDatabase.delete("total", "ts<?", arrayOf(cut.toString()))
        writableDatabase.delete("appmem", "ts<?", arrayOf(cut.toString()))
    }

    data class Point(val ts: Long, val avgKb: Long, val maxKb: Long)

    /** Total used RAM since [from], squeezed into at most [buckets] points. */
    fun totalSeries(from: Long, to: Long, buckets: Int = 240): List<Point> {
        val step = maxOf(60000L, (to - from) / buckets)
        return readableDatabase.rawQuery(
            "SELECT (ts/$step)*$step, AVG(used), MAX(used) FROM total WHERE ts>=? AND ts<=? GROUP BY ts/$step ORDER BY 1",
            arrayOf(from.toString(), to.toString())
        ).use { c -> buildList { while (c.moveToNext()) add(Point(c.getLong(0), c.getLong(1), c.getLong(2))) } }
    }

    fun appSeries(key: String, from: Long, to: Long, buckets: Int = 240): List<Point> {
        val step = maxOf(300000L, (to - from) / buckets)
        return readableDatabase.rawQuery(
            "SELECT (m.ts/$step)*$step, AVG(m.kb), MAX(m.kb) FROM appmem m JOIN app a ON a.id=m.app " +
                "WHERE a.pkg=? AND m.ts>=? AND m.ts<=? GROUP BY m.ts/$step ORDER BY 1",
            arrayOf(key, from.toString(), to.toString())
        ).use { c -> buildList { while (c.moveToNext()) add(Point(c.getLong(0), c.getLong(1), c.getLong(2))) } }
    }

    data class AppStat(val key: String, val avgKb: Long, val maxKb: Long, val share: Float)

    /** Apps ranked by their average RAM over the period (time not running counts as zero). */
    fun topApps(from: Long, to: Long, limit: Int = 60): List<AppStat> {
        val db = readableDatabase
        val n = db.rawQuery("SELECT COUNT(DISTINCT ts) FROM appmem WHERE ts>=? AND ts<=?",
            arrayOf(from.toString(), to.toString())).use { c -> if (c.moveToFirst()) c.getLong(0) else 0 }
        if (n == 0L) return emptyList()
        return db.rawQuery(
            "SELECT a.pkg, SUM(m.kb)/$n, MAX(m.kb), COUNT(*) FROM appmem m JOIN app a ON a.id=m.app " +
                "WHERE m.ts>=? AND m.ts<=? GROUP BY m.app ORDER BY 2 DESC LIMIT $limit",
            arrayOf(from.toString(), to.toString())
        ).use { c ->
            buildList { while (c.moveToNext()) add(AppStat(c.getString(0), c.getLong(1), c.getLong(2), c.getLong(3).toFloat() / n)) }
        }
    }

    companion object {
        const val SYSTEM_KEY = "(android system)"
        @Volatile private var instance: Db? = null
        fun get(ctx: Context): Db = instance ?: synchronized(this) {
            instance ?: Db(ctx.applicationContext).also { instance = it }
        }
    }
}
