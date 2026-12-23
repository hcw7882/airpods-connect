#!/system/bin/sh
# Runtime-gated Bluetooth Device ID props for OnePlus 15 / ColorOS 17.
# ColorOS 17 libbluetooth_jni.so reads vendor_id_source/product_id/version from these sysprops
# (btif_enable_bluetooth_evt @ 0x80880c..0x808848), while vendor=0x079A is hardcoded in C++
# and overridden to 0x004C by the isolated :xposed-vendorid ARM64 hook when FLAG_FILE exists.
FLAG_FILE="/data/local/tmp/airpods_connect_spoof_004c"

if [ -f "$FLAG_FILE" ] && command -v resetprop >/dev/null 2>&1; then
  resetprop bluetooth.device_id.vendor_id 0x004C
  resetprop bluetooth.device_id.vendor_id_source 0x0001
  resetprop bluetooth.device_id.product_id 0x0000
  resetprop bluetooth.device_id.version 0x0000
fi
