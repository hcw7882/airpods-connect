package com.hcw7882.airpodsconnect

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.hcw7882.airpodsconnect.overlay.FastPairBannerNotifier
import com.hcw7882.airpodsconnect.protocol.*
import com.hcw7882.airpodsconnect.service.AirPodsForegroundService
import com.hcw7882.airpodsconnect.service.AirPodsServiceBus
import com.hcw7882.airpodsconnect.storage.AppPreferencesStore
import com.hcw7882.airpodsconnect.transport.OnePlusDiagnostics
import com.hcw7882.airpodsconnect.transport.OplusConflictDetector
import com.hcw7882.airpodsconnect.transport.VendorIdStatusClient
import com.hcw7882.airpodsconnect.ui.AirPodsApp
import com.hcw7882.airpodsconnect.ui.AirPodsUiActions
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_OPEN_SYSTEM_READINESS = "extra_open_system_readiness"
    }

    private val prefsStore by lazy { AppPreferencesStore(this) }
    private var openSystemReadinessSignal by mutableIntStateOf(0)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.BLUETOOTH_CONNECT] == true) {
            AirPodsForegroundService.startAndConnect(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        if (intent?.getBooleanExtra(EXTRA_OPEN_SYSTEM_READINESS, false) == true) {
            openSystemReadinessSignal += 1
        }

        // Hydrate persisted preferences even when AirPodsForegroundService is not yet running
        if (!AirPodsServiceBus.state.value.serviceRunning) {
            val savedPrefs = prefsStore.load()
            AirPodsServiceBus.updateState { it.copy(preferences = savedPrefs) }
        }

        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        )

        setContent {
            val state by AirPodsServiceBus.state.collectAsState()
            val traces by AirPodsServiceBus.traces.collectAsState()
            val vendorIdRawStatus by VendorIdStatusClient.rawStatus.collectAsState()
            var diagnostics by remember { mutableStateOf(OplusConflictDetector.inspect(this)) }
            var attOutput by remember { mutableStateOf<String?>(null) }
            val uiScope = rememberCoroutineScope()

            LaunchedEffect(vendorIdRawStatus) {
                diagnostics = OplusConflictDetector.inspect(this@MainActivity)
            }

            // Auto-refresh permission/overlay/battery/VendorID IPC diagnostics on resume
            DisposableEffect(this) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        VendorIdStatusClient.queryStatus(this@MainActivity)
                        diagnostics = OplusConflictDetector.inspect(this@MainActivity)
                    }
                }
                this@MainActivity.lifecycle.addObserver(observer)
                onDispose {
                    this@MainActivity.lifecycle.removeObserver(observer)
                }
            }

            val updatePrefs: (AppPreferences) -> Unit = { updated ->
                prefsStore.save(updated)
                AirPodsServiceBus.updateState { it.copy(preferences = updated) }
                AirPodsServiceBus.commandHandler?.updatePreferences(updated)
            }

            val actions = AirPodsUiActions(
                onRefreshDiagnostics = {
                    VendorIdStatusClient.queryStatus(this)
                    diagnostics = OplusConflictDetector.inspect(this)
                },
                onOpenBatterySettings = { openBatteryOptimizationSettings() },
                onOpenOverlaySettings = { openOverlayPermissionSettings() },
                onStartOrConnect = { AirPodsForegroundService.startAndConnect(this) },
                onReleaseAcl = { AirPodsServiceBus.commandHandler?.disconnectAndReleaseAcl() },
                onClaimAudioOwnership = {
                    val handler = AirPodsServiceBus.commandHandler
                    if (handler != null) {
                        handler.claimAudioOwnership()
                    } else {
                        AirPodsForegroundService.startAndConnect(this)
                    }
                },
                onRenameAirPods = { newName -> AirPodsServiceBus.commandHandler?.renameAirPods(newName) },
                onSavePeerAlias = { mac, rawAlias ->
                    val normalized = normalizePeerMac(mac)
                    val trimmed = rawAlias.trim().take(32)
                    val nextAliases = state.preferences.peerAliases.toMutableMap().apply {
                        if (trimmed.isEmpty()) remove(normalized) else put(normalized, trimmed)
                    }
                    updatePrefs(state.preferences.copy(peerAliases = nextAliases))
                },
                onSelectMode = { AirPodsServiceBus.commandHandler?.setListeningMode(it) },
                onToggleFeature = { cmd, enabled -> AirPodsServiceBus.commandHandler?.setFeatureToggle(cmd, enabled) },
                onAutoAncChange = { AirPodsServiceBus.commandHandler?.setAutoAncStrength(it) },
                onToneVolumeChange = { AirPodsServiceBus.commandHandler?.setToneVolume(it) },
                onMicSelectionChange = { AirPodsServiceBus.commandHandler?.setMicSelection(it) },
                onCycleMaskToggle = { bit ->
                    val nextMask = state.features.listeningModeCycleMask xor bit
                    if (nextMask != 0) AirPodsServiceBus.commandHandler?.setListeningModeCycleMask(nextMask)
                },
                onClickHoldChange = { right, left -> AirPodsServiceBus.commandHandler?.setClickHoldMode(right, left) },
                onPressSpeedChange = { AirPodsServiceBus.commandHandler?.setPressSpeed(it) },
                onHoldDurationChange = { AirPodsServiceBus.commandHandler?.setHoldDuration(it) },
                onVolumeSwipeSpeedChange = { AirPodsServiceBus.commandHandler?.setVolumeSwipeSpeed(it) },
                onCallControlModeChange = { AirPodsServiceBus.commandHandler?.setCallControlMode(it) },
                onUpdatePreferences = updatePrefs,
                onPreviewPopup = { style ->
                    if (style == PopupStyle.FAST_PAIR_BANNER) {
                        AirPodsServiceBus.commandHandler?.previewPopup(style)
                            ?: FastPairBannerNotifier.show(this, state, isPreview = true)
                    } else {
                        AirPodsServiceBus.commandHandler?.previewPopup(style)
                    }
                },
                onReadAtt = { handle ->
                    uiScope.launch {
                        attOutput = "Reading ${handle.label}..."
                        val res = AirPodsServiceBus.commandHandler?.readAttHandle(handle)
                            ?: Result.failure(IllegalStateException("Service not running"))
                        attOutput = res.fold(
                            onSuccess = { "${handle.label}: ${it.toHexString()}" },
                            onFailure = { "Read error: ${it.message}" },
                        )
                    }
                },
                onClearTraces = { AirPodsServiceBus.clearTraces() },
                onCopyDebugTrace = { copyDebugTraceToClipboard(state, traces, diagnostics) },
                onReadAccessibilityAtt = {
                    uiScope.launch {
                        val handler = AirPodsServiceBus.commandHandler
                        if (handler == null) {
                            attOutput = "Connect AirPods first"
                            return@launch
                        }
                        attOutput = "Syncing settings from AirPods..."
                        val transpRes = handler.readTransparencyCustomization()
                        val loudRes = handler.readLoudSoundReduction()
                        val parts = mutableListOf<String>()
                        parts += transpRes.fold(
                            onSuccess = { "Transparency: Synced (amp ${"%.0f".format(it.amplification * 50f)}%)" },
                            onFailure = { "Transparency: ${it.message}" },
                        )
                        parts += loudRes.fold(
                            onSuccess = { "Loud Sound Reduction: ${if (it) "On" else "Off"}" },
                            onFailure = { "Loud Sound Reduction: ${it.message}" },
                        )
                        attOutput = parts.joinToString(" · ")
                    }
                },
                onApplyTransparency = { cfg ->
                    uiScope.launch {
                        attOutput = "Applying Transparency settings..."
                        val res = AirPodsServiceBus.commandHandler?.applyTransparencyCustomization(cfg)
                            ?: Result.failure(IllegalStateException("Service not running"))
                        attOutput = res.fold(
                            onSuccess = { "Transparency settings applied" },
                            onFailure = { "Apply failed: ${it.message}" },
                        )
                    }
                },
                onSetLoudSoundReduction = { enabled ->
                    uiScope.launch {
                        attOutput = "Updating Loud Sound Reduction..."
                        val res = AirPodsServiceBus.commandHandler?.setLoudSoundReduction(enabled)
                            ?: Result.failure(IllegalStateException("Service not running"))
                        attOutput = res.fold(
                            onSuccess = { "Loud Sound Reduction: ${if (enabled) "On" else "Off"}" },
                            onFailure = { "Update failed: ${it.message}" },
                        )
                    }
                },
                onSetHearingAidEnabled = { AirPodsServiceBus.commandHandler?.setHearingAidEnabled(it) },
                onSetHearingAssistEnabled = { AirPodsServiceBus.commandHandler?.setHearingAssistEnabled(it) },
            )

            AirPodsApp(
                state = state,
                traces = traces,
                diagnostics = diagnostics,
                attOutput = attOutput,
                openSystemReadinessSignal = openSystemReadinessSignal,
                actions = actions,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_SYSTEM_READINESS, false)) {
            openSystemReadinessSignal += 1
        }
    }

    private fun copyDebugTraceToClipboard(
        state: AirPodsState,
        traces: List<TraceEntry>,
        diagnostics: OnePlusDiagnostics,
    ) {
        val appVersion = runCatching {
            val info = packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            "${info.versionName ?: "unknown"} (${info.longVersionCode})"
        }.getOrDefault("unknown")
        val deviceSummary = "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val vendorIdSummary = "hookState=${diagnostics.vendorIdHookState.name}, " +
            "hookRaw=${diagnostics.vendorIdHookStatusRaw ?: "none"}, " +
            "vendorIdProp=${diagnostics.bluetoothVendorId ?: "unset"}, " +
            "apple004C=${diagnostics.appleVendorIdActive}, " +
            "mpReleaseDelaySec=${state.preferences.multipointReleaseDelaySec}"
        val summary = DebugTraceFormatter.formatDiagnosticSummary(
            appVersion = appVersion,
            deviceSummary = deviceSummary,
            overlayStatus = diagnostics.overlayStatus.name,
            ignoringBatteryOptimizations = diagnostics.ignoringBatteryOptimizations,
            canDrawOverlays = diagnostics.canDrawOverlays,
            hasBluetoothPrivileged = diagnostics.hasBluetoothPrivileged,
            vendorIdHelperSummary = vendorIdSummary,
            state = state,
            traces = traces,
        )
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("AirPods Connect Debug Trace", summary))
        Toast.makeText(this, "Debug trace copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun openBatteryOptimizationSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
            )
        }
    }

    private fun openOverlayPermissionSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
    }
}
