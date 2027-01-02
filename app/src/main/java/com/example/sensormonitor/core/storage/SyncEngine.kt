package com.example.sensormonitor.core.storage

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

interface SyncSink {
    val name: String
    fun uploadBatch(table: String, rowsJson: String): Boolean
}

class SyncEngine(
    context: Context,
    private val db: LocalTelemetryDb,
    private val sinks: List<SyncSink>
) {
    private val appContext = context.applicationContext
    private val connectivity =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val executor = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)
    private var nextAllowedSyncMs = 0L
    private var backoffMs = MIN_BACKOFF_MS
    private var callbackRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                triggerSync()
            }
        }
    }

    fun start() {
        if (callbackRegistered) return
        try {
            connectivity.registerDefaultNetworkCallback(networkCallback)
            callbackRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to register NetworkCallback", e)
        }
    }

    fun stop() {
        if (callbackRegistered) {
            try {
                connectivity.unregisterNetworkCallback(networkCallback)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister NetworkCallback", e)
            }
            callbackRegistered = false
        }
        executor.shutdownNow()
    }

    fun isOnline(): Boolean {
        val network = connectivity.activeNetwork ?: return false
        val caps = connectivity.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun triggerSync(batteryPct: Int = 100, isCharging: Boolean = false) {
        if (sinks.isEmpty() || !isOnline()) return
        val now = System.currentTimeMillis()
        if (now < nextAllowedSyncMs) return
        if (!running.compareAndSet(false, true)) return

        val lowPower = batteryPct < 15 && !isCharging
        executor.execute {
            try {
                val tables = if (lowPower) {
                    listOf("diagnostic_events", "battery_history")
                } else {
                    LocalTelemetryDb.SYNC_TABLES
                }
                var allOk = true
                for (table in tables) {
                    val (ids, rows) = db.fetchPendingBatch(table, if (lowPower) 20 else 100)
                    if (ids.isEmpty()) continue
                    val payload = rows.toString()
                    var tableOk = true
                    for (sink in sinks) {
                        val ok = try {
                            sink.uploadBatch(table, payload)
                        } catch (e: Exception) {
                            Log.e(TAG, "Sink ${sink.name} failed for $table", e)
                            false
                        }
                        if (!ok) tableOk = false
                    }
                    if (tableOk) {
                        db.markSynced(table, ids)
                    } else {
                        allOk = false
                    }
                }
                if (allOk) {
                    backoffMs = MIN_BACKOFF_MS
                    nextAllowedSyncMs = 0L
                } else {
                    nextAllowedSyncMs = System.currentTimeMillis() + backoffMs
                    backoffMs = min(backoffMs * 2, MAX_BACKOFF_MS)
                }
            } finally {
                running.set(false)
            }
        }
    }

    companion object {
        private const val TAG = "SyncEngine"
        private const val MIN_BACKOFF_MS = 30_000L
        private const val MAX_BACKOFF_MS = 60 * 60 * 1000L
    }
}
