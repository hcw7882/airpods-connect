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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.hcw7882.airpodsconnect.overlay.FastPairBannerNotifier
import com.hcw7882.airpodsconnect.protocol.*
import com.hcw7882.airpodsconnect.service.AirPodsForegroundService
import com.hcw7882.airpodsconnect.service.AirPodsServiceBus
import com.hcw7882.airpodsconnect.storage.AppPreferencesStore
import com.hcw7882.airpodsconnect.transport.OnePlusDiagnostics
import com.hcw7882.airpodsconnect.transport.OplusConflictDetector
import com.hcw7882.airpodsconnect.transport.OverlayStatus
import com.hcw7882.airpodsconnect.transport.VendorIdStatusClient
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val prefsStore by lazy { AppPreferencesStore(this) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.BLUETOOTH_CONNECT] == true) {
            AirPodsForegroundService.startAndConnect(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
            MaterialTheme(colorScheme = darkColorScheme()) {
                val state by AirPodsServiceBus.state.collectAsState()
                val traces by AirPodsServiceBus.traces.collectAsState()
                val vendorIdRawStatus by VendorIdStatusClient.rawStatus.collectAsState()
                var diagnostics by remember { mutableStateOf(OplusConflictDetector.inspect(this)) }
                var attOutput by remember { mutableStateOf<String?>(null) }
                var showRenameDialog by remember { mutableStateOf(false) }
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

                if (showRenameDialog) {
                    RenameAirPodsDialog(
                        currentName = state.deviceName,
                        onDismiss = { showRenameDialog = false },
                        onConfirm = { newName ->
                            AirPodsServiceBus.commandHandler?.renameAirPods(newName)
                            showRenameDialog = false
                        },
                    )
                }

                AirPodsDashboardScreen(
                    state = state,
                    traces = traces,
                    diagnostics = diagnostics,
                    attOutput = attOutput,
                    onRefreshDiagnostics = {
                        VendorIdStatusClient.queryStatus(this)
                        diagnostics = OplusConflictDetector.inspect(this)
                    },
                    onOpenBatterySettings = { openBatteryOptimizationSettings() },
                    onOpenOverlaySettings = { openOverlayPermissionSettings() },
                    onStartOrConnect = { AirPodsForegroundService.startAndConnect(this) },
                    onReleaseAcl = { AirPodsServiceBus.commandHandler?.disconnectAndReleaseAcl() },
                    onTakeBackAudio = { AirPodsServiceBus.commandHandler?.takeBackAudio() },
                    onOpenRenameDialog = { showRenameDialog = true },
                    onSelectMode = { AirPodsServiceBus.commandHandler?.setListeningMode(it) },
                    onToggleFeature = { cmd, enabled -> AirPodsServiceBus.commandHandler?.setFeatureToggle(cmd, enabled) },
                    onAutoAncChange = { AirPodsServiceBus.commandHandler?.setAutoAncStrength(it) },
                    onToneVolumeChange = { AirPodsServiceBus.commandHandler?.setToneVolume(it) },
                    onMicSelectionChange = { AirPodsServiceBus.commandHandler?.setMicSelection(it) },
                    onCycleMaskToggle = { bit ->
                        val nextMask = state.features.listeningModeCycleMask xor bit
                        if (nextMask != 0) AirPodsServiceBus.commandHandler?.setListeningModeCycleMask(nextMask)
                    },
                    onClickHoldChange = { right, left ->
                        AirPodsServiceBus.commandHandler?.setClickHoldMode(right, left)
                    },
                    onPressSpeedChange = { AirPodsServiceBus.commandHandler?.setPressSpeed(it) },
                    onHoldDurationChange = { AirPodsServiceBus.commandHandler?.setHoldDuration(it) },
                    onVolumeSwipeSpeedChange = { AirPodsServiceBus.commandHandler?.setVolumeSwipeSpeed(it) },
                    onCallControlModeChange = { AirPodsServiceBus.commandHandler?.setCallControlMode(it) },
                    onUpdatePreferences = { updated ->
                        // Persist directly so preference edits work even when the foreground service is stopped
                        prefsStore.save(updated)
                        AirPodsServiceBus.updateState { it.copy(preferences = updated) }
                        AirPodsServiceBus.commandHandler?.updatePreferences(updated)
                    },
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
                            attOutput = "Reading ${handle.label} (0x${handle.handle.toString(16)})..."
                            val res = AirPodsServiceBus.commandHandler?.readAttHandle(handle)
                                ?: Result.failure(IllegalStateException("Service not running"))
                            attOutput = res.fold(
                                onSuccess = { "${handle.label}: ${it.toHexString()}" },
                                onFailure = { "ATT Error: ${it.message}" },
                            )
                        }
                    },
                    onClearTraces = { AirPodsServiceBus.clearTraces() },
                    onCopyDebugTrace = { copyDebugTraceToClipboard(state, traces, diagnostics) },
                    onReadAccessibilityAtt = {
                        uiScope.launch {
                            val handler = AirPodsServiceBus.commandHandler
                            if (handler == null) {
                                attOutput = "Service not running"
                                return@launch
                            }
                            attOutput = "Reading ATT 0x0018 & 0x001B..."
                            val transpRes = handler.readTransparencyCustomization()
                            val loudRes = handler.readLoudSoundReduction()
                            val parts = mutableListOf<String>()
                            parts += transpRes.fold(
                                onSuccess = { "0x0018: OK (enabled=${it.enabled}, amp=${"%.2f".format(it.amplification)})" },
                                onFailure = { "0x0018: ${it.message}" },
                            )
                            parts += loudRes.fold(
                                onSuccess = { "0x001B: ${if (it) "On" else "Off"}" },
                                onFailure = { "0x001B: ${it.message}" },
                            )
                            attOutput = parts.joinToString(" | ")
                        }
                    },
                    onApplyTransparency = { cfg ->
                        uiScope.launch {
                            attOutput = "Writing ATT 0x0018 + 0x0053..."
                            val res = AirPodsServiceBus.commandHandler?.applyTransparencyCustomization(cfg)
                                ?: Result.failure(IllegalStateException("Service not running"))
                            attOutput = res.fold(
                                onSuccess = { "Transparency & 0x0053 Accommodation applied" },
                                onFailure = { "ATT 0x0018 write error: ${it.message}" },
                            )
                        }
                    },
                    onSetLoudSoundReduction = { enabled ->
                        uiScope.launch {
                            attOutput = "Writing ATT 0x001B=${if (enabled) "On" else "Off"}..."
                            val res = AirPodsServiceBus.commandHandler?.setLoudSoundReduction(enabled)
                                ?: Result.failure(IllegalStateException("Service not running"))
                            attOutput = res.fold(
                                onSuccess = { "Loud Sound Reduction confirmed: ${if (enabled) "On" else "Off"}" },
                                onFailure = { "ATT 0x001B write error: ${it.message}" },
                            )
                        }
                    },
                    onSetHearingAidEnabled = { AirPodsServiceBus.commandHandler?.setHearingAidEnabled(it) },
                    onSetHearingAssistEnabled = { AirPodsServiceBus.commandHandler?.setHearingAssistEnabled(it) },
                )
            }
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

@Composable
private fun RenameAirPodsDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember(currentName) { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename AirPods (0x001A)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Sends UTF-8 rename packet (opcode 0x001A, max 32 bytes). Reconnect to verify Bluetooth name refresh.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 32) draft = it },
                    singleLine = true,
                    label = { Text("AirPods Name") },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(draft) },
                enabled = draft.isNotBlank(),
            ) { Text("Send") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun AirPodsDashboardScreen(
    state: AirPodsState,
    traces: List<TraceEntry>,
    diagnostics: OnePlusDiagnostics,
    attOutput: String?,
    onRefreshDiagnostics: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onStartOrConnect: () -> Unit,
    onReleaseAcl: () -> Unit,
    onTakeBackAudio: () -> Unit,
    onOpenRenameDialog: () -> Unit,
    onSelectMode: (ListeningMode) -> Unit,
    onToggleFeature: (Byte, Boolean) -> Unit,
    onAutoAncChange: (Int) -> Unit,
    onToneVolumeChange: (Int) -> Unit,
    onMicSelectionChange: (MicSelection) -> Unit,
    onCycleMaskToggle: (Int) -> Unit,
    onClickHoldChange: (right: ClickHoldAction, left: ClickHoldAction) -> Unit,
    onPressSpeedChange: (PressSpeed) -> Unit,
    onHoldDurationChange: (HoldDuration) -> Unit,
    onVolumeSwipeSpeedChange: (VolumeSwipeSpeed) -> Unit,
    onCallControlModeChange: (CallControlMode) -> Unit,
    onUpdatePreferences: (AppPreferences) -> Unit,
    onPreviewPopup: (PopupStyle) -> Unit,
    onReadAtt: (AttHandle) -> Unit,
    onClearTraces: () -> Unit,
    onCopyDebugTrace: () -> Unit,
    onReadAccessibilityAtt: () -> Unit,
    onApplyTransparency: (TransparencyCustomization) -> Unit,
    onSetLoudSoundReduction: (Boolean) -> Unit,
    onSetHearingAidEnabled: (Boolean) -> Unit,
    onSetHearingAssistEnabled: (Boolean) -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(state.deviceName, style = MaterialTheme.typography.headlineSmall)
                        if (state.isAacpConnected) {
                            TextButton(
                                onClick = onOpenRenameDialog,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            ) { Text("Rename", style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                    val fw = state.firmwareVersion?.let { " · FW $it" } ?: ""
                    val statusLabel = when (state.connectionSource) {
                        ConnectionSource.AACP_ACTIVE -> "Connected · AACP 0x1001$fw"
                        ConnectionSource.BLE_PASSIVE -> when {
                            state.bleVerifiedByIrk && state.bleBatteryPrecise -> "BLE Idle · IRK + 1% ENC"
                            state.bleVerifiedByIrk -> "BLE Idle · IRK Verified (10%)"
                            else -> "BLE Nearby (Unverified)"
                        }
                        ConnectionSource.NONE -> if (state.serviceRunning) "Service Listening..." else "Service Stopped"
                    }
                    Text(
                        statusLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state.isAacpConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onStartOrConnect) {
                        Text(if (state.isAacpConnected) "Reconnect" else "Connect")
                    }
                    if (state.isAacpConnected) {
                        OutlinedButton(onClick = onReleaseAcl) { Text("Release") }
                    }
                }
            }

            // OnePlus 15 Readiness Banners
            if (diagnostics.overlayStatus == OverlayStatus.ENABLED_CONFLICT) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("OPlus Bluetooth Overlay Conflict Active", style = MaterialTheme.typography.titleSmall)
                        Text(
                            OplusConflictDetector.DISABLE_OVERLAY_CMD,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                        TextButton(onClick = onRefreshDiagnostics) { Text("Re-check") }
                    }
                }
            }

            // Show overlay banner only when the selected pop-up style actually requires SYSTEM_ALERT_WINDOW
            if (!diagnostics.canDrawOverlays && state.preferences.popupStyle.requiresOverlayPermission) {
                ElevatedCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Grant Display Over Other Apps to enable Case-Open & Dynamic Island popups.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onOpenOverlaySettings) { Text("Enable") }
                    }
                }
            }

            if (!diagnostics.ignoringBatteryOptimizations) {
                ElevatedCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Disable OnePlus battery optimization for stable background ANC & popups.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = onOpenBatterySettings) { Text("Allow") }
                    }
                }
            }

            // Resolved Left / Right / Case Battery & Ear Detection Cards
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BatteryCard("Left", state.battery.leftPercent, state.battery.leftCharging, state.earState.left.label, Modifier.weight(1f))
                BatteryCard("Right", state.battery.rightPercent, state.battery.rightCharging, state.earState.right.label, Modifier.weight(1f))
                BatteryCard("Case", state.battery.casePercent, state.battery.caseCharging, if (state.lidOpen) "Open" else "Closed", Modifier.weight(1f))
            }

            // Noise Control (2x2 grid prevents truncation on OnePlus 15)
            Text("Noise Control", style = MaterialTheme.typography.titleMedium)
            ChipGrid2x2(
                items = ListeningMode.entries,
                selected = { state.listeningMode == it },
                enabled = state.isAacpConnected,
                label = { it.label },
                onClick = onSelectMode,
            )
            if (!state.isAacpConnected) {
                Text(
                    "Controls unlock automatically once AACP 0x1001 connects.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }

            // Stem Press-and-Hold Cycle Mask (0x1A)
            Text("Stem Cycle Modes (0x1A)", style = MaterialTheme.typography.titleSmall)
            ChipGrid2x2(
                items = ListeningMode.entries,
                selected = { (state.features.listeningModeCycleMask and it.cycleBit) != 0 },
                enabled = state.isAacpConnected,
                label = { it.label },
                onClick = { onCycleMaskToggle(it.cycleBit) },
            )

            // Pop-Up Overlay & Smart Alerts Preferences
            HorizontalDivider()
            val previewEnabled = state.preferences.popupStyle == PopupStyle.FAST_PAIR_BANNER ||
                (state.preferences.popupStyle.requiresOverlayPermission && diagnostics.canDrawOverlays && state.serviceRunning)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Pop-Up Window & Alerts", style = MaterialTheme.typography.titleMedium)
                TextButton(
                    onClick = { onPreviewPopup(state.preferences.popupStyle) },
                    enabled = previewEnabled,
                ) { Text("Preview") }
            }
            ChipGrid2x2(
                items = PopupStyle.entries,
                selected = { state.preferences.popupStyle == it },
                enabled = true,
                label = { it.label },
                onClick = { onUpdatePreferences(state.preferences.copy(popupStyle = it)) },
            )
            if (state.preferences.popupStyle == PopupStyle.FAST_PAIR_BANNER) {
                Text(
                    "Uses a silent auto-dismissing heads-up banner (~4.5s) — no Display Over Other Apps permission needed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
            FeatureToggle(
                "Suppress Pop-Up When Screen Is Off",
                state.preferences.suppressPopupWhenScreenOff,
                enabled = true,
            ) { onUpdatePreferences(state.preferences.copy(suppressPopupWhenScreenOff = it)) }
            FeatureToggle(
                "Smart Battery Alerts (Low <=15% / Full 100%)",
                state.preferences.batteryAlertsEnabled,
                enabled = true,
            ) { onUpdatePreferences(state.preferences.copy(batteryAlertsEnabled = it)) }

            // Multipoint & Seamless Switching Card
            HorizontalDivider()
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Multipoint & Seamless Switching", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${state.multipointState.label} · ${state.connectedPeerCount} peer(s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.multipointState == MultipointState.OTHER_DEVICE_ACTIVE) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.outline
                                },
                            )
                        }
                        if (state.multipointState == MultipointState.OTHER_DEVICE_ACTIVE || state.connectedPeerCount >= 2) {
                            FilledTonalButton(
                                onClick = onTakeBackAudio,
                                enabled = state.serviceRunning,
                            ) { Text("Take Back") }
                        }
                    }

                    HorizontalDivider()
                    Text("Legacy Single-Host Idle Hand-Back (A2DP Release)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Optional A2DP disconnect for non-0x004C setups. Leave Off when using True 2-Device Multipoint.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    FeatureToggle(
                        "Auto-Pull on Media Play / Call",
                        state.preferences.autoHandoffPullOnPlay,
                        enabled = true,
                    ) { onUpdatePreferences(state.preferences.copy(autoHandoffPullOnPlay = it)) }

                    Text("Idle Hand-Back Timeout", style = MaterialTheme.typography.labelLarge)
                    ChipGrid2x2(
                        items = IdleHandBackTimeout.entries,
                        selected = { state.preferences.idleHandBackTimeout == it },
                        enabled = true,
                        label = { it.label },
                        onClick = { onUpdatePreferences(state.preferences.copy(idleHandBackTimeout = it)) },
                    )

                    val privStatus = if (diagnostics.hasBluetoothPrivileged) {
                        "BLUETOOTH_PRIVILEGED: Granted (silent A2DP/HFP pull ready)"
                    } else {
                        "BLUETOOTH_PRIVILEGED: Not granted (install :ksu-systemapp for silent A2DP pull/release)"
                    }
                    Text(
                        privStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    state.handoffStatus?.let { status ->
                        Text(
                            "Last handoff: $status",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    HorizontalDivider()
                    Text("True 2-Device Multipoint (VendorID 0x004C · ARM64 Hook)", style = MaterialTheme.typography.titleSmall)
                    Text("Fast Multipoint Audio Release (0x06=0)", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MULTIPOINT_RELEASE_DELAY_OPTIONS_SEC.forEach { sec ->
                            val chipLabel = if (sec == 0) "Off" else "${sec}s"
                            FilterChip(
                                selected = state.preferences.multipointReleaseDelaySec == sec,
                                onClick = {
                                    onUpdatePreferences(state.preferences.copy(multipointReleaseDelaySec = sec))
                                },
                                enabled = true,
                                label = { Text(chipLabel, maxLines = 1) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Text(
                        "Releases audio ownership (0x06=0) shortly after pause so paired Apple devices can take over instantly without disconnecting A2DP.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )

                    val propLabel = diagnostics.bluetoothVendorId ?: "unset"
                    Text(
                        "VendorID Hook: ${diagnostics.vendorIdHookState.label}\n" +
                            "Controlled by LSPosed toggle for com.android.bluetooth\n" +
                            "KSU priv-app: ${if (diagnostics.hasBluetoothPrivileged) "Granted" else "Not granted"} · " +
                            "Sysprop: $propLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (diagnostics.appleVendorIdActive) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                    if (!diagnostics.appleVendorIdActive) {
                        val hint = when (diagnostics.vendorIdHookState) {
                            com.hcw7882.airpodsconnect.transport.VendorIdHookState.ARMED ->
                                "Hook armed — toggle Bluetooth off/on or reboot once so SDP_SetLocalDiRecord fires."
                            com.hcw7882.airpodsconnect.transport.VendorIdHookState.BYPASSED_CRASH_LOOP ->
                                "Auto-disabled by BT crash-loop guard inside Bluetooth device-protected filesDir."
                            com.hcw7882.airpodsconnect.transport.VendorIdHookState.FAIL_OPEN ->
                                "Hook failed open safely (${diagnostics.vendorIdHookStatusRaw ?: "OTA drift"})."
                            com.hcw7882.airpodsconnect.transport.VendorIdHookState.DISABLED ->
                                "Disabled by emergency disable file inside Bluetooth device-protected filesDir."
                            else ->
                                "Enable the isolated VendorID hook module for com.android.bluetooth in LSPosed, disable KSU Unmount Modules for com.android.bluetooth, and reboot. No SELinux patches or flag files are needed."
                        }
                        Text(
                            hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    OutlinedButton(
                        onClick = onRefreshDiagnostics,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Refresh Status") }
                    Text(
                        "ColorOS 17 hardcodes VendorID 0x079A in libbluetooth_jni.so. The isolated VendorID hook module rewrites 0x079A -> 0x004C cleanly via .data pointer swap (zero L2CAP hooks).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )

                    HorizontalDivider()
                    Text("BLE Background Auto-Connect (IRK)", style = MaterialTheme.typography.titleSmall)
                    FeatureToggle(
                        "BLE Background Auto-Connect (IRK)",
                        state.preferences.bleAutoConnectEnabled,
                        enabled = true,
                    ) { onUpdatePreferences(state.preferences.copy(bleAutoConnectEnabled = it)) }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE,
                            BleAutoConnectTriggerMode.LID_OPEN,
                        ).forEach { mode ->
                            FilterChip(
                                selected = state.preferences.bleAutoConnectTriggerMode == mode,
                                onClick = {
                                    onUpdatePreferences(state.preferences.copy(bleAutoConnectTriggerMode = mode))
                                },
                                enabled = state.preferences.bleAutoConnectEnabled,
                                label = { Text(mode.label, maxLines = 1) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    val lastWakeText = state.bleLastWakeMs?.let { ts ->
                        val fmt = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                        fmt.format(java.util.Date(ts))
                    } ?: "None yet"
                    Text(
                        "Scanner: ${state.bleScannerState.label}\n" +
                            "IRK wake matches: ${state.bleWakeMatches} · Last wake: $lastWakeText" +
                            (state.bleLastAutoConnectResult?.let { "\nLast result: $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.bleScannerState == BleAutoConnectScannerState.WATCHING) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outline
                        },
                    )
                    if (!diagnostics.hasBluetoothPrivileged) {
                        Text(
                            "BLE wake detection is active; flash :ksu-systemapp for silent background A2DP connect.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }

            // Hearing & Transparency (ATT 0x001f + AACP 0x0053)
            HorizontalDivider()
            ElevatedCard(Modifier.fillMaxWidth()) {
                val curTransp = state.features.transparencyCustomization
                var transpEnabled by remember(curTransp?.enabled) { mutableStateOf(curTransp?.enabled ?: true) }
                var convoBoost by remember(curTransp?.conversationBoost) { mutableStateOf(curTransp?.conversationBoost ?: false) }
                var ampSlider by remember(curTransp?.amplification) { mutableFloatStateOf(curTransp?.amplification ?: 0.5f) }
                var balSlider by remember(curTransp?.balance) { mutableFloatStateOf(curTransp?.balance ?: 0.0f) }
                var toneSliderTransp by remember(curTransp?.tone) { mutableFloatStateOf(curTransp?.tone ?: 0.5f) }
                var anrSlider by remember(curTransp?.ambientNoiseReduction) { mutableFloatStateOf(curTransp?.ambientNoiseReduction ?: 0.0f) }

                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Hearing & Transparency (ATT 0x001f)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(
                            onClick = onReadAccessibilityAtt,
                            enabled = state.isAacpConnected,
                        ) { Text("Read ATT") }
                    }
                    if (!diagnostics.appleVendorIdActive) {
                        Text(
                            "Requires VendorID 0x004C — Current: ${diagnostics.vendorIdHookState.label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    FeatureToggle("Customized Transparency (0x0018)", transpEnabled, state.isAacpConnected) {
                        transpEnabled = it
                    }
                    FeatureToggle("Conversation Boost (00 00 80 3F)", convoBoost, state.isAacpConnected) {
                        convoBoost = it
                    }
                    Column {
                        Text("Amplification: ${"%.0f".format(ampSlider * 50f)}%", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = ampSlider,
                            onValueChange = { ampSlider = it },
                            valueRange = 0f..2f,
                            enabled = state.isAacpConnected,
                        )
                    }
                    Column {
                        Text("Balance (L ↔ R): ${"%.2f".format(balSlider)}", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = balSlider,
                            onValueChange = { balSlider = it },
                            valueRange = -1f..1f,
                            enabled = state.isAacpConnected,
                        )
                    }
                    Column {
                        Text("Tone (Darker ↔ Brighter): ${"%.2f".format(toneSliderTransp)}", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = toneSliderTransp,
                            onValueChange = { toneSliderTransp = it },
                            valueRange = 0f..2f,
                            enabled = state.isAacpConnected,
                        )
                    }
                    Column {
                        Text("Ambient Noise Reduction: ${"%.0f".format(anrSlider * 100f)}%", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = anrSlider,
                            onValueChange = { anrSlider = it },
                            valueRange = 0f..1f,
                            enabled = state.isAacpConnected,
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            onApplyTransparency(
                                TransparencyCustomization.fromSliders(
                                    enabled = transpEnabled,
                                    amplification = ampSlider,
                                    balance = balSlider,
                                    tone = toneSliderTransp,
                                    conversationBoost = convoBoost,
                                    ambientNoiseReduction = anrSlider,
                                    leftEq = curTransp?.leftEq ?: List(8) { 0f },
                                    rightEq = curTransp?.rightEq ?: List(8) { 0f },
                                    ownVoiceAmplification = curTransp?.ownVoiceAmplification,
                                )
                            )
                        },
                        enabled = state.isAacpConnected,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Apply Transparency (ATT 0x0018 + 0x0053)")
                    }
                    HorizontalDivider()
                    FeatureToggle(
                        "Loud Sound Reduction (ATT 0x001B)",
                        state.features.loudSoundReductionEnabled ?: false,
                        state.isAacpConnected,
                    ) { onSetLoudSoundReduction(it) }
                    FeatureToggle(
                        "Hearing Aid (0x2C · Confirmed)",
                        state.features.hearingAidEnabled,
                        state.isAacpConnected,
                    ) { onSetHearingAidEnabled(it) }
                    FeatureToggle(
                        "Media Assist / Hearing Assist (0x33)",
                        state.features.hearingAssistEnabled,
                        state.isAacpConnected,
                    ) { onSetHearingAssistEnabled(it) }
                    attOutput?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }

            // AirPods Pro 2 Controls (Confirmation-Driven)
            HorizontalDivider()
            Text("AirPods Pro 2 Controls", style = MaterialTheme.typography.titleMedium)
            FeatureToggle("Conversational Awareness", state.features.conversationalAwareness, state.isAacpConnected) {
                onToggleFeature(AacpCodec.CMD_CONVERSATION_DETECT, it)
            }
            FeatureToggle("CA Auto Media Volume Ducking", state.preferences.conversationalDuckingEnabled, true) {
                onUpdatePreferences(state.preferences.copy(conversationalDuckingEnabled = it))
            }
            FeatureToggle("Personalized Volume", state.features.adaptiveVolume, state.isAacpConnected) {
                onToggleFeature(AacpCodec.CMD_ADAPTIVE_VOLUME, it)
            }
            FeatureToggle("Volume Swipe", state.features.volumeSwipeEnabled, state.isAacpConnected) {
                onToggleFeature(AacpCodec.CMD_VOLUME_SWIPE, it)
            }
            FeatureToggle("One-Bud ANC", state.features.oneBudAncEnabled, state.isAacpConnected) {
                onToggleFeature(AacpCodec.CMD_ONE_BUD_ANC, it)
            }
            FeatureToggle("Ear Detection (Smart Pause)", state.features.earDetectionEnabled, state.isAacpConnected) {
                onToggleFeature(AacpCodec.CMD_EAR_DETECTION, it)
            }
            FeatureToggle("Privileged Speaker Reroute (Needs KSU Module)", state.preferences.privilegedSpeakerRerouteEnabled, true) {
                onUpdatePreferences(state.preferences.copy(privilegedSpeakerRerouteEnabled = it))
            }
            FeatureToggle("Charging Case Sounds (0x31)", state.features.caseSoundsEnabled, state.isAacpConnected) {
                onToggleFeature(AacpCodec.CMD_CASE_SOUNDS, it)
            }
            FeatureToggle("Allow Off Listening Mode (0x34)", state.features.allowOffOption, state.isAacpConnected) {
                onToggleFeature(AacpCodec.CMD_ALLOW_OFF_OPTION, it)
            }

            // Stem & Call Controls (Confirmation-Guarded; Phase 2 btsnoop calibration targets)
            HorizontalDivider()
            Text("Stem & Call Controls (Confirmation-Driven)", style = MaterialTheme.typography.titleMedium)

            Text("Left Stem Press-and-Hold (0x16)", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ClickHoldAction.entries.forEach { action ->
                    FilterChip(
                        selected = state.features.leftClickHoldAction == action,
                        onClick = { onClickHoldChange(state.features.rightClickHoldAction, action) },
                        enabled = state.isAacpConnected,
                        label = { Text(action.label, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Text("Right Stem Press-and-Hold (0x16)", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ClickHoldAction.entries.forEach { action ->
                    FilterChip(
                        selected = state.features.rightClickHoldAction == action,
                        onClick = { onClickHoldChange(action, state.features.leftClickHoldAction) },
                        enabled = state.isAacpConnected,
                        label = { Text(action.label, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            state.clickHoldNotice?.let { notice ->
                Text(
                    notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }

            Text("Press Speed (0x17)", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PressSpeed.entries.forEach { speed ->
                    FilterChip(
                        selected = state.features.pressSpeed == speed,
                        onClick = { onPressSpeedChange(speed) },
                        enabled = state.isAacpConnected,
                        label = { Text(speed.label, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Text("Press-and-Hold Duration (0x18)", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HoldDuration.entries.forEach { duration ->
                    FilterChip(
                        selected = state.features.holdDuration == duration,
                        onClick = { onHoldDurationChange(duration) },
                        enabled = state.isAacpConnected,
                        label = { Text(duration.label, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Text("Volume Swipe Speed (0x23)", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VolumeSwipeSpeed.entries.forEach { speed ->
                    FilterChip(
                        selected = state.features.volumeSwipeSpeed == speed,
                        onClick = { onVolumeSwipeSpeedChange(speed) },
                        enabled = state.isAacpConnected,
                        label = { Text(speed.label, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Text("Call Controls (0x24 · Phase 2 btsnoop-calibrated)", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CallControlMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.features.callControlMode == mode,
                        onClick = { onCallControlModeChange(mode) },
                        enabled = state.isAacpConnected,
                        label = { Text(mode.label, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Mic Selection (0x01)
            Text("Microphone Selection (0x01)", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MicSelection.entries.forEach { mic ->
                    FilterChip(
                        selected = state.features.micSelection == mic,
                        onClick = { onMicSelectionChange(mic) },
                        enabled = state.isAacpConnected,
                        label = { Text(mic.label.replace("Always ", ""), maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Sliders: Adaptive Noise & Chime Volume
            var ancSlider by remember(state.features.autoAncStrength) {
                mutableFloatStateOf(state.features.autoAncStrength.toFloat())
            }
            Column {
                Text("Adaptive Noise Strength: ${ancSlider.toInt()}%", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = ancSlider,
                    onValueChange = { ancSlider = it },
                    onValueChangeFinished = { onAutoAncChange(ancSlider.toInt()) },
                    valueRange = 0f..100f,
                    enabled = state.isAacpConnected,
                )
            }

            var toneSlider by remember(state.features.toneVolume) {
                mutableFloatStateOf(state.features.toneVolume.toFloat())
            }
            Column {
                Text("Tone / Chime Volume: ${toneSlider.toInt()}%", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = toneSlider,
                    onValueChange = { toneSlider = it },
                    onValueChangeFinished = { onToneVolumeChange(toneSlider.toInt()) },
                    valueRange = 15f..100f,
                    enabled = state.isAacpConnected,
                )
            }

            // Handshake Profile Selector (9A348+ v8 vs v2)
            HorizontalDivider()
            Text("AACP Handshake Profile", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                HandshakeProfile.entries.forEach { prof ->
                    FilterChip(
                        selected = state.preferences.handshakeProfile == prof,
                        onClick = { onUpdatePreferences(state.preferences.copy(handshakeProfile = prof)) },
                        label = { Text(prof.label.split(" ").first(), maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // On-Demand ATT Inspector (PSM 0x001f)
            HorizontalDivider()
            Text("On-Demand ATT Inspector (PSM 0x001f)", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AttHandle.entries.forEach { handle ->
                    OutlinedButton(
                        onClick = { onReadAtt(handle) },
                        enabled = state.isAacpConnected,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                    ) {
                        Text(handle.label.split(" ").first(), maxLines = 1)
                    }
                }
            }
            attOutput?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }

            // Live AACP Trace Viewer
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Live AACP Trace (${traces.size}) · IRK: ${if (state.hasStoredKeys) "Saved" else "Pending"}",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onCopyDebugTrace) { Text("Copy Log") }
                    TextButton(onClick = onClearTraces) { Text("Clear") }
                }
            }
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (traces.isEmpty()) {
                        Text("No packets yet. Connect AirPods Pro 2 to capture live AACP traffic.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        traces.take(15).forEach { t ->
                            Text(
                                "[${t.direction}] ${t.summary}: ${t.hex}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }

            state.lastError?.let { err ->
                Text("Last Error: $err", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun <T> ChipGrid2x2(
    items: List<T>,
    selected: (T) -> Boolean,
    enabled: Boolean,
    label: (T) -> String,
    onClick: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { item ->
                    FilterChip(
                        selected = selected(item),
                        onClick = { onClick(item) },
                        enabled = enabled,
                        label = { Text(label(item), maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (rowItems.size == 1) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun BatteryCard(label: String, percent: Int?, charging: Boolean, sub: String, modifier: Modifier) {
    ElevatedCard(modifier = modifier) {
        Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(
                text = if (percent != null) "$percent%${if (charging) " ⚡" else ""}" else "--",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun FeatureToggle(title: String, checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
    }
}
