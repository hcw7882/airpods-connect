#!/system/bin/sh
ui_print "- Installing AirPods Connect into /system/priv-app/AirPodsConnect"
if [ ! -f "$MODPATH/system/priv-app/AirPodsConnect/AirPodsConnect.apk" ]; then
  abort "! Missing AirPodsConnect.apk — build this zip using ./scripts/package_ksu_module.sh"
fi
set_perm_recursive "$MODPATH" 0 0 0755 0644
ui_print "- Reminder: Disable KernelSU 'Unmount Modules' for com.android.bluetooth if enabling xposed-vendorid"
