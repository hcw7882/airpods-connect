package com.hcw7882.airpodsconnect.ui

import com.hcw7882.airpodsconnect.protocol.AppPreferences
import com.hcw7882.airpodsconnect.protocol.AttHandle
import com.hcw7882.airpodsconnect.protocol.CallControlMode
import com.hcw7882.airpodsconnect.protocol.ClickHoldAction
import com.hcw7882.airpodsconnect.protocol.HoldDuration
import com.hcw7882.airpodsconnect.protocol.ListeningMode
import com.hcw7882.airpodsconnect.protocol.MicSelection
import com.hcw7882.airpodsconnect.protocol.PopupStyle
import com.hcw7882.airpodsconnect.protocol.PressSpeed
import com.hcw7882.airpodsconnect.protocol.TransparencyCustomization
import com.hcw7882.airpodsconnect.protocol.VolumeSwipeSpeed

data class AirPodsUiActions(
    val onRefreshDiagnostics: () -> Unit,
    val onOpenBatterySettings: () -> Unit,
    val onOpenOverlaySettings: () -> Unit,
    val onStartOrConnect: () -> Unit,
    val onReleaseAcl: () -> Unit,
    val onClaimAudioOwnership: () -> Unit,
    val onRenameAirPods: (String) -> Unit,
    val onSavePeerAlias: (mac: String, alias: String) -> Unit,
    val onSelectMode: (ListeningMode) -> Unit,
    val onToggleFeature: (Byte, Boolean) -> Unit,
    val onAutoAncChange: (Int) -> Unit,
    val onToneVolumeChange: (Int) -> Unit,
    val onMicSelectionChange: (MicSelection) -> Unit,
    val onCycleMaskToggle: (Int) -> Unit,
    val onClickHoldChange: (right: ClickHoldAction, left: ClickHoldAction) -> Unit,
    val onPressSpeedChange: (PressSpeed) -> Unit,
    val onHoldDurationChange: (HoldDuration) -> Unit,
    val onVolumeSwipeSpeedChange: (VolumeSwipeSpeed) -> Unit,
    val onCallControlModeChange: (CallControlMode) -> Unit,
    val onUpdatePreferences: (AppPreferences) -> Unit,
    val onPreviewPopup: (PopupStyle) -> Unit,
    val onReadAtt: (AttHandle) -> Unit,
    val onClearTraces: () -> Unit,
    val onCopyDebugTrace: () -> Unit,
    val onReadAccessibilityAtt: () -> Unit,
    val onApplyTransparency: (TransparencyCustomization) -> Unit,
    val onSetLoudSoundReduction: (Boolean) -> Unit,
    val onSetHearingAidEnabled: (Boolean) -> Unit,
    val onSetHearingAssistEnabled: (Boolean) -> Unit,
)
