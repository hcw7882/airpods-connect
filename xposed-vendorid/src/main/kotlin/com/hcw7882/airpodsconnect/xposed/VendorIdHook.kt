package com.hcw7882.airpodsconnect.xposed

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

/**
 * Isolated LSPosed module scoped exclusively to com.android.bluetooth.
 *
 * ColorOS 17 / OnePlus 15 Audit (libbluetooth_jni.so Build ID 8e51bb208fa735fc597120d6d24e259e):
 * - btif_enable_bluetooth_evt (0x808808) hardcodes tSDP_DI_RECORD.vendor = 0x079A in C++ and
 *   omits reading bluetooth.device_id.vendor_id.
 * - BTA_DmSetLocalDiRecord (0x4bc66c) invokes SDP_SetLocalDiRecord (0x98cca8) exclusively via
 *   the writable .data function pointer at legacy::sdp::api (0x108bbc0).
 * - libairpods_vendorid.so atomically swaps that verified .data pointer (zero .text patching,
 *   zero legacy Fluoride L2CAP hooks, full ARM64 BTI/PAC compatibility) to rewrite 0x079A -> 0x004C.
 *
 * INVARIANTS (ADR-002 & ADR-003):
 * - NEVER hook legacy Fluoride L2CAP flow-control functions (OxygenOS 16 / ColorOS 17 fixed upstream).
 * - Runtime-gated: loads libairpods_vendorid.so ONLY when `/data/local/tmp/airpods_connect_spoof_004c` exists.
 * - Crash-loop kill switch (`/data/local/tmp/airpods_connect_hook_guard`): if com.android.bluetooth
 *   restarts twice within 15 seconds while active, auto-bypasses the hook cleanly.
 * - Fails open on any symbol/signature mismatch across future ColorOS OTAs.
 */
class VendorIdHook : IXposedHookZygoteInit, IXposedHookLoadPackage {
    companion object {
        private const val TOGGLE_FLAG_PATH = "/data/local/tmp/airpods_connect_spoof_004c"
        private const val CRASH_GUARD_PRIMARY = "/data/local/tmp/airpods_connect_hook_guard"
        private const val CRASH_GUARD_FALLBACK = "/data/user_de/0/com.android.bluetooth/cache/airpods_connect_hook_guard"
        private const val HOOK_STATUS_PATH = "/data/local/tmp/airpods_connect_hook_status"
        private const val CRASH_WINDOW_MS = 15_000L
        private const val CRASH_THRESHOLD_RESTARTS = 2

        @Volatile private var moduleApkPath: String? = null
        @Volatile private var nativeLoaded: Boolean = false

        @JvmStatic
        private external fun nativeInstallHook(): String
    }

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        moduleApkPath = startupParam.modulePath
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "com.android.bluetooth") return

        val enabled = File(TOGGLE_FLAG_PATH).exists()
        XposedBridge.log("AirPodsHook: attached to com.android.bluetooth (spoof004C=$enabled)")
        if (!enabled) {
            writeStatusBestEffort("DISABLED")
            return
        }

        if (checkAndRecordCrashLoopGuard()) {
            XposedBridge.log("AirPodsHook: auto-disabled after BT crash loop")
            writeStatusBestEffort("BYPASSED_CRASH_LOOP")
            return
        }

        runCatching {
            val adapterService = XposedHelpers.findClassIfExists(
                "com.android.bluetooth.btservice.AdapterService",
                lpparam.classLoader,
            )
            if (adapterService == null) {
                XposedBridge.log("AirPodsHook: AdapterService not found on this ROM; failing open safely")
                writeStatusBestEffort("FAIL_OPEN:no_adapter_service")
                return
            }

            // Hook before onCreate() so the .data pointer swap lands before btif_enable_bluetooth_evt()
            XposedHelpers.findAndHookMethod(
                adapterService,
                "onCreate",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        installNativeHookIfNeeded("AdapterService.onCreate(before)")
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        installNativeHookIfNeeded("AdapterService.onCreate(after)")
                    }
                },
            )
        }.onFailure { err ->
            XposedBridge.log("AirPodsHook: failing open on OS update drift -> ${err.message}")
            writeStatusBestEffort("FAIL_OPEN:${err::class.java.simpleName}")
        }
    }

    private fun installNativeHookIfNeeded(stage: String) {
        if (!File(TOGGLE_FLAG_PATH).exists()) return
        runCatching {
            if (!nativeLoaded) {
                if (!loadNativeLibrary()) {
                    XposedBridge.log("AirPodsHook: could not load libairpods_vendorid.so at $stage; failing open")
                    writeStatusBestEffort("FAIL_OPEN:native_load_failed")
                    return
                }
                nativeLoaded = true
            }
            val result = nativeInstallHook()
            XposedBridge.log("AirPodsHook: nativeInstallHook($stage) -> $result")
        }.onFailure { err ->
            XposedBridge.log("AirPodsHook: nativeInstallHook($stage) failed open -> ${err.message}")
            writeStatusBestEffort("FAIL_OPEN:${err::class.java.simpleName}")
        }
    }

    private fun loadNativeLibrary(): Boolean {
        val apkPath = moduleApkPath
        val candidates = mutableListOf<String>()
        if (!apkPath.isNullOrBlank()) {
            val apkDir = File(apkPath).parentFile
            if (apkDir != null) {
                candidates += File(apkDir, "lib/arm64/libairpods_vendorid.so").absolutePath
                candidates += File(apkDir, "lib/arm64-v8a/libairpods_vendorid.so").absolutePath
            }
            candidates += "$apkPath!/lib/arm64-v8a/libairpods_vendorid.so"
        }

        for (path in candidates) {
            val ok = runCatching {
                System.load(path)
                XposedBridge.log("AirPodsHook: loaded native library from $path")
                true
            }.getOrDefault(false)
            if (ok) return true
        }

        return runCatching {
            System.loadLibrary("airpods_vendorid")
            XposedBridge.log("AirPodsHook: loaded native library via System.loadLibrary")
            true
        }.getOrDefault(false)
    }

    /**
     * Records process start timestamp and returns true if com.android.bluetooth has already
     * restarted at least [CRASH_THRESHOLD_RESTARTS] times within [CRASH_WINDOW_MS].
     */
    private fun checkAndRecordCrashLoopGuard(): Boolean {
        val nowMs = System.currentTimeMillis()
        val guardFile = selectWritableGuardFile() ?: return false
        val recent = runCatching {
            if (!guardFile.exists()) {
                emptyList()
            } else {
                guardFile.readLines()
                    .mapNotNull { it.trim().toLongOrNull() }
                    .filter { ts -> nowMs - ts in 0..CRASH_WINDOW_MS }
            }
        }.getOrDefault(emptyList())

        val updated = (recent + nowMs).takeLast(6)
        runCatching {
            guardFile.parentFile?.mkdirs()
            guardFile.writeText(updated.joinToString("\n") + "\n")
            guardFile.setReadable(true, false)
        }
        return recent.size >= CRASH_THRESHOLD_RESTARTS
    }

    private fun selectWritableGuardFile(): File? {
        for (path in listOf(CRASH_GUARD_PRIMARY, CRASH_GUARD_FALLBACK)) {
            val f = File(path)
            val writable = runCatching {
                f.parentFile?.mkdirs()
                if (f.exists()) f.canWrite() else f.createNewFile()
            }.getOrDefault(false)
            if (writable) return f
        }
        return null
    }

    private fun writeStatusBestEffort(status: String) {
        runCatching {
            val f = File(HOOK_STATUS_PATH)
            f.writeText("$status\n")
            f.setReadable(true, false)
        }
    }
}
