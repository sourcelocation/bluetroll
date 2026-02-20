package com.bluetroll.finder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class BleMonitorService : Service() {
    private val repo by lazy { TargetMacRepository(applicationContext) }
    private val settingsRepo by lazy { MonitorSettingsRepository(applicationContext) }
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var scanner: BluetoothLeScanner? = null
    private var currentTargets: Set<String> = emptySet()
    private var classicReceiverRegistered = false
    private var wakeLock: PowerManager.WakeLock? = null

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            DetectionStore.noteBleCallback()
            processResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            DetectionStore.noteBleCallback(results.size)
            results.forEach(::processResult)
        }

        override fun onScanFailed(errorCode: Int) {
            DetectionStore.noteScanFailure(errorCode)
            DetectionStore.setError("Scan failed: $errorCode")
            restartScan()
        }
    }

    private val classicDiscoveryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    DetectionStore.noteClassicCallback()
                    val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                    val address = DetectionStore.normalizeMac(device.address ?: return)
                    val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).toInt()
                        .takeIf { it != Short.MIN_VALUE.toInt() }
                    val isTarget = currentTargets.contains(address)
                    val name = safeDeviceName(device, null)
                    DetectionStore.onNearbySeen(
                        mac = address,
                        name = name,
                        rssi = rssi,
                        transport = "Classic",
                        isTarget = isTarget
                    )
                    if (!isTarget) return
                    DetectionStore.onMatchedClassic(address, name, rssi)
                    triggerAlertIfNeeded(address, rssi ?: -85)
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    startClassicDiscovery()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannels()
        startForeground(SERVICE_NOTIFICATION_ID, buildServiceNotification())
        acquireWakeLock()
        registerClassicReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        currentTargets = repo.load().map(DetectionStore::normalizeMac).toSet()
        DetectionStore.setTrackedMacs(currentTargets.toList())
        if (currentTargets.isEmpty()) {
            DetectionStore.setError("No target MAC addresses configured (debug scan still running)")
        }
        if (!hasScanPermission()) {
            DetectionStore.setError("Missing required scan permissions (Bluetooth Scan + Fine Location)")
            DetectionStore.setScanning(false)
            return START_STICKY
        }
        if (!isLocationServicesEnabled()) {
            DetectionStore.setError("Location services are OFF. Many devices won't return BLE scans until Location is ON.")
        }

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = bluetoothManager.adapter
        if (adapter == null || !adapter.isEnabled) {
            DetectionStore.setError("Bluetooth is disabled")
            DetectionStore.setScanning(false)
            return START_STICKY
        }

        bluetoothAdapter = adapter
        scanner = adapter.bluetoothLeScanner
        restartScan()
        startClassicDiscovery()
        return START_STICKY
    }

    override fun onDestroy() {
        stopScan()
        stopClassicDiscovery()
        unregisterClassicReceiver()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun processResult(result: ScanResult) {
        val address = DetectionStore.normalizeMac(result.device.address ?: return)
        val isTarget = currentTargets.contains(address)
        DetectionStore.onNearbySeen(
            mac = address,
            name = safeDeviceName(result.device, result.scanRecord?.deviceName),
            rssi = result.rssi,
            transport = "BLE",
            isTarget = isTarget
        )
        if (!isTarget) return

        DetectionStore.onMatchedResult(result)
        triggerAlertIfNeeded(address, result.rssi)
    }

    private fun triggerAlertIfNeeded(mac: String, rssi: Int) {
        val lastAlertMs = DetectionStore.state.value.lastAlertAtMs
        val now = System.currentTimeMillis()
        if (lastAlertMs != null && now - lastAlertMs <= 10_000L) return
        DetectionStore.noteAlertNow()
        AlertController.playAlert(this, settingsRepo.loadAlertVolumeFraction())
        notifyAndOpen(mac, rssi)
    }

    private fun notifyAndOpen(mac: String, rssi: Int) {
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_SOURCE_ALERT, true)

        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            1001,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val content = "$mac RSSI $rssi dBm"
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.alert_notification_title))
            .setContentText(content)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(fullScreenPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .build()

        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(ALERT_NOTIFICATION_ID, notification)
    }

    private fun restartScan() {
        stopScan()
        val activeScanner = scanner ?: return

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
            .build()

        try {
            // Scan unfiltered and match in-app. Some chipsets miss device-address filters.
            activeScanner.startScan(emptyList(), settings, callback)
            DetectionStore.setScanning(true)
            DetectionStore.setError(null)
            DetectionStore.clearScanFailure()
        } catch (ex: SecurityException) {
            DetectionStore.setScanning(false)
            DetectionStore.setError("Scan permission rejected")
        } catch (ex: IllegalArgumentException) {
            DetectionStore.setScanning(false)
            DetectionStore.setError("Invalid scan filter configuration")
        }
    }

    private fun stopScan() {
        try {
            scanner?.stopScan(callback)
        } catch (_: Throwable) {
        }
        DetectionStore.setScanning(false)
    }

    private fun startClassicDiscovery() {
        val adapter = bluetoothAdapter ?: return
        try {
            if (adapter.isDiscovering) return
            adapter.startDiscovery()
        } catch (_: SecurityException) {
        }
    }

    private fun stopClassicDiscovery() {
        val adapter = bluetoothAdapter ?: return
        try {
            if (adapter.isDiscovering) {
                adapter.cancelDiscovery()
            }
        } catch (_: SecurityException) {
        }
    }

    private fun registerClassicReceiver() {
        if (classicReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        registerReceiver(classicDiscoveryReceiver, filter)
        classicReceiverRegistered = true
    }

    private fun unregisterClassicReceiver() {
        if (!classicReceiverRegistered) return
        try {
            unregisterReceiver(classicDiscoveryReceiver)
        } catch (_: Throwable) {
        }
        classicReceiverRegistered = false
    }

    private fun hasScanPermission(): Boolean {
        val grantedScan = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.BLUETOOTH_SCAN
        ) == PackageManager.PERMISSION_GRANTED
        val grantedFineLocation = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return grantedScan && grantedFineLocation
    }

    private fun isLocationServicesEnabled(): Boolean {
        val lm = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lm.isLocationEnabled
        } else {
            @Suppress("DEPRECATION")
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }

    private fun buildServiceNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            1002,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, SERVICE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(getString(R.string.service_notification_text))
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun safeDeviceName(device: BluetoothDevice, fallback: String?): String? {
        return try {
            device.name ?: fallback
        } catch (_: SecurityException) {
            fallback
        }
    }

    private fun createChannels() {
        val manager = getSystemService(NotificationManager::class.java)

        val serviceChannel = NotificationChannel(
            SERVICE_CHANNEL_ID,
            getString(R.string.service_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.service_channel_desc)
            setSound(null, null)
        }

        val alertChannel = NotificationChannel(
            ALERT_CHANNEL_ID,
            getString(R.string.alert_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.alert_channel_desc)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        manager.createNotificationChannel(serviceChannel)
        manager.createNotificationChannel(alertChannel)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "BluetoothRetriever:BleScanWakeLock"
        ).apply {
            setReferenceCounted(false)
            try {
                acquire()
            } catch (_: Throwable) {
            }
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        try {
            if (lock.isHeld) {
                lock.release()
            }
        } catch (_: Throwable) {
        } finally {
            wakeLock = null
        }
    }

    companion object {
        const val SERVICE_CHANNEL_ID = "monitor_channel"
        const val ALERT_CHANNEL_ID = "alert_channel"
        private const val SERVICE_NOTIFICATION_ID = 4001
        private const val ALERT_NOTIFICATION_ID = 4002

        fun start(context: Context) {
            val intent = Intent(context, BleMonitorService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, BleMonitorService::class.java)
            context.stopService(intent)
        }
    }
}
