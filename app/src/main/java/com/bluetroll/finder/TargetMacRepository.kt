package com.bluetroll.finder

import android.content.Context

class TargetMacRepository(context: Context) {
    private val prefs = context.getSharedPreferences("tracked_devices", Context.MODE_PRIVATE)

    fun load(): List<String> {
        val raw = prefs.getString("macs", "") ?: ""
        return parseMacs(raw)
    }

    fun saveFromInput(input: String): List<String> {
        val parsed = parseMacs(input)
        prefs.edit().putString("macs", parsed.joinToString(",")).apply()
        return parsed
    }

    fun toEditableText(macs: List<String>): String = macs.joinToString("\n")

    companion object {
        fun parseMacs(input: String): List<String> {
            return input
                .split(',', '\n', ';', ' ')
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .map(DetectionStore::normalizeMac)
                .distinct()
        }
    }
}
