package com.bluetroll.finder

import android.content.Context

class MonitorSettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("monitor_settings", Context.MODE_PRIVATE)

    fun loadAlertVolumeFraction(): Float {
        return prefs.getFloat(KEY_ALERT_VOLUME_FRACTION, DEFAULT_ALERT_VOLUME_FRACTION)
            .coerceIn(0f, 1f)
    }

    fun saveAlertVolumeFraction(value: Float) {
        prefs.edit().putFloat(KEY_ALERT_VOLUME_FRACTION, value.coerceIn(0f, 1f)).apply()
    }

    companion object {
        private const val KEY_ALERT_VOLUME_FRACTION = "alert_volume_fraction"
        const val DEFAULT_ALERT_VOLUME_FRACTION = 1.0f
    }
}
