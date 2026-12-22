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
)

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
    val lidOpen: Boolean = false,
    val speechDetected: Boolean = false,
    val multipointState: MultipointState = MultipointState.SINGLE_DEVICE,
    val connectedPeerCount: Int = 0,
    val activeAudioOwnerMac: String? = null,
    val handoffStatus: String? = null,
    val clickHoldNotice: String? = null,
    val lastError: String? = null,
) {
    val isAacpConnected: Boolean get() = connectionSource == ConnectionSource.AACP_ACTIVE
}

sealed interface AacpEvent {
    data class BatteryReport(val battery: BatteryState) : AacpEvent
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
    ) : AacpEvent
    data class KeysReceived(val keys: AirPodsKeys) : AacpEvent
    data class DeviceInfoReceived(val model: String?, val firmware: String?) : AacpEvent
    data class Unknown(val opcode: Int, val raw: ByteArray) : AacpEvent
}

fun ByteArray.toHexString(): String = joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
