package com.example.sensormonitor

import android.Manifest
import android.annotation.SuppressLint
import android.accounts.AccountManager
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.biometrics.BiometricManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.speech.tts.TextToSpeech
import android.telephony.TelephonyManager
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.graphics.Typeface
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

class MainActivity : AppCompatActivity(), SensorEventListener, LocationListener {

    private lateinit var sensorManager: SensorManager
    private lateinit var locationManager: LocationManager
    private lateinit var wifiManager: WifiManager
    private lateinit var activityManager: ActivityManager
    private lateinit var telephonyManager: TelephonyManager
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var nfcAdapter: NfcAdapter? = null
    private var cameraManager: CameraManager? = null
    private var audioManager: AudioManager? = null

    private lateinit var tvSummary: TextView
    private lateinit var btnToggle: MaterialButton
    private lateinit var btnPermissions: MaterialButton
    private lateinit var btnSnapshot: MaterialButton
    private lateinit var btnScanRadios: MaterialButton
    private lateinit var btnBgService: MaterialButton
    private lateinit var btnBatteryOpt: MaterialButton
    private lateinit var btnGmailSheets: MaterialButton
    private lateinit var btnCsv: MaterialButton
    private lateinit var btnSheetsSync: MaterialButton
    private lateinit var btnDataUsage: MaterialButton
    private lateinit var btnMusic: MaterialButton
    private lateinit var btnTts: MaterialButton
    private var smartMusicPlayer: SmartMusicPlayer? = null
    private lateinit var btnDnd: MaterialButton
    private lateinit var btnBgApps: MaterialButton
    private lateinit var btnAutoStart: MaterialButton
    private lateinit var btnUninstaller: MaterialButton
    private val btBatteryLevels = mutableMapOf<String, Int>()
    private var btStatusReceiverRegistered = false
    private val btStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED" -> {
                    val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    val level = intent.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1)
                    if (dev != null && level in 0..100) {
                        btBatteryLevels[dev.address] = level
                    }
                }
            }
            updateBluetoothStatus()
        }
    }
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var spinnerRate: Spinner
    private lateinit var etSearch: EditText
    private var currentQuery: String = ""

    private var bleScanner: BluetoothLeScanner? = null
    private val discoveredBtMap = linkedMapOf<String, String>()
    private val discoveredBleMap = linkedMapOf<String, String>()
    private var lastNfcTagText = "Tap an NFC tag while app is open"
    private var isBleScanning = false
    private lateinit var recyclerSensors: RecyclerView

    private val items = mutableListOf<MonitorItem>()
    private val keyIndexMap = mutableMapOf<String, Int>()
    private val sensorKeyMap = mutableMapOf<Sensor, String>()
    private lateinit var adapter: MonitorAdapter

    private var isPaused = false
    private var currentDelay = SensorManager.SENSOR_DELAY_UI
    private val lastSensorUpdateMs = mutableMapOf<String, Long>()
    private var minUiIntervalMs = 60L

    private val refreshHandler = Handler(Looper.getMainLooper())
    private val periodicRefreshRunnable = object : Runnable {
        override fun run() {
            if (!isPaused) {
                updateDeviceMemoryAndDisplay()
                updateWifiStatus()
                updateCellularStatus()
                updateBluetoothStatus()
                updateNfcStatus()
                updateBiometricStatus()
                updateCameraStatus()
                updateMicrophoneStatus()
                updateSummaryHeader()
            }
            refreshHandler.postDelayed(this, 1000L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        updatePermissionButton()
        startLocationUpdates()
        updateWifiStatus()
        updateCellularStatus()
        updateBluetoothStatus()
        updateNfcStatus()
        updateCameraStatus()
        updateMicrophoneStatus()
    }

    private val gmailPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val email = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            if (!email.isNullOrBlank()) {
                DataLogger.setGmail(this, email)
                Toast.makeText(this, "Gmail linked: $email", Toast.LENGTH_SHORT).show()
                showGmailSheetsDialog()
            }
        }
    }

    private val bleScanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val addr = dev.address ?: return
            val name = dev.name ?: result.scanRecord?.deviceName ?: "BLE Device"
            discoveredBleMap[addr] = "$name ($addr) • ${result.rssi} dBm"
            smartMusicPlayer?.updateBtRssi(addr, result.rssi)
            updateNearbyRadiosCard()
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (isPaused || intent == null) return
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> updateBatteryFromIntent(intent)
                WifiManager.WIFI_STATE_CHANGED_ACTION,
                WifiManager.RSSI_CHANGED_ACTION,
                WifiManager.NETWORK_STATE_CHANGED_ACTION -> updateWifiStatus()
                BluetoothAdapter.ACTION_STATE_CHANGED -> updateBluetoothStatus()
                BluetoothDevice.ACTION_FOUND -> handleBluetoothDeviceFound(intent)
                WifiManager.SCAN_RESULTS_AVAILABLE_ACTION -> updateNearbyRadiosCard()
                NfcAdapter.ACTION_ADAPTER_STATE_CHANGED -> updateNfcStatus()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvSummary = findViewById(R.id.tvSummary)
        btnToggle = findViewById(R.id.btnToggle)
        btnPermissions = findViewById(R.id.btnPermissions)
        btnSnapshot = findViewById(R.id.btnSnapshot)
        btnScanRadios = findViewById(R.id.btnScanRadios)
        btnBgService = findViewById(R.id.btnBgService)
        btnBatteryOpt = findViewById(R.id.btnBatteryOpt)
        btnGmailSheets = findViewById(R.id.btnGmailSheets)
        btnCsv = findViewById(R.id.btnCsv)
        btnSheetsSync = findViewById(R.id.btnSheetsSync)
        btnDataUsage = findViewById(R.id.btnDataUsage)
        btnMusic = findViewById(R.id.btnMusic)
        btnTts = findViewById(R.id.btnTts)
        btnDnd = findViewById(R.id.btnDnd)
        btnBgApps = findViewById(R.id.btnBgApps)
        btnAutoStart = findViewById(R.id.btnAutoStart)
        btnUninstaller = findViewById(R.id.btnUninstaller)
        spinnerRate = findViewById(R.id.spinnerRate)
        etSearch = findViewById(R.id.etSearch)
        recyclerSensors = findViewById(R.id.recyclerSensors)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        activityManager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        telephonyManager = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        bluetoothAdapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        cameraManager = getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        buildMonitorList()

        adapter = MonitorAdapter(items)
        recyclerSensors.layoutManager = LinearLayoutManager(this)
        recyclerSensors.itemAnimator = null
        recyclerSensors.setHasFixedSize(true)
        recyclerSensors.adapter = adapter
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                currentQuery = s?.toString()?.trim()?.lowercase(Locale.US) ?: ""
                applyFilter()
            }
        })

        val systemCount = items.count { it.isSystem }
        val hardwareCount = items.count { !it.isSystem }
        tvSummary.text = "${Build.MODEL} • $systemCount modules • $hardwareCount sensors"

        btnPermissions.setOnClickListener {
            requestMissingPermissions()
        }

        btnSnapshot.setOnClickListener {
            showSensorSnapshotDialog()
        }

        btnScanRadios.setOnClickListener {
            scanAndSaveNearbyRadios()
        }

        btnBgService.setOnClickListener {
            toggleBackgroundService()
        }

        btnBatteryOpt.setOnClickListener {
            requestBatteryOptimizationExemption()
        }

        btnGmailSheets.setOnClickListener {
            showGmailSheetsDialog()
        }

        btnCsv.setOnClickListener {
            showCsvDialog()
        }

        btnSheetsSync.text = "Sync: ${DataLogger.getSheetsSyncIntervalMin(this)}m"
        btnSheetsSync.setOnClickListener {
            showSheetsSyncIntervalDialog()
        }

        btnDataUsage.setOnClickListener {
            openUnrestrictedDataSettings()
        }

        btnMusic.setOnClickListener {
            showMusicPlayerDialog()
        }

        btnTts.setOnClickListener {
            showTtsManagerDialog()
        }

        updateDndButtonLabel()
        btnDnd.setOnClickListener {
            toggleDnd()
        }

        btnBgApps.setOnClickListener {
            showBackgroundAppsDialog()
        }

        btnAutoStart.setOnClickListener {
            showAutoStartAppsDialog()
        }

        registerBtStatusReceiver()

        btnUninstaller.setOnClickListener {
            showAppUninstallerDialog()
        }

        tts = TextToSpeech(this) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
        }

        btnToggle.setOnClickListener {
            isPaused = !isPaused
            if (isPaused) {
                btnToggle.setText(R.string.resume)
                stopAllUpdates()
            } else {
                btnToggle.setText(R.string.pause)
                startAllUpdates()
            }
        }

        setupRateSpinner()
        updatePermissionButton()

        // Initial snapshots
        updateDeviceMemoryAndDisplay()
        updateBatterySnapshot()
        updateGpsInitialState()
        updateWifiStatus()
        updateCellularStatus()
        updateBluetoothStatus()
        updateNfcStatus()
        updateBiometricStatus()
        updateCameraStatus()
        updateMicrophoneStatus()
        updateNearbyRadiosCard()
        updateBgServiceButton()

        // Automatically request all runtime permissions & start background logging on first launch
        val prefs = getSharedPreferences(DataLogger.PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(DataLogger.KEY_PREF_ASKED_PERMS, false)) {
            prefs.edit().putBoolean(DataLogger.KEY_PREF_ASKED_PERMS, true).apply()
            requestMissingPermissions()
        }
        if (!prefs.getBoolean(DataLogger.KEY_PREF_AUTO_STARTED, false)) {
            prefs.edit().putBoolean(DataLogger.KEY_PREF_AUTO_STARTED, true).apply()
            try {
                DataLogger.appendRowsToCsv(this, buildAllLogRows())
                ContextCompat.startForegroundService(this, Intent(this, MonitorForegroundService::class.java))
                DataLogger.setBgRunning(this, true)
                updateBgServiceButton()
                Toast.makeText(this, "Auto-started CSV & background logging", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        }
        updateSummaryHeader()
    }

    private fun requiredPermissions(): Array<String> {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            perms.add(Manifest.permission.ACTIVITY_RECOGNITION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
        }
        return perms.toTypedArray()
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun missingPermissions(): Array<String> {
        return requiredPermissions().filter { !hasPermission(it) }.toTypedArray()
    }

    private fun updatePermissionButton() {
        btnPermissions.visibility = if (missingPermissions().isEmpty()) View.GONE else View.VISIBLE
    }

    private fun requestMissingPermissions() {
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing)
        }
    }

    private fun setupRateSpinner() {
        // Tuned for 120Hz IPS LCD on Tecno Spark 20 Pro 5G
        val labels = listOf(
            "Eco (200ms)",
            "Balanced (60ms)",
            "Smooth 60Hz (16ms)",
            "Max Rate (8ms)"
        )
        val delays = listOf(
            SensorManager.SENSOR_DELAY_NORMAL,
            SensorManager.SENSOR_DELAY_UI,
            SensorManager.SENSOR_DELAY_GAME,
            SensorManager.SENSOR_DELAY_FASTEST
        )
        val intervals = listOf(200L, 60L, 16L, 8L)

        val spinnerAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            labels
        ).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        spinnerRate.adapter = spinnerAdapter
        spinnerRate.setSelection(1)

        spinnerRate.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?,
                view: View?,
                position: Int,
                id: Long
            ) {
                currentDelay = delays[position]
                minUiIntervalMs = intervals[position]
                if (!isPaused) {
                    sensorManager.unregisterListener(this@MainActivity)
                    registerHardwareSensors()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun buildMonitorList() {
        items.clear()
        keyIndexMap.clear()
        sensorKeyMap.clear()

        // 1. Device, Radios & System Modules
        addItem(
            MonitorItem(
                key = KEY_DEVICE,
                displayName = "Device, RAM, Storage & Display",
                badge = "SYSTEM",
                meta = "${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE}",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_BATTERY,
                displayName = "Battery",
                badge = "POWER",
                meta = "5000mAh class • level, charging, temp, voltage, health",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_GPS,
                displayName = "GPS / GNSS Location",
                badge = "RADIO",
                meta = "Latitude, longitude, altitude, speed, accuracy",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_CELLULAR,
                displayName = "5G / Cellular Network",
                badge = "RADIO",
                meta = "Carrier, network generation (5G NR / LTE)",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_WIFI,
                displayName = "Wi-Fi (2.4 / 5 GHz)",
                badge = "RADIO",
                meta = "Status, SSID, RSSI, link speed, frequency, IP",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_BLUETOOTH,
                displayName = "Bluetooth",
                badge = "RADIO",
                meta = "Adapter state, name, paired devices",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_NFC,
                displayName = "NFC",
                badge = "RADIO",
                meta = "Hardware support & enabled state",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_BIOMETRIC,
                displayName = "Fingerprint / Biometric",
                badge = "SECURITY",
                meta = "Side-mounted sensor availability & enrollment",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_CAMERA,
                displayName = "Camera",
                badge = "MEDIA",
                meta = "Front/back lenses, resolution, flash & hardware level",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_MICROPHONE,
                displayName = "Microphone",
                badge = "MEDIA",
                meta = "Built-in & connected audio inputs, mute state",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_NEARBY_RADIOS,
                displayName = "Nearby BT, Wi-Fi, NFC & RF Towers",
                badge = "SCAN",
                meta = "Tap 'Scan Radios' to discover & save nearby radio devices",
                isSystem = true
            )
        )
        addItem(
            MonitorItem(
                key = KEY_DIAGNOSTICS,
                displayName = "System Health & Sync Status",
                badge = "TOOLS",
                meta = "Battery opt, unrestricted data, TTS voices & ThingSpeak",
                isSystem = true
            )
        )

        // 2. All Hardware & Virtual Sensors exposed by Android SensorManager (no deduplication)
        val allSensors = sensorManager.getSensorList(Sensor.TYPE_ALL)
        val priorityOrder = listOf(
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_MAGNETIC_FIELD,
            Sensor.TYPE_LIGHT,
            Sensor.TYPE_PROXIMITY,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_LINEAR_ACCELERATION,
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
            Sensor.TYPE_STEP_COUNTER,
            Sensor.TYPE_STEP_DETECTOR,
            Sensor.TYPE_PRESSURE
        )

        val sorted = allSensors.sortedWith(compareBy<Sensor> {
            val idx = priorityOrder.indexOf(it.type)
            if (idx == -1) priorityOrder.size else idx
        }.thenBy { it.name })

        sorted.forEachIndexed { idx, sensor ->
            val key = "sensor_${sensor.type}_${sensor.name}_$idx"
            sensorKeyMap[sensor] = key
            val wakeupTag = if (sensor.isWakeUpSensor) " • wake-up" else ""
            addItem(
                MonitorItem(
                    key = key,
                    displayName = friendlySensorName(sensor),
                    badge = sensorUnit(sensor.type),
                    meta = "${sensor.vendor} • max ${formatFloat(sensor.maximumRange)}$wakeupTag",
                    isSystem = false,
                    sensor = sensor
                )
            )
        }
    }

    private fun addItem(item: MonitorItem) {
        keyIndexMap[item.key] = items.size
        items.add(item)
    }

    private fun filteredItems(): List<MonitorItem> {
        if (currentQuery.isBlank()) return items
        return items.filter {
            it.displayName.lowercase(Locale.US).contains(currentQuery) ||
                it.badge.lowercase(Locale.US).contains(currentQuery) ||
                it.meta.lowercase(Locale.US).contains(currentQuery) ||
                it.valueText.lowercase(Locale.US).contains(currentQuery)
        }
    }

    private fun applyFilter() {
        adapter.updateList(filteredItems())
    }

    private fun updateSummaryHeader() {
        val systemCount = items.count { it.isSystem }
        val hardwareCount = items.count { !it.isSystem }
        val bgState = if (DataLogger.isBgRunning(this)) "BG: ON" else "BG: OFF"
        val sheetsState = if (DataLogger.getSheetsUrl(this).isNotBlank()) "Sheets: Linked" else "CSV: Local"
        val rows = DataLogger.getCsvRowCount(this)
        val tsState = if (ThingSpeakClient.getWriteApiKey(this).isNotBlank()) "TS: ON" else "TS: OFF"
        val sMin = DataLogger.getSheetsSyncIntervalMin(this)
        val qCnt = DataLogger.getPendingSheetsCount()
        tvSummary.text = "${Build.MODEL} • $systemCount mod • $hardwareCount sens • $bgState • $tsState • $sheetsState ${sMin}m($qCnt) ($rows)"
        updateDiagnosticsCard()
    }

    private fun updateItemValue(key: String, text: String) {
        val index = keyIndexMap[key] ?: return
        val item = items[index]
        if (item.valueText == text) return
        if (currentQuery.isBlank()) {
            adapter.updateValue(index, text)
        } else {
            item.valueText = text
            val visIdx = filteredItems().indexOf(item)
            if (visIdx >= 0) {
                adapter.updateValue(visIdx, text)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionButton()
        updateBgServiceButton()
        try {
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_MUTABLE
            )
            nfcAdapter?.enableForegroundDispatch(this, pendingIntent, null, null)
        } catch (_: Exception) {}
        if (!isPaused) {
            startAllUpdates()
        }
    }

    override fun onDestroy() {
        try {
            tts?.stop()
            tts?.shutdown()
            smartMusicPlayer?.destroyAll()
            if (btStatusReceiverRegistered) {
                try { unregisterReceiver(btStatusReceiver) } catch (_: Exception) {}
                btStatusReceiverRegistered = false
            }
        } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        try {
            nfcAdapter?.disableForegroundDispatch(this)
        } catch (_: Exception) {}
        stopAllUpdates()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (NfcAdapter.ACTION_TAG_DISCOVERED == intent.action ||
            NfcAdapter.ACTION_TECH_DISCOVERED == intent.action ||
            NfcAdapter.ACTION_NDEF_DISCOVERED == intent.action
        ) {
            @Suppress("DEPRECATION")
            val tag: Tag? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
            } else {
                intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
            }
            if (tag != null) {
                val uidHex = tag.id?.joinToString(":") { String.format(Locale.US, "%02X", it) } ?: "N/A"
                val techs = tag.techList?.joinToString(", ") { it.substringAfterLast('.') } ?: "N/A"
                lastNfcTagText = "UID $uidHex ($techs)"
                val row = DataLogger.makeRow(this, "RADIO_SCAN", "NFC Tag", "NFC", uidHex, techs, "Tapped")
                DataLogger.appendRowsToCsv(this, listOf(row))
                if (DataLogger.getSheetsUrl(this).isNotBlank()) {
                    DataLogger.postRowsToSheets(this, listOf(row))
                }
                updateNearbyRadiosCard()
                Toast.makeText(this, "NFC tag saved: $uidHex", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startAllUpdates() {
        registerHardwareSensors()
        startLocationUpdates()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(WifiManager.RSSI_CHANGED_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(systemReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(systemReceiver, filter)
        }

        refreshHandler.removeCallbacks(periodicRefreshRunnable)
        refreshHandler.post(periodicRefreshRunnable)
    }

    private fun stopAllUpdates() {
        sensorManager.unregisterListener(this)
        try {
            locationManager.removeUpdates(this)
        } catch (_: SecurityException) {
        }
        try {
            unregisterReceiver(systemReceiver)
        } catch (_: IllegalArgumentException) {
        }
        refreshHandler.removeCallbacks(periodicRefreshRunnable)
    }

    private fun registerHardwareSensors() {
        items.forEach { item ->
            item.sensor?.let { sensor ->
                sensorManager.registerListener(this, sensor, currentDelay)
            }
        }
    }

    // --- Device, RAM, Storage & Display ---
    private fun updateDeviceMemoryAndDisplay() {
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)
        val totalRamGb = memInfo.totalMem / (1024.0 * 1024.0 * 1024.0)
        val availRamGb = memInfo.availMem / (1024.0 * 1024.0 * 1024.0)
        val usedRamGb = totalRamGb - availRamGb

        val stat = StatFs(Environment.getDataDirectory().path)
        val totalStorageGb = (stat.blockCountLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
        val freeStorageGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)

        val dm = resources.displayMetrics
        val refreshRate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.refreshRate ?: 60f
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.refreshRate
        }

        val text = String.format(
            Locale.US,
            "RAM: %.2f / %.2f GB used (lowMem: %s)\nStorage: %.1f / %.1f GB free\nDisplay: %dx%d @ %.0f Hz",
            usedRamGb, totalRamGb, memInfo.lowMemory,
            freeStorageGb, totalStorageGb,
            dm.widthPixels, dm.heightPixels, refreshRate
        )
        updateItemValue(KEY_DEVICE, text)
    }

    // --- Battery ---
    private fun updateBatterySnapshot() {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (intent != null) {
            updateBatteryFromIntent(intent)
        }
    }

    private fun updateBatteryFromIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1

        val status = when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
            BatteryManager.BATTERY_STATUS_FULL -> "Full"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
            else -> "Unknown"
        }

        val plugged = when (intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)) {
            BatteryManager.BATTERY_PLUGGED_AC -> "AC"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
            else -> "Battery"
        }

        val tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        val voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val tech = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY) ?: "Unknown"
        val health = when (intent.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over voltage"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
            else -> "Unknown"
        }

        val text = "Level: $pct% ($status via $plugged)\n" +
            "Temp: ${formatFloat(tempC)} °C   Volt: $voltageMv mV\n" +
            "Health: $health   Tech: $tech"
        updateItemValue(KEY_BATTERY, text)
    }

    // --- GPS / GNSS ---
    private fun updateGpsInitialState() {
        if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            updateItemValue(KEY_GPS, "Location permission needed (tap Permissions)")
            return
        }
        val gpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
        val netEnabled = locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        updateItemValue(
            KEY_GPS,
            "GPS: ${if (gpsEnabled) "ON" else "OFF"}   Network: ${if (netEnabled) "ON" else "OFF"}\nWaiting for fix…"
        )
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            updateItemValue(KEY_GPS, "Location permission needed (tap Permissions)")
            return
        }

        try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this)
                locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let {
                    onLocationChanged(it)
                }
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 0f, this)
                locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)?.let {
                    onLocationChanged(it)
                }
            }
            if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) &&
                !locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            ) {
                updateItemValue(KEY_GPS, "Location services are turned OFF in Settings")
            }
        } catch (e: Exception) {
            updateItemValue(KEY_GPS, "Error reading GPS: ${e.message}")
        }
    }

    override fun onLocationChanged(location: Location) {
        val speedKmh = location.speed * 3.6f
        val text = "Lat: ${String.format(Locale.US, "%.6f", location.latitude)}   " +
            "Lon: ${String.format(Locale.US, "%.6f", location.longitude)}\n" +
            "Alt: ${formatFloat(location.altitude.toFloat())} m   Acc: ±${formatFloat(location.accuracy)} m\n" +
            "Speed: ${formatFloat(speedKmh)} km/h   Bearing: ${formatFloat(location.bearing)}° (${location.provider})"
        updateItemValue(KEY_GPS, text)
    }

    // --- 5G / Cellular ---
    @SuppressLint("MissingPermission")
    private fun updateCellularStatus() {
        val operator = telephonyManager.networkOperatorName.ifBlank { "No SIM / Searching" }
        val simState = when (telephonyManager.simState) {
            TelephonyManager.SIM_STATE_READY -> "Ready"
            TelephonyManager.SIM_STATE_ABSENT -> "No SIM"
            TelephonyManager.SIM_STATE_PIN_REQUIRED -> "PIN required"
            else -> "Unknown"
        }

        if (!hasPermission(Manifest.permission.READ_PHONE_STATE)) {
            updateItemValue(KEY_CELLULAR, "Carrier: $operator   SIM: $simState\nGrant Phone permission for network type")
            return
        }

        val typeStr = try {
            when (telephonyManager.dataNetworkType) {
                TelephonyManager.NETWORK_TYPE_NR -> "5G NR"
                TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
                TelephonyManager.NETWORK_TYPE_HSPAP,
                TelephonyManager.NETWORK_TYPE_HSPA,
                TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                TelephonyManager.NETWORK_TYPE_EDGE,
                TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
                TelephonyManager.NETWORK_TYPE_UNKNOWN -> "Unknown"
                else -> "Other (${telephonyManager.dataNetworkType})"
            }
        } catch (_: SecurityException) {
            "Permission required"
        }

        updateItemValue(KEY_CELLULAR, "Carrier: $operator   SIM: $simState\nNetwork: $typeStr")
    }

    // --- Wi-Fi (2.4 / 5 GHz) ---
    @Suppress("DEPRECATION")
    private fun updateWifiStatus() {
        try {
            if (!wifiManager.isWifiEnabled) {
                updateItemValue(KEY_WIFI, "State: OFF")
                return
            }

            val info = wifiManager.connectionInfo
            val rawSsid = info?.ssid ?: "<unknown ssid>"
            val ssid = if (rawSsid == "<unknown ssid>") {
                if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) "Not connected / Hidden"
                else "Hidden (grant Location permission)"
            } else {
                rawSsid.trim('"')
            }

            val rssi = info?.rssi ?: 0
            val linkSpeed = info?.linkSpeed ?: 0
            val freq = info?.frequency ?: 0
            val band = when {
                freq in 2400..2500 -> "2.4 GHz"
                freq in 4900..5900 -> "5 GHz"
                else -> "—"
            }
            val ip = info?.ipAddress ?: 0
            val ipStr = String.format(
                Locale.US,
                "%d.%d.%d.%d",
                ip and 0xff,
                (ip shr 8) and 0xff,
                (ip shr 16) and 0xff,
                (ip shr 24) and 0xff
            )

            val text = "State: ON   SSID: $ssid\n" +
                "RSSI: $rssi dBm   Speed: $linkSpeed Mbps   Band: $band ($freq MHz)\n" +
                "IP: $ipStr"
            updateItemValue(KEY_WIFI, text)
        } catch (e: Exception) {
            updateItemValue(KEY_WIFI, "Error reading Wi-Fi: ${e.message}")
        }
    }

    // --- Bluetooth 5.3 ---
    @SuppressLint("MissingPermission")
    private fun updateBluetoothStatus() {
        val bt = bluetoothAdapter
        if (bt == null) {
            updateItemValue(KEY_BLUETOOTH, "Not supported on this device")
            return
        }

        val stateStr = when (bt.state) {
            BluetoothAdapter.STATE_ON -> "ON"
            BluetoothAdapter.STATE_OFF -> "OFF"
            BluetoothAdapter.STATE_TURNING_ON -> "Turning ON…"
            BluetoothAdapter.STATE_TURNING_OFF -> "Turning OFF…"
            else -> "Unknown"
        }

        val needConnectPerm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)

        if (needConnectPerm) {
            updateItemValue(
                KEY_BLUETOOTH,
                "State: $stateStr\nGrant Bluetooth permission for name & paired devices"
            )
            return
        }

        try {
            val name = bt.name ?: "Unnamed"
            val bonded = bt.bondedDevices?.toList().orEmpty()
            val connectedLines = mutableListOf<String>()
            for (dev in bonded) {
                val isConn = try {
                    val m = dev.javaClass.getMethod("isConnected")
                    (m.invoke(dev) as? Boolean) == true
                } catch (_: Exception) {
                    false
                }
                val batReflect = try {
                    val m = dev.javaClass.getMethod("getBatteryLevel")
                    (m.invoke(dev) as? Int)?.takeIf { it in 0..100 }
                } catch (_: Exception) {
                    null
                }
                val bat = btBatteryLevels[dev.address] ?: batReflect
                val rssiInfo = discoveredBtMap[dev.address] ?: discoveredBleMap[dev.address] ?: ""
                val rssiPart = Regex("(-?\\d+\\s*dBm)").find(rssiInfo)?.value
                if (isConn || bat != null) {
                    val meta = mutableListOf<String>()
                    meta.add(if (bat != null) "Bat: $bat%" else "Bat: N/A")
                    if (rssiPart != null) meta.add("Sig: $rssiPart")
                    val dName = dev.name ?: dev.address
                    connectedLines.add("  • $dName [${meta.joinToString(" | ")}]")
                }
            }
            val paired = bonded.mapNotNull { it.name }
            val pairedPreview = if (paired.isEmpty()) "None" else paired.take(3).joinToString(", ") +
                if (paired.size > 3) " (+${paired.size - 3})" else ""
            val sb = StringBuilder()
            sb.append("State: $stateStr   Adapter: $name")
            if (connectedLines.isNotEmpty()) {
                sb.append("\nConnected (${connectedLines.size}):\n").append(connectedLines.joinToString("\n"))
            }
            sb.append("\nPaired (${paired.size}): $pairedPreview")
            updateItemValue(KEY_BLUETOOTH, sb.toString())
        } catch (e: Exception) {
            updateItemValue(KEY_BLUETOOTH, "State: $stateStr\nDetails unavailable: ${e.message}")
        }
    }

    // --- NFC ---
    private fun updateNfcStatus() {
        val nfc = nfcAdapter
        if (nfc == null) {
            updateItemValue(KEY_NFC, "Not supported on this variant")
            return
        }
        val state = if (nfc.isEnabled) "ENABLED (Ready)" else "DISABLED (Turn on in Settings)"
        updateItemValue(KEY_NFC, "Supported: YES\nState: $state")
    }

    // --- Fingerprint / Biometric ---
    private fun updateBiometricStatus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bm = getSystemService(Context.BIOMETRIC_SERVICE) as? BiometricManager
            val result = bm?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            val statusText = when (result) {
                BiometricManager.BIOMETRIC_SUCCESS -> "Hardware ready & enrolled"
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "Hardware present (none enrolled)"
                BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "No strong biometric hardware"
                BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "Hardware temporarily unavailable"
                else -> "Status unknown"
            }
            updateItemValue(KEY_BIOMETRIC, "State: $statusText")
        } else {
            val hasFp = packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
            updateItemValue(KEY_BIOMETRIC, "Fingerprint hardware: ${if (hasFp) "YES" else "NO"}")
        }
    }

    // --- Camera ---
    private fun updateCameraStatus() {
        val cm = cameraManager
        val permGranted = hasPermission(Manifest.permission.CAMERA)
        val permLabel = if (permGranted) "Granted" else "Not granted"
        if (cm == null) {
            updateItemValue(KEY_CAMERA, "CameraManager unavailable (Permission: $permLabel)")
            return
        }
        try {
            val ids = cm.cameraIdList
            if (ids.isEmpty()) {
                updateItemValue(KEY_CAMERA, "No cameras reported\nPermission: $permLabel")
                return
            }
            val details = ids.map { id ->
                val chars = cm.getCameraCharacteristics(id)
                val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_BACK -> "Back"
                    CameraCharacteristics.LENS_FACING_FRONT -> "Front"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "External"
                    else -> "Unknown"
                }
                val flash = if (chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) "Flash" else "No flash"
                val size = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                val mpText = if (size != null) {
                    val mp = (size.width.toLong() * size.height.toLong()) / 1_000_000.0
                    String.format(Locale.US, " %.1fMP", mp)
                } else ""
                val level = when (chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "L3"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                    else -> "N/A"
                }
                "ID $id: $facing$mpText • $flash • $level"
            }
            updateItemValue(
                KEY_CAMERA,
                "Cameras: ${ids.size} (Permission: $permLabel)\n" + details.joinToString("\n")
            )
        } catch (e: Exception) {
            updateItemValue(KEY_CAMERA, "Permission: $permLabel\nDetails unavailable: ${e.message}")
        }
    }

    // --- Microphone ---
    private fun updateMicrophoneStatus() {
        val hasMicFeature = packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
        val permGranted = hasPermission(Manifest.permission.RECORD_AUDIO)
        val permLabel = if (permGranted) "Granted" else "Not granted"
        val am = audioManager
        if (am == null) {
            updateItemValue(
                KEY_MICROPHONE,
                "Hardware: ${if (hasMicFeature) "YES" else "NO"} • Permission: $permLabel"
            )
            return
        }
        val muteStr = if (am.isMicrophoneMute) "MUTED" else "ACTIVE"
        val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val inputSummary = if (inputs.isEmpty()) {
            "None detected"
        } else {
            inputs.joinToString(", ") { dev ->
                val typeName = when (dev.type) {
                    AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in"
                    AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired"
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
                    else -> "Input"
                }
                val rates = dev.sampleRates
                if (rates.isNotEmpty()) "$typeName (${rates.maxOrNull() ?: 0}Hz)" else typeName
            }
        }
        updateItemValue(
            KEY_MICROPHONE,
            "Hardware: ${if (hasMicFeature) "YES" else "NO"} • State: $muteStr • Permission: $permLabel\nInputs (${inputs.size}): $inputSummary"
        )
    }

    // --- Background Service & Battery Optimization ---
    private fun updateBgServiceButton() {
        val running = DataLogger.isBgRunning(this)
        btnBgService.setText(if (running) R.string.bg_stop else R.string.bg_start)
    }

    private fun toggleBackgroundService() {
        val running = DataLogger.isBgRunning(this)
        val svcIntent = Intent(this, MonitorForegroundService::class.java)
        if (running) {
            stopService(svcIntent)
            DataLogger.setBgRunning(this, false)
            Toast.makeText(this, "Background logging stopped", Toast.LENGTH_SHORT).show()
        } else {
            ContextCompat.startForegroundService(this, svcIntent)
            DataLogger.setBgRunning(this, true)
            Toast.makeText(this, "Background logging started (every 30s)", Toast.LENGTH_SHORT).show()
        }
        updateBgServiceButton()
    }

    private fun requestBatteryOptimizationExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Already excluded from battery optimization", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, "Unable to open battery settings: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // --- Gmail Login & Google Sheets Sync ---
    private fun showGmailSheetsDialog() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        val currentGmail = DataLogger.getGmail(this)
        val tvAccount = TextView(this).apply {
            text = if (currentGmail.isNotBlank()) "Gmail: $currentGmail" else "Gmail: Not selected"
            textSize = 13f
            setPadding(0, 0, 0, pad / 2)
        }
        container.addView(tvAccount)

        val btnPickGmail = MaterialButton(this).apply {
            text = if (currentGmail.isNotBlank()) "Switch Gmail Account" else "Login / Select Gmail"
            setOnClickListener {
                try {
                    val intent = AccountManager.newChooseAccountIntent(
                        null,
                        null,
                        arrayOf("com.google"),
                        null,
                        null,
                        null,
                        null
                    )
                    gmailPickerLauncher.launch(intent)
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Account picker unavailable: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
        container.addView(btnPickGmail)

        val tvTsStatus = TextView(this).apply {
            text = "ThingSpeak Ch ${ThingSpeakClient.DEFAULT_CHANNEL_ID}: ${ThingSpeakClient.getLastSync(this@MainActivity)}"
            textSize = 11.5f
            setPadding(0, pad / 4, 0, pad / 4)
        }
        container.addView(tvTsStatus)

        val etTsKey = EditText(this).apply {
            hint = "ThingSpeak Write API Key"
            setText(ThingSpeakClient.getWriteApiKey(this@MainActivity))
            textSize = 12f
        }
        container.addView(etTsKey)

        val tvLastSync = TextView(this).apply {
            text = "Status: ${DataLogger.getLastSync(this@MainActivity)}"
            textSize = 11.5f
            setPadding(0, pad / 4, 0, pad / 4)
        }
        container.addView(tvLastSync)

        val tvUrlLabel = TextView(this).apply {
            text = "Google Sheets Web App URL (Apps Script):"
            textSize = 12f
            setPadding(0, pad / 2, 0, 4)
        }
        container.addView(tvUrlLabel)

        val etUrl = EditText(this).apply {
            hint = "https://script.google.com/macros/s/.../exec"
            setText(DataLogger.getSheetsUrl(this@MainActivity))
            textSize = 12f
        }
        container.addView(etUrl)

        val btnScriptHelp = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = "Copy Apps Script Setup Code"
            setOnClickListener {
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("Apps Script", DataLogger.APPS_SCRIPT_TEMPLATE))
                Toast.makeText(this@MainActivity, "Apps Script copied! Paste in Sheets → Extensions → Apps Script", Toast.LENGTH_LONG).show()
            }
        }
        container.addView(btnScriptHelp)

        MaterialAlertDialogBuilder(this)
            .setTitle("Gmail & Google Sheets Sync")
            .setView(container)
            .setPositiveButton("Save & Sync Now") { _, _ ->
                ThingSpeakClient.setWriteApiKey(this, etTsKey.text.toString())
                DataLogger.setSheetsUrl(this, etUrl.text.toString())
                syncAllCurrentDataNow()
            }
            .setNeutralButton("Save CSV Only") { _, _ ->
                ThingSpeakClient.setWriteApiKey(this, etTsKey.text.toString())
                DataLogger.setSheetsUrl(this, etUrl.text.toString())
                val rows = buildAllLogRows()
                val saved = DataLogger.appendRowsToCsv(this, rows)
                Toast.makeText(this, "Saved $saved rows to offline CSV", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun buildAllLogRows(): List<LogRow> {
        val rows = mutableListOf<LogRow>()
        for (item in items) {
            val cat = if (item.isSystem) "SYSTEM" else "SENSOR"
            rows.add(DataLogger.makeRow(this, cat, item.displayName, item.badge, item.key, item.meta, item.valueText))
        }
        return rows
    }

    private fun syncAllCurrentDataNow() {
        val rows = buildAllLogRows()
        val saved = DataLogger.appendRowsToCsv(this, rows)
        if (DataLogger.getSheetsUrl(this).isBlank()) {
            Toast.makeText(this, "Saved $saved rows offline CSV (set Sheets URL to sync online)", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Saved $saved rows offline. Syncing to Sheets…", Toast.LENGTH_SHORT).show()
        DataLogger.postRowsToSheets(this, rows) { ok, msg ->
            runOnUiThread {
                Toast.makeText(this, if (ok) "Google Sheets: $msg" else "Offline OK ($saved rows). $msg", Toast.LENGTH_LONG).show()
            }
        }
    }

    // --- Offline CSV Export Dialog ---
    private fun showCsvDialog() {
        val file = DataLogger.getCsvFile(this)
        val count = DataLogger.getCsvRowCount(this)
        val sizeKb = if (file.exists()) file.length() / 1024L else 0L
        val msg = "File: ${file.name}\nRows saved: $count\nSize: ${sizeKb} KB\nPath: ${file.absolutePath}"

        MaterialAlertDialogBuilder(this)
            .setTitle("Offline CSV Log")
            .setMessage(msg)
            .setPositiveButton("Share CSV") { _, _ ->
                if (!file.exists() || count == 0) {
                    val saved = DataLogger.appendRowsToCsv(this, buildAllLogRows())
                    Toast.makeText(this, "Captured $saved rows first", Toast.LENGTH_SHORT).show()
                }
                try {
                    val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Share sensor_log.csv"))
                } catch (e: Exception) {
                    Toast.makeText(this, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Capture Now") { _, _ ->
                val saved = DataLogger.appendRowsToCsv(this, buildAllLogRows())
                Toast.makeText(this, "Saved $saved rows to CSV", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Clear CSV") { _, _ ->
                DataLogger.clearCsv(this)
                Toast.makeText(this, "Offline CSV cleared", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    // --- Nearby Radio Scanner (Wi-Fi, Bluetooth, BLE, Cellular RF, NFC) ---
    @SuppressLint("MissingPermission")
    private fun handleBluetoothDeviceFound(intent: Intent) {
        @Suppress("DEPRECATION")
        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
        if (device != null && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hasPermission(Manifest.permission.BLUETOOTH_CONNECT))) {
            val addr = device.address ?: return
            val name = device.name ?: "BT Device"
            val rssiText = if (rssi != Short.MIN_VALUE.toInt()) "$rssi dBm" else "N/A"
            discoveredBtMap[addr] = "$name ($addr) • $rssiText"
            if (rssi != Short.MIN_VALUE.toInt()) smartMusicPlayer?.updateBtRssi(addr, rssi)
            updateNearbyRadiosCard()
        }
    }

    @SuppressLint("MissingPermission")
    private fun scanAndSaveNearbyRadios() {
        val radioRows = mutableListOf<LogRow>()
        val bt = bluetoothAdapter

        // 1. Trigger Wi-Fi scan
        try {
            @Suppress("DEPRECATION")
            wifiManager.startScan()
            val results = wifiManager.scanResults ?: emptyList()
            for (r in results) {
                val band = if (r.frequency in 4900..5900) "5GHz" else "2.4GHz"
                radioRows.add(
                    DataLogger.makeRow(
                        this,
                        "RADIO_SCAN",
                        r.SSID.ifBlank { "<hidden>" },
                        "WIFI",
                        r.BSSID ?: "",
                        "$band ${r.frequency}MHz ${r.level}dBm",
                        r.capabilities ?: ""
                    )
                )
            }
        } catch (_: Exception) {}

        // 2. Classic BT discovery + BLE scan
        try {
            if (bt != null && bt.isEnabled) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                    for (d in bt.bondedDevices) {
                        val addr = d.address ?: continue
                        val name = d.name ?: "Paired BT"
                        discoveredBtMap[addr] = "$name ($addr) • Bonded"
                        radioRows.add(DataLogger.makeRow(this, "RADIO_SCAN", name, "BT_PAIRED", addr, "Bonded", "type=${d.type}"))
                    }
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hasPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                    bt.startDiscovery()
                    bleScanner = bt.bluetoothLeScanner
                    if (!isBleScanning && bleScanner != null) {
                        isBleScanning = true
                        bleScanner?.startScan(bleScanCallback)
                        refreshHandler.postDelayed({
                            try {
                                bleScanner?.stopScan(bleScanCallback)
                            } catch (_: Exception) {}
                            isBleScanning = false
                            val bleRows = discoveredBleMap.entries.map { (addr, desc) ->
                                DataLogger.makeRow(this, "RADIO_SCAN", desc.substringBefore(" ("), "BLE", addr, "BLE scan", desc)
                            }
                            if (bleRows.isNotEmpty()) {
                                DataLogger.appendRowsToCsv(this, bleRows)
                                if (DataLogger.getSheetsUrl(this).isNotBlank()) {
                                    DataLogger.postRowsToSheets(this, bleRows)
                                }
                            }
                            updateNearbyRadiosCard()
                        }, 6000L)
                    }
                }
            }
        } catch (_: Exception) {}

        // 3. Cellular / RF towers
        try {
            if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
                val cells = telephonyManager.allCellInfo ?: emptyList()
                for (c in cells) {
                    val info = when {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && c is CellInfoNr -> "5G NR dBm=${c.cellSignalStrength.dbm}"
                        c is CellInfoLte -> "LTE pci=${c.cellIdentity.pci} dBm=${c.cellSignalStrength.dbm}"
                        c is CellInfoWcdma -> "WCDMA psc=${c.cellIdentity.psc} dBm=${c.cellSignalStrength.dbm}"
                        c is CellInfoGsm -> "GSM cid=${c.cellIdentity.cid} dBm=${c.cellSignalStrength.dbm}"
                        else -> c.javaClass.simpleName
                    }
                    radioRows.add(
                        DataLogger.makeRow(
                            this,
                            "RADIO_SCAN",
                            "Cell Tower",
                            "RF",
                            if (c.isRegistered) "Registered" else "Neighbor",
                            "Cellular",
                            info
                        )
                    )
                }
            }
        } catch (_: Exception) {}

        // 4. Save immediately to CSV & Google Sheets
        if (radioRows.isNotEmpty()) {
            DataLogger.appendRowsToCsv(this, radioRows)
            if (DataLogger.getSheetsUrl(this).isNotBlank()) {
                DataLogger.postRowsToSheets(this, radioRows)
            }
        }
        updateNearbyRadiosCard()
        Toast.makeText(this, "Scanning BT/BLE/Wi-Fi/RF… saved ${radioRows.size} entries to CSV", Toast.LENGTH_SHORT).show()
    }

    @SuppressLint("MissingPermission")
    private fun updateNearbyRadiosCard() {
        val wifiCount = try { wifiManager.scanResults?.size ?: 0 } catch (_: Exception) { 0 }
        val cellCount = try {
            if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) telephonyManager.allCellInfo?.size ?: 0 else 0
        } catch (_: Exception) { 0 }
        val btPreview = discoveredBtMap.values.take(3).joinToString("\n  • ")
        val blePreview = discoveredBleMap.values.take(3).joinToString("\n  • ")

        val sb = StringBuilder()
        sb.append("Wi-Fi nearby: $wifiCount • RF Towers: $cellCount\n")
        sb.append("BT devices: ${discoveredBtMap.size} • BLE devices: ${discoveredBleMap.size}\n")
        sb.append("NFC last tag: $lastNfcTagText")
        if (btPreview.isNotBlank()) sb.append("\nBT: • $btPreview")
        if (blePreview.isNotBlank()) sb.append("\nBLE: • $blePreview")
        updateItemValue(KEY_NEARBY_RADIOS, sb.toString())
    }

    // --- v7.0: Unrestricted Data, Google TTS (HI/EN), App Uninstaller & Diagnostics ---
    private fun getBackgroundDataStatusLabel(): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                when (cm.restrictBackgroundStatus) {
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> "Restricted (Data Saver ON)"
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> "Unrestricted (Whitelisted)"
                    ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED -> "Allowed (Data Saver OFF)"
                    else -> "Unknown"
                }
            } else {
                "Not applicable (< Android 7)"
            }
        } catch (_: Exception) {
            "Unavailable"
        }
    }

    private fun openUnrestrictedDataSettings() {
        val opened = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val i = Intent(
                    Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
                startActivity(i)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
        if (!opened) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open app settings", Toast.LENGTH_SHORT).show()
                return
            }
        }
        Toast.makeText(
            this,
            "Enable 'Unrestricted data usage' under Mobile data & Wi-Fi",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun isVoiceAvailable(locale: Locale): Boolean {
        if (!ttsReady) return false
        return try {
            val voices = tts?.voices ?: return false
            voices.any { v ->
                v.locale.language.equals(locale.language, ignoreCase = true) &&
                    v.locale.country.equals(locale.country, ignoreCase = true) &&
                    v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun speakStatus(locale: Locale, message: String) {
        val engine = tts
        if (!ttsReady || engine == null) {
            Toast.makeText(this, "TTS engine is still initializing…", Toast.LENGTH_SHORT).show()
            return
        }
        val res = engine.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            Toast.makeText(
                this,
                "Voice pack missing for ${locale.displayName}. Opening TTS installer…",
                Toast.LENGTH_LONG
            ).show()
            try {
                startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
            } catch (_: Exception) { }
            return
        }
        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, "spark_tts_test")
    }

    // --- v13.0: DND Toggle, BT Battery/Signal Receiver, BG Apps Killer & Auto-Startup Manager ---
    private fun registerBtStatusReceiver() {
        if (btStatusReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED")
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(btStatusReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(btStatusReceiver, filter)
            }
            btStatusReceiverRegistered = true
        } catch (_: Exception) {}
    }

    private fun updateDndButtonLabel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val isOn = nm.isNotificationPolicyAccessGranted &&
            nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        btnDnd.text = if (isOn) "DND: ON" else "DND: OFF"
    }

    private fun toggleDnd() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            Toast.makeText(
                this,
                "Grant Do Not Disturb access for Spark 20 Pro 5G Monitor",
                Toast.LENGTH_LONG
            ).show()
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open DND settings", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val turningOn = nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
        smartMusicPlayer?.suppressTransientFocusLoss(2500L)
        nm.setInterruptionFilter(
            if (turningOn) NotificationManager.INTERRUPTION_FILTER_NONE
            else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        updateDndButtonLabel()
        Toast.makeText(this, if (turningOn) "DND turned ON" else "DND turned OFF", Toast.LENGTH_SHORT).show()
    }

    private fun showBackgroundAppsDialog() {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val pm = packageManager

        val runningSet = try {
            am.runningAppProcesses?.mapNotNull { it.processName }?.toSet().orEmpty()
        } catch (_: Exception) {
            emptySet()
        }

        val userApps = try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && it.packageName != packageName }
                .map { ai ->
                    val label = pm.getApplicationLabel(ai).toString()
                    val isRunning = runningSet.contains(ai.packageName)
                    Triple(label, ai.packageName, isRunning)
                }
                .sortedWith(compareByDescending<Triple<String, String, Boolean>> { it.third }.thenBy { it.first.lowercase(Locale.US) })
        } catch (_: Exception) {
            emptyList()
        }

        if (userApps.isEmpty()) {
            Toast.makeText(this, "No background user apps found", Toast.LENGTH_SHORT).show()
            return
        }

        val rows = mutableListOf("⚡ Kill All Background Apps (${userApps.size})")
        rows.addAll(userApps.map { (name, pkg, run) ->
            val tag = if (run) " [Running]" else ""
            "$name$tag\n$pkg"
        })

        MaterialAlertDialogBuilder(this)
            .setTitle("Background Apps (Tap to Kill)")
            .setItems(rows.toTypedArray()) { _, idx ->
                if (idx == 0) {
                    var count = 0
                    for ((_, pkg, _) in userApps) {
                        try {
                            am.killBackgroundProcesses(pkg)
                            count++
                        } catch (_: Exception) {}
                    }
                    Toast.makeText(this, "Sent kill signal to $count background apps", Toast.LENGTH_SHORT).show()
                } else {
                    val (appName, pkg, _) = userApps[idx - 1]
                    MaterialAlertDialogBuilder(this)
                        .setTitle(appName)
                        .setItems(arrayOf("Kill Background Process", "Open App Info (Force Stop)")) { _, action ->
                            if (action == 0) {
                                try {
                                    am.killBackgroundProcesses(pkg)
                                    Toast.makeText(this, "Killed background process: $appName", Toast.LENGTH_SHORT).show()
                                } catch (_: Exception) {
                                    Toast.makeText(this, "Could not kill $appName", Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                try {
                                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
                                } catch (_: Exception) {}
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAutoStartAppsDialog() {
        val pm = packageManager
        val bootIntent = Intent(Intent.ACTION_BOOT_COMPLETED)
        val receivers = try {
            pm.queryBroadcastReceivers(bootIntent, 0).orEmpty()
        } catch (_: Exception) {
            emptyList()
        }

        val unique = linkedMapOf<String, Pair<String, Boolean>>()
        for (ri in receivers) {
            val ai = ri.activityInfo?.applicationInfo ?: continue
            val pkg = ai.packageName
            if (unique.containsKey(pkg)) continue
            val isUser = (ai.flags and ApplicationInfo.FLAG_SYSTEM) == 0
            val label = try {
                pm.getApplicationLabel(ai).toString()
            } catch (_: Exception) {
                pkg
            }
            unique[pkg] = label to isUser
        }

        val sorted = unique.entries
            .sortedWith(compareByDescending<Map.Entry<String, Pair<String, Boolean>>> { it.value.second }.thenBy { it.value.first.lowercase(Locale.US) })

        val rows = mutableListOf("Open System Auto-Start / Apps Settings")
        rows.addAll(sorted.map { (pkg, pair) ->
            val kind = if (pair.second) "[User]" else "[System]"
            "${pair.first} $kind\n$pkg"
        })

        MaterialAlertDialogBuilder(this)
            .setTitle("Auto-Startup Apps (${sorted.size})")
            .setItems(rows.toTypedArray()) { _, idx ->
                if (idx == 0) {
                    val opened = try {
                        startActivity(Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS))
                        true
                    } catch (_: Exception) {
                        false
                    }
                    if (!opened) {
                        try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
                    }
                } else {
                    val entry = sorted[idx - 1]
                    try {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${entry.key}")))
                        Toast.makeText(this, "Manage battery / auto-start for ${entry.value.first}", Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {
                        Toast.makeText(this, "Could not open app info", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun getOrCreateMusicPlayer(): SmartMusicPlayer {
        return smartMusicPlayer ?: SmartMusicPlayer(applicationContext).also {
            smartMusicPlayer = it
        }
    }

    private fun showMusicPlayerDialog() {
        val player = getOrCreateMusicPlayer()
        if (!player.hasAudioPermission()) {
            Toast.makeText(this, "Please grant Audio / Media permission first", Toast.LENGTH_LONG).show()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requestPermissions(arrayOf(Manifest.permission.READ_MEDIA_AUDIO), 901)
            } else {
                requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 901)
            }
            return
        }

        if (player.getTracks().isEmpty()) {
            player.refreshTracks()
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 28, 40, 24)
        }

        val fmtTime: (Long) -> String = { ms ->
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val hrs = totalSec / 3600L
            val mins = (totalSec % 3600L) / 60L
            val secs = totalSec % 60L
            if (hrs > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
            } else {
                String.format(Locale.US, "%d:%02d", mins, secs)
            }
        }

        val infoCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 22, 28, 22)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF1F2937.toInt())
                cornerRadius = 18f
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val tvOutput = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFF93C5FD.toInt())
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvStateBadge = TextView(this).apply {
            textSize = 10.5f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, Typeface.BOLD)
            setPadding(16, 6, 16, 6)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF4B5563.toInt())
                cornerRadius = 999f
            }
        }
        headerRow.addView(tvOutput)
        headerRow.addView(tvStateBadge)

        val tvRouteMeta = TextView(this).apply {
            textSize = 11f
            setTextColor(0xFF7DD3FC.toInt())
            setPadding(0, 4, 0, 2)
        }
        val tvSleep = TextView(this).apply {
            textSize = 10.5f
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, 2, 0, 10)
        }
        val tvTrack = TextView(this).apply {
            textSize = 16.5f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, Typeface.BOLD)
        }
        val tvArtist = TextView(this).apply {
            textSize = 12.5f
            setTextColor(0xFFD1D5DB.toInt())
            setPadding(0, 2, 0, 8)
        }

        val seekBar = android.widget.SeekBar(this).apply {
            max = 1000
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(0xFF38BDF8.toInt())
            thumbTintList = android.content.res.ColorStateList.valueOf(0xFF38BDF8.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF374151.toInt())
        }
        val timeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(4, 2, 4, 8)
        }
        val tvElapsed = TextView(this).apply {
            text = "0:00"
            textSize = 11f
            setTextColor(0xFFE5E7EB.toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvTotal = TextView(this).apply {
            text = "0:00"
            textSize = 11f
            setTextColor(0xFF9CA3AF.toInt())
        }
        timeRow.addView(tvElapsed)
        timeRow.addView(tvTotal)

        val tvStatus = TextView(this).apply {
            textSize = 11.5f
            setTextColor(0xFFFCD34D.toInt())
            setTypeface(null, Typeface.BOLD)
        }

        infoCard.addView(headerRow)
        infoCard.addView(tvRouteMeta)
        infoCard.addView(tvSleep)
        infoCard.addView(tvTrack)
        infoCard.addView(tvArtist)
        infoCard.addView(seekBar)
        infoCard.addView(timeRow)
        infoCard.addView(tvStatus)
        container.addView(infoCard)

        val btnBtConnect = MaterialButton(this).apply {
            text = "Connect to Bluetooth"
            textSize = 12f
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFD32F2F.toInt())
            cornerRadius = 12
        }
        val btLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 18, 0, 8)
        }
        container.addView(btnBtConnect, btLp)

        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            setMargins(4, 0, 4, 0)
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 4, 0, 4)
        }
        val btnPrev = MaterialButton(this).apply {
            text = "Prev"
            textSize = 12f
            cornerRadius = 10
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFD32F2F.toInt())
        }
        val btnPlayPause = MaterialButton(this).apply {
            text = "Play"
            textSize = 12f
            cornerRadius = 10
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFD32F2F.toInt())
        }
        val btnNext = MaterialButton(this).apply {
            text = "Next"
            textSize = 12f
            cornerRadius = 10
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFD32F2F.toInt())
        }
        btnRow.addView(btnPrev, lp)
        btnRow.addView(btnPlayPause, lp)
        btnRow.addView(btnNext, lp)
        container.addView(btnRow)

        val btnRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 6, 0, 8)
        }
        val btnList = MaterialButton(this).apply {
            text = "Tracks"
            textSize = 11f
            cornerRadius = 10
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFD32F2F.toInt())
        }
        val btnSleepToggle = MaterialButton(this).apply {
            text = "AI: ON"
            textSize = 11f
            cornerRadius = 10
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFD32F2F.toInt())
        }
        val btnTestSleep = MaterialButton(this).apply {
            text = "Test Warn"
            textSize = 11f
            cornerRadius = 10
            setTextColor(0xFFFFFFFF.toInt())
            backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFD32F2F.toInt())
        }
        btnRow2.addView(btnList, lp)
        btnRow2.addView(btnSleepToggle, lp)
        btnRow2.addView(btnTestSleep, lp)
        container.addView(btnRow2)

        val btnStopSquare = android.widget.Button(this).apply {
            text = "STOP & EXIT"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFD32F2F.toInt())
                cornerRadius = 6f
            }
            setPadding(24, 24, 24, 24)
        }
        val stopLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 14, 0, 6)
        }
        container.addView(btnStopSquare, stopLp)

        val tvNote = TextView(this).apply {
            textSize = 11f
            setPadding(0, 8, 0, 0)
            text = "en-IN TTS warns 3x after sleep or 30m continuous play, then 2m auto-exit. Music & podcasts only."
        }
        container.addView(tvNote)

        var isUserSeeking = false
        val updateProgressViews: (Long, Long) -> Unit = { posMs, durMs ->
            if (!isUserSeeking) {
                val safeDur = durMs.coerceAtLeast(0L)
                val safePos = posMs.coerceIn(0L, if (safeDur > 0L) safeDur else 0L)
                seekBar.max = safeDur.coerceAtLeast(1L).toInt()
                seekBar.progress = safePos.toInt()
                seekBar.isEnabled = player.isSeekable()
                tvElapsed.text = fmtTime(safePos)
                tvTotal.text = fmtTime(safeDur)
            }
        }

        seekBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && isUserSeeking) {
                    tvElapsed.text = fmtTime(progress.toLong())
                }
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {
                isUserSeeking = true
            }
            override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {
                isUserSeeking = false
                sb?.let { player.seekTo(it.progress.toLong()) }
            }
        })

        val refreshUi = {
            val route = player.getAudioRouteInfo()
            if (route.isBluetooth) {
                tvOutput.text = "BT: ${route.name}"
                val batText = route.batteryPct?.let {
                    if (it < 30) "$it% LOW" else "$it%"
                } ?: "N/A"
                val sigText = if (route.signalPct != null && route.signalDbm != null) {
                    "${route.signalPct}% (${route.signalDbm} dBm)"
                } else {
                    "N/A"
                }
                tvRouteMeta.text = "Battery: $batText  •  Signal: $sigText  •  MediaSession Synced"
            } else {
                tvOutput.text = route.name
                tvRouteMeta.text = "MediaSession Synced"
            }

            val stateLabel = player.getPlaybackStateLabel()
            tvStateBadge.text = stateLabel
            val badgeColor = when (stateLabel) {
                "Playing" -> 0xFF16A34A.toInt()
                "Paused" -> 0xFFD97706.toInt()
                "Buffering" -> 0xFF2563EB.toInt()
                else -> 0xFF4B5563.toInt()
            }
            (tvStateBadge.background as? android.graphics.drawable.GradientDrawable)?.setColor(badgeColor)

            tvSleep.text = player.getSleepDetectorSummary()
            val t = player.getCurrentTrack()
            if (t != null) {
                val sourceTag = if (t.isPodcast) "Local Podcast" else "Local Music"
                tvTrack.text = t.title
                tvArtist.text = "${t.artist}  •  $sourceTag"
                updateProgressViews(player.getCurrentPositionMs(), player.getDurationMs())
            } else {
                tvTrack.text = "No music / podcast tracks"
                tvArtist.text = "Add audio files or podcasts to your device"
                updateProgressViews(0L, 0L)
            }
            tvStatus.text = "Status: ${player.statusMessage}"
            btnPlayPause.text = when {
                player.isPausedForSleepCheck -> "Resume"
                player.isBuffering -> "…"
                player.isPlaying -> "Pause"
                else -> "Play"
            }
            btnSleepToggle.text = if (player.sleepDetectEnabled) "AI: ON" else "AI: OFF"
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Smart Music Player v15.1")
            .setView(container)
            .setNegativeButton("Hide", null)
            .create()

        dialog.setOnDismissListener {
            if (player.listener != null) {
                player.listener = null
            }
        }

        player.listener = object : SmartMusicPlayer.Listener {
            override fun onStateChanged() {
                runOnUiThread {
                    if (dialog.isShowing) refreshUi()
                }
            }
            override fun onProgressTick(positionMs: Long, durationMs: Long) {
                runOnUiThread {
                    if (dialog.isShowing) updateProgressViews(positionMs, durationMs)
                }
            }
            override fun onAutoExited() {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Music player closed automatically", Toast.LENGTH_SHORT).show()
                    if (dialog.isShowing) dialog.dismiss()
                }
            }
        }

        btnBtConnect.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Could not open Bluetooth settings", Toast.LENGTH_SHORT).show()
            }
        }
        btnPrev.setOnClickListener { player.prevTrack() }
        btnPlayPause.setOnClickListener { player.togglePlayPause() }
        btnNext.setOnClickListener { player.nextTrack() }
        btnSleepToggle.setOnClickListener {
            player.sleepDetectEnabled = !player.sleepDetectEnabled
            refreshUi()
        }
        btnTestSleep.setOnClickListener {
            player.triggerSleepCheck("Manual test check")
        }
        btnStopSquare.setOnClickListener {
            player.stopAndRelease()
            dialog.dismiss()
        }
        btnList.setOnClickListener {
            val all = player.refreshTracks()
            if (all.isEmpty()) {
                Toast.makeText(this, "No music/podcasts found", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val names = all.map {
                val tag = if (it.isPodcast) " [Podcast]" else ""
                "${it.title}$tag — ${it.artist}"
            }.toTypedArray()
            MaterialAlertDialogBuilder(this)
                .setTitle("Music & Podcasts (${all.size})")
                .setItems(names) { _, idx ->
                    player.playIndex(idx)
                }
                .setNegativeButton("Close", null)
                .show()
        }

        refreshUi()
        dialog.show()
    }

    private fun showSheetsSyncIntervalDialog() {
        val current = DataLogger.getSheetsSyncIntervalMin(this)
        val queued = DataLogger.getPendingSheetsCount()
        val options = arrayOf(
            "Every 1 minute  (~1,440 calls/day)",
            "Every 2 minutes  (~720 calls/day)",
            "Every 3 minutes  (~480 calls/day)",
            "Every 4 minutes  (~360 calls/day)",
            "Every 5 minutes  (~288 calls/day — recommended)",
            "Flush queued batch now ($queued rows pending)"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Google Sheets Batch Sync (Current: ${current}m)")
            .setItems(options) { _, idx ->
                if (idx in 0..4) {
                    val mins = idx + 1
                    DataLogger.setSheetsSyncIntervalMin(this, mins)
                    btnSheetsSync.text = "Sync: ${mins}m"
                    updateSummaryHeader()
                    Toast.makeText(
                        this,
                        "Google Sheets batch sync set to every $mins min",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    if (DataLogger.getSheetsUrl(this).isBlank()) {
                        Toast.makeText(this, "Set Google Sheets URL first", Toast.LENGTH_SHORT).show()
                    } else if (DataLogger.getPendingSheetsCount() == 0) {
                        Toast.makeText(this, "No queued rows waiting", Toast.LENGTH_SHORT).show()
                    } else {
                        DataLogger.flushSheetsBatchIfDue(this, force = true) { ok, msg ->
                            runOnUiThread {
                                Toast.makeText(this, if (ok) "Batch flushed: $msg" else "Flush failed: $msg", Toast.LENGTH_SHORT).show()
                                updateSummaryHeader()
                            }
                        }
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showTtsManagerDialog() {
        val hiLocale = Locale("hi", "IN")
        val enLocale = Locale("en", "IN")
        val hiReady = if (isVoiceAvailable(hiLocale)) "Installed" else "Not installed / Download"
        val enReady = if (isVoiceAvailable(enLocale)) "Installed" else "Not installed / Download"
        val tsStatus = if (ThingSpeakClient.getWriteApiKey(this).isNotBlank()) "active" else "inactive"
        val rows = DataLogger.getCsvRowCount(this)

        val batAlertOn = DataLogger.isBatteryVoiceAlertEnabled(this)
        val batAlertLabel = if (batAlertOn) "ON" else "OFF"
        val options = arrayOf(
            "1. Download / Manage TTS Voices (Android)",
            "2. Open Android Text-to-Speech Settings",
            "3. Test Hindi (India) Voice  [$hiReady]",
            "4. Test English (India) Voice  [$enReady]",
            "5. Open Speech Services by Google (Play Store)",
            "6. Low Battery Voice Alert (<30%, 5m, Shiva): [$batAlertLabel]",
            "7. Test Shiva Low Battery Voice Reminder"
        )

        MaterialAlertDialogBuilder(this)
            .setTitle("Google TTS (India HI / EN)")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> try {
                        startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                    } catch (_: Exception) {
                        Toast.makeText(this, "TTS installer not available", Toast.LENGTH_SHORT).show()
                    }
                    1 -> try {
                        startActivity(Intent("com.android.settings.TTS_SETTINGS"))
                    } catch (_: Exception) {
                        try {
                            startActivity(Intent(Settings.ACTION_SETTINGS))
                        } catch (_: Exception) { }
                    }
                    2 -> speakStatus(
                        hiLocale,
                        "नमस्ते। स्पार्क 20 प्रो 5जी सेंसर मॉनिटर तैयार है। थिंगस्पीक सिंक $tsStatus है। लोकल सीएसवी में $rows रिकॉर्ड हैं।"
                    )
                    3 -> speakStatus(
                        enLocale,
                        "Spark 20 Pro 5G Sensor Monitor is running. ThingSpeak sync is $tsStatus. Local CSV has $rows rows."
                    )
                    4 -> {
                        try {
                            startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse("market://details?id=com.google.android.tts")
                                )
                            )
                        } catch (_: Exception) {
                            try {
                                startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.tts")
                                    )
                                )
                            } catch (_: Exception) {
                                Toast.makeText(this, "Could not open Play Store", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    5 -> {
                        val next = !DataLogger.isBatteryVoiceAlertEnabled(this)
                        DataLogger.setBatteryVoiceAlertEnabled(this, next)
                        Toast.makeText(
                            this,
                            "Low battery voice alert for Shiva: " + if (next) "ON (<30%, every 5m)" else "OFF",
                            Toast.LENGTH_SHORT
                        ).show()
                        updateDiagnosticsCard()
                    }
                    6 -> speakStatus(
                        enLocale,
                        "Shiva, your battery is below 30 percent. Please charge your phone."
                    )
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showAppUninstallerDialog() {
        val pm = packageManager
        val userApps = try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && it.packageName != packageName }
                .map { pm.getApplicationLabel(it).toString() to it.packageName }
                .sortedBy { it.first.lowercase(Locale.US) }
        } catch (_: Exception) {
            emptyList()
        }

        if (userApps.isEmpty()) {
            Toast.makeText(this, "No removable user apps found", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = userApps.map { (name, pkg) -> "$name\n$pkg" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Uninstall Apps (${userApps.size})")
            .setItems(labels) { _, idx ->
                val (appName, pkg) = userApps[idx]
                try {
                    val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))
                    startActivity(intent)
                    Toast.makeText(this, "Confirm uninstall for $appName", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(this, "Cannot launch uninstaller for $appName", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun updateDiagnosticsCard() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOpt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && pm.isIgnoringBatteryOptimizations(packageName)) {
            "Unrestricted (OK)"
        } else {
            "Optimized (Tap Battery Opt)"
        }
        val bgData = getBackgroundDataStatusLabel()
        val hiOk = if (isVoiceAvailable(Locale("hi", "IN"))) "HI: OK" else "HI: Missing"
        val enOk = if (isVoiceAvailable(Locale("en", "IN"))) "EN: OK" else "EN: Missing"
        val tsSync = ThingSpeakClient.getLastSync(this).ifBlank { "Waiting…" }
        val sheetsSync = DataLogger.getLastSync(this).ifBlank { "Local CSV only" }
        val rows = DataLogger.getCsvRowCount(this)

        val sb = StringBuilder()
        sb.append("Battery Opt: $batteryOpt\n")
        sb.append("Bg Data: $bgData\n")
        sb.append("Google TTS: $hiOk • $enOk\n")
        sb.append("ThingSpeak: $tsSync\n")
        val syncMin = DataLogger.getSheetsSyncIntervalMin(this)
        val queued = DataLogger.getPendingSheetsCount()
        val batAlert = if (DataLogger.isBatteryVoiceAlertEnabled(this)) "ON (<30%, 5m, Shiva)" else "OFF"
        sb.append("Sheets Batch: Every ${syncMin}m ($queued queued)\n")
        sb.append("Battery Voice Alert: $batAlert\n")
        sb.append("Sheets/CSV: $sheetsSync ($rows rows)")
        updateItemValue(KEY_DIAGNOSTICS, sb.toString())
    }

    // --- One-Shot Sensor Snapshot List ---
    private fun buildSnapshotReport(): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val sb = StringBuilder()
        sb.appendLine("Spark 20 Pro 5G Sensor Snapshot")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("Captured: $ts")
        sb.appendLine()

        val systemItems = items.filter { it.isSystem }
        val sensorItems = items.filter { !it.isSystem }

        sb.appendLine("SYSTEM & MEDIA MODULES (${systemItems.size})")
        sb.appendLine("----------------------------")
        systemItems.forEachIndexed { i, item ->
            sb.appendLine("${i + 1}. ${item.displayName} [${item.badge}]")
            item.valueText.lines().forEach { line -> sb.appendLine("   $line") }
        }

        sb.appendLine()
        sb.appendLine("HARDWARE & VIRTUAL SENSORS (${sensorItems.size})")
        sb.appendLine("----------------------------")
        sensorItems.forEachIndexed { i, item ->
            sb.appendLine("${i + 1}. ${item.displayName} [${item.badge}]")
            sb.appendLine("   Meta: ${item.meta}")
            item.valueText.lines().forEach { line -> sb.appendLine("   Value: $line") }
        }

        return sb.toString().trimEnd()
    }

    private fun showSensorSnapshotDialog() {
        updateDeviceMemoryAndDisplay()
        updateBatterySnapshot()
        updateWifiStatus()
        updateCellularStatus()
        updateBluetoothStatus()
        updateNfcStatus()
        updateBiometricStatus()
        updateCameraStatus()
        updateMicrophoneStatus()

        val report = buildSnapshotReport()
        val pad = (16 * resources.displayMetrics.density).toInt()
        val textView = TextView(this).apply {
            text = report
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(pad, pad, pad, pad)
        }
        val scrollView = ScrollView(this).apply {
            addView(textView)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Sensor Info List (${items.size} items)")
            .setView(scrollView)
            .setPositiveButton("Copy") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Sensor Info List", report))
                Toast.makeText(this, "Sensor list copied", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Share") { _, _ ->
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Spark 20 Pro 5G Sensor List")
                    putExtra(Intent.EXTRA_TEXT, report)
                }
                startActivity(Intent.createChooser(shareIntent, "Share Sensor List"))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // --- Hardware & Virtual Sensors ---
    override fun onSensorChanged(event: SensorEvent) {
        if (isPaused) return

        val key = sensorKeyMap[event.sensor] ?: return
        val now = System.currentTimeMillis()
        val last = lastSensorUpdateMs[key] ?: 0L
        if (now - last < minUiIntervalMs) return
        lastSensorUpdateMs[key] = now

        val formatted = formatSensorValues(event.sensor.type, event.values)
        updateItemValue(key, formatted)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun formatSensorValues(type: Int, v: FloatArray): String {
        return when (type) {
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_LINEAR_ACCELERATION,
            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_MAGNETIC_FIELD -> {
                if (v.size >= 3) {
                    val mag = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                    "X: ${formatFloat(v[0])}   Y: ${formatFloat(v[1])}   Z: ${formatFloat(v[2])}\n|M|: ${formatFloat(mag)}"
                } else {
                    v.joinToString("  ") { formatFloat(it) }
                }
            }
            Sensor.TYPE_PROXIMITY -> {
                val dist = v.firstOrNull() ?: 0f
                val state = if (dist < 5f) "NEAR" else "FAR"
                "Distance: ${formatFloat(dist)} cm ($state)"
            }
            Sensor.TYPE_LIGHT -> "Illuminance: ${formatFloat(v.firstOrNull() ?: 0f)} lx"
            Sensor.TYPE_PRESSURE -> "Pressure: ${formatFloat(v.firstOrNull() ?: 0f)} hPa"
            Sensor.TYPE_AMBIENT_TEMPERATURE -> "Temp: ${formatFloat(v.firstOrNull() ?: 0f)} °C"
            Sensor.TYPE_RELATIVE_HUMIDITY -> "Humidity: ${formatFloat(v.firstOrNull() ?: 0f)} %"
            Sensor.TYPE_STEP_COUNTER -> "Steps: ${v.firstOrNull()?.toInt() ?: 0}"
            else -> v.take(5).mapIndexed { i, value -> "[$i] ${formatFloat(value)}" }.joinToString("   ")
        }
    }

    private fun friendlySensorName(sensor: Sensor): String = when (sensor.type) {
        Sensor.TYPE_ACCELEROMETER -> "G-Sensor • ${sensor.name}"
        Sensor.TYPE_MAGNETIC_FIELD -> "E-Compass • ${sensor.name}"
        Sensor.TYPE_LIGHT -> "Light • ${sensor.name}"
        Sensor.TYPE_PROXIMITY -> "Proximity • ${sensor.name}"
        Sensor.TYPE_GYROSCOPE -> "Gyroscope • ${sensor.name}"
        else -> sensor.name
    }

    private fun sensorUnit(type: Int): String = when (type) {
        Sensor.TYPE_ACCELEROMETER,
        Sensor.TYPE_GRAVITY,
        Sensor.TYPE_LINEAR_ACCELERATION -> "m/s²"
        Sensor.TYPE_GYROSCOPE -> "rad/s"
        Sensor.TYPE_MAGNETIC_FIELD -> "µT"
        Sensor.TYPE_LIGHT -> "lx"
        Sensor.TYPE_PROXIMITY -> "cm"
        Sensor.TYPE_PRESSURE -> "hPa"
        Sensor.TYPE_AMBIENT_TEMPERATURE -> "°C"
        Sensor.TYPE_RELATIVE_HUMIDITY -> "%"
        Sensor.TYPE_STEP_COUNTER -> "steps"
        else -> "raw"
    }

    private fun formatFloat(value: Float): String = String.format(Locale.US, "%.2f", value)

    companion object {
        private const val KEY_DEVICE = "sys_device"
        private const val KEY_BATTERY = "sys_battery"
        private const val KEY_GPS = "sys_gps"
        private const val KEY_CELLULAR = "sys_cellular"
        private const val KEY_WIFI = "sys_wifi"
        private const val KEY_BLUETOOTH = "sys_bluetooth"
        private const val KEY_NFC = "sys_nfc"
        private const val KEY_BIOMETRIC = "sys_biometric"
        private const val KEY_CAMERA = "sys_camera"
        private const val KEY_MICROPHONE = "sys_microphone"
        private const val KEY_NEARBY_RADIOS = "sys_nearby_radios"
        private const val KEY_DIAGNOSTICS = "sys_diagnostics"
    }
}
