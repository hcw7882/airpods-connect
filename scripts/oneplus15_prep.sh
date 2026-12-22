#!/usr/bin/env bash
set -euo pipefail

echo "[1/3] Checking connected OnePlus 15 device..."
adb get-state

echo "[2/3] Disabling conflicting native OPlus Bluetooth AirPods overlay..."
adb shell pm disable-user --user 0 com.android.bluetooth.oplus.overlay || true

echo "[3/3] Verifying disabled package list..."
adb shell pm list packages -d | grep -i oplus || true
echo "Done. Reboot device so AirPods Connect has exclusive L2CAP PSM 0x1001 ownership."
