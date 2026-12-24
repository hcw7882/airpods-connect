package com.hcw7882.airpodsconnect.transport

import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import com.hcw7882.airpodsconnect.protocol.isAppleVendorIdValue

enum class OverlayStatus {
    ENABLED_CONFLICT,
    DISABLED_OK,
    NOT_INSTALLED,
}

enum class VendorIdHookState(val label: String) {
    ACTIVE("Active (0x079A -> 0x004C)"),
    ARMED("Armed (awaiting BT enable)"),
    BYPASSED_CRASH_LOOP("Bypassed (BT crash-loop guard)"),
    FAIL_OPEN("Fail-Open (symbol/OTA mismatch)"),
    DISABLED("Disabled"),
    UNKNOWN("Inactive / Not loaded"),
}

data class OnePlusDiagnostics(
    val overlayStatus: OverlayStatus,
    val ignoringBatteryOptimizations: Boolean,
    val canDrawOverlays: Boolean,
    val hasBluetoothPrivileged: Boolean,
    val bluetoothVendorId: String?,
    val vendorIdHookState: VendorIdHookState,
    val vendorIdHookStatusRaw: String?,
    val appleVendorIdActive: Boolean,
)

object OplusConflictDetector {
    const val OPLUS_BT_OVERLAY_PACKAGE = "com.android.bluetooth.oplus.overlay"
    const val SYSPROP_VENDOR_ID = "bluetooth.device_id.vendor_id"
    const val DISABLE_OVERLAY_CMD = "adb shell pm disable-user --user 0 com.android.bluetooth.oplus.overlay && adb reboot"

    fun inspect(context: Context): OnePlusDiagnostics {
        val overlay = checkOverlayState(context)
        val pm = context.getSystemService(PowerManager::class.java)
        val ignoringOpt = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        val canDraw = Settings.canDrawOverlays(context)
        val hasPrivileged = context.checkSelfPermission("android.permission.BLUETOOTH_PRIVILEGED") ==
            PackageManager.PERMISSION_GRANTED
        val vendorProp = readBluetoothVendorId()
        val hookStatusRaw = readVendorIdHookStatusRaw()
        val hookState = parseHookState(hookStatusRaw)
        val isOplusRom = overlay != OverlayStatus.NOT_INSTALLED
        val appleActive = isAppleVendorIdActive(
            vendorProp = vendorProp,
            hookState = hookState,
            isOplusRom = isOplusRom,
        )
        return OnePlusDiagnostics(
            overlayStatus = overlay,
            ignoringBatteryOptimizations = ignoringOpt,
            canDrawOverlays = canDraw,
            hasBluetoothPrivileged = hasPrivileged,
            bluetoothVendorId = vendorProp,
            vendorIdHookState = hookState,
            vendorIdHookStatusRaw = hookStatusRaw,
            appleVendorIdActive = appleActive,
        )
    }

    fun readBluetoothVendorId(): String? = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val getter = clazz.getMethod("get", String::class.java, String::class.java)
        (getter.invoke(null, SYSPROP_VENDOR_ID, "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun readVendorIdHookStatusRaw(): String? = VendorIdStatusClient.latestRawStatus

    fun parseHookState(raw: String?): VendorIdHookState = when {
        raw == null -> VendorIdHookState.UNKNOWN
        raw.startsWith("ACTIVE:0x004C", ignoreCase = true) -> VendorIdHookState.ACTIVE
        raw.startsWith("ARMED", ignoreCase = true) || raw.startsWith("ALREADY_ARMED", ignoreCase = true) -> VendorIdHookState.ARMED
        raw.startsWith("BYPASSED_CRASH_LOOP", ignoreCase = true) -> VendorIdHookState.BYPASSED_CRASH_LOOP
        raw.startsWith("FAIL_OPEN", ignoreCase = true) -> VendorIdHookState.FAIL_OPEN
        raw.startsWith("DISABLED", ignoreCase = true) -> VendorIdHookState.DISABLED
        else -> VendorIdHookState.UNKNOWN
    }

    /**
     * Reports Apple VendorID 0x004C active strictly from confirmed status IPC (or sysprop on
     * non-OPlus ROMs). On ColorOS 17 / OnePlus 15, bluetooth.device_id.vendor_id is ignored in
     * libbluetooth_jni.so (hardcoded 0x079A), so only a confirmed ACTIVE status reports 0x004C.
     */
    fun isAppleVendorIdActive(
        vendorProp: String? = readBluetoothVendorId(),
        hookState: VendorIdHookState = parseHookState(readVendorIdHookStatusRaw()),
        isOplusRom: Boolean = true,
    ): Boolean = when {
        hookState == VendorIdHookState.ACTIVE -> true
        !isOplusRom && isAppleVendorIdValue(vendorProp) -> true
        else -> false
    }

    fun checkOverlayState(context: Context): OverlayStatus {
        return try {
            val info = context.packageManager.getApplicationInfo(OPLUS_BT_OVERLAY_PACKAGE, 0)
            if (info.enabled) OverlayStatus.ENABLED_CONFLICT else OverlayStatus.DISABLED_OK
        } catch (_: PackageManager.NameNotFoundException) {
            OverlayStatus.NOT_INSTALLED
        }
    }
}
