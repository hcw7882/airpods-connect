package com.hcw7882.airpodsconnect.service

import com.hcw7882.airpodsconnect.protocol.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

interface AirPodsCommandHandler {
    fun connectPreferredAirPods()
    fun disconnectAndReleaseAcl()
    fun setListeningMode(mode: ListeningMode)
    fun cycleListeningMode()
    fun setFeatureToggle(cmdId: Byte, enabled: Boolean)
    fun setAutoAncStrength(strength: Int)
    fun setToneVolume(volume: Int)
    fun setMicSelection(mic: MicSelection)
    fun setListeningModeCycleMask(mask: Int)
    fun renameAirPods(newName: String)
    fun setClickHoldMode(right: ClickHoldAction, left: ClickHoldAction)
    fun setPressSpeed(speed: PressSpeed)
    fun setHoldDuration(duration: HoldDuration)
    fun setVolumeSwipeSpeed(speed: VolumeSwipeSpeed)
    fun setCallControlMode(mode: CallControlMode)
    fun onProfileDisconnected(macAddress: String, profileType: Int)
    fun takeBackAudio()
    fun claimAudioOwnership()
    fun updatePreferences(prefs: AppPreferences)
    fun previewPopup(style: PopupStyle)
    suspend fun readAttHandle(handle: AttHandle): Result<ByteArray>
    suspend fun readLoudSoundReduction(): Result<Boolean>
    suspend fun setLoudSoundReduction(enabled: Boolean): Result<Unit>
    suspend fun readTransparencyCustomization(): Result<TransparencyCustomization>
    suspend fun applyTransparencyCustomization(config: TransparencyCustomization): Result<Unit>
    fun setHearingAidEnabled(enabled: Boolean)
    fun setHearingAssistEnabled(enabled: Boolean)
}

object AirPodsServiceBus {
    private const val MAX_TRACE_ENTRIES = 80

    private val _state = MutableStateFlow(AirPodsState())
    val state: StateFlow<AirPodsState> = _state.asStateFlow()

    private val _traces = MutableStateFlow<List<TraceEntry>>(emptyList())
    val traces: StateFlow<List<TraceEntry>> = _traces.asStateFlow()

    @Volatile var commandHandler: AirPodsCommandHandler? = null

    fun updateState(transform: (AirPodsState) -> AirPodsState) {
        _state.update(transform)
    }

    fun appendTrace(direction: String, summary: String, hex: String) {
        val entry = TraceEntry(System.currentTimeMillis(), direction, summary, hex)
        _traces.update { current -> (listOf(entry) + current).take(MAX_TRACE_ENTRIES) }
    }

    fun clearTraces() {
        _traces.value = emptyList()
    }
}
