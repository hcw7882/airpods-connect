package com.hcw7882.airpodsconnect.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hcw7882.airpodsconnect.protocol.*
import com.hcw7882.airpodsconnect.ui.icons.AirPodsIcons

private val HOME_MODE_ORDER = listOf(
    ListeningMode.OFF,
    ListeningMode.TRANSPARENCY,
    ListeningMode.ADAPTIVE,
    ListeningMode.ANC,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AirPodsHomeScreen(
    state: AirPodsState,
    actions: AirPodsUiActions,
    onRequestRenameAirPods: () -> Unit,
    onRequestRenamePeer: (mac: String, currentLabel: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Hero Device Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 2.dp,
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = state.deviceName,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (state.isAacpConnected) {
                                IconButton(
                                    onClick = onRequestRenameAirPods,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = AirPodsIcons.Edit,
                                        contentDescription = "Rename AirPods",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        val (pillText, pillContainer, pillContent) = when {
                            state.isAacpConnected && state.connectedPeerCount >= 2 -> Triple(
                                "Connected · ${state.connectedPeerCount} devices",
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            state.isAacpConnected -> Triple(
                                "Connected",
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            state.bleScannerState == BleAutoConnectScannerState.WATCHING -> Triple(
                                "Watching in background",
                                MaterialTheme.colorScheme.secondaryContainer,
                                MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            else -> Triple(
                                "Disconnected",
                                MaterialTheme.colorScheme.surfaceContainerHighest,
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = pillContainer,
                        ) {
                            Text(
                                text = pillText,
                                style = MaterialTheme.typography.labelMedium,
                                color = pillContent,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }

                    Spacer(Modifier.width(8.dp))

                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(
                            onClick = actions.onStartOrConnect,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Text(if (state.isAacpConnected) "Reconnect" else "Connect")
                        }
                        if (state.isAacpConnected) {
                            TextButton(
                                onClick = actions.onReleaseAcl,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text("Disconnect", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }

                // Battery progress tiles
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BatteryProgressTile(
                        label = "Left",
                        percent = state.battery.leftPercent,
                        charging = state.battery.leftCharging,
                        status = state.earState.left.label,
                        modifier = Modifier.weight(1f),
                    )
                    BatteryProgressTile(
                        label = "Right",
                        percent = state.battery.rightPercent,
                        charging = state.battery.rightCharging,
                        status = state.earState.right.label,
                        modifier = Modifier.weight(1f),
                    )
                    BatteryProgressTile(
                        label = "Case",
                        percent = state.battery.casePercent,
                        charging = state.battery.caseCharging,
                        status = if (state.lidOpen) "Open" else "Closed",
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Single-row Noise Control Bar
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Noise Control",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                HOME_MODE_ORDER.forEachIndexed { index, mode ->
                    val shortLabel = when (mode) {
                        ListeningMode.TRANSPARENCY -> "Transp."
                        else -> mode.label
                    }
                    SegmentedButton(
                        selected = state.listeningMode == mode,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            actions.onSelectMode(mode)
                        },
                        enabled = state.isAacpConnected,
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = HOME_MODE_ORDER.size),
                        icon = {},
                        label = {
                            Text(
                                text = shortLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                }
            }
            if (!state.isAacpConnected) {
                Text(
                    text = "Noise control unlocks automatically when AirPods connect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Connected Devices Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Connected Devices",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    if (state.connectedPeerCount > 0) {
                        Text(
                            text = "${state.connectedPeerCount} active",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (state.connectedPeers.isEmpty()) {
                    val emptyLabel = if (state.isAacpConnected) {
                        "This Phone · Active"
                    } else {
                        "Connect your AirPods to view active devices."
                    }
                    Text(
                        text = emptyLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.connectedPeers.forEach { peer ->
                        val isLocal = state.inferredLocalHostMac != null &&
                            peer.macAddress.equals(state.inferredLocalHostMac, ignoreCase = true)
                        val isAudioOwner = state.activeAudioOwnerMac != null &&
                            peer.macAddress.equals(state.activeAudioOwnerMac, ignoreCase = true)
                        val displayName = resolvePeerDisplayName(
                            mac = peer.macAddress,
                            isLocal = isLocal,
                            aliases = state.preferences.peerAliases,
                        )
                        val subLabel = when {
                            isAudioOwner -> "Active audio"
                            isLocal && state.multipointState == MultipointState.THIS_DEVICE_ACTIVE -> "Active audio"
                            !isLocal && state.multipointState == MultipointState.OTHER_DEVICE_ACTIVE -> "Active audio"
                            else -> "Standing by"
                        }
                        ListItem(
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            headlineContent = {
                                Text(
                                    text = displayName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = subLabel,
                                    color = if (subLabel == "Active audio") {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            },
                            trailingContent = {
                                IconButton(
                                    onClick = { onRequestRenamePeer(peer.macAddress, displayName) },
                                ) {
                                    Icon(
                                        imageVector = AirPodsIcons.Edit,
                                        contentDescription = "Rename $displayName",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            },
                        )
                    }
                }

                if (state.multipointState == MultipointState.OTHER_DEVICE_ACTIVE) {
                    Spacer(Modifier.height(4.dp))
                    FilledTonalButton(
                        onClick = actions.onClaimAudioOwnership,
                        enabled = state.serviceRunning,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Switch Audio Here")
                    }
                }
            }
        }

        // Daily Quick Toggles
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                Text(
                    text = "Quick Controls",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                )
                ToggleListItem(
                    headline = "Conversation Awareness",
                    supporting = "Lowers volume and enables transparency when you speak",
                    checked = state.features.conversationalAwareness,
                    enabled = state.isAacpConnected,
                    onCheckedChange = { actions.onToggleFeature(AacpCodec.CMD_CONVERSATION_DETECT, it) },
                )
                ToggleListItem(
                    headline = "In-Ear Auto-Pause & Resume",
                    supporting = "Pauses local media when removed; resumes within 30 s",
                    checked = state.preferences.inEarAutoPauseEnabled,
                    enabled = true,
                    onCheckedChange = {
                        actions.onUpdatePreferences(state.preferences.copy(inEarAutoPauseEnabled = it))
                    },
                )
                ToggleListItem(
                    headline = "Personalized Volume",
                    supporting = "Adjusts media volume to match your environment",
                    checked = state.features.adaptiveVolume,
                    enabled = state.isAacpConnected,
                    onCheckedChange = { actions.onToggleFeature(AacpCodec.CMD_ADAPTIVE_VOLUME, it) },
                )
                ToggleListItem(
                    headline = "Loud Sound Reduction",
                    supporting = "Reduces sudden loud ambient noises",
                    checked = state.features.loudSoundReductionEnabled ?: false,
                    enabled = state.isAacpConnected,
                    onCheckedChange = { actions.onSetLoudSoundReduction(it) },
                )
                ToggleListItem(
                    headline = "Volume Swipe",
                    supporting = "Swipe up or down on stems to adjust volume",
                    checked = state.features.volumeSwipeEnabled,
                    enabled = state.isAacpConnected,
                    onCheckedChange = { actions.onToggleFeature(AacpCodec.CMD_VOLUME_SWIPE, it) },
                )
            }
        }

        state.lastError?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun BatteryProgressTile(
    label: String,
    percent: Int?,
    charging: Boolean,
    status: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (charging) {
                    Icon(
                        imageVector = AirPodsIcons.Bolt,
                        contentDescription = "Charging",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                text = if (percent != null) "$percent%" else "--",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            LinearProgressIndicator(
                progress = { ((percent ?: 0).coerceIn(0, 100)) / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(50)),
                color = when {
                    percent == null -> MaterialTheme.colorScheme.outlineVariant
                    percent <= 15 && !charging -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.primary
                },
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
internal fun ToggleListItem(
    headline: String,
    supporting: String? = null,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        headlineContent = { Text(headline) },
        supportingContent = supporting?.let { { Text(it) } },
        trailingContent = {
            Switch(
                checked = checked,
                enabled = enabled,
                onCheckedChange = onCheckedChange,
            )
        },
    )
}
