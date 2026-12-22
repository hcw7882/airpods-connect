#!/system/bin/sh
ui_print "- Installing AirPods Connect into /system/priv-app/AirPodsConnect"
if [ ! -f "$MODPATH/system/priv-app/AirPodsConnect/AirPodsConnect.apk" ]; then
  abort "! Missing AirPodsConnect.apk — build this zip using ./scripts/package_ksu_module.sh"
fi
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
ui_print "- OnePlus 15 / ColorOS 17 Apple VendorID 0x004C (no LSPosed needed):"
ui_print "  Enable : su -c 'touch /data/local/tmp/airpods_connect_spoof_004c && reboot'"
ui_print "  Disable: su -c 'rm -f /data/local/tmp/airpods_connect_spoof_004c && reboot'"
