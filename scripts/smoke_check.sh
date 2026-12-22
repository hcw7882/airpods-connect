#!/usr/bin/env bash
set -euo pipefail

echo "=== OPlus Overlay State ==="
adb shell pm list packages -d | grep -i "com.android.bluetooth.oplus.overlay" || echo "WARNING: Overlay may still be enabled!"

echo "=== Bluetooth Manager Summary ==="
adb shell dumpsys bluetooth_manager | head -n 40

echo "=== Streaming AirPodsConnect, bt_l2cap & AirPodsHook logs (Ctrl+C to stop) ==="
adb logcat -s AirPodsConnect bt_l2cap AirPodsHook
