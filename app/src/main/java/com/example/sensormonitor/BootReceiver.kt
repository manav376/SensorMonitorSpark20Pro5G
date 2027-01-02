package com.example.sensormonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            if (DataLogger.isBgRunning(context)) {
                try {
                    val svc = Intent(context, MonitorForegroundService::class.java)
                    ContextCompat.startForegroundService(context, svc)
                } catch (_: Exception) {
                }
            }
        }
    }
}
