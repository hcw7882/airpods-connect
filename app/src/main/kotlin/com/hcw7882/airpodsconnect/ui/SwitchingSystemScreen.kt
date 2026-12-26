package com.hcw7882.airpodsconnect.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hcw7882.airpodsconnect.protocol.*
import com.hcw7882.airpodsconnect.transport.OnePlusDiagnostics
import com.hcw7882.airpodsconnect.transport.OplusConflictDetector
import com.hcw7882.airpodsconnect.transport.OverlayStatus
import com.hcw7882.airpodsconnect.transport.VendorIdHookState
import com.hcw7882.airpodsconnect.ui.icons.AirPodsIcons
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwitchingSystemScreen(
    state: AirPodsState,
    traces: List<TraceEntry>,
    diagnostics: OnePlusDiagnostics,
    attOutput: String?,
    showReadinessSheet: Boolean,
    onShowReadinessSheetChange: (Boolean) -> Unit,
    actions: AirPodsUiActions,
    modifier: Modifier = Modifier,
) {
    var diagnosticsExpanded by remember { mutableStateOf(false) }

    val coreReady = diagnostics.appleVendorIdActive &&
        diagnostics.overlayStatus != OverlayStatus.ENABLED_CONFLICT &&
        state.hasStoredKeys &&
        diagnostics.ignoringBatteryOptimizations
    val hasCriticalIssue = diagnostics.overlayStatus == OverlayStatus.ENABLED_CONFLICT ||
        diagnostics.vendorIdHookState == VendorIdHookState.FAIL_OPEN ||
        diagnostics.vendorIdHookState == VendorIdHookState.BYPASSED_CRASH_LOOP

    if (showReadinessSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { onShowReadinessSheetChange(false) },
            sheetState = sheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "System Readiness",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )

                ReadinessChecklistRow(
                    title = "Multipoint VendorID (0x004C)",
                    status = when {
                        diagnostics.appleVendorIdActive -> "Active"
                        diagnostics.vendorIdHookState == VendorIdHookState.FAIL_OPEN ||
                            diagnostics.vendorIdHookState == VendorIdHookState.BYPASSED_CRASH_LOOP -> "Fallback"
                        else -> "Inactive"
                    },
                    ok = diagnostics.appleVendorIdActive,
                    actionLabel = "Refresh",
                    onAction = actions.onRefreshDiagnostics,
                )
                ReadinessChecklistRow(
                    title = "Privileged Auto-Connect",
                    status = if (diagnostics.hasBluetoothPrivileged) "Granted" else "Flash system-app module",
                    ok = diagnostics.hasBluetoothPrivileged,
                )
                ReadinessChecklistRow(
                    title = "OPlus Overlay Conflict",
                    status = when (diagnostics.overlayStatus) {
                        OverlayStatus.DISABLED_OK -> "Disabled OK"
                        OverlayStatus.NOT_INSTALLED -> "Not present"
                        OverlayStatus.ENABLED_CONFLICT -> "Action needed"
                    },
                    ok = diagnostics.overlayStatus != OverlayStatus.ENABLED_CONFLICT,
                )
                if (diagnostics.overlayStatus == OverlayStatus.ENABLED_CONFLICT) {
                    Text(
                        text = OplusConflictDetector.DISABLE_OVERLAY_CMD,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                ReadinessChecklistRow(
                    title = "AirPods Magic Keys (IRK)",
                    status = if (state.hasStoredKeys) "Synced" else "Connect AirPods once",
                    ok = state.hasStoredKeys,
                )
                ReadinessChecklistRow(
                    title = "Battery Optimization",
                    status = if (diagnostics.ignoringBatteryOptimizations) "Unrestricted" else "Grant permission",
                    ok = diagnostics.ignoringBatteryOptimizations,
                    actionLabel = if (!diagnostics.ignoringBatteryOptimizations) "Grant" else null,
                    onAction = actions.onOpenBatterySettings,
                )
                if (!diagnostics.canDrawOverlays && state.preferences.popupStyle.requiresOverlayPermission) {
                    ReadinessChecklistRow(
                        title = "Display Over Other Apps",
                        status = "Needed for ${state.preferences.popupStyle.label}",
                        ok = false,
                        actionLabel = "Enable",
                        onAction = actions.onOpenOverlaySettings,
                    )
                }

                Spacer(Modifier.height(4.dp))
                FilledTonalButton(
                    onClick = actions.onRefreshDiagnostics,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Refresh Status")
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // System Readiness Summary Card (Progressive Disclosure)
        val (cardBg, cardFg, headline, subtitle) = when {
            hasCriticalIssue -> Quad(
                MaterialTheme.colorScheme.errorContainer,
                MaterialTheme.colorScheme.onErrorContainer,
                "Setup Attention Needed",
                "Tap to review Multipoint Helper or overlay conflict.",
            )
            coreReady -> Quad(
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer,
                "All Systems Ready",
                if (diagnostics.hasBluetoothPrivileged) {
                    "Multipoint, keys, and background switching are ready."
                } else {
                    "Ready · Privileged Auto-Connect pending system-app module"
                },
            )
            else -> Quad(
                MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.colorScheme.onTertiaryContainer,
                "Setup Attention Needed",
                "Tap to inspect system permissions and helper status.",
            )
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onShowReadinessSheetChange(true) },
            shape = RoundedCornerShape(22.dp),
            color = cardBg,
        ) {
            Row(
                modifier = Modifier.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(
                    imageVector = if (coreReady && !hasCriticalIssue) AirPodsIcons.CheckCircle else AirPodsIcons.Warning,
                    contentDescription = null,
                    tint = cardFg,
                    modifier = Modifier.size(28.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cardFg,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = cardFg.copy(alpha = 0.9f),
                    )
                }
                Text(
                    text = "Details",
                    style = MaterialTheme.typography.labelLarge,
                    color = cardFg,
                )
            }
        }

        // Multipoint & Auto-Switch Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Multipoint & Auto-Switch",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Auto-Switch on Play / Call", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Requests audio when media or calls start on this phone",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.preferences.autoHandoffPullOnPlay,
                        onCheckedChange = {
                            actions.onUpdatePreferences(state.preferences.copy(autoHandoffPullOnPlay = it))
                        },
                    )
                }

                Text("Fast Release Delay", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    MULTIPOINT_RELEASE_DELAY_OPTIONS_SEC.forEachIndexed { index, sec ->
                        val chipLabel = if (sec == 0) "Off" else "${sec}s"
                        SegmentedButton(
                            selected = state.preferences.multipointReleaseDelaySec == sec,
                            onClick = {
                                actions.onUpdatePreferences(state.preferences.copy(multipointReleaseDelaySec = sec))
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = MULTIPOINT_RELEASE_DELAY_OPTIONS_SEC.size,
                            ),
                            icon = {},
                            label = { Text(chipLabel, maxLines = 1) },
                        )
                    }
                }
                Text(
                    text = "Last handoff: ${state.handoffStatus ?: "None yet"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Background Auto-Connect (BLE) Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Background Auto-Connect (BLE)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("BLE Background Auto-Connect", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Joins silently as a second device without stealing audio",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.preferences.bleAutoConnectEnabled,
                        onCheckedChange = {
                            actions.onUpdatePreferences(state.preferences.copy(bleAutoConnectEnabled = it))
                        },
                    )
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE,
                        BleAutoConnectTriggerMode.LID_OPEN,
                    ).forEach { mode ->
                        FilterChip(
                            selected = state.preferences.bleAutoConnectTriggerMode == mode,
                            onClick = {
                                actions.onUpdatePreferences(state.preferences.copy(bleAutoConnectTriggerMode = mode))
                            },
                            enabled = state.preferences.bleAutoConnectEnabled,
                            label = { Text(mode.label, maxLines = 1) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                val lastWakeText = state.bleLastWakeMs?.let { ts ->
                    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ts))
                }
                val compactScanner = buildString {
                    append(state.bleScannerState.label.replace(" (", " · ").removeSuffix(")"))
                    append(" · ${state.bleWakeMatches} wake(s)")
                    if (lastWakeText != null) append(" · $lastWakeText")
                }
                Text(
                    text = compactScanner,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.bleScannerState == BleAutoConnectScannerState.WATCHING) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (!diagnostics.hasBluetoothPrivileged) {
                    Text(
                        text = "Flash the KernelSU system-app module for silent background A2DP connect.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
        }

        // Pop-Ups & Alerts Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val previewEnabled = state.preferences.popupStyle == PopupStyle.FAST_PAIR_BANNER ||
                    (state.preferences.popupStyle.requiresOverlayPermission && diagnostics.canDrawOverlays && state.serviceRunning)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Pop-Ups & Alerts",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    TextButton(
                        onClick = { actions.onPreviewPopup(state.preferences.popupStyle) },
                        enabled = previewEnabled,
                    ) { Text("Preview") }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PopupStyle.entries.chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { style ->
                                FilterChip(
                                    selected = state.preferences.popupStyle == style,
                                    onClick = { actions.onUpdatePreferences(state.preferences.copy(popupStyle = style)) },
                                    label = { Text(style.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                ToggleListItem(
                    headline = "Suppress When Screen Is Off",
                    checked = state.preferences.suppressPopupWhenScreenOff,
                    enabled = true,
                    onCheckedChange = {
                        actions.onUpdatePreferences(state.preferences.copy(suppressPopupWhenScreenOff = it))
                    },
                )
                ToggleListItem(
                    headline = "Smart Battery Alerts",
                    supporting = "Notify at low battery (<=15%) and full charge (100%)",
                    checked = state.preferences.batteryAlertsEnabled,
                    enabled = true,
                    onCheckedChange = {
                        actions.onUpdatePreferences(state.preferences.copy(batteryAlertsEnabled = it))
                    },
                )
                ToggleListItem(
                    headline = "Privileged Speaker Reroute",
                    supporting = "Requires system-app module",
                    checked = state.preferences.privilegedSpeakerRerouteEnabled,
                    enabled = true,
                    onCheckedChange = {
                        actions.onUpdatePreferences(state.preferences.copy(privilegedSpeakerRerouteEnabled = it))
                    },
                )
            }
        }

        // Expandable Developer & Diagnostics Section
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { diagnosticsExpanded = !diagnosticsExpanded }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Developer & Diagnostics",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "Legacy idle release, handshake, and live AACP trace (${traces.size})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        imageVector = if (diagnosticsExpanded) AirPodsIcons.ExpandLess else AirPodsIcons.ExpandMore,
                        contentDescription = if (diagnosticsExpanded) "Collapse" else "Expand",
                    )
                }

                AnimatedVisibility(visible = diagnosticsExpanded) {
                    Column(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        HorizontalDivider()

                        Text("Legacy Single-Host Idle Hand-Back", style = MaterialTheme.typography.labelLarge)
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            IdleHandBackTimeout.entries.forEachIndexed { index, timeout ->
                                val shortLabel = timeout.label.replace(" min", "m")
                                SegmentedButton(
                                    selected = state.preferences.idleHandBackTimeout == timeout,
                                    onClick = {
                                        actions.onUpdatePreferences(state.preferences.copy(idleHandBackTimeout = timeout))
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = IdleHandBackTimeout.entries.size,
                                    ),
                                    icon = {},
                                    label = { Text(shortLabel, maxLines = 1) },
                                )
                            }
                        }

                        Text("Handshake Profile", style = MaterialTheme.typography.labelLarge)
                        val profileLabels = listOf("Auto", "v8", "v2")
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            HandshakeProfile.entries.forEachIndexed { index, prof ->
                                SegmentedButton(
                                    selected = state.preferences.handshakeProfile == prof,
                                    onClick = {
                                        actions.onUpdatePreferences(state.preferences.copy(handshakeProfile = prof))
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = HandshakeProfile.entries.size,
                                    ),
                                    icon = {},
                                    label = { Text(profileLabels[index], maxLines = 1) },
                                )
                            }
                        }

                        Text("On-Demand ATT Inspector (PSM 0x001f)", style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AttHandle.entries.forEach { handle ->
                                OutlinedButton(
                                    onClick = { actions.onReadAtt(handle) },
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

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = actions.onCopyDebugTrace,
                                modifier = Modifier.weight(1f),
                            ) { Text("Copy Debug Log", maxLines = 1) }
                            OutlinedButton(
                                onClick = actions.onRefreshDiagnostics,
                                modifier = Modifier.weight(1f),
                            ) { Text("Refresh Helper", maxLines = 1) }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Live AACP Trace (${traces.size}) · Keys: ${if (state.hasStoredKeys) "Saved" else "Pending"}",
                                style = MaterialTheme.typography.labelMedium,
                            )
                            TextButton(onClick = actions.onClearTraces) { Text("Clear") }
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (traces.isEmpty()) {
                                    Text(
                                        "No packets yet. Connect AirPods to capture live trace entries.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    traces.take(20).forEach { t ->
                                        Text(
                                            text = "[${t.direction}] ${t.summary}: ${t.hex}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ReadinessChecklistRow(
    title: String,
    status: String,
    ok: Boolean,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = if (ok) AirPodsIcons.CheckCircle else AirPodsIcons.Warning,
            contentDescription = null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(20.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
