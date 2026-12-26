package com.hcw7882.airpodsconnect.protocol

enum class ListeningMode(val wireValue: Byte, val label: String, val cycleBit: Int) {
    OFF(0x01, "Off", 0x01),
    ANC(0x02, "ANC", 0x02),
    TRANSPARENCY(0x03, "Transparency", 0x04),
    ADAPTIVE(0x04, "Adaptive", 0x08);

    fun nextCycleMode(cycleMask: Int = 0x0E): ListeningMode {
        val allowed = entries.filter { (cycleMask and it.cycleBit) != 0 }.ifEmpty { entries }
        val idx = allowed.indexOf(this)
        return allowed[(idx + 1) % allowed.size]
    }

    companion object {
        fun fromWire(value: Byte): ListeningMode? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class EarPlacement(val wireValue: Byte, val label: String) {
    IN_EAR(0x00, "In Ear"),
    OUT_OF_EAR(0x01, "Out"),
    IN_CASE(0x02, "In Case"),
    DISCONNECTED(0x03, "Off");

    companion object {
        fun fromWire(value: Byte): EarPlacement = entries.firstOrNull { it.wireValue == value } ?: DISCONNECTED
    }
}

enum class MicSelection(val wireValue: Byte, val label: String) {
    AUTO(0x00, "Automatic"),
    RIGHT_ONLY(0x01, "Always Right"),
    LEFT_ONLY(0x02, "Always Left");

    companion object {
        fun fromWire(value: Byte): MicSelection = entries.firstOrNull { it.wireValue == value } ?: AUTO
    }
}

enum class ClickHoldAction(val wireValue: Byte, val label: String) {
    NOISE_CONTROL(0x01, "Noise Control"),
    VOICE_ASSISTANT(0x05, "Voice Assistant");

    companion object {
        fun fromWire(value: Byte): ClickHoldAction? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class PressSpeed(val wireValue: Byte, val label: String) {
    DEFAULT(0x00, "Default"),
    SLOWER(0x01, "Slower"),
    SLOWEST(0x02, "Slowest");

    companion object {
        fun fromWire(value: Byte): PressSpeed? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class HoldDuration(val wireValue: Byte, val label: String) {
    DEFAULT(0x00, "Default"),
    SHORTER(0x01, "Shorter"),
    SHORTEST(0x02, "Shortest");

    companion object {
        fun fromWire(value: Byte): HoldDuration? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class VolumeSwipeSpeed(val wireValue: Byte, val label: String) {
    DEFAULT(0x00, "Default"),
    LONGER(0x01, "Longer"),
    LONGEST(0x02, "Longest");

    companion object {
        fun fromWire(value: Byte): VolumeSwipeSpeed? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class CallControlMode(val wireValue: Byte, val label: String) {
    MUTE_ONCE_END_TWICE(0x02, "1x Mute · 2x End"),
    MUTE_TWICE_END_ONCE(0x03, "2x Mute · 1x End");

    companion object {
        fun fromWire(value: Byte): CallControlMode? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class HandshakeProfile(val label: String) {
    AUTO_V8_WITH_V2_FALLBACK("Auto (9A348+ v8 / v2)"),
    FIRMWARE_9A348_V8("Firmware 9A348+ (v8)"),
    LEGACY_V2("Legacy (v2)"),
}

enum class PopupStyle(val label: String, val requiresOverlayPermission: Boolean) {
    FAST_PAIR_BANNER("Fast Pair Banner", false),
    BOTTOM_SHEET("Case-Open Sheet", true),
    DYNAMIC_ISLAND("Dynamic Island", true),
    OFF("Disabled", false),
}

enum class IdleHandBackTimeout(val durationMs: Long, val label: String) {
    OFF(0L, "Off"),
    ONE_MIN(60_000L, "1 min"),
    THREE_MIN(180_000L, "3 min"),
    FIVE_MIN(300_000L, "5 min"),
}

enum class BleAutoConnectTriggerMode(val label: String) {
    IN_EAR_OR_OUT_OF_CASE("Out of Case"),
    LID_OPEN("Lid Open"),
    OFF("Off"),
}

enum class BleAutoConnectScannerState(val label: String) {
    WATCHING("Watching (Low Power)"),
    PAUSED_CONNECTED("Paused (Connected)"),
    SUPPRESSED_MANUAL_DISCONNECT("Paused (Manual Disconnect)"),
    NEEDS_IRK("Needs stored IRK"),
    NEEDS_BONDED_DEVICE("Needs bonded AirPods"),
    BLUETOOTH_OFF("Paused (Bluetooth Off)"),
    DISABLED("Disabled"),
}

enum class MultipointState(val label: String) {
    SINGLE_DEVICE("Single Device"),
    THIS_DEVICE_ACTIVE("This Phone Active"),
    OTHER_DEVICE_ACTIVE("Another Device Active"),
}

enum class AttHandle(val handle: Int, val label: String) {
    TRANSPARENCY(0x0018, "Transparency"),
    LOUD_SOUND_REDUCTION(0x001B, "Loud Sound Reduction"),
    HEARING_AID(0x002A, "Hearing Aid"),
}

enum class ConnectionSource {
    NONE,
    BLE_PASSIVE,
    AACP_ACTIVE,
}

data class BatteryState(
    val leftPercent: Int? = null,
    val rightPercent: Int? = null,
    val casePercent: Int? = null,
    val leftCharging: Boolean = false,
    val rightCharging: Boolean = false,
    val caseCharging: Boolean = false,
)

/**
 * Tracks both raw AACP primary/secondary slots and resolved Left/Right placement.
 * When primaryIsLeft is updated from AACP metadata/battery presence, UI cards always match physical ears.
 */
data class EarState(
    val primary: EarPlacement = EarPlacement.DISCONNECTED,
    val secondary: EarPlacement = EarPlacement.DISCONNECTED,
    val primaryIsLeft: Boolean = true,
) {
    val left: EarPlacement get() = if (primaryIsLeft) primary else secondary
    val right: EarPlacement get() = if (primaryIsLeft) secondary else primary

    val inEarCount: Int
        get() = (if (primary == EarPlacement.IN_EAR) 1 else 0) +
            (if (secondary == EarPlacement.IN_EAR) 1 else 0)

    val anyInEar: Boolean get() = inEarCount > 0
    val bothInEar: Boolean get() = inEarCount == 2
}

data class HearingAidConfig(
    val leftAudiogramDb: List<Float> = List(8) { 0f },
    val rightAudiogramDb: List<Float> = List(8) { 0f },
    val amplification: Float = 0f,
    val balance: Float = 0f,
    val tone: Float = 0f,
    val conversationBoost: Boolean = false,
    val ambientNoiseReduction: Float = 0f,
    val ownVoiceAmplification: Float = 0.5f,
    val phoneAccommodationEnabled: Boolean = true,
    val mediaAccommodationEnabled: Boolean = true,
) {
    val leftAmplification: Float get() = amplification - balance * 0.5f
    val rightAmplification: Float get() = amplification + balance * 0.5f
}

data class TransparencyCustomization(
    val enabled: Boolean = true,
    val leftEq: List<Float> = List(8) { 0f },
    val rightEq: List<Float> = List(8) { 0f },
    val leftAmplification: Float = 0.5f,
    val rightAmplification: Float = 0.5f,
    val leftTone: Float = 0.5f,
    val rightTone: Float = 0.5f,
    val leftConversationBoost: Boolean = false,
    val rightConversationBoost: Boolean = false,
    val leftAmbientNoiseReduction: Float = 0.0f,
    val rightAmbientNoiseReduction: Float = 0.0f,
    val ownVoiceAmplification: Float? = null,
) {
    val amplification: Float get() = ((leftAmplification + rightAmplification) * 0.5f).coerceIn(0f, 2f)
    val balance: Float get() = (rightAmplification - leftAmplification).coerceIn(-1f, 1f)
    val tone: Float get() = ((leftTone + rightTone) * 0.5f).coerceIn(0f, 2f)
    val conversationBoost: Boolean get() = leftConversationBoost || rightConversationBoost
    val ambientNoiseReduction: Float get() = ((leftAmbientNoiseReduction + rightAmbientNoiseReduction) * 0.5f).coerceIn(0f, 1f)

    companion object {
        fun fromSliders(
            enabled: Boolean,
            amplification: Float,
            balance: Float,
            tone: Float,
            conversationBoost: Boolean,
            ambientNoiseReduction: Float,
            leftEq: List<Float> = List(8) { 0f },
            rightEq: List<Float> = leftEq,
            ownVoiceAmplification: Float? = null,
        ): TransparencyCustomization {
            val clampedAmp = amplification.coerceIn(0f, 2f)
            val clampedBal = balance.coerceIn(-1f, 1f)
            val clampedTone = tone.coerceIn(0f, 2f)
            val clampedAnr = ambientNoiseReduction.coerceIn(0f, 1f)
            val leftAmp = (clampedAmp - clampedBal * 0.5f).coerceIn(0f, 2f)
            val rightAmp = (clampedAmp + clampedBal * 0.5f).coerceIn(0f, 2f)
            return TransparencyCustomization(
                enabled = enabled,
                leftEq = leftEq.take(8).let { if (it.size == 8) it else it + List(8 - it.size) { 0f } },
                rightEq = rightEq.take(8).let { if (it.size == 8) it else it + List(8 - it.size) { 0f } },
                leftAmplification = leftAmp,
                rightAmplification = rightAmp,
                leftTone = clampedTone,
                rightTone = clampedTone,
                leftConversationBoost = conversationBoost,
                rightConversationBoost = conversationBoost,
                leftAmbientNoiseReduction = clampedAnr,
                rightAmbientNoiseReduction = clampedAnr,
                ownVoiceAmplification = ownVoiceAmplification,
            )
        }
    }
}

data class FeatureSettings(
    val allowOffOption: Boolean = false,
    val conversationalAwareness: Boolean = false,
    val adaptiveVolume: Boolean = false,
    val volumeSwipeEnabled: Boolean = true,
    val oneBudAncEnabled: Boolean = false,
    val earDetectionEnabled: Boolean = true,
    val caseSoundsEnabled: Boolean = true,
    val sleepDetectionEnabled: Boolean = false,
    val autoAncStrength: Int = 50,
    val toneVolume: Int = 100, // 15..100
    val micSelection: MicSelection = MicSelection.AUTO,
    val listeningModeCycleMask: Int = 0x0E, // ANC + Transparency + Adaptive
    val leftClickHoldAction: ClickHoldAction = ClickHoldAction.NOISE_CONTROL,
    val rightClickHoldAction: ClickHoldAction = ClickHoldAction.NOISE_CONTROL,
    val pressSpeed: PressSpeed = PressSpeed.DEFAULT,
    val holdDuration: HoldDuration = HoldDuration.DEFAULT,
    val volumeSwipeSpeed: VolumeSwipeSpeed = VolumeSwipeSpeed.DEFAULT,
    val callControlMode: CallControlMode = CallControlMode.MUTE_ONCE_END_TWICE,
    val hearingAidEnrolled: Boolean = false,
    val hearingAidEnabled: Boolean = false,
    val hearingAssistEnabled: Boolean = false,
    val hpsGainSwipeEnabled: Boolean = false,
    val loudSoundReductionEnabled: Boolean? = null,
    val transparencyCustomization: TransparencyCustomization? = null,
    val hearingAidConfig: HearingAidConfig? = null,
)

val MULTIPOINT_RELEASE_DELAY_OPTIONS_SEC = listOf(2, 3, 5, 0)

data class AppPreferences(
    val popupStyle: PopupStyle = PopupStyle.FAST_PAIR_BANNER,
    val suppressPopupWhenScreenOff: Boolean = true,
    val conversationalDuckingEnabled: Boolean = true,
    val conversationalDuckOnlyBothInEar: Boolean = false,
    val privilegedSpeakerRerouteEnabled: Boolean = false,
    val batteryAlertsEnabled: Boolean = true,
    val autoHandoffPullOnPlay: Boolean = false,
    val autoHandoffRecencySec: Int = 60,
    val idleHandBackTimeout: IdleHandBackTimeout = IdleHandBackTimeout.OFF,
    val multipointReleaseDelaySec: Int = 3,
    val bleAutoConnectEnabled: Boolean = true,
    val bleAutoConnectTriggerMode: BleAutoConnectTriggerMode = BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE,
    val inEarAutoPauseEnabled: Boolean = true,
    val peerAliases: Map<String, String> = emptyMap(),
    val handshakeProfile: HandshakeProfile = HandshakeProfile.AUTO_V8_WITH_V2_FALLBACK,
)

data class AirPodsKeys(
    val irk: ByteArray,
    val encKey: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AirPodsKeys) return false
        return irk.contentEquals(other.irk) && encKey.contentEquals(other.encKey)
    }

    override fun hashCode(): Int = 31 * irk.contentHashCode() + encKey.contentHashCode()
}

data class TraceEntry(
    val timestampMs: Long,
    val direction: String, // "TX" | "RX" | "SYS"
    val summary: String,
    val hex: String,
)

data class ConnectedPeer(
    val macAddress: String,
    val status0: Int,
    val status1: Int,
) {
    val isActive: Boolean get() = status0 != 0 || status1 != 0
}

data class AirPodsState(
    val deviceName: String = "AirPods Pro 2",
    val macAddress: String? = null,
    val firmwareVersion: String? = null,
    val connectionSource: ConnectionSource = ConnectionSource.NONE,
    val serviceRunning: Boolean = false,
    val a2dpConnected: Boolean = false,
    val hfpConnected: Boolean = false,
    val listeningMode: ListeningMode = ListeningMode.OFF,
    val battery: BatteryState = BatteryState(),
    val earState: EarState = EarState(),
    val features: FeatureSettings = FeatureSettings(),
    val preferences: AppPreferences = AppPreferences(),
    val hasStoredKeys: Boolean = false,
    val bleVerifiedByIrk: Boolean = false,
    val bleBatteryPrecise: Boolean = false,
    val bleScannerState: BleAutoConnectScannerState = BleAutoConnectScannerState.DISABLED,
    val bleWakeMatches: Int = 0,
    val bleLastWakeMs: Long? = null,
    val bleLastAutoConnectResult: String? = null,
    val lidOpen: Boolean = false,
    val speechDetected: Boolean = false,
    val multipointState: MultipointState = MultipointState.SINGLE_DEVICE,
    val connectedPeerCount: Int = 0,
    val connectedPeers: List<ConnectedPeer> = emptyList(),
    val inferredLocalHostMac: String? = null,
    val activeAudioOwnerMac: String? = null,
    val handoffStatus: String? = null,
    val clickHoldNotice: String? = null,
    val lastError: String? = null,
) {
    val isAacpConnected: Boolean get() = connectionSource == ConnectionSource.AACP_ACTIVE
}

sealed interface AacpEvent {
    data class BatteryReport(
        val battery: BatteryState,
        val leftPresent: Boolean = battery.leftPercent != null,
        val rightPresent: Boolean = battery.rightPercent != null,
        val casePresent: Boolean = battery.casePercent != null,
        val leftDisconnected: Boolean = false,
        val rightDisconnected: Boolean = false,
        val caseDisconnected: Boolean = false,
    ) : AacpEvent
    data class EarDetectionReport(val primary: EarPlacement, val secondary: EarPlacement) : AacpEvent
    data class ControlStateChanged(val commandId: Byte, val data1: Byte, val data2: Byte) : AacpEvent
    data class ConversationalSpeechChanged(val speaking: Boolean) : AacpEvent
    data class AudioOwnershipChanged(
        val ownedByThisDevice: Boolean,
        val activeSourceMac: String? = null,
        val sourceType: Int = 0,
    ) : AacpEvent
    data class ConnectedDevicesChanged(
        val activeDeviceCount: Int,
        val deviceMacs: List<String>,
        val peers: List<ConnectedPeer> = deviceMacs.map { ConnectedPeer(it, 1, 0) },
    ) : AacpEvent
    data class PeerStatusChanged(
        val statusCode: Int,
        val peerMac: String? = null,
        val rawPayload: ByteArray = ByteArray(0),
    ) : AacpEvent
    data class HearingAccommodationReceived(
        val phoneEnabled: Boolean,
        val mediaEnabled: Boolean,
        val leftEq: List<Float>,
        val rightEq: List<Float>,
    ) : AacpEvent
    data class KeysReceived(val keys: AirPodsKeys) : AacpEvent
    data class DeviceInfoReceived(val model: String?, val firmware: String?) : AacpEvent
    data class Unknown(val opcode: Int, val raw: ByteArray) : AacpEvent
}

fun isAppleVendorIdValue(raw: String?): Boolean {
    val normalized = raw?.trim()?.uppercase() ?: return false
    return normalized == "0X004C" ||
        normalized == "0X4C" ||
        normalized == "004C" ||
        normalized == "4C" ||
        normalized == "76"
}

fun normalizePeerMac(mac: String): String = mac.trim().uppercase()

fun resolvePeerDisplayName(
    mac: String,
    isLocal: Boolean,
    aliases: Map<String, String>,
): String {
    val normalized = normalizePeerMac(mac)
    val alias = aliases[normalized]?.trim()?.takeIf { it.isNotEmpty() }
        ?: aliases.entries.firstOrNull { it.key.equals(normalized, ignoreCase = true) }?.value?.trim()?.takeIf { it.isNotEmpty() }
    if (alias != null) return alias
    if (isLocal) return "This Phone"
    val suffix = normalized.takeLast(5).ifEmpty { "Peer" }
    return "Connected Device ($suffix)"
}

fun ByteArray.toHexString(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
