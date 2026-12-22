package com.hcw7882.airpodsconnect.xposed

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

/**
 * Isolated LSPosed module scoped exclusively to com.android.bluetooth.
 *
 * LEGACY FALLBACK ONLY: NOT required on OnePlus 15 / ColorOS 17, which reads
 * `bluetooth.device_id.*` natively via KernelSU Next `resetprop` in `:ksu-systemapp`.
 *
 * INVARIANTS (ADR-002 & ADR-003):
 * - NEVER hook legacy Fluoride L2CAP flow-control functions (OxygenOS 16 / ColorOS 17 fixed upstream).
 * - Runtime-gated: create `/data/local/tmp/airpods_connect_spoof_004c` (or toggle via root) to enable.
 * - Fails open cleanly if ColorOS 17 / Android 17 alters Bluetooth AdapterService internals.
 */
class VendorIdHook : IXposedHookLoadPackage {
    companion object {
        private const val TOGGLE_FLAG_PATH = "/data/local/tmp/airpods_connect_spoof_004c"
        private const val APPLE_VENDOR_ID = 0x004C
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "com.android.bluetooth") return

        val enabled = File(TOGGLE_FLAG_PATH).exists()
        XposedBridge.log("AirPodsHook: attached to com.android.bluetooth (spoof004C=$enabled)")
        if (!enabled) return

        runCatching {
            // Fail-open probe for Device Identification / AdapterProperties hooks;
            // native BTA_DmSetLocalDiRecord symbol hook is added via JNI in Milestone M4 after OnePlus 15 ELF audit.
            val adapterService = XposedHelpers.findClassIfExists(
                "com.android.bluetooth.btservice.AdapterService",
                lpparam.classLoader,
            )
            if (adapterService == null) {
                XposedBridge.log("AirPodsHook: AdapterService not found on this ROM; failing open safely")
                return
            }
            XposedHelpers.findAndHookMethod(
                adapterService,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        XposedBridge.log(
                            "AirPodsHook: AdapterService ready for Apple VendorID 0x${APPLE_VENDOR_ID.toString(16)} override"
                        )
                    }
                },
            )
        }.onFailure { err ->
            XposedBridge.log("AirPodsHook: failing open on OS update drift -> ${err.message}")
        }
    }
}
