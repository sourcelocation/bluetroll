package com.bluetroll.finder

import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import kotlin.math.pow

data class SignalPoint(
    val timestampMs: Long,
    val rssi: Int
)

data class DeviceTelemetry(
    val mac: String,
    val name: String?,
    val rssi: Int,
    val txPower: Int,
    val estimatedDistanceMeters: Double,
    val packetCount: Long,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val serviceUuids: List<String>,
    val manufacturerDataSummary: String,
    val rawBytesSize: Int,
    val history: List<SignalPoint>
)

data class NearbyDeviceDebug(
    val mac: String,
    val name: String?,
    val rssi: Int?,
    val transport: String,
    val isTarget: Boolean,
    val lastSeenMs: Long
)

data class MonitorUiState(
    val isScanning: Boolean = false,
    val trackedMacs: List<String> = emptyList(),
    val activeDevice: DeviceTelemetry? = null,
    val lastAlertAtMs: Long? = null,
    val error: String? = null,
    val nearbyDevices: List<NearbyDeviceDebug> = emptyList(),
    val bleCallbacks: Long = 0,
    val classicCallbacks: Long = 0,
    val lastScanFailureCode: Int? = null
)

object DetectionStore {
    private const val historyWindowMs = 60_000L
    private const val maxDebugDevices = 50

    private val _state = MutableStateFlow(MonitorUiState())
    val state: StateFlow<MonitorUiState> = _state

    fun setTrackedMacs(macs: List<String>) {
        _state.update { it.copy(trackedMacs = macs.map(::normalizeMac)) }
    }

    fun setScanning(scanning: Boolean) {
        _state.update { it.copy(isScanning = scanning) }
    }

    fun setError(message: String?) {
        _state.update { it.copy(error = message) }
    }

    fun noteAlertNow() {
        _state.update { it.copy(lastAlertAtMs = System.currentTimeMillis()) }
    }

    fun clearActive() {
        _state.update { it.copy(activeDevice = null) }
    }

    fun noteBleCallback(count: Int = 1) {
        _state.update { it.copy(bleCallbacks = it.bleCallbacks + count) }
    }

    fun noteClassicCallback() {
        _state.update { it.copy(classicCallbacks = it.classicCallbacks + 1) }
    }

    fun noteScanFailure(code: Int) {
        _state.update { it.copy(lastScanFailureCode = code) }
    }

    fun clearScanFailure() {
        _state.update { it.copy(lastScanFailureCode = null) }
    }

    fun onNearbySeen(
        mac: String,
        name: String?,
        rssi: Int?,
        transport: String,
        isTarget: Boolean
    ) {
        val normalizedMac = normalizeMac(mac)
        val now = System.currentTimeMillis()
        _state.update { current ->
            val updated = current.nearbyDevices
                .filterNot { it.mac == normalizedMac }
                .toMutableList()
                .apply {
                    add(
                        0,
                        NearbyDeviceDebug(
                            mac = normalizedMac,
                            name = name,
                            rssi = rssi,
                            transport = transport,
                            isTarget = isTarget,
                            lastSeenMs = now
                        )
                    )
                }
                .take(maxDebugDevices)
            current.copy(nearbyDevices = updated)
        }
    }

    fun onMatchedResult(result: ScanResult) {
        val now = System.currentTimeMillis()
        val mac = normalizeMac(result.device.address ?: return)
        val tx = if (result.txPower == ScanResult.TX_POWER_NOT_PRESENT) -59 else result.txPower
        val distance = estimateDistanceMeters(result.rssi, tx)
        val rec = result.scanRecord
        val name = result.device.name ?: rec?.deviceName
        val serviceUuids = rec?.serviceUuids?.map { it.toString() }.orEmpty()
        val manufacturerDataSummary = summarizeManufacturerData(rec)
        val rawBytesSize = rec?.bytes?.size ?: 0

        updateActiveDevice(
            now = now,
            mac = mac,
            name = name,
            rssi = result.rssi,
            txPower = tx,
            estimatedDistanceMeters = distance,
            serviceUuids = serviceUuids,
            manufacturerDataSummary = manufacturerDataSummary,
            rawBytesSize = rawBytesSize
        )
    }

    fun onMatchedClassic(mac: String, name: String?, rssi: Int?) {
        val now = System.currentTimeMillis()
        val normalizedMac = normalizeMac(mac)
        val tx = -59
        val signal = rssi ?: -85
        val distance = estimateDistanceMeters(signal, tx)

        updateActiveDevice(
            now = now,
            mac = normalizedMac,
            name = name,
            rssi = signal,
            txPower = tx,
            estimatedDistanceMeters = distance,
            serviceUuids = emptyList(),
            manufacturerDataSummary = "classic_discovery",
            rawBytesSize = 0
        )
    }

    private fun updateActiveDevice(
        now: Long,
        mac: String,
        name: String?,
        rssi: Int,
        txPower: Int,
        estimatedDistanceMeters: Double,
        serviceUuids: List<String>,
        manufacturerDataSummary: String,
        rawBytesSize: Int
    ) {
        _state.update { current ->
            val old = current.activeDevice
            val history = buildHistory(old?.history.orEmpty(), now, rssi)
            val packetCount = if (old?.mac == mac) old.packetCount + 1 else 1
            val firstSeen = if (old?.mac == mac) old.firstSeenMs else now

            current.copy(
                activeDevice = DeviceTelemetry(
                    mac = mac,
                    name = name,
                    rssi = rssi,
                    txPower = txPower,
                    estimatedDistanceMeters = estimatedDistanceMeters,
                    packetCount = packetCount,
                    firstSeenMs = firstSeen,
                    lastSeenMs = now,
                    serviceUuids = serviceUuids,
                    manufacturerDataSummary = manufacturerDataSummary,
                    rawBytesSize = rawBytesSize,
                    history = history
                ),
                error = null
            )
        }
    }

    fun normalizeMac(mac: String): String {
        return mac.uppercase(Locale.US).replace('-', ':').trim()
    }

    private fun summarizeManufacturerData(record: ScanRecord?): String {
        record ?: return "none"
        val data = record.manufacturerSpecificData
        if (data == null || data.size() == 0) return "none"
        val pieces = mutableListOf<String>()
        for (i in 0 until data.size()) {
            val key = data.keyAt(i)
            val value = data.valueAt(i)
            pieces += "id=$key bytes=${value?.size ?: 0}"
        }
        return pieces.joinToString("; ")
    }

    private fun buildHistory(old: List<SignalPoint>, now: Long, rssi: Int): List<SignalPoint> {
        val cutoff = now - historyWindowMs
        val filtered = old.filter { it.timestampMs >= cutoff }.toMutableList()

        val last = filtered.lastOrNull()
        if (last != null && (now / 1000L) == (last.timestampMs / 1000L)) {
            filtered[filtered.lastIndex] = SignalPoint(now, rssi)
        } else {
            filtered += SignalPoint(now, rssi)
        }
        return filtered
    }

    private fun estimateDistanceMeters(rssi: Int, txPower: Int): Double {
        if (rssi == 0) return -1.0
        val ratio = (txPower - rssi).toDouble() / 20.0
        return 10.0.pow(ratio)
    }
}
