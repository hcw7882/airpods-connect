#!/system/bin/sh
# Optional Device ID sysprop override strictly for non-OPlus ROMs.
# Unused on OnePlus 15 / ColorOS 17, where libbluetooth_jni.so hardcodes VendorID 0x079A
# and the isolated VendorID hook module overrides it to 0x004C in-memory with zero SELinux patches.
OPT_IN_FILE="/data/adb/airpods_connect_enable_resetprop"

if [ -f "$OPT_IN_FILE" ] && command -v resetprop >/dev/null 2>&1; then
  resetprop bluetooth.device_id.vendor_id 0x004C
  resetprop bluetooth.device_id.vendor_id_source 0x0001
  resetprop bluetooth.device_id.product_id 0x0000
  resetprop bluetooth.device_id.version 0x0000
fi
