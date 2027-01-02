package com.example.sensormonitor
import android.util.Log
import android.location.LocationListener
import android.location.Location

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.StatFs
import android.speech.tts.TextToSpeech
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale

class MonitorForegroundService : Service(), SensorEventListener {

    private var cachedLiveLocation: Location? = null
    private var locUpdatesStarted = false
    private val liveLocListener = LocationListener { loc -> cachedLiveLocation = loc }
    private fun ensureLiveLocationUpdates(lm: LocationManager) {
        if (locUpdatesStarted) return
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 15_000L, 5f, liveLocListener, Looper.getMainLooper())
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 15_000L, 10f, liveLocListener, Looper.getMainLooper())
            }
            locUpdatesStarted = true
            Log.i("SensorMonitor", "Live location updates started")
        } catch (e: SecurityException) {
            Log.e("SensorMonitor", "Missing location permission", e)
        } catch (e: Exception) {
            Log.e("SensorMonitor", "Location update error", e)
        }
    }


    private lateinit var sensorManager: SensorManager
    private val latestSensorValues = mutableMapOf<String, String>()
    private val handler = Handler(Looper.getMainLooper())
    private var totalSnapshots = 0
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lastBatteryVoiceAlertMs = 0L

    private val logRunnable = object : Runnable {
        override fun run() {
            collectAndSaveSnapshot()
            val intervalMs = (applicationContext.getSharedPreferences(
                DataLogger.PREFS_NAME,
                Context.MODE_PRIVATE
            ).getInt(DataLogger.KEY_PREF_BG_INTERVAL, 30)).coerceAtLeast(10) * 1000L
            handler.postDelayed(this, intervalMs)
        }
    }

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Starting background monitor…"))

        val sensors = sensorManager.getSensorList(Sensor.TYPE_ALL)
        for (sensor in sensors) {
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
        DataLogger.setBgRunning(this, true)
        tts = TextToSpeech(this) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
            if (ttsReady) {
                val res = tts?.setLanguage(Locale("en", "IN"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.setLanguage(Locale.ENGLISH)
                }
            }
        }
        handler.postDelayed(logRunnable, 2000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try { (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(liveLocListener) } catch (e: Exception) { Log.w("SensorMonitor", "removeUpdates failed", e) }

        handler.removeCallbacksAndMessages(null)
        sensorManager.unregisterListener(this)
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {}
        DataLogger.setBgRunning(this, false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onSensorChanged(event: SensorEvent) {
        val key = "${event.sensor.type}:${event.sensor.name}"
        latestSensorValues[key] = event.values.take(4).joinToString(" ") {
            String.format(Locale.US, "%.2f", it)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun hasPerm(p: String): Boolean =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun collectAndSaveSnapshot() {
        val rows = mutableListOf<LogRow>()
        val ts = DataLogger.nowTimestamp()
        val gmail = DataLogger.getGmail(this)
        val device = "${Build.MANUFACTURER} ${Build.MODEL}"

        fun add(cat: String, name: String, badge: String, idAddr: String, meta: String, value: String) {
            rows.add(LogRow(ts, gmail, device, cat, name, badge, idAddr, meta, value))
        }

        // RAM & Storage
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val usedGb = (mi.totalMem - mi.availMem) / (1024.0 * 1024.0 * 1024.0)
            val totalGb = mi.totalMem / (1024.0 * 1024.0 * 1024.0)
            val stat = StatFs(Environment.getDataDirectory().path)
            val freeGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
            add("SYSTEM", "Memory & Storage", "SYS", "", "BG snapshot", String.format(Locale.US, "RAM %.2f/%.2f GB | Storage %.1f GB free", usedGb, totalGb, freeGb))
        } catch (_: Exception) {}

        // Battery
        try {
            val bIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (bIntent != null) {
                val lvl = bIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val temp = bIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
                val volt = bIntent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
                add("POWER", "Battery", "POWER", "", "temp/volt", "Level $lvl% | ${temp}C | ${volt}mV")
            }
        } catch (_: Exception) {}

        // GPS last known
        try {
            if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION) || hasPerm(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                ensureLiveLocationUpdates(lm)
            val loc = cachedLiveLocation ?: lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (loc != null) {
                    add("RADIO", "GPS", "GPS", loc.provider ?: "", "acc ${loc.accuracy}m", "${loc.latitude}, ${loc.longitude} (alt ${(if (loc.hasAltitude()) loc.altitude else null)}m)")
                }
            }
        } catch (_: Exception) {}

        // Camera & Microphone metadata
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            if (cm != null) {
                for (id in cm.cameraIdList) {
                    val chars = cm.getCameraCharacteristics(id)
                    val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                        CameraCharacteristics.LENS_FACING_BACK -> "Back"
                        CameraCharacteristics.LENS_FACING_FRONT -> "Front"
                        else -> "External"
                    }
                    val size = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                    val mp = if (size != null) String.format(Locale.US, "%.1fMP", (size.width.toLong() * size.height.toLong()) / 1_000_000.0) else "N/A"
                    add("MEDIA", "Camera $id", "CAM", "id=$id", facing, mp)
                }
            }
        } catch (_: Exception) {}

        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (am != null) {
                val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                add("MEDIA", "Microphone", "MIC", "count=${inputs.size}", if (am.isMicrophoneMute) "MUTED" else "ACTIVE", "perm=${hasPerm(Manifest.permission.RECORD_AUDIO)}")
            }
        } catch (_: Exception) {}

        // Nearby Wi-Fi scan results
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val results = wm.scanResults
            for (r in results.take(15)) {
                val band = if (r.frequency in 4900..5900) "5GHz" else "2.4GHz"
                add("RADIO_SCAN", r.SSID.ifBlank { "<hidden>" }, "WIFI", r.BSSID ?: "", "$band ${r.frequency}MHz ${r.level}dBm", r.capabilities ?: "")
            }
        } catch (_: Exception) {}

        // Bluetooth paired devices
        try {
            val bt = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (bt != null && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hasPerm(Manifest.permission.BLUETOOTH_CONNECT))) {
                for (d in bt.bondedDevices.take(15)) {
                    add("RADIO_SCAN", d.name ?: "Unnamed", "BT", d.address ?: "", "Bonded", "type=${d.type}")
                }
            }
        } catch (_: Exception) {}

        // Cellular RF Towers
        try {
            if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) {
                val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                val cells = tm.allCellInfo ?: emptyList()
                for (c in cells.take(10)) {
                    val info = when {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && c is CellInfoNr -> "NR dBm=${c.cellSignalStrength.dbm}"
                        c is CellInfoLte -> "LTE pci=${c.cellIdentity.pci} dBm=${c.cellSignalStrength.dbm}"
                        c is CellInfoWcdma -> "WCDMA psc=${c.cellIdentity.psc} dBm=${c.cellSignalStrength.dbm}"
                        c is CellInfoGsm -> "GSM cid=${c.cellIdentity.cid} dBm=${c.cellSignalStrength.dbm}"
                        else -> c.javaClass.simpleName
                    }
                    add("RADIO_SCAN", "Cell Tower", "RF", if (c.isRegistered) "Registered" else "Neighbor", "Cellular", info)
                }
            }
        } catch (_: Exception) {}

        // NFC State
        try {
            val nfc = NfcAdapter.getDefaultAdapter(this)
            add("RADIO", "NFC", "NFC", "", "supported=${nfc != null}", "enabled=${nfc?.isEnabled == true}")
        } catch (_: Exception) {}

        // Hardware & Virtual Sensors
        for ((k, v) in latestSensorValues.entries.toList()) {
            val parts = k.split(":", limit = 2)
            val sType = parts.getOrNull(0) ?: ""
            val sName = parts.getOrNull(1) ?: k
            add("SENSOR", sName, "TYPE_$sType", "", "live", v)
        }

        DataLogger.appendRowsToCsv(this, rows)
        val queued = if (DataLogger.getSheetsUrl(this).isNotBlank()) {
            val q = DataLogger.queueRowsForSheets(this, rows)
            DataLogger.flushSheetsBatchIfDue(this)
            q
        } else {
            0
        }
        sendThingSpeakSnapshot()
        val batAlertNote = checkLowBatteryVoiceReminder()

        totalSnapshots++
        val totalRows = DataLogger.getCsvRowCount(this)
        val syncMin = DataLogger.getSheetsSyncIntervalMin(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val msg = if (batAlertNote.isNotBlank()) {
            batAlertNote
        } else {
            "BG #$totalSnapshots • Sheets:${syncMin}m($queued) • CSV:$totalRows"
        }
        nm.notify(NOTIF_ID, buildNotification(msg))
    }


    private fun checkLowBatteryVoiceReminder(): String {
        if (!DataLogger.isBatteryVoiceAlertEnabled(this)) return ""
        return try {
            val bIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?: return ""
            val level = bIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = bIntent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = bIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            if (level < 0 || scale <= 0) return ""
            val pct = (level * 100) / scale
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            if (!isCharging && pct < 30) {
                val now = System.currentTimeMillis()
                if (now - lastBatteryVoiceAlertMs >= 5 * 60_000L) {
                    lastBatteryVoiceAlertMs = now
                    val alertText = "Shiva, your battery is at $pct percent. Please charge your phone."
                    if (ttsReady) {
                        tts?.speak(alertText, TextToSpeech.QUEUE_FLUSH, null, "shiva_low_battery")
                    }
                    "Low battery ($pct%) • Voice alert sent"
                } else {
                    ""
                }
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendThingSpeakSnapshot() {
        var gpsAcc: Float? = null
        var gpsSpd: Float? = null
        var gpsBrg: Float? = null
        var lat: Double? = null
        var lon: Double? = null
        var alt: Double? = null
        var wifiRssi: Int? = null
        var wifiFreq: Int? = null
        var wifiCount: Int? = null
        var wifiSsid = ""
        var wifiBssid = ""
        var btCount: Int? = null
        var btSample = ""
        var cellDbm: Int? = null
        var batPct: Int? = null

        try {
            if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION) || hasPerm(Manifest.permission.ACCESS_COARSE_LOCATION)) {
                val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                ensureLiveLocationUpdates(lm)
            val loc = cachedLiveLocation ?: lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (loc != null) {
                    lat = loc.latitude
                    lon = loc.longitude
                    alt = (if (loc.hasAltitude()) loc.altitude else null)
                    gpsAcc = loc.accuracy
                    gpsSpd = loc.speed * 3.6f
                    gpsBrg = loc.bearing
                }
            }
        } catch (_: Exception) {}

        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val info = wm.connectionInfo
            if (info != null) {
                wifiRssi = info.rssi
                wifiFreq = info.frequency
                wifiSsid = (info.ssid ?: "").trim('"')
                wifiBssid = info.bssid ?: ""
            }
            wifiCount = wm.scanResults?.size ?: 0
        } catch (_: Exception) {}

        try {
            val bt = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            if (bt != null && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hasPerm(Manifest.permission.BLUETOOTH_CONNECT))) {
                val bonded = bt.bondedDevices
                btCount = bonded.size
                btSample = bonded.firstOrNull()?.let { "${it.name ?: "BT"} (${it.address})" } ?: ""
            }
        } catch (_: Exception) {}

        try {
            if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) {
                val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                val cells = tm.allCellInfo ?: emptyList()
                val reg = cells.firstOrNull { it.isRegistered } ?: cells.firstOrNull()
                if (reg != null) {
                    val candidate = when {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && reg is CellInfoNr -> reg.cellSignalStrength.dbm
                        reg is CellInfoLte -> reg.cellSignalStrength.dbm
                        reg is CellInfoWcdma -> reg.cellSignalStrength.dbm
                        reg is CellInfoGsm -> reg.cellSignalStrength.dbm
                        else -> null
                    }
                    if (candidate != null && candidate in -150..-30) {
                        cellDbm = candidate
                    }
                }
            }
            if (cellDbm == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                val sigs = tm.signalStrength?.cellSignalStrengths ?: emptyList()
                cellDbm = sigs.map { it.dbm }.firstOrNull { it in -150..-30 }
            }
        } catch (_: Exception) {}

        try {
            val bIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            batPct = bIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }
        } catch (_: Exception) {}

        val statusParts = mutableListOf<String>()
        if (wifiSsid.isNotBlank() && wifiSsid != "<unknown ssid>") statusParts.add("WiFi:$wifiSsid")
        if (wifiBssid.isNotBlank() && wifiBssid != "02:00:00:00:00:00") statusParts.add("BSSID:$wifiBssid")
        if (btSample.isNotBlank()) statusParts.add("BT:$btSample")
        if (batPct != null) statusParts.add("Bat:$batPct%")

        ThingSpeakClient.sendUpdate(
            this,
            ThingSpeakSnapshot(
                gpsAccuracyM = gpsAcc,
                gpsSpeedKmh = gpsSpd,
                gpsBearingDeg = gpsBrg,
                lat = lat,
                lon = lon,
                altitudeM = alt,
                wifiRssiDbm = wifiRssi,
                wifiFreqMhz = wifiFreq,
                wifiNearbyCount = wifiCount,
                btDevicesCount = btCount,
                cellularDbm = cellDbm,
                statusText = statusParts.joinToString(" | ")
            )
        )
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Background Sensor Monitor",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps sensor, camera/mic, and radio logging running in the background"
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MonitorForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Spark 20 Pro 5G Monitor")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "sensor_monitor_bg_channel"
        private const val NOTIF_ID = 2001
        const val ACTION_STOP = "com.example.sensormonitor.STOP_BG"
    }
}
