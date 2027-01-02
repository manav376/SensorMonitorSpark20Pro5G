package com.example.sensormonitor

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class ThingSpeakSnapshot(
    val gpsAccuracyM: Float? = null,
    val gpsSpeedKmh: Float? = null,
    val gpsBearingDeg: Float? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val altitudeM: Double? = null,
    val wifiRssiDbm: Int? = null,
    val wifiFreqMhz: Int? = null,
    val wifiNearbyCount: Int? = null,
    val btDevicesCount: Int? = null,
    val cellularDbm: Int? = null,
    val statusText: String = ""
)

object ThingSpeakClient {
    const val DEFAULT_CHANNEL_ID = "3633897"
    const val DEFAULT_WRITE_API_KEY = "7FRBOVHMDI2YZA0P"
    const val KEY_PREF_TS_API_KEY = "thingspeak_write_api_key"
    const val KEY_PREF_TS_LAST_SYNC = "thingspeak_last_sync"
    private const val UPDATE_URL = "https://api.thingspeak.com/update"

    fun getWriteApiKey(context: Context): String =
        context.getSharedPreferences(DataLogger.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREF_TS_API_KEY, DEFAULT_WRITE_API_KEY)
            ?.ifBlank { DEFAULT_WRITE_API_KEY }
            ?: DEFAULT_WRITE_API_KEY

    fun setWriteApiKey(context: Context, key: String) {
        context.getSharedPreferences(DataLogger.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PREF_TS_API_KEY, key.trim()).apply()
    }

    fun getLastSync(context: Context): String =
        context.getSharedPreferences(DataLogger.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREF_TS_LAST_SYNC, "Waiting for first upload")
            ?: "Waiting for first upload"

    private fun setLastSync(context: Context, msg: String) {
        context.getSharedPreferences(DataLogger.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_PREF_TS_LAST_SYNC, msg).apply()
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    fun sendUpdate(
        context: Context,
        snap: ThingSpeakSnapshot,
        callback: ((Boolean, String) -> Unit)? = null
    ) {
        val apiKey = getWriteApiKey(context)
        if (apiKey.isBlank()) {
            callback?.invoke(false, "ThingSpeak Write API Key empty")
            return
        }

        val params = mutableListOf<String>()
        params.add("api_key=${enc(apiKey)}")
        snap.gpsAccuracyM?.let { params.add("field1=${enc(String.format(Locale.US, "%.2f", it))}") }
        snap.gpsSpeedKmh?.let { params.add("field2=${enc(String.format(Locale.US, "%.2f", it))}") }
        snap.gpsBearingDeg?.let { params.add("field3=${enc(String.format(Locale.US, "%.1f", it))}") }
        snap.wifiRssiDbm?.let { params.add("field4=$it") }
        snap.wifiFreqMhz?.let { params.add("field5=$it") }
        snap.wifiNearbyCount?.let { params.add("field6=$it") }
        snap.btDevicesCount?.let { params.add("field7=$it") }
        snap.cellularDbm?.let { params.add("field8=$it") }
        snap.lat?.let { params.add("lat=${enc(String.format(Locale.US, "%.6f", it))}") }
        snap.lon?.let { params.add("long=${enc(String.format(Locale.US, "%.6f", it))}") }
        snap.altitudeM?.let { params.add("elevation=${enc(String.format(Locale.US, "%.1f", it))}") }
        if (snap.statusText.isNotBlank()) {
            params.add("status=${enc(snap.statusText.take(255))}")
        }
        val body = params.joinToString("&")

        Thread {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(UPDATE_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 15000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                }
                conn.outputStream.use { os ->
                    os.write(body.toByteArray(Charsets.UTF_8))
                }
                val code = conn.responseCode
                val respText = try {
                    conn.inputStream.bufferedReader().use { it.readText().trim() }
                } catch (_: Exception) {
                    ""
                }
                val entryId = respText.toIntOrNull() ?: 0
                val ok = code in 200..299 && entryId > 0
                val statusMsg = if (ok) {
                    "TS entry #$entryId at ${DataLogger.nowTimestamp()}"
                } else {
                    "TS HTTP $code ($respText)"
                }
                setLastSync(context, statusMsg)
                callback?.invoke(ok, statusMsg)
            } catch (e: Exception) {
                val err = "TS error: ${e.message}"
                setLastSync(context, err)
                callback?.invoke(false, err)
            } finally {
                conn?.disconnect()
            }
        }.start()
    }
}
