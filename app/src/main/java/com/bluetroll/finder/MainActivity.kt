package com.bluetroll.finder

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bluetroll.finder.ui.theme.BluetoothRetrieverTheme
import kotlin.math.max
import kotlin.math.min

class MainActivity : ComponentActivity() {
    private lateinit var repo: TargetMacRepository
    private lateinit var settingsRepo: MonitorSettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = TargetMacRepository(applicationContext)
        settingsRepo = MonitorSettingsRepository(applicationContext)
        DetectionStore.setTrackedMacs(repo.load())

        enableEdgeToEdge()
        setContent {
            BluetoothRetrieverTheme {
                MonitorScreen(repo = repo, settingsRepo = settingsRepo)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    companion object {
        const val EXTRA_SOURCE_ALERT = "source_alert"
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun MonitorScreen(
    repo: TargetMacRepository,
    settingsRepo: MonitorSettingsRepository
) {
    val context = LocalContext.current
    val state by DetectionStore.state.collectAsStateWithLifecycle()
    var macInput by rememberSaveable { mutableStateOf(repo.toEditableText(state.trackedMacs)) }
    var alertVolumeFraction by rememberSaveable {
        mutableFloatStateOf(settingsRepo.loadAlertVolumeFraction())
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        BleMonitorService.start(context)
    }

    LaunchedEffect(state.trackedMacs) {
        if (macInput.isBlank()) macInput = repo.toEditableText(state.trackedMacs)
    }

    LaunchedEffect(Unit) {
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) launcher.launch(missing.toTypedArray()) else BleMonitorService.start(context)
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Bluetooth Retriever", fontWeight = FontWeight.SemiBold) })
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (state.isScanning) Color(0xFF123126) else Color(0xFF351A1D)
                    )
                ) {
                    Text(
                        text = if (state.isScanning) "Scanner running" else "Scanner stopped",
                        modifier = Modifier.padding(12.dp),
                        color = if (state.isScanning) Color(0xFF9AF2D6) else Color(0xFFFFB1B9),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            state.error?.let { errorMsg ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                        Text(
                            text = errorMsg,
                            modifier = Modifier.padding(12.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            item {
                DiagnosticsCard(state = state)
            }

            item {
                SettingsCard(
                    macInput = macInput,
                    onMacInputChange = { macInput = it },
                    alertVolumeFraction = alertVolumeFraction,
                    onAlertVolumeChange = {
                        alertVolumeFraction = it
                        settingsRepo.saveAlertVolumeFraction(it)
                    },
                    onSave = {
                        val saved = repo.saveFromInput(macInput)
                        DetectionStore.setTrackedMacs(saved)
                        BleMonitorService.start(context)
                    },
                    onStop = { BleMonitorService.stop(context) }
                )
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { BleMonitorService.start(context) }) { Text("Start") }
                    Button(onClick = { AlertController.stopAlert() }) { Text("Silence") }
                }
            }

            item { DeviceTelemetryCard(state.activeDevice) }

            item { NearbyDebugCard(state.nearbyDevices) }
        }
    }
}

@Composable
private fun DiagnosticsCard(state: MonitorUiState) {
    val context = LocalContext.current
    val scanGranted = isPermissionGranted(context, Manifest.permission.BLUETOOTH_SCAN)
    val connectGranted = isPermissionGranted(context, Manifest.permission.BLUETOOTH_CONNECT)
    val notifyGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        isPermissionGranted(context, Manifest.permission.POST_NOTIFICATIONS)
    } else {
        true
    }
    val locationOn = isLocationServicesEnabled(context)
    val batteryOptimizationsIgnored = isIgnoringBatteryOptimizations(context)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Diagnostics", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
            Text("Perm BLUETOOTH_SCAN: $scanGranted")
            Text("Perm BLUETOOTH_CONNECT: $connectGranted")
            Text("Perm NOTIFICATIONS: $notifyGranted")
            Text("Location services ON: $locationOn")
            Text("Battery optimization ignored: $batteryOptimizationsIgnored")
            Text("BLE callbacks: ${state.bleCallbacks}")
            Text("Classic callbacks: ${state.classicCallbacks}")
            Text("BLE scan failure code: ${state.lastScanFailureCode ?: "none"}")
            Text("Targets configured: ${state.trackedMacs.size}")
            if (!batteryOptimizationsIgnored) {
                Spacer(modifier = Modifier.height(6.dp))
                Button(onClick = { requestIgnoreBatteryOptimizations(context) }) {
                    Text("Disable battery optimization")
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    macInput: String,
    onMacInputChange: (String) -> Unit,
    alertVolumeFraction: Float,
    onAlertVolumeChange: (Float) -> Unit,
    onSave: () -> Unit,
    onStop: () -> Unit
) {
    Card {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Settings", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Tracked MAC addresses")
            OutlinedTextField(
                value = macInput,
                onValueChange = onMacInputChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp),
                placeholder = { Text("AA:BB:CC:DD:EE:FF\\n11:22:33:44:55:66") }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onSave) { Text("Save + Reload") }
                Button(onClick = onStop) { Text("Stop Service") }
            }
            Text("Alert Volume: ${(alertVolumeFraction * 100).toInt()}%")
            Slider(value = alertVolumeFraction, onValueChange = onAlertVolumeChange, valueRange = 0f..1f)
        }
    }
}

@Composable
private fun DeviceTelemetryCard(device: DeviceTelemetry?) {
    Card(modifier = Modifier.fillMaxWidth()) {
        if (device == null) {
            Text("No tracked device detected yet.", modifier = Modifier.padding(12.dp))
        } else {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Matched Device", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("MAC: ${device.mac}")
                Text("Name: ${device.name ?: "unknown"}")
                Text("RSSI: ${device.rssi} dBm")
                Text("Estimated distance: ${"%.2f".format(device.estimatedDistanceMeters)} m")
                Text("TX power: ${device.txPower} dBm")
                Text("Packets seen: ${device.packetCount}")
                Text("Last seen: ${DateUtils.getRelativeTimeSpanString(device.lastSeenMs)}")
                Text(
                    "Services: ${if (device.serviceUuids.isEmpty()) "none" else device.serviceUuids.joinToString()}",
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text("Manufacturer data: ${device.manufacturerDataSummary}")
                Text("Raw bytes: ${device.rawBytesSize}")
                Spacer(modifier = Modifier.height(8.dp))
                Text("RSSI history (60s)", fontWeight = FontWeight.SemiBold)
                RssiHistoryGraph(points = device.history)
            }
        }
    }
}

@Composable
private fun NearbyDebugCard(devices: List<NearbyDeviceDebug>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Nearby Devices (Debug)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Latest ${min(devices.size, 25)} devices seen")

            if (devices.isEmpty()) {
                Text("No scan results yet.")
            } else {
                devices.take(25).forEach { item ->
                    val age = DateUtils.getRelativeTimeSpanString(item.lastSeenMs).toString()
                    val label = buildString {
                        append(item.mac)
                        if (item.isTarget) append("  [TARGET]")
                    }
                    Text(label, fontWeight = if (item.isTarget) FontWeight.Bold else FontWeight.Normal)
                    Text(
                        text = "${item.transport} | RSSI ${item.rssi?.toString() ?: "n/a"} | ${item.name ?: "unknown"} | $age",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun RssiHistoryGraph(points: List<SignalPoint>) {
    val lineColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(190.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(8.dp)
    ) {
        if (points.isEmpty()) return@Canvas

        val width = size.width
        val height = size.height
        val now = points.last().timestampMs
        val start = now - 60_000L

        val minRssi = min(points.minOf { it.rssi }, -95)
        val maxRssi = max(points.maxOf { it.rssi }, -20)
        val span = (maxRssi - minRssi).coerceAtLeast(8)

        for (i in 0..4) {
            val y = (height / 4f) * i
            drawLine(gridColor, Offset(0f, y), Offset(width, y), strokeWidth = 1f)
        }

        var prev: Offset? = null
        points.forEach { point ->
            val xRatio = ((point.timestampMs - start).toFloat() / 60_000f).coerceIn(0f, 1f)
            val yRatio = (point.rssi - minRssi).toFloat() / span
            val x = xRatio * width
            val y = height - yRatio * height
            val current = Offset(x, y)
            prev?.let { drawLine(lineColor, it, current, strokeWidth = 3f) }
            prev = current
        }
    }
}

private fun requiredPermissions(): List<String> {
    val list = mutableListOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.ACCESS_FINE_LOCATION
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        list += Manifest.permission.POST_NOTIFICATIONS
    }
    return list
}

private fun isPermissionGranted(context: Context, permission: String): Boolean {
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

private fun isLocationServicesEnabled(context: Context): Boolean {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        lm.isLocationEnabled
    } else {
        @Suppress("DEPRECATION")
        lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

private fun requestIgnoreBatteryOptimizations(context: Context) {
    val requestIntent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}")
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    runCatching { context.startActivity(requestIntent) }
        .onFailure { runCatching { context.startActivity(fallbackIntent) } }
}
