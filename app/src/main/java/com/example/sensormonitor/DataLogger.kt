package com.example.sensormonitor

import android.content.Context
import android.os.Build
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LogRow(
    val timestamp: String,
    val gmail: String,
    val device: String,
    val category: String,
    val name: String,
    val badge: String,
    val idOrAddress: String,
    val signalOrMeta: String,
    val value: String
)

object DataLogger {
    const val PREFS_NAME = "sensor_monitor_prefs"
    const val KEY_PREF_ASKED_PERMS = "asked_perms_v2"
    const val KEY_PREF_GMAIL = "selected_gmail"
    const val KEY_PREF_SHEETS_URL = "sheets_webhook_url"
    const val KEY_PREF_BG_RUNNING = "bg_service_running"
    const val KEY_PREF_BG_INTERVAL = "bg_interval_sec"
    const val KEY_PREF_LAST_SYNC = "last_sync_status"
    const val KEY_PREF_AUTO_STARTED = "auto_started_v5"
    const val KEY_PREF_SHEETS_SYNC_MIN = "sheets_sync_interval_min"
    const val KEY_PREF_SHEETS_LAST_BATCH_MS = "sheets_last_batch_ms"
    const val KEY_PREF_BATTERY_VOICE_ALERT = "battery_voice_alert_enabled"
    private const val MAX_PENDING_SHEETS_ROWS = 600
    private val pendingSheetsLock = Any()
    private val pendingSheetsRows = mutableListOf<LogRow>()

    private const val CSV_FILE_NAME = "sensor_log.csv"
    private const val CSV_HEADER = "timestamp,gmail_account,device_model,category,name,badge,id_or_address,signal_or_meta,value"
    private val csvLock = Any()

    const val APPS_SCRIPT_TEMPLATE =
        "function doPost(e) {\n" +
        "  var sheet = SpreadsheetApp.getActiveSpreadsheet().getActiveSheet();\n" +
        "  if (sheet.getLastRow() === 0) {\n" +
        "    sheet.appendRow(['timestamp','gmail','device','category','name','badge','id_or_address','signal_or_meta','value']);\n" +
        "  }\n" +
        "  var data = JSON.parse(e.postData.contents);\n" +
        "  var rows = data.rows || [];\n" +
        "  for (var i = 0; i < rows.length; i++) {\n" +
        "    var r = rows[i];\n" +
        "    sheet.appendRow([r.timestamp, r.gmail, r.device, r.category, r.name, r.badge, r.idOrAddress, r.signalOrMeta, r.value]);\n" +
        "  }\n" +
        "  return ContentService.createTextOutput('OK:' + rows.length);\n" +
        "}"

    fun nowTimestamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    fun getGmail(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREF_GMAIL, "") ?: ""

    fun setGmail(context: Context, email: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PREF_GMAIL, email.trim()).apply()
    }

    fun getSheetsUrl(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREF_SHEETS_URL, "") ?: ""

    fun setSheetsUrl(context: Context, url: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PREF_SHEETS_URL, url.trim()).apply()
    }

    fun isBgRunning(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PREF_BG_RUNNING, false)

    fun getLastSync(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREF_LAST_SYNC, "Never synced") ?: "Never synced"

    fun setLastSync(context: Context, status: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PREF_LAST_SYNC, status).apply()
    }

    fun setBgRunning(context: Context, running: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PREF_BG_RUNNING, running).apply()
    }

    fun getSheetsSyncIntervalMin(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PREF_SHEETS_SYNC_MIN, 5).coerceIn(1, 5)

    fun setSheetsSyncIntervalMin(context: Context, minutes: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_PREF_SHEETS_SYNC_MIN, minutes.coerceIn(1, 5)).apply()
    }

    fun isBatteryVoiceAlertEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_PREF_BATTERY_VOICE_ALERT, true)

    fun setBatteryVoiceAlertEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_PREF_BATTERY_VOICE_ALERT, enabled).apply()
    }

    fun getPendingSheetsCount(): Int = synchronized(pendingSheetsLock) {
        pendingSheetsRows.size
    }

    fun queueRowsForSheets(context: Context, rows: List<LogRow>): Int = synchronized(pendingSheetsLock) {
        if (rows.isNotEmpty()) {
            pendingSheetsRows.addAll(rows)
            if (pendingSheetsRows.size > MAX_PENDING_SHEETS_ROWS) {
                val drop = pendingSheetsRows.size - MAX_PENDING_SHEETS_ROWS
                pendingSheetsRows.subList(0, drop).clear()
            }
        }
        pendingSheetsRows.size
    }

    fun flushSheetsBatchIfDue(
        context: Context,
        force: Boolean = false,
        callback: ((Boolean, String) -> Unit)? = null
    ) {
        if (getSheetsUrl(context).isBlank()) {
            callback?.invoke(false, "Google Sheets Web App URL not set")
            return
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val intervalMs = getSheetsSyncIntervalMin(context) * 60_000L
        val lastMs = prefs.getLong(KEY_PREF_SHEETS_LAST_BATCH_MS, 0L)
        val now = System.currentTimeMillis()
        if (!force && lastMs > 0L && (now - lastMs) < intervalMs) {
            return
        }

        val batch: List<LogRow> = synchronized(pendingSheetsLock) {
            if (pendingSheetsRows.isEmpty()) return
            val copy = pendingSheetsRows.toList()
            pendingSheetsRows.clear()
            copy
        }

        prefs.edit().putLong(KEY_PREF_SHEETS_LAST_BATCH_MS, now).apply()
        postRowsToSheets(context, batch) { ok, msg ->
            if (!ok) {
                synchronized(pendingSheetsLock) {
                    val merged = ArrayList<LogRow>(batch.size + pendingSheetsRows.size)
                    merged.addAll(batch)
                    merged.addAll(pendingSheetsRows)
                    pendingSheetsRows.clear()
                    val startIdx = (merged.size - MAX_PENDING_SHEETS_ROWS).coerceAtLeast(0)
                    pendingSheetsRows.addAll(merged.subList(startIdx, merged.size))
                }
            }
            callback?.invoke(ok, msg)
        }
    }

    fun getCsvFile(context: Context): File {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
        if (!dir.exists()) dir.mkdirs()
        return File(dir, CSV_FILE_NAME)
    }

    private fun escapeCsv(field: String): String {
        val clean = field.replace("\r", " ").replace("\n", " | ")
        return if (clean.contains(",") || clean.contains("\"")) {
            "\"" + clean.replace("\"", "\"\"") + "\""
        } else {
            clean
        }
    }

    fun appendRowsToCsv(context: Context, rows: List<LogRow>): Int {
        if (rows.isEmpty()) return 0
        synchronized(csvLock) {
            val file = getCsvFile(context)
            val writeHeader = !file.exists() || file.length() == 0L
            BufferedWriter(FileWriter(file, true)).use { writer ->
                if (writeHeader) {
                    writer.write(CSV_HEADER)
                    writer.newLine()
                }
                for (r in rows) {
                    val line = listOf(
                        r.timestamp,
                        r.gmail,
                        r.device,
                        r.category,
                        r.name,
                        r.badge,
                        r.idOrAddress,
                        r.signalOrMeta,
                        r.value
                    ).joinToString(",") { escapeCsv(it) }
                    writer.write(line)
                    writer.newLine()
                }
            }
        }
        return rows.size
    }

    fun getCsvRowCount(context: Context): Int {
        synchronized(csvLock) {
            val file = getCsvFile(context)
            if (!file.exists()) return 0
            val lines = file.useLines { it.count() }
            return if (lines > 1) lines - 1 else 0
        }
    }

    fun clearCsv(context: Context) {
        synchronized(csvLock) {
            val file = getCsvFile(context)
            if (file.exists()) file.delete()
        }
    }

    fun postRowsToSheets(
        context: Context,
        rows: List<LogRow>,
        callback: ((Boolean, String) -> Unit)? = null
    ) {
        val webhookUrl = getSheetsUrl(context)
        if (webhookUrl.isBlank() || rows.isEmpty()) {
            callback?.invoke(false, if (webhookUrl.isBlank()) "Google Sheets Web App URL not set" else "No rows to send")
            return
        }
        Thread {
            var conn: HttpURLConnection? = null
            try {
                val jsonArray = JSONArray()
                for (r in rows) {
                    jsonArray.put(JSONObject().apply {
                        put("timestamp", r.timestamp)
                        put("gmail", r.gmail)
                        put("device", r.device)
                        put("category", r.category)
                        put("name", r.name)
                        put("badge", r.badge)
                        put("idOrAddress", r.idOrAddress)
                        put("signalOrMeta", r.signalOrMeta)
                        put("value", r.value)
                    })
                }
                val payload = JSONObject().put("rows", jsonArray).toString()
                val url = URL(webhookUrl)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 15000
                    doOutput = true
                    instanceFollowRedirects = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                conn.outputStream.use { os ->
                    os.write(payload.toByteArray(Charsets.UTF_8))
                }
                val code = conn.responseCode
                val ok = code in 200..399
                val statusMsg = if (ok) "Synced ${rows.size} rows (HTTP $code) at ${nowTimestamp()}" else "Sheets returned HTTP $code"
                setLastSync(context, statusMsg)
                callback?.invoke(ok, statusMsg)
            } catch (e: Exception) {
                callback?.invoke(false, "Sync error: ${e.message}")
            } finally {
                conn?.disconnect()
            }
        }.start()
    }

    fun makeRow(
        context: Context,
        category: String,
        name: String,
        badge: String,
        idOrAddress: String,
        signalOrMeta: String,
        value: String
    ): LogRow = LogRow(
        timestamp = nowTimestamp(),
        gmail = getGmail(context),
        device = "${Build.MANUFACTURER} ${Build.MODEL}",
        category = category,
        name = name,
        badge = badge,
        idOrAddress = idOrAddress,
        signalOrMeta = signalOrMeta,
        value = value
    )
}
