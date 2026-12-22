package com.hcw7882.airpodsconnect.transport

import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import com.hcw7882.airpodsconnect.protocol.isAppleVendorIdValue
import java.io.File

enum class OverlayStatus {
    ENABLED_CONFLICT,
    DISABLED_OK,
    NOT_INSTALLED,
}

data class OnePlusDiagnostics(
    val overlayStatus: OverlayStatus,
    val ignoringBatteryOptimizations: Boolean,
    val canDrawOverlays: Boolean,
    val hasBluetoothPrivileged: Boolean,
    val vendorIdHelperInstalled: Boolean,
    val vendorIdToggleActive: Boolean,
    val bluetoothVendorId: String?,
    val appleVendorIdActive: Boolean,
)

object OplusConflictDetector {
    const val OPLUS_BT_OVERLAY_PACKAGE = "com.android.bluetooth.oplus.overlay"
    const val VENDOR_ID_HELPER_PACKAGE = "com.hcw7882.airpodsconnect.xposed"
    const val VENDOR_ID_TOGGLE_FLAG = "/data/local/tmp/airpods_connect_spoof_004c"
    const val SYSPROP_VENDOR_ID = "bluetooth.device_id.vendor_id"
    const val DISABLE_OVERLAY_CMD = "adb shell pm disable-user --user 0 com.android.bluetooth.oplus.overlay && adb reboot"
    const val ENABLE_SPOOF_CMD = "su -c 'touch /data/local/tmp/airpods_connect_spoof_004c && reboot'"
    const val DISABLE_SPOOF_CMD = "su -c 'rm -f /data/local/tmp/airpods_connect_spoof_004c && reboot'"

    fun inspect(context: Context): OnePlusDiagnostics {
        val overlay = checkOverlayState(context)
        val pm = context.getSystemService(PowerManager::class.java)
        val ignoringOpt = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        val canDraw = Settings.canDrawOverlays(context)
        val hasPrivileged = context.checkSelfPermission("android.permission.BLUETOOTH_PRIVILEGED") ==
            PackageManager.PERMISSION_GRANTED
        val helperInstalled = runCatching {
            context.packageManager.getApplicationInfo(VENDOR_ID_HELPER_PACKAGE, 0)
            true
        }.getOrDefault(false)
        val toggleActive = runCatching { File(VENDOR_ID_TOGGLE_FLAG).exists() }.getOrDefault(false)
        val vendorProp = readBluetoothVendorId()
        val appleActive = isAppleVendorIdActive(vendorProp, toggleActive)
        return OnePlusDiagnostics(
            overlayStatus = overlay,
            ignoringBatteryOptimizations = ignoringOpt,
            canDrawOverlays = canDraw,
            hasBluetoothPrivileged = hasPrivileged,
            vendorIdHelperInstalled = helperInstalled,
            vendorIdToggleActive = toggleActive,
            bluetoothVendorId = vendorProp,
            appleVendorIdActive = appleActive,
        )
    }

    fun readBluetoothVendorId(): String? = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val getter = clazz.getMethod("get", String::class.java, String::class.java)
        (getter.invoke(null, SYSPROP_VENDOR_ID, "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun isAppleVendorIdActive(
        vendorProp: String? = readBluetoothVendorId(),
        flagExists: Boolean = runCatching { File(VENDOR_ID_TOGGLE_FLAG).exists() }.getOrDefault(false),
    ): Boolean = if (vendorProp != null) isAppleVendorIdValue(vendorProp) else flagExists

    fun checkOverlayState(context: Context): OverlayStatus {
        return try {
            val info = context.packageManager.getApplicationInfo(OPLUS_BT_OVERLAY_PACKAGE, 0)
            if (info.enabled) OverlayStatus.ENABLED_CONFLICT else OverlayStatus.DISABLED_OK
        } catch (_: PackageManager.NameNotFoundException) {
            OverlayStatus.NOT_INSTALLED
        }
    }
}
