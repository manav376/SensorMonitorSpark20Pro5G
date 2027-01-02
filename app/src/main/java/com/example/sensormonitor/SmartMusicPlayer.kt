package com.example.sensormonitor

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

data class AudioTrackItem(
    val id: Long,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val uri: Uri,
    val path: String,
    val isPodcast: Boolean
)

data class AudioRouteInfo(
    val isBluetooth: Boolean,
    val name: String,
    val batteryPct: Int?,
    val signalPct: Int?,
    val signalDbm: Int?
)

class SmartMusicPlayer(private val appContext: Context) : SensorEventListener {

    interface Listener {
        fun onStateChanged()
        fun onAutoExited()
        fun onProgressTick(positionMs: Long, durationMs: Long) {}
    }

    var listener: Listener? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private var mediaPlayer: MediaPlayer? = null
    private var mediaSession: MediaSession? = null
    private var focusRequest: AudioFocusRequest? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechRecognizer: SpeechRecognizer? = null

    private var tracks: List<AudioTrackItem> = emptyList()
    var currentIndex: Int = 0
        private set
    var isPlaying: Boolean = false
        private set
    var isBuffering: Boolean = false
        private set
    var isPausedForSleepCheck: Boolean = false
        private set
    var playbackStateCode: Int = PlaybackState.STATE_STOPPED
        private set
    var statusMessage: String = "Ready"
        private set
    var autoExitSecondsLeft: Int = 0
        private set
    var warningCount: Int = 0
        private set
    var sleepDetectEnabled: Boolean = true

    // Sensor-based sleep + 30-min continuous playback detection
    private var lastAccelMag = 9.81f
    private var lastMovementMs = System.currentTimeMillis()
    private var lastLightLux = 50f
    private var continuousPlayStartMs = 0L
    private var sleepCheckRunning = false
    private var pausedForTransientFocus = false
    private var ignoreFocusLossUntilMs = 0L
    private var sensorsRegistered = false
    private var noisyReceiverRegistered = false
    private val btBatteryLevels = mutableMapOf<String, Int>()
    private val btRssiLevels = mutableMapOf<String, Int>()
    private var btBatteryReceiverRegistered = false
    private var audioDeviceCallbackRegistered = false
    private var lastBtBatteryWarnMs = 0L
    private var lastMediaSessionPosSyncMs = 0L

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (isPlaying) {
                statusMessage = "Playing on ${getOutputDeviceLabel()}"
            }
            notifyState()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (isPlaying) {
                statusMessage = "Playing on ${getOutputDeviceLabel()}"
            }
            notifyState()
        }
    }

    private val btBatteryReceiver = object : BroadcastReceiver() {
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
                        checkBtBatteryLowWarningHindi(dev.name ?: "Bluetooth device", level)
                    }
                }
            }
            notifyState()
        }
    }

    private val maxWarnings = 3
    private val continuousPlayLimitMs = 30 * 60_000L // 30 minutes
    private val warningRetryDelayMs = 15_000L // wait 15s between warning attempts if no reply

    private val sessionActions = PlaybackState.ACTION_PLAY or
        PlaybackState.ACTION_PAUSE or
        PlaybackState.ACTION_PLAY_PAUSE or
        PlaybackState.ACTION_SKIP_TO_NEXT or
        PlaybackState.ACTION_SKIP_TO_PREVIOUS or
        PlaybackState.ACTION_SEEK_TO or
        PlaybackState.ACTION_STOP

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && isPlaying) {
                pauseInternal("Bluetooth / headset disconnected — paused")
            }
        }
    }

    fun suppressTransientFocusLoss(durationMs: Long = 2500L) {
        ignoreFocusLossUntilMs = System.currentTimeMillis() + durationMs.coerceAtLeast(0L)
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        val suppress = System.currentTimeMillis() < ignoreFocusLossUntilMs
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                if (suppress && isPlaying && !isPausedForSleepCheck) {
                    mediaPlayer?.setVolume(0.3f, 0.3f)
                    mainHandler.postDelayed({
                        if (isPlaying) mediaPlayer?.setVolume(1.0f, 1.0f)
                    }, 1500L)
                } else {
                    pausedForTransientFocus = false
                    pauseInternal("Paused (audio focus lost)")
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (suppress && isPlaying && !isPausedForSleepCheck) {
                    mediaPlayer?.setVolume(0.3f, 0.3f)
                } else if (isPlaying && !isPausedForSleepCheck) {
                    pausedForTransientFocus = true
                    pauseInternal("Paused (brief interruption — auto-resuming)")
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> mediaPlayer?.setVolume(0.25f, 0.25f)
            AudioManager.AUDIOFOCUS_GAIN -> {
                val mp = mediaPlayer
                mp?.setVolume(1.0f, 1.0f)
                if (pausedForTransientFocus && !isPlaying && !isPausedForSleepCheck && mp != null && !isBuffering) {
                    pausedForTransientFocus = false
                    try {
                        mp.start()
                        isPlaying = true
                        statusMessage = "Playing on ${getOutputDeviceLabel()}"
                        updateMediaSessionMetadataAndState(PlaybackState.STATE_PLAYING)
                        startProgressTicker()
                        notifyState()
                    } catch (_: Exception) {
                        isPlaying = false
                        updateMediaSessionMetadataAndState(PlaybackState.STATE_PAUSED)
                        notifyState()
                    }
                }
            }
        }
    }

    private val sleepMonitorRunnable = object : Runnable {
        override fun run() {
            if (isPlaying && !sleepCheckRunning && !isPausedForSleepCheck) {
                val now = System.currentTimeMillis()
                val continuousMs = if (continuousPlayStartMs > 0L) now - continuousPlayStartMs else 0L
                val stillMs = now - lastMovementMs
                val inNightWindow = isInsideSleepWindow()
                val isDark = lastLightLux < 12f

                val hitContinuous30m = continuousMs >= continuousPlayLimitMs
                val hitSleepSensor = sleepDetectEnabled && (
                    (inNightWindow && isDark && stillMs >= 5 * 60_000L) ||
                    (inNightWindow && stillMs >= 10 * 60_000L) ||
                    (stillMs >= 25 * 60_000L)
                )

                checkConnectedBtBatteryAndWarn()
                if (hitContinuous30m) {
                    triggerSleepCheck(reason = "30 minutes continuous play")
                } else if (hitSleepSensor) {
                    triggerSleepCheck(reason = "Sleep detected")
                }
            }
            mainHandler.postDelayed(this, 15_000L)
        }
    }

    private val nextWarningRunnable = Runnable {
        if (isPausedForSleepCheck && warningCount < maxWarnings) {
            issueWarningAttempt()
        }
    }

    private val autoExitRunnable = object : Runnable {
        override fun run() {
            if (!isPausedForSleepCheck) {
                autoExitSecondsLeft = 0
                return
            }
            autoExitSecondsLeft--
            if (autoExitSecondsLeft <= 0) {
                statusMessage = "No reply after 3 warnings — closing player"
                notifyState()
                speakIndiaEnglish("No reply received after three warnings. Closing music player. Good night, Shiva.") {
                    mainHandler.post {
                        stopAndRelease()
                        listener?.onAutoExited()
                    }
                }
                return
            }
            val mins = autoExitSecondsLeft / 60
            val secs = autoExitSecondsLeft % 60
            statusMessage = String.format(Locale.US, "No reply (3/3) — auto-exit in %d:%02d", mins, secs)
            notifyState()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val progressTickRunnable = object : Runnable {
        override fun run() {
            if (isPlaying || isBuffering) {
                val pos = getCurrentPositionMs()
                val dur = getDurationMs()
                val now = System.currentTimeMillis()
                if (now - lastMediaSessionPosSyncMs >= 2000L) {
                    lastMediaSessionPosSyncMs = now
                    updateMediaSessionMetadataAndState(playbackStateCode)
                }
                mainHandler.post { listener?.onProgressTick(pos, dur) }
                mainHandler.postDelayed(this, 500L)
            }
        }
    }

    init {
        initTts()
        initMediaSession()
        registerNoisyReceiver()
        registerBtBatteryReceiver()
        registerAudioDeviceCallback()
        registerSensors()
        mainHandler.postDelayed(sleepMonitorRunnable, 15_000L)
    }

    private fun initMediaSession() {
        try {
            mediaSession = MediaSession(appContext, "SmartMusicPlayer").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() {
                        if (isPausedForSleepCheck) {
                            continuePlayingFromPrompt()
                        } else if (!isPlaying) {
                            togglePlayPause()
                        }
                    }

                    override fun onPause() {
                        if (isPlaying) {
                            pauseInternal("Paused via Bluetooth")
                        }
                    }

                    override fun onSkipToNext() {
                        nextTrack()
                    }

                    override fun onSkipToPrevious() {
                        prevTrack()
                    }

                    override fun onSeekTo(pos: Long) {
                        seekTo(pos)
                    }

                    override fun onStop() {
                        stopAndRelease()
                    }
                }, mainHandler)
                setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(sessionActions)
                        .setState(PlaybackState.STATE_STOPPED, 0L, 1.0f)
                        .build()
                )
                isActive = true
            }
        } catch (_: Exception) {}
    }

    private fun updateMediaSessionMetadataAndState(state: Int) {
        playbackStateCode = state
        val session = mediaSession ?: return
        try {
            val track = getCurrentTrack()
            val dur = getDurationMs().takeIf { it > 0L } ?: track?.durationMs ?: 0L
            if (track != null) {
                val source = if (track.isPodcast) "Local Podcast" else "Local Music"
                session.setMetadata(
                    MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, source)
                        .putLong(MediaMetadata.METADATA_KEY_DURATION, dur)
                        .build()
                )
            }
            val pos = getCurrentPositionMs()
            val speed = if (state == PlaybackState.STATE_PLAYING) 1.0f else 0f
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(sessionActions)
                    .setState(state, pos, speed, SystemClock.elapsedRealtime())
                    .build()
            )
            session.isActive = (state != PlaybackState.STATE_STOPPED || track != null)
        } catch (_: Exception) {}
    }

    private fun startProgressTicker() {
        mainHandler.removeCallbacks(progressTickRunnable)
        mainHandler.post(progressTickRunnable)
    }

    private fun stopProgressTicker() {
        mainHandler.removeCallbacks(progressTickRunnable)
    }

    fun getPlaybackStateLabel(): String = when (playbackStateCode) {
        PlaybackState.STATE_PLAYING -> "Playing"
        PlaybackState.STATE_PAUSED -> "Paused"
        PlaybackState.STATE_BUFFERING -> "Buffering"
        else -> "Stopped"
    }

    fun getCurrentPositionMs(): Long {
        return try {
            if (mediaPlayer != null && !isBuffering) {
                mediaPlayer?.currentPosition?.toLong()?.coerceAtLeast(0L) ?: 0L
            } else {
                0L
            }
        } catch (_: Exception) {
            0L
        }
    }

    fun getDurationMs(): Long {
        val fromPlayer = try {
            if (mediaPlayer != null && !isBuffering) {
                mediaPlayer?.duration?.toLong()?.takeIf { it > 0L }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
        return fromPlayer ?: getCurrentTrack()?.durationMs ?: 0L
    }

    fun isSeekable(): Boolean = mediaPlayer != null && !isBuffering && getDurationMs() > 0L

    fun seekTo(positionMs: Long) {
        val mp = mediaPlayer ?: return
        if (isBuffering) return
        val dur = getDurationMs()
        if (dur <= 0L) return
        val target = positionMs.coerceIn(0L, dur)
        try {
            mp.seekTo(target.toInt())
            lastMediaSessionPosSyncMs = System.currentTimeMillis()
            updateMediaSessionMetadataAndState(playbackStateCode)
            mainHandler.post { listener?.onProgressTick(target, dur) }
            notifyState()
        } catch (_: Exception) {}
    }

    fun updateBtRssi(address: String, rssiDbm: Int) {
        if (address.isNotBlank() && rssiDbm in -120..20) {
            btRssiLevels[address] = rssiDbm
        }
    }

    fun rssiDbmToPercent(rssiDbm: Int): Int {
        return (((rssiDbm + 100) * 100) / 60).coerceIn(0, 100)
    }

    private fun initTts() {
        try {
            tts = TextToSpeech(appContext) { status ->
                ttsReady = (status == TextToSpeech.SUCCESS)
                if (ttsReady) {
                    val enIn = Locale("en", "IN")
                    val res = tts?.setLanguage(enIn)
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts?.setLanguage(Locale.ENGLISH)
                    }
                }
            }
        } catch (_: Exception) {
            ttsReady = false
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        try {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(noisyReceiver, filter)
            }
            noisyReceiverRegistered = true
        } catch (_: Exception) {}
    }

    private fun registerSensors() {
        if (sensorsRegistered) return
        try {
            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
            sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
            sensorsRegistered = true
        } catch (_: Exception) {}
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                val mag = sqrt(x * x + y * y + z * z)
                if (abs(mag - lastAccelMag) > 0.45f) {
                    lastMovementMs = System.currentTimeMillis()
                }
                lastAccelMag = mag
            }
            Sensor.TYPE_LIGHT -> {
                lastLightLux = event.values[0]
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun isInsideSleepWindow(): Boolean {
        val cal = Calendar.getInstance()
        val mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return mins >= 22 * 60 + 30 || mins < 6 * 60 + 30
    }

    private fun registerBtBatteryReceiver() {
        if (btBatteryReceiverRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED")
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(btBatteryReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appContext.registerReceiver(btBatteryReceiver, filter)
            }
            btBatteryReceiverRegistered = true
        } catch (_: Exception) {}
    }

    private fun registerAudioDeviceCallback() {
        if (audioDeviceCallbackRegistered) return
        try {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            audioDeviceCallbackRegistered = true
        } catch (_: Exception) {}
    }

    fun getConnectedBtBatteryInfo(): Pair<String, Int>? {
        return try {
            val bm = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val bt = bm.adapter ?: return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                return null
            }
            val bonded = bt.bondedDevices?.toList().orEmpty()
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
                if (isConn && bat != null) {
                    return (dev.name ?: "Bluetooth Device") to bat
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun checkConnectedBtBatteryAndWarn() {
        val info = getConnectedBtBatteryInfo() ?: return
        checkBtBatteryLowWarningHindi(info.first, info.second)
    }

    private fun checkBtBatteryLowWarningHindi(deviceName: String, levelPct: Int) {
        if (levelPct >= 30) return
        val now = System.currentTimeMillis()
        if (now - lastBtBatteryWarnMs < 5 * 60_000L) return
        lastBtBatteryWarnMs = now
        val hindiMsg = "शिवा, आपके ब्लूटूथ डिवाइस $deviceName की बैटरी $levelPct प्रतिशत रह गई है। कृपया इसे चार्ज करें।"
        statusMessage = "BT Battery Low ($levelPct%) — चार्ज करें!"
        notifyState()
        speakHindi(hindiMsg)
    }

    private fun speakHindi(text: String) {
        val engine = tts
        if (!ttsReady || engine == null) return
        try {
            val hi = Locale("hi", "IN")
            val res = engine.setLanguage(hi)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale("en", "IN"))
            }
            engine.speak(text, TextToSpeech.QUEUE_ADD, null, "bt_bat_warn_${System.currentTimeMillis()}")
        } catch (_: Exception) {}
    }

    fun getAudioRouteInfo(): AudioRouteInfo {
        return try {
            val outs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val bt = outs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
            }
            if (bt != null) {
                val name = bt.productName?.toString()?.trim().orEmpty().ifBlank { "Bluetooth Device" }
                val batInfo = getConnectedBtBatteryInfo()
                val connAddr = findConnectedBtAddress()
                val rssiDbm = if (connAddr != null) btRssiLevels[connAddr] else null
                val sigPct = rssiDbm?.let { rssiDbmToPercent(it) }
                AudioRouteInfo(
                    isBluetooth = true,
                    name = batInfo?.first ?: name,
                    batteryPct = batInfo?.second,
                    signalPct = sigPct,
                    signalDbm = rssiDbm
                )
            } else {
                val wired = outs.firstOrNull {
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        it.type == AudioDeviceInfo.TYPE_USB_HEADSET
                }
                if (wired != null) {
                    AudioRouteInfo(false, "Wired Headset", null, null, null)
                } else {
                    AudioRouteInfo(false, "Phone Speaker", null, null, null)
                }
            }
        } catch (_: Exception) {
            AudioRouteInfo(false, "Audio Output", null, null, null)
        }
    }

    private fun findConnectedBtAddress(): String? {
        return try {
            val bm = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            val bt = bm.adapter ?: return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
            ) {
                return null
            }
            val bonded = bt.bondedDevices?.toList().orEmpty()
            for (dev in bonded) {
                val isConn = try {
                    val m = dev.javaClass.getMethod("isConnected")
                    (m.invoke(dev) as? Boolean) == true
                } catch (_: Exception) {
                    false
                }
                if (isConn) return dev.address
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun getOutputDeviceLabel(): String {
        val route = getAudioRouteInfo()
        return if (route.isBluetooth) {
            val batStr = if (route.batteryPct != null) {
                val lowTag = if (route.batteryPct < 30) " [LOW! Charge करें]" else ""
                "${route.batteryPct}%$lowTag"
            } else "N/A"
            val sigStr = if (route.signalPct != null) "${route.signalPct}%" else "N/A"
            "BT: ${route.name} • Bat: $batStr • Sig: $sigStr"
        } else {
            route.name
        }
    }

    fun getSleepDetectorSummary(): String {
        val stillMin = ((System.currentTimeMillis() - lastMovementMs) / 60_000L).coerceAtLeast(0)
        val playMin = if (isPlaying && continuousPlayStartMs > 0L) {
            ((System.currentTimeMillis() - continuousPlayStartMs) / 60_000L).coerceAtLeast(0)
        } else 0L
        val lightLabel = if (lastLightLux < 12f) "Dark" else "${lastLightLux.toInt()} lx"
        val ai = if (sleepDetectEnabled) "ON" else "OFF"
        return "AI Sleep: $ai • Play ${playMin}m/30m • Still ${stillMin}m • $lightLabel"
    }

    fun hasAudioPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun getTracks(): List<AudioTrackItem> = tracks

    fun getCurrentTrack(): AudioTrackItem? = tracks.getOrNull(currentIndex)

    private fun isExcludedRecording(
        dataPath: String,
        relPath: String,
        bucketName: String,
        displayName: String,
        title: String
    ): Boolean {
        val raw = "$dataPath $relPath $bucketName $displayName $title".lowercase(Locale.US)
        val normalized = raw
            .replace(" ", "")
            .replace("_", "")
            .replace("-", "")
            .replace(".", "")

        val excludedNormalized = listOf(
            "soundrecorder",
            "callrecorder",
            "callrecording",
            "voicerecorder",
            "voicerecording",
            "audiorecorder",
            "audiorecording",
            "phonerecorder",
            "callrec",
            "voicenote",
            "whatsappaudio",
            "telegramaudio",
            "screenrecord",
            "diktafon",
            "recordings",
            "recording",
            "recorder",
            "transound",
            "soundrec",
            "calllog"
        )
        if (excludedNormalized.any { normalized.contains(it) }) return true

        val excludedRawTokens = listOf("call_", "call ", "/call/", "voice_", "voice ", "/voice/", "rec_", "ptt", "memo", "acr", "cube", "telephony")
        if (excludedRawTokens.any { raw.contains(it) }) return true

        val lowerName = displayName.lowercase(Locale.US)
        if (lowerName.endsWith(".amr") || lowerName.endsWith(".3gpp") || lowerName.endsWith(".3gp") || lowerName.endsWith(".awb") || lowerName.endsWith(".qcp")) {
            return true
        }
        return false
    }

    fun refreshTracks(): List<AudioTrackItem> {
        if (!hasAudioPermission()) {
            tracks = emptyList()
            statusMessage = "Grant audio permission to load music & podcasts"
            notifyState()
            return tracks
        }

        val list = mutableListOf<AudioTrackItem>()
        val projection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.IS_MUSIC,
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_ALARM,
            MediaStore.Audio.Media.DATA
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.IS_PODCAST)
                add(MediaStore.Audio.Media.RELATIVE_PATH)
                add(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
            }
        }.toTypedArray()

        try {
            appContext.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Audio.Media.TITLE} ASC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val dispCol = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val durCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val musicCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_MUSIC)
                val ringCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_RINGTONE)
                val notifCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_NOTIFICATION)
                val alarmCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.IS_ALARM)
                val dataCol = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                val podCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.Audio.Media.IS_PODCAST) else -1
                val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1
                val bucketCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) c.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME) else -1

                while (c.moveToNext()) {
                    val isMusic = c.getInt(musicCol) != 0
                    val isPod = podCol >= 0 && c.getInt(podCol) != 0
                    val isRing = c.getInt(ringCol) != 0
                    val isNotif = c.getInt(notifCol) != 0
                    val isAlarm = c.getInt(alarmCol) != 0
                    val dur = c.getLong(durCol)

                    if ((!isMusic && !isPod) || isRing || isNotif || isAlarm) continue
                    if (dur < 20_000L) continue

                    val title = c.getString(titleCol)?.trim().orEmpty().ifBlank { "Unknown Track" }
                    val displayName = if (dispCol >= 0) c.getString(dispCol).orEmpty() else ""
                    val artist = c.getString(artistCol)?.trim().orEmpty().ifBlank { "Unknown Artist" }
                    val dataPath = if (dataCol >= 0) c.getString(dataCol).orEmpty() else ""
                    val relPath = if (relCol >= 0) c.getString(relCol).orEmpty() else ""
                    val bucketName = if (bucketCol >= 0) c.getString(bucketCol).orEmpty() else ""

                    if (isExcludedRecording(dataPath, relPath, bucketName, displayName, title)) continue

                    val id = c.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    list.add(AudioTrackItem(id, title, artist, dur, uri, dataPath.ifBlank { relPath }, isPod))
                }
            }
        } catch (_: Exception) {
            statusMessage = "Could not scan audio library"
        }

        tracks = list
        if (currentIndex >= tracks.size) currentIndex = 0
        statusMessage = if (tracks.isEmpty()) {
            "No music/podcasts found (Sound Recorder & Call Recorder excluded)"
        } else {
            "${tracks.size} music/podcast tracks ready (BT MediaSession ON)"
        }
        notifyState()
        return tracks
    }

    fun playIndex(index: Int) {
        if (tracks.isEmpty()) return
        currentIndex = ((index % tracks.size) + tracks.size) % tracks.size
        cancelTimersAndRecognizer()
        isPausedForSleepCheck = false
        sleepCheckRunning = false
        pausedForTransientFocus = false
        warningCount = 0
        lastMovementMs = System.currentTimeMillis()
        continuousPlayStartMs = System.currentTimeMillis()

        val track = tracks[currentIndex]
        try {
            stopProgressTicker()
            mediaPlayer?.release()
            mediaPlayer = null
            requestAudioFocus()
            isPlaying = false
            isBuffering = true
            statusMessage = "Buffering ${track.title}…"
            updateMediaSessionMetadataAndState(PlaybackState.STATE_BUFFERING)
            notifyState()

            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(if (track.isPodcast) AudioAttributes.CONTENT_TYPE_SPEECH else AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(appContext, track.uri)
                setOnCompletionListener {
                    playIndex(currentIndex + 1)
                }
                setOnInfoListener { _, what, _ ->
                    when (what) {
                        MediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                            isBuffering = true
                            statusMessage = "Buffering…"
                            updateMediaSessionMetadataAndState(PlaybackState.STATE_BUFFERING)
                            notifyState()
                            true
                        }
                        MediaPlayer.MEDIA_INFO_BUFFERING_END -> {
                            isBuffering = false
                            val nextState = if (this@SmartMusicPlayer.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
                            statusMessage = if (this@SmartMusicPlayer.isPlaying) "Playing on ${getOutputDeviceLabel()}" else "Paused"
                            updateMediaSessionMetadataAndState(nextState)
                            notifyState()
                            true
                        }
                        else -> false
                    }
                }
                setOnErrorListener { _, _, _ ->
                    isBuffering = false
                    this@SmartMusicPlayer.isPlaying = false
                    stopProgressTicker()
                    statusMessage = "Skipped unreadable track"
                    updateMediaSessionMetadataAndState(PlaybackState.STATE_STOPPED)
                    notifyState()
                    true
                }
                setOnPreparedListener { preparedMp ->
                    if (mediaPlayer !== preparedMp) return@setOnPreparedListener
                    isBuffering = false
                    preparedMp.start()
                    this@SmartMusicPlayer.isPlaying = true
                    lastMediaSessionPosSyncMs = System.currentTimeMillis()
                    statusMessage = "Playing on ${getOutputDeviceLabel()}"
                    updateMediaSessionMetadataAndState(PlaybackState.STATE_PLAYING)
                    startProgressTicker()
                    notifyState()
                }
                prepareAsync()
            }
            mediaPlayer = mp
        } catch (_: Exception) {
            isBuffering = false
            isPlaying = false
            stopProgressTicker()
            statusMessage = "Failed to play ${track.title}"
            updateMediaSessionMetadataAndState(PlaybackState.STATE_STOPPED)
            notifyState()
        }
    }

    fun togglePlayPause() {
        if (isPausedForSleepCheck) {
            continuePlayingFromPrompt()
            return
        }
        val mp = mediaPlayer
        if (mp == null) {
            if (tracks.isEmpty()) refreshTracks()
            if (tracks.isNotEmpty()) playIndex(currentIndex)
            return
        }
        if (isPlaying) {
            pausedForTransientFocus = false
            pauseInternal("Paused")
        } else if (!isBuffering) {
            requestAudioFocus()
            mp.start()
            isPlaying = true
            lastMovementMs = System.currentTimeMillis()
            continuousPlayStartMs = System.currentTimeMillis()
            statusMessage = "Playing on ${getOutputDeviceLabel()}"
            updateMediaSessionMetadataAndState(PlaybackState.STATE_PLAYING)
            startProgressTicker()
            notifyState()
        }
    }

    fun nextTrack() {
        if (tracks.isNotEmpty()) playIndex(currentIndex + 1)
    }

    fun prevTrack() {
        if (tracks.isNotEmpty()) playIndex(currentIndex - 1)
    }

    fun continuePlayingFromPrompt() {
        cancelTimersAndRecognizer()
        isPausedForSleepCheck = false
        sleepCheckRunning = false
        warningCount = 0
        lastMovementMs = System.currentTimeMillis()
        continuousPlayStartMs = System.currentTimeMillis()
        val mp = mediaPlayer
        if (mp != null) {
            requestAudioFocus()
            mp.start()
            isPlaying = true
            isBuffering = false
            statusMessage = "Resumed — next check in 30 min"
            updateMediaSessionMetadataAndState(PlaybackState.STATE_PLAYING)
            startProgressTicker()
        } else if (tracks.isNotEmpty()) {
            playIndex(currentIndex)
        }
        notifyState()
    }

    private fun pauseInternal(reason: String) {
        stopProgressTicker()
        try {
            if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause()
        } catch (_: Exception) {}
        isPlaying = false
        isBuffering = false
        statusMessage = reason
        updateMediaSessionMetadataAndState(PlaybackState.STATE_PAUSED)
        notifyState()
    }

    fun triggerSleepCheck(reason: String = "Sleep check") {
        if (sleepCheckRunning) return
        cancelTimersAndRecognizer()
        sleepCheckRunning = true
        isPausedForSleepCheck = true
        pausedForTransientFocus = false
        warningCount = 0
        pauseInternal("$reason — starting 3 voice warnings (en-IN)…")
        issueWarningAttempt(reason)
    }

    private fun issueWarningAttempt(reason: String = "Sleep check") {
        if (!isPausedForSleepCheck) return
        warningCount++
        statusMessage = "Warning $warningCount/$maxWarnings (en-IN) — asking Shiva…"
        notifyState()

        val prompt = when (warningCount) {
            1 -> "Shiva, $reason. Do you want to continue playing music? Say yes to continue, or no to stop."
            2 -> "Second warning, Shiva. Music is paused. Please say yes to continue playing, or no to exit."
            else -> "Final warning, Shiva. Say yes to continue music, or the player will close automatically in two minutes."
        }
        speakIndiaEnglish(prompt) {
            mainHandler.post {
                listenForVoiceReply()
            }
        }
    }

    private fun speakIndiaEnglish(text: String, onDone: () -> Unit) {
        val engine = tts
        if (!ttsReady || engine == null) {
            mainHandler.postDelayed(onDone, 500L)
            return
        }
        try {
            val res = engine.setLanguage(Locale("en", "IN"))
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.ENGLISH)
            }
        } catch (_: Exception) {}

        val uttId = "smart_music_${System.currentTimeMillis()}"
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                if (utteranceId == uttId) onDone()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == uttId) onDone()
            }
        })
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, uttId)
    }

    private fun listenForVoiceReply() {
        if (!isPausedForSleepCheck) return
        val hasMic = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasMic || !SpeechRecognizer.isRecognitionAvailable(appContext)) {
            onNoVoiceReply()
            return
        }

        statusMessage = "Listening (Warning $warningCount/$maxWarnings) — say yes or no…"
        notifyState()

        try {
            speechRecognizer?.destroy()
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    override fun onPartialResults(partialResults: Bundle?) = Unit
                    override fun onError(error: Int) {
                        onNoVoiceReply()
                    }
                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val heard = matches.joinToString(" ").lowercase(Locale.US)
                        val yesWords = listOf("yes", "yeah", "yep", "continue", "play", "resume", "keep", "haan", "ha", "chalao")
                        val noWords = listOf("no", "nope", "stop", "exit", "close", "sleep", "off", "nahi", "band")
                        when {
                            yesWords.any { heard.contains(it) } -> continuePlayingFromPrompt()
                            noWords.any { heard.contains(it) } -> {
                                stopAndRelease()
                                listener?.onAutoExited()
                            }
                            else -> onNoVoiceReply()
                        }
                    }
                })
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            }
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            onNoVoiceReply()
        }
    }

    private fun onNoVoiceReply() {
        if (!isPausedForSleepCheck) return
        if (warningCount < maxWarnings) {
            statusMessage = "No reply ($warningCount/$maxWarnings) — repeating warning in 15s…"
            notifyState()
            mainHandler.removeCallbacks(nextWarningRunnable)
            mainHandler.postDelayed(nextWarningRunnable, warningRetryDelayMs)
        } else {
            startAutoExitTimer()
        }
    }

    private fun startAutoExitTimer() {
        sleepCheckRunning = false
        if (!isPausedForSleepCheck) return
        autoExitSecondsLeft = 120
        statusMessage = "No reply (3/3) — auto-exit in 2:00"
        notifyState()
        mainHandler.removeCallbacks(autoExitRunnable)
        mainHandler.postDelayed(autoExitRunnable, 1000L)
    }

    private fun cancelTimersAndRecognizer() {
        mainHandler.removeCallbacks(autoExitRunnable)
        mainHandler.removeCallbacks(nextWarningRunnable)
        autoExitSecondsLeft = 0
        try {
            speechRecognizer?.destroy()
            speechRecognizer = null
        } catch (_: Exception) {}
    }

    private fun requestAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
                focusRequest = req
                audioManager.requestAudioFocus(req)
            }
        } catch (_: Exception) {}
    }

    fun stopAndRelease() {
        stopProgressTicker()
        cancelTimersAndRecognizer()
        isPausedForSleepCheck = false
        sleepCheckRunning = false
        pausedForTransientFocus = false
        isPlaying = false
        isBuffering = false
        warningCount = 0
        continuousPlayStartMs = 0L
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {}
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            }
        } catch (_: Exception) {}
        updateMediaSessionMetadataAndState(PlaybackState.STATE_STOPPED)
        statusMessage = "Stopped"
        notifyState()
    }

    fun destroyAll() {
        stopAndRelease()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            mediaSession?.isActive = false
            mediaSession?.release()
            mediaSession = null
        } catch (_: Exception) {}
        try {
            if (sensorsRegistered) sensorManager.unregisterListener(this)
            sensorsRegistered = false
        } catch (_: Exception) {}
        try {
            if (noisyReceiverRegistered) appContext.unregisterReceiver(noisyReceiver)
            if (btBatteryReceiverRegistered) {
                appContext.unregisterReceiver(btBatteryReceiver)
                btBatteryReceiverRegistered = false
            }
            if (audioDeviceCallbackRegistered) {
                audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
                audioDeviceCallbackRegistered = false
            }
            noisyReceiverRegistered = false
        } catch (_: Exception) {}
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {}
    }

    private fun notifyState() {
        mainHandler.post { listener?.onStateChanged() }
    }
}
