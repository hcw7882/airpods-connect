#!/system/bin/sh
ui_print "- Installing AirPods Connect v0.6.2 into /system/priv-app/AirPodsConnect"
if [ ! -f "$MODPATH/system/priv-app/AirPodsConnect/AirPodsConnect.apk" ]; then
  abort "! Missing AirPodsConnect.apk — build this zip using ./scripts/package_ksu_module.sh"
fi
set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
ui_print "- OnePlus 15 / ColorOS 17 Multipoint (zero SELinux patches required):"
ui_print "  Install the isolated VendorID hook APK and enable it for com.android.bluetooth in LSPosed."
ui_print "- Non-OPlus ROM optional resetprop opt-in:"
ui_print "  su -c 'touch /data/adb/airpods_connect_enable_resetprop && reboot'"
