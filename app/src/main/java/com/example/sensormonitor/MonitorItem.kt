package com.example.sensormonitor

import android.hardware.Sensor

data class MonitorItem(
    val key: String,
    val displayName: String,
    val badge: String,
    val meta: String,
    val isSystem: Boolean = false,
    val sensor: Sensor? = null,
    var valueText: String = "Waiting for data…"
)
