package com.hcw7882.airpodsconnect.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hcw7882.airpodsconnect.protocol.*
import com.hcw7882.airpodsconnect.transport.OnePlusDiagnostics

@Composable
fun SoundHearingScreen(
    state: AirPodsState,
    diagnostics: OnePlusDiagnostics,
    attOutput: String?,
    actions: AirPodsUiActions,
    modifier: Modifier = Modifier,
) {
    val curTransp = state.features.transparencyCustomization
    var transpEnabled by remember(curTransp?.enabled) { mutableStateOf(curTransp?.enabled ?: true) }
    var convoBoost by remember(curTransp?.conversationBoost) { mutableStateOf(curTransp?.conversationBoost ?: false) }
    var ampSlider by remember(curTransp?.amplification) { mutableFloatStateOf(curTransp?.amplification ?: 0.5f) }
    var balSlider by remember(curTransp?.balance) { mutableFloatStateOf(curTransp?.balance ?: 0.0f) }
    var toneSliderTransp by remember(curTransp?.tone) { mutableFloatStateOf(curTransp?.tone ?: 0.5f) }
    var anrSlider by remember(curTransp?.ambientNoiseReduction) { mutableFloatStateOf(curTransp?.ambientNoiseReduction ?: 0.0f) }

    var ancSlider by remember(state.features.autoAncStrength) {
        mutableFloatStateOf(state.features.autoAncStrength.toFloat())
    }
    var toneSlider by remember(state.features.toneVolume) {
        mutableFloatStateOf(state.features.toneVolume.toFloat())
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Adaptive & Transparency Tuning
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
                    text = "Adaptive & Transparency Tuning",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )

                LabeledSlider(
                    title = "Adaptive Noise Level",
                    valueLabel = "${ancSlider.toInt()}%",
                    value = ancSlider,
                    valueRange = 0f..100f,
                    enabled = state.isAacpConnected,
                    onValueChange = { ancSlider = it },
                    onValueChangeFinished = { actions.onAutoAncChange(ancSlider.toInt()) },
                )

                LabeledSlider(
                    title = "Chime & Alert Volume",
                    valueLabel = "${toneSlider.toInt()}%",
                    value = toneSlider,
                    valueRange = 15f..100f,
                    enabled = state.isAacpConnected,
                    onValueChange = { toneSlider = it },
                    onValueChangeFinished = { actions.onToneVolumeChange(toneSlider.toInt()) },
                )

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Custom Transparency", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Fine-tune amplification, tone, and balance",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = transpEnabled,
                        enabled = state.isAacpConnected,
                        onCheckedChange = { transpEnabled = it },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Conversation Boost", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Focuses on voices directly in front of you",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = convoBoost,
                        enabled = state.isAacpConnected,
                        onCheckedChange = { convoBoost = it },
                    )
                }

                LabeledSlider(
                    title = "Amplification",
                    valueLabel = "${"%.0f".format(ampSlider * 50f)}%",
                    value = ampSlider,
                    valueRange = 0f..2f,
                    enabled = state.isAacpConnected,
                    onValueChange = { ampSlider = it },
                )

                LabeledSlider(
                    title = "Balance (Left ↔ Right)",
                    valueLabel = "${"%.2f".format(balSlider)}",
                    value = balSlider,
                    valueRange = -1f..1f,
                    enabled = state.isAacpConnected,
                    onValueChange = { balSlider = it },
                )

                LabeledSlider(
                    title = "Tone (Darker ↔ Brighter)",
                    valueLabel = "${"%.2f".format(toneSliderTransp)}",
                    value = toneSliderTransp,
                    valueRange = 0f..2f,
                    enabled = state.isAacpConnected,
                    onValueChange = { toneSliderTransp = it },
                )

                LabeledSlider(
                    title = "Ambient Noise Reduction",
                    valueLabel = "${"%.0f".format(anrSlider * 100f)}%",
                    value = anrSlider,
                    valueRange = 0f..1f,
                    enabled = state.isAacpConnected,
                    onValueChange = { anrSlider = it },
                )

                FilledTonalButton(
                    onClick = {
                        actions.onApplyTransparency(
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
                    Text("Apply Transparency Settings")
                }
            }
        }

        // Hearing & Transparency (human-readable labels)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Hearing & Transparency",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = actions.onReadAccessibilityAtt,
                        enabled = state.isAacpConnected,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text("Sync from AirPods", maxLines = 1)
                    }
                }

                if (!diagnostics.appleVendorIdActive) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Some hearing features require Multipoint Helper to be active. Status: ${diagnostics.vendorIdHookState.label}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }

                SoundToggleRow(
                    title = "Loud Sound Reduction",
                    checked = state.features.loudSoundReductionEnabled ?: false,
                    enabled = state.isAacpConnected,
                    onCheckedChange = actions.onSetLoudSoundReduction,
                )
                SoundToggleRow(
                    title = "Hearing Aid",
                    checked = state.features.hearingAidEnabled,
                    enabled = state.isAacpConnected,
                    onCheckedChange = actions.onSetHearingAidEnabled,
                )
                SoundToggleRow(
                    title = "Media & Call Assist",
                    checked = state.features.hearingAssistEnabled,
                    enabled = state.isAacpConnected,
                    onCheckedChange = actions.onSetHearingAssistEnabled,
                )
                SoundToggleRow(
                    title = "Duck Media During Speech",
                    checked = state.preferences.conversationalDuckingEnabled,
                    enabled = true,
                    onCheckedChange = {
                        actions.onUpdatePreferences(state.preferences.copy(conversationalDuckingEnabled = it))
                    },
                )

                attOutput?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Stem, Microphone & Extra Controls
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Stem, Mic & Ear Controls",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )

                Text("Stem Cycle Modes", style = MaterialTheme.typography.labelLarge)
                ChipGrid2x2(
                    items = ListeningMode.entries,
                    selected = { (state.features.listeningModeCycleMask and it.cycleBit) != 0 },
                    enabled = state.isAacpConnected,
                    label = { it.label },
                    onClick = { actions.onCycleMaskToggle(it.cycleBit) },
                )

                Text("Left Stem Press & Hold", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ClickHoldAction.entries.forEach { action ->
                        FilterChip(
                            selected = state.features.leftClickHoldAction == action,
                            onClick = { actions.onClickHoldChange(state.features.rightClickHoldAction, action) },
                            enabled = state.isAacpConnected,
                            label = { Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Text("Right Stem Press & Hold", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ClickHoldAction.entries.forEach { action ->
                        FilterChip(
                            selected = state.features.rightClickHoldAction == action,
                            onClick = { actions.onClickHoldChange(action, state.features.leftClickHoldAction) },
                            enabled = state.isAacpConnected,
                            label = { Text(action.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                state.clickHoldNotice?.let { notice ->
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }

                Text("Press Speed", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PressSpeed.entries.forEach { speed ->
                        FilterChip(
                            selected = state.features.pressSpeed == speed,
                            onClick = { actions.onPressSpeedChange(speed) },
                            enabled = state.isAacpConnected,
                            label = { Text(speed.label, maxLines = 1) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Text("Hold Duration", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HoldDuration.entries.forEach { duration ->
                        FilterChip(
                            selected = state.features.holdDuration == duration,
                            onClick = { actions.onHoldDurationChange(duration) },
                            enabled = state.isAacpConnected,
                            label = { Text(duration.label, maxLines = 1) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Text("Volume Swipe Speed", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VolumeSwipeSpeed.entries.forEach { speed ->
                        FilterChip(
                            selected = state.features.volumeSwipeSpeed == speed,
                            onClick = { actions.onVolumeSwipeSpeedChange(speed) },
                            enabled = state.isAacpConnected,
                            label = { Text(speed.label, maxLines = 1) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Text("Call Controls", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CallControlMode.entries.forEach { mode ->
                        FilterChip(
                            selected = state.features.callControlMode == mode,
                            onClick = { actions.onCallControlModeChange(mode) },
                            enabled = state.isAacpConnected,
                            label = { Text(mode.label, maxLines = 1) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                Text("Microphone", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MicSelection.entries.forEach { mic ->
                        FilterChip(
                            selected = state.features.micSelection == mic,
                            onClick = { actions.onMicSelectionChange(mic) },
                            enabled = state.isAacpConnected,
                            label = { Text(mic.label.replace("Always ", ""), maxLines = 1) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                HorizontalDivider()

                SoundToggleRow(
                    title = "One-Bud Noise Cancellation",
                    checked = state.features.oneBudAncEnabled,
                    enabled = state.isAacpConnected,
                    onCheckedChange = { actions.onToggleFeature(AacpCodec.CMD_ONE_BUD_ANC, it) },
                )
                SoundToggleRow(
                    title = "Ear Detection (AirPods Firmware)",
                    checked = state.features.earDetectionEnabled,
                    enabled = state.isAacpConnected,
                    onCheckedChange = { actions.onToggleFeature(AacpCodec.CMD_EAR_DETECTION, it) },
                )
                SoundToggleRow(
                    title = "Charging Case Sounds",
                    checked = state.features.caseSoundsEnabled,
                    enabled = state.isAacpConnected,
                    onCheckedChange = { actions.onToggleFeature(AacpCodec.CMD_CASE_SOUNDS, it) },
                )
                SoundToggleRow(
                    title = "Allow Off Listening Mode",
                    checked = state.features.allowOffOption,
                    enabled = state.isAacpConnected,
                    onCheckedChange = { actions.onToggleFeature(AacpCodec.CMD_ALLOW_OFF_OPTION, it) },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun LabeledSlider(
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(valueLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            enabled = enabled,
        )
    }
}

@Composable
private fun SoundToggleRow(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, enabled = enabled, onCheckedChange = onCheckedChange)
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
