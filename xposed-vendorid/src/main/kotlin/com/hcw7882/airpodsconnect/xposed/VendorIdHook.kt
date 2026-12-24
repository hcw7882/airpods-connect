package com.hcw7882.airpodsconnect.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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
 * v0.6.2 Reboot-Persistent Zero-SELinux Design:
 * - Enabling this module for com.android.bluetooth in LSPosed Manager directly enables the hook
 *   on every boot (no external flag file required).
 * - Crash-loop guard, status file, and optional emergency disable file live inside
 *   com.android.bluetooth's own SELinux-allowed device-protected filesDir.
 * - Reports live status to com.hcw7882.airpodsconnect via explicit package-targeted broadcasts.
 *
 * v0.6.3 Hotfix:
 * - Removes eager Handler(Looper.getMainLooper()) from <clinit> so LSPosed class loading during
 *   Zygote.specializeAppProcess (before ActivityThread.main() prepares Looper) never throws.
 *
 * INVARIANTS (ADR-002 & ADR-003):
 * - NEVER hook legacy Fluoride L2CAP flow-control functions (OxygenOS 16 / ColorOS 17 fixed upstream).
 * - Fails open on any symbol/signature mismatch across future ColorOS OTAs.
 */
class VendorIdHook : IXposedHookZygoteInit, IXposedHookLoadPackage {
    companion object {
        private const val TARGET_BT_PACKAGE = "com.android.bluetooth"
        private const val APP_PACKAGE = "com.hcw7882.airpodsconnect"
        private const val ACTION_QUERY_VENDORID_STATUS = "com.hcw7882.airpodsconnect.ACTION_QUERY_VENDORID_STATUS"
        private const val ACTION_VENDORID_STATUS = "com.hcw7882.airpodsconnect.ACTION_VENDORID_STATUS"
        private const val EXTRA_STATUS = "status"

        private const val CRASH_GUARD_FILENAME = "airpods_connect_hook_guard"
        private const val HOOK_STATUS_FILENAME = "airpods_connect_hook_status"
        private const val EMERGENCY_DISABLE_FILENAME = "airpods_connect_disable_hook"
        private const val FALLBACK_BT_FILES_DIR = "/data/user_de/0/com.android.bluetooth/files"

        private const val CRASH_WINDOW_MS = 15_000L
        private const val CRASH_THRESHOLD_RESTARTS = 2

        private val crashGuardChecked = AtomicBoolean(false)
        private val receiverRegistered = AtomicBoolean(false)

        @Volatile private var moduleApkPath: String? = null
        @Volatile private var nativeLoaded: Boolean = false
        @Volatile private var hookBlocked: Boolean = false
        @Volatile private var cachedAppContext: Context? = null
        @Volatile private var cachedStorageDir: File? = null
        @Volatile private var lastStatus: String = "ARMED:pending"

        @JvmStatic
        private external fun nativeInstallHook(statusPath: String): String

        @JvmStatic
        private external fun nativeGetLastStatus(): String

        @JvmStatic
        fun onNativeStatusChanged(status: String) {
            if (status.isBlank()) return
            lastStatus = status
            val ctx = cachedAppContext ?: return
            postToMain {
                broadcastStatus(ctx, status)
            }
        }

        private fun postToMain(block: () -> Unit) {
            runCatching {
                val looper = Looper.getMainLooper()
                if (looper == null) {
                    XposedBridge.log("AirPodsHook: main Looper unavailable; skipping async broadcast")
                    return
                }
                Handler(looper).post {
                    runCatching(block).onFailure { err ->
                        XposedBridge.log("AirPodsHook: main-thread callback failed -> ${err.message}")
                    }
                }
            }.onFailure { err ->
                XposedBridge.log("AirPodsHook: postToMain failed safely -> ${err.message}")
            }
        }

        private fun safeAppContext(raw: Any?): Context? {
            val ctx = raw as? Context ?: return null
            val appCtx = runCatching { ctx.applicationContext }.getOrNull() ?: ctx
            // Verify base context is attached before caching or invoking Context methods
            return if (runCatching { appCtx.packageName }.getOrNull() != null) appCtx else null
        }

        private fun broadcastStatus(context: Context, status: String) {
            runCatching {
                if (runCatching { context.packageName }.getOrNull() == null) {
                    XposedBridge.log("AirPodsHook: context base not attached yet; skipping broadcastStatus")
                    return
                }
                val intent = Intent(ACTION_VENDORID_STATUS).apply {
                    setPackage(APP_PACKAGE)
                    putExtra(EXTRA_STATUS, status)
                }
                context.sendBroadcast(intent)
            }.onFailure { err ->
                XposedBridge.log("AirPodsHook: broadcastStatus failed -> ${err.message}")
            }
        }
    }

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        moduleApkPath = startupParam.modulePath
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != TARGET_BT_PACKAGE) return
        XposedBridge.log("AirPodsHook: attached to $TARGET_BT_PACKAGE (LSPosed-managed persistent mode)")

        runCatching {
            val adapterService = XposedHelpers.findClassIfExists(
                "com.android.bluetooth.btservice.AdapterService",
                lpparam.classLoader,
            )
            if (adapterService == null) {
                XposedBridge.log("AirPodsHook: AdapterService not found on this ROM; failing open safely")
                lastStatus = "FAIL_OPEN:no_adapter_service"
                return
            }

            // Hook before onCreate() so the .data pointer swap lands before btif_enable_bluetooth_evt()
            XposedHelpers.findAndHookMethod(
                adapterService,
                "onCreate",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val appCtx = safeAppContext(param.thisObject)
                            val storageDir = resolveStorageDir(appCtx)
                            cachedStorageDir = storageDir
                            if (appCtx != null) {
                                cachedAppContext = appCtx
                            }

                            val statusFile = File(storageDir, HOOK_STATUS_FILENAME)
                            if (File(storageDir, EMERGENCY_DISABLE_FILENAME).exists()) {
                                hookBlocked = true
                                lastStatus = "DISABLED:emergency_file"
                                writeStatusBestEffort(statusFile, lastStatus)
                                XposedBridge.log("AirPodsHook: emergency disable file present; passing through untouched")
                                return
                            }

                            if (checkAndRecordCrashLoopGuardOnce(storageDir)) {
                                hookBlocked = true
                                lastStatus = "BYPASSED_CRASH_LOOP"
                                writeStatusBestEffort(statusFile, lastStatus)
                                XposedBridge.log("AirPodsHook: auto-disabled after BT crash loop")
                                return
                            }

                            installNativeHookIfNeeded(statusFile, "AdapterService.onCreate(before)")
                        }.onFailure { err ->
                            XposedBridge.log("AirPodsHook: beforeHookedMethod failed open -> ${err.message}")
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val appCtx = safeAppContext(param.thisObject)
                            val storageDir = resolveStorageDir(appCtx)
                            cachedStorageDir = storageDir
                            if (appCtx != null) {
                                cachedAppContext = appCtx
                                registerStatusQueryReceiver(appCtx)
                            }

                            val statusFile = File(storageDir, HOOK_STATUS_FILENAME)
                            if (!hookBlocked) {
                                installNativeHookIfNeeded(statusFile, "AdapterService.onCreate(after)")
                            }

                            val current = resolveCurrentStatus(statusFile)
                            if (appCtx != null) {
                                broadcastStatus(appCtx, current)
                            }
                        }.onFailure { err ->
                            XposedBridge.log("AirPodsHook: afterHookedMethod failed open -> ${err.message}")
                        }
                    }
                },
            )
        }.onFailure { err ->
            val fallback = "FAIL_OPEN:${err::class.java.simpleName}"
            lastStatus = fallback
            XposedBridge.log("AirPodsHook: failing open on OS update drift -> ${err.message}")
        }
    }

    private fun resolveStorageDir(context: Context?): File {
        val resolved = runCatching {
            context?.createDeviceProtectedStorageContext()?.filesDir
        }.getOrNull()
            ?: runCatching { context?.filesDir }.getOrNull()
            ?: File(FALLBACK_BT_FILES_DIR)
        runCatching { resolved.mkdirs() }
        return resolved
    }

    private fun registerStatusQueryReceiver(context: Context) {
        if (runCatching { context.packageName }.getOrNull() == null) {
            XposedBridge.log("AirPodsHook: context base not attached yet; deferring receiver registration")
            return
        }
        if (!receiverRegistered.compareAndSet(false, true)) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(recvCtx: Context, intent: Intent?) {
                runCatching {
                    if (intent?.action != ACTION_QUERY_VENDORID_STATUS) return
                    val storageDir = cachedStorageDir ?: resolveStorageDir(safeAppContext(recvCtx))
                    val statusFile = File(storageDir, HOOK_STATUS_FILENAME)
                    broadcastStatus(recvCtx, resolveCurrentStatus(statusFile))
                }.onFailure { err ->
                    XposedBridge.log("AirPodsHook: status query receiver failed -> ${err.message}")
                }
            }
        }
        val filter = IntentFilter(ACTION_QUERY_VENDORID_STATUS)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(receiver, filter)
            }
            XposedBridge.log("AirPodsHook: registered status query IPC receiver")
        }.onFailure { err ->
            receiverRegistered.set(false)
            XposedBridge.log("AirPodsHook: failed to register status query receiver -> ${err.message}")
        }
    }

    private fun resolveCurrentStatus(statusFile: File): String {
        if (nativeLoaded) {
            val fromNative = runCatching { nativeGetLastStatus() }.getOrNull()?.trim()
            if (!fromNative.isNullOrEmpty()) {
                lastStatus = fromNative
                return fromNative
            }
        }
        val fromFile = runCatching {
            if (statusFile.isFile && statusFile.canRead()) statusFile.readText().trim() else null
        }.getOrNull()
        if (!fromFile.isNullOrEmpty()) {
            lastStatus = fromFile
            return fromFile
        }
        return lastStatus
    }

    private fun installNativeHookIfNeeded(statusFile: File, stage: String) {
        runCatching {
            if (!nativeLoaded) {
                if (!loadNativeLibrary()) {
                    lastStatus = "FAIL_OPEN:native_load_failed"
                    writeStatusBestEffort(statusFile, lastStatus)
                    XposedBridge.log("AirPodsHook: could not load libairpods_vendorid.so at $stage; failing open")
                    return
                }
                nativeLoaded = true
            }
            val result = nativeInstallHook(statusFile.absolutePath)
            if (result.isNotBlank()) {
                lastStatus = result
            }
            XposedBridge.log("AirPodsHook: nativeInstallHook($stage) -> $result")
        }.onFailure { err ->
            lastStatus = "FAIL_OPEN:${err::class.java.simpleName}"
            writeStatusBestEffort(statusFile, lastStatus)
            XposedBridge.log("AirPodsHook: nativeInstallHook($stage) failed open -> ${err.message}")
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
     * Records process start timestamp once per Bluetooth process and returns true if
     * com.android.bluetooth has already restarted at least [CRASH_THRESHOLD_RESTARTS] times
     * within [CRASH_WINDOW_MS].
     */
    private fun checkAndRecordCrashLoopGuardOnce(storageDir: File): Boolean {
        if (!crashGuardChecked.compareAndSet(false, true)) {
            return hookBlocked
        }
        val nowMs = System.currentTimeMillis()
        val guardFile = File(storageDir, CRASH_GUARD_FILENAME)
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
        }
        return recent.size >= CRASH_THRESHOLD_RESTARTS
    }

    private fun writeStatusBestEffort(statusFile: File, status: String) {
        runCatching {
            statusFile.parentFile?.mkdirs()
            statusFile.writeText("$status\n")
        }
    }
}
