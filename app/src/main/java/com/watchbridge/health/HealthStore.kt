package com.watchbridge.health

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.random.Random

/**
 * Health records waiting for the iPhone, kept in the app's private storage on the watch.
 * Ids only ever go up, so "send everything after id N" never misses or repeats a record.
 */
class HealthStore private constructor(context: Context) :
    SQLiteOpenHelper(context, "health.db", null, 1) {

    companion object {
        const val PREFS_NAME = "watchbridge_health"
        private const val KEY_STORE_ID = "store_id"
        private const val KEY_ACKED_ID = "acked_id"
        private const val KEY_ACKED_AT = "acked_at"
        private const val KEEP_S = 30 * 24 * 3600L

        @Volatile
        private var instance: HealthStore? = null

        fun get(context: Context): HealthStore = instance ?: synchronized(this) {
            instance ?: HealthStore(context.applicationContext).also { instance = it }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Identifies this database: after a reinstall the ids start over, and the iPhone must too. */
    val storeId: Long = prefs.getLong(KEY_STORE_ID, 0L).takeIf { it != 0L }
        ?: Random.nextLong(1, Long.MAX_VALUE).also { prefs.edit().putLong(KEY_STORE_ID, it).apply() }

    private val _revision = MutableStateFlow(0)

    /** Changes whenever records are added or acknowledged. */
    val revision: StateFlow<Int> = _revision.asStateFlow()

    val ackedId: Long get() = prefs.getLong(KEY_ACKED_ID, 0)

    /** When the iPhone last confirmed records, in seconds since 1970, or 0. */
    val ackedAt: Long get() = prefs.getLong(KEY_ACKED_AT, 0)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE records (id INTEGER PRIMARY KEY AUTOINCREMENT, type INTEGER NOT NULL, " +
                "start INTEGER NOT NULL, end INTEGER NOT NULL, value REAL NOT NULL, " +
                "UNIQUE (type, start, end))"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** Adds records; one already stored (the same data delivered twice) is skipped. */
    @Synchronized
    fun add(records: List<HealthRecord>) {
        if (records.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (record in records) {
                // A restart after the database commit but before clearing the open timer
                // can replay a session with a different end. Never count the same time twice.
                if (record.type == HealthType.SLEEP && db.rawQuery(
                        "SELECT 1 FROM records WHERE type = ${HealthType.SLEEP.code} AND start < ? AND end > ? LIMIT 1",
                        arrayOf(record.end.toString(), record.start.toString())
                    ).use { it.moveToFirst() }) continue
                val values = ContentValues().apply {
                    put("type", record.type.code)
                    put("start", record.start)
                    put("end", record.end)
                    put("value", record.value)
                }
                db.insertWithOnConflict("records", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            }
            val cutoff = System.currentTimeMillis() / 1000 - KEEP_S
            db.delete("records", "end < ?", arrayOf(cutoff.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _revision.value++
    }

    @Synchronized
    fun after(id: Long, limit: Int): List<HealthRecord> =
        readableDatabase.query(
            "records", arrayOf("id", "type", "start", "end", "value"),
            "id > ?", arrayOf(id.toString()), null, null, "id", limit.toString()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val type = HealthType.of(cursor.getInt(1)) ?: continue
                    add(
                        HealthRecord(
                            type, cursor.getLong(2), cursor.getLong(3), cursor.getDouble(4),
                            cursor.getLong(0)
                        )
                    )
                }
            }
        }

    /** The newest id ever given out, also if that record has since been deleted. */
    fun newestId(): Long = number("SELECT seq FROM sqlite_sequence WHERE name = 'records'").toLong()

    fun waitingCount(): Int = number("SELECT COUNT(*) FROM records WHERE id > $ackedId").toInt()

    fun total(type: HealthType, since: Long): Double =
        number("SELECT SUM(value) FROM records WHERE type = ${type.code} AND start >= $since")

    /** Time asleep in sleeps that ended after [since], in seconds. */
    fun sleptSeconds(since: Long): Long =
        number("SELECT SUM(end - start) FROM records WHERE type = ${HealthType.SLEEP.code} AND end >= $since").toLong()

    fun latestSleep(): HealthRecord? =
        readableDatabase.rawQuery(
            "SELECT start, end, value, id FROM records WHERE type = ${HealthType.SLEEP.code} ORDER BY end DESC LIMIT 1",
            null
        ).use {
            if (it.moveToFirst()) HealthRecord(HealthType.SLEEP, it.getLong(0), it.getLong(1), it.getDouble(2), it.getLong(3))
            else null
        }

    /** Start of the newest record of this type, or 0. */
    fun newestStart(type: HealthType): Long =
        number("SELECT MAX(start) FROM records WHERE type = ${type.code}").toLong()

    /** The lowest and highest since then, or null. */
    fun heartRateRange(since: Long): IntRange? =
        readableDatabase.rawQuery(
            "SELECT MIN(value), MAX(value) FROM records WHERE type = ${HealthType.HEART_RATE.code} AND start >= $since",
            null
        ).use { if (it.moveToFirst() && !it.isNull(0)) it.getInt(0)..it.getInt(1) else null }

    fun latestHeartRate(): HealthRecord? =
        readableDatabase.rawQuery(
            "SELECT start, value FROM records WHERE type = ${HealthType.HEART_RATE.code} " +
                "ORDER BY start DESC LIMIT 1", null
        ).use {
            if (it.moveToFirst()) {
                HealthRecord(HealthType.HEART_RATE, it.getLong(0), it.getLong(0), it.getDouble(1))
            } else null
        }

    @Synchronized
    fun acknowledge(id: Long) {
        // Never past what exists: a wrong id must not make the watch skip future records
        val acked = id.coerceAtMost(newestId()).coerceAtLeast(ackedId)
        prefs.edit()
            .putLong(KEY_ACKED_ID, acked)
            .putLong(KEY_ACKED_AT, System.currentTimeMillis() / 1000)
            .apply()
        _revision.value++
    }

    private fun number(sql: String): Double =
        readableDatabase.rawQuery(sql, null).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getDouble(0) else 0.0
        }
}
