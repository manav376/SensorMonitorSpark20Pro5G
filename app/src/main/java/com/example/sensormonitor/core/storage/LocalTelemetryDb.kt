package com.example.sensormonitor.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class LocalTelemetryDb(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS device_profiles (
                device_id TEXT PRIMARY KEY,
                model TEXT NOT NULL,
                android_version TEXT,
                app_version TEXT,
                sampling_mode TEXT DEFAULT 'AUTO',
                voice_history_enabled INTEGER DEFAULT 0,
                settings_json TEXT,
                updated_at INTEGER NOT NULL,
                synced_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sensor_readings (
                record_id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                sensor_key TEXT NOT NULL,
                value_numeric REAL,
                value_json TEXT,
                status TEXT NOT NULL,
                ts_ms INTEGER NOT NULL,
                synced_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sr_sensor_ts ON sensor_readings(sensor_key, ts_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sr_unsynced ON sensor_readings(synced_at)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS battery_history (
                record_id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                level_pct INTEGER NOT NULL,
                is_charging INTEGER NOT NULL,
                charge_source TEXT,
                voltage_mv INTEGER,
                current_ma INTEGER,
                drain_rate_pct_hr REAL,
                ts_ms INTEGER NOT NULL,
                synced_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bat_ts ON battery_history(ts_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS temperature_history (
                record_id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                source TEXT NOT NULL,
                temp_c REAL NOT NULL,
                thermal_status TEXT,
                ts_ms INTEGER NOT NULL,
                synced_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_temp_ts ON temperature_history(ts_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS diagnostic_events (
                record_id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                sensor_key TEXT,
                severity TEXT NOT NULL,
                rule_code TEXT NOT NULL,
                explanation_en TEXT NOT NULL,
                explanation_hi TEXT,
                sample_count INTEGER,
                ts_ms INTEGER NOT NULL,
                resolved_at INTEGER,
                synced_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_diag_ts ON diagnostic_events(ts_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS automation_routines (
                routine_id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                name TEXT NOT NULL,
                trigger_type TEXT NOT NULL,
                trigger_config_json TEXT NOT NULL,
                action_type TEXT NOT NULL,
                action_config_json TEXT NOT NULL,
                requires_approval INTEGER DEFAULT 1,
                enabled INTEGER DEFAULT 1,
                updated_at INTEGER NOT NULL,
                synced_at INTEGER
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS voice_command_history (
                record_id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                transcript TEXT NOT NULL,
                locale TEXT,
                matched_intent TEXT,
                executed INTEGER DEFAULT 0,
                ts_ms INTEGER NOT NULL,
                synced_at INTEGER
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun upsertDeviceProfile(
        deviceId: String,
        model: String,
        androidVersion: String,
        appVersion: String,
        samplingMode: String = "AUTO"
    ) {
        val cv = ContentValues().apply {
            put("device_id", deviceId)
            put("model", model)
            put("android_version", androidVersion)
            put("app_version", appVersion)
            put("sampling_mode", samplingMode)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("device_profiles", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun insertSensorReading(
        deviceId: String,
        sensorKey: String,
        valueNumeric: Double?,
        valueJson: String?,
        status: String,
        tsMs: Long = System.currentTimeMillis()
    ): String {
        val id = UUID.randomUUID().toString()
        val cv = ContentValues().apply {
            put("record_id", id)
            put("device_id", deviceId)
            put("sensor_key", sensorKey)
            if (valueNumeric != null) put("value_numeric", valueNumeric) else putNull("value_numeric")
            put("value_json", valueJson)
            put("status", status)
            put("ts_ms", tsMs)
        }
        writableDatabase.insert("sensor_readings", null, cv)
        return id
    }

    fun insertBatteryHistory(
        deviceId: String,
        levelPct: Int,
        isCharging: Boolean,
        chargeSource: String?,
        voltageMv: Int?,
        currentMa: Int?,
        drainRatePctHr: Double? = null,
        tsMs: Long = System.currentTimeMillis()
    ): String {
        val id = UUID.randomUUID().toString()
        val cv = ContentValues().apply {
            put("record_id", id)
            put("device_id", deviceId)
            put("level_pct", levelPct)
            put("is_charging", if (isCharging) 1 else 0)
            put("charge_source", chargeSource)
            if (voltageMv != null) put("voltage_mv", voltageMv) else putNull("voltage_mv")
            if (currentMa != null) put("current_ma", currentMa) else putNull("current_ma")
            if (drainRatePctHr != null) put("drain_rate_pct_hr", drainRatePctHr) else putNull("drain_rate_pct_hr")
            put("ts_ms", tsMs)
        }
        writableDatabase.insert("battery_history", null, cv)
        return id
    }

    fun insertTemperatureHistory(
        deviceId: String,
        source: String,
        tempC: Double,
        thermalStatus: String = "NORMAL",
        tsMs: Long = System.currentTimeMillis()
    ): String {
        val id = UUID.randomUUID().toString()
        val cv = ContentValues().apply {
            put("record_id", id)
            put("device_id", deviceId)
            put("source", source)
            put("temp_c", tempC)
            put("thermal_status", thermalStatus)
            put("ts_ms", tsMs)
        }
        writableDatabase.insert("temperature_history", null, cv)
        return id
    }

    fun insertDiagnosticEvent(
        deviceId: String,
        sensorKey: String?,
        severity: String,
        ruleCode: String,
        explanationEn: String,
        explanationHi: String? = null,
        sampleCount: Int? = null,
        tsMs: Long = System.currentTimeMillis()
    ): String {
        val id = UUID.randomUUID().toString()
        val cv = ContentValues().apply {
            put("record_id", id)
            put("device_id", deviceId)
            put("sensor_key", sensorKey)
            put("severity", severity)
            put("rule_code", ruleCode)
            put("explanation_en", explanationEn)
            put("explanation_hi", explanationHi)
            if (sampleCount != null) put("sample_count", sampleCount) else putNull("sample_count")
            put("ts_ms", tsMs)
        }
        writableDatabase.insert("diagnostic_events", null, cv)
        return id
    }

    fun fetchPendingBatch(table: String, limit: Int = 100): Pair<List<String>, JSONArray> {
        val ids = mutableListOf<String>()
        val rows = JSONArray()
        val cursor = readableDatabase.rawQuery(
            "SELECT * FROM $table WHERE synced_at IS NULL ORDER BY ts_ms ASC LIMIT ?",
            arrayOf(limit.toString())
        )
        cursor.use {
            val cols = it.columnNames
            while (it.moveToNext()) {
                val obj = JSONObject()
                for (i in cols.indices) {
                    val name = cols[i]
                    when (it.getType(i)) {
                        android.database.Cursor.FIELD_TYPE_INTEGER -> obj.put(name, it.getLong(i))
                        android.database.Cursor.FIELD_TYPE_FLOAT -> obj.put(name, it.getDouble(i))
                        android.database.Cursor.FIELD_TYPE_STRING -> obj.put(name, it.getString(i))
                        else -> obj.put(name, JSONObject.NULL)
                    }
                }
                if (obj.has("record_id")) ids.add(obj.getString("record_id"))
                rows.put(obj)
            }
        }
        return ids to rows
    }

    fun markSynced(table: String, recordIds: List<String>, syncedAt: Long = System.currentTimeMillis()) {
        if (recordIds.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply { put("synced_at", syncedAt) }
            for (id in recordIds) {
                db.update(table, cv, "record_id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getPendingCount(table: String): Int {
        val cursor = readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $table WHERE synced_at IS NULL",
            null
        )
        return cursor.use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    fun pruneOldSynced(table: String, maxAgeMs: Long = 14L * 24 * 60 * 60 * 1000L): Int {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        return writableDatabase.delete(
            table,
            "synced_at IS NOT NULL AND ts_ms < ?",
            arrayOf(cutoff.toString())
        )
    }

    companion object {
        const val DB_NAME = "telemetry_v17.db"
        const val DB_VERSION = 1
        val SYNC_TABLES = listOf(
            "sensor_readings",
            "battery_history",
            "temperature_history",
            "diagnostic_events",
            "voice_command_history"
        )
    }
}
