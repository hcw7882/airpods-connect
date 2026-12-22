#!/system/bin/sh
# Runtime-gated Apple VendorID 0x004C spoofing for OnePlus 15 / ColorOS 17.
# ColorOS 17 reads bluetooth.device_id.* natively in oplus_btif_device_identification.cc —
# zero C++ native hooks and zero LSPosed dependency required.
FLAG_FILE="/data/local/tmp/airpods_connect_spoof_004c"

if [ -f "$FLAG_FILE" ] && command -v resetprop >/dev/null 2>&1; then
  resetprop bluetooth.device_id.vendor_id 0x004C
  resetprop bluetooth.device_id.vendor_id_source 0x0001
  resetprop bluetooth.device_id.product_id 0x0000
  resetprop bluetooth.device_id.version 0x0000
fi
