# Bluetooth Retriever (Android)

Native Kotlin Android app that continuously scans BLE devices in a foreground service, matches against configured MAC addresses, triggers a max-volume alert, and opens a live telemetry screen with estimated distance and a rolling 60-second RSSI graph.

## What is implemented

- Continuous BLE scan in `SCAN_MODE_LOW_LATENCY` from a persistent foreground service.
- Tracked MAC list stored locally in shared preferences.
- Boot receiver to restart monitor service after reboot.
- High-priority alert notification with full-screen intent to open the app from background/lockscreen flow.
- Alarm stream forced to max volume and looped alarm sound until silenced.
- Live telemetry panel for the matched device:
  - MAC, name, RSSI, TX power
  - Estimated distance (RSSI model)
  - Packet count and last-seen time
  - Service UUIDs, manufacturer-data summary, raw payload size
  - 1-minute RSSI history graph (updated at ~1Hz)

## Key files

- `app/src/main/java/com/bluetroll/finder/BleMonitorService.kt`
- `app/src/main/java/com/bluetroll/finder/MainActivity.kt`
- `app/src/main/java/com/bluetroll/finder/DetectionStore.kt`
- `app/src/main/java/com/bluetroll/finder/AlertController.kt`
- `app/src/main/java/com/bluetroll/finder/TargetMacRepository.kt`
- `app/src/main/java/com/bluetroll/finder/BootReceiver.kt`

## Build

Use Android Studio (Hedgehog+/AGP 8.5+) to open this folder and run Gradle sync.

Note: this environment did not have `gradle` installed, so wrapper generation/build verification could not be run here.

## Runtime notes

- You must grant Bluetooth and notification permissions.
- For better persistence, disable battery optimizations for the app manually in Android settings.
- Approximate distance from RSSI is noisy; treat it as directional guidance, not exact meters.
