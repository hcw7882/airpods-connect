package com.hcw7882.airpodsconnect.protocol

data class BleProximityPacket(
    val modelId: Int,
    val lidOpen: Boolean,
    val lidStateReliable: Boolean,
    val anyInEar: Boolean,
    val leftInEar: Boolean,
    val rightInEar: Boolean,
    val bothInCase: Boolean,
    val atLeastOneBudOutOfCase: Boolean,
    val bothInClosedCase: Boolean,
    val report: BleProximityReport? = null,
) {
    fun matchesTrigger(mode: BleAutoConnectTriggerMode): Boolean = when (mode) {
        BleAutoConnectTriggerMode.OFF -> false
        BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE -> atLeastOneBudOutOfCase
        BleAutoConnectTriggerMode.LID_OPEN -> (lidStateReliable && lidOpen) || atLeastOneBudOutOfCase
    }
}

/**
 * Pure-JVM Apple BLE Continuity Proximity Pairing (Company ID 0x004C, Type 0x07) parser
 * focused on safe wake-state extraction for IRK-verified background Peer-2 auto-connect.
 *
 * Relies safely on IRK RPA match + unencrypted status/lid flags so wrong/missing ENC keys
 * never drop valid wake events. Optional 1% battery decryption is delegated to
 * [BleContinuityParser] for AirPods Pro 2 frames.
 * Zero android.* imports.
 */
object BleProximityParser {
    const val APPLE_COMPANY_ID: Int = 0x004C
    const val PROXIMITY_PAIRING_TYPE: Byte = 0x07

    val AIRPODS_PRO_2_MODEL_IDS: Set<Int> = setOf(0x2014, 0x2024)
    val SUPPORTED_AIRPODS_MODEL_IDS: Set<Int> = setOf(
        0x2002, // AirPods 1
        0x200A, // AirPods Max (Lightning)
        0x200E, // AirPods Pro 1
        0x200F, // AirPods 2
        0x2013, // AirPods 3
        0x2014, // AirPods Pro 2 (Lightning)
        0x2019, // AirPods 4
        0x201B, // AirPods 4 (ANC)
        0x201F, // AirPods Max (USB-C)
        0x2024, // AirPods Pro 2 (USB-C)
    )

    fun parse(
        manufacturerData: ByteArray,
        bleMacAddress: String? = null,
        irk: ByteArray? = null,
        encKey: ByteArray? = null,
        rpaResolver: BleRpaResolver? = null,
    ): BleProximityPacket? {
        val tlvOffset = findProximityPairingTlvOffset(manufacturerData) ?: return null
        if (tlvOffset + 10 > manufacturerData.size) return null

        val modelId = ((manufacturerData[tlvOffset + 3].toInt() and 0xFF) shl 8) or
            (manufacturerData[tlvOffset + 4].toInt() and 0xFF)
        if (modelId !in SUPPORTED_AIRPODS_MODEL_IDS) return null

        val verified = if (irk != null && bleMacAddress != null) {
            val resolver = rpaResolver ?: BleRpaResolver()
            if (!resolver.matches(bleMacAddress, irk)) return null
            true
        } else {
            false
        }

        val statusByte = manufacturerData[tlvOffset + 5].toInt() and 0xFF
        val lidByte = manufacturerData[tlvOffset + 8].toInt() and 0xFF

        val primaryIsLeft = (statusByte and 0x20) != 0
        val bothInCase = (statusByte and 0x04) != 0
        val primaryInCase = (statusByte and 0x40) != 0

        val rawPrimaryInEar = (statusByte and 0x02) != 0
        val rawSecondaryInEar = (statusByte and 0x08) != 0
        val earOrderIsLeftPrimary = primaryIsLeft xor primaryInCase
        val leftInEar = if (earOrderIsLeftPrimary) rawPrimaryInEar else rawSecondaryInEar
        val rightInEar = if (earOrderIsLeftPrimary) rawSecondaryInEar else rawPrimaryInEar
        val anyInEar = leftInEar || rightInEar

        // Lid bit 3 (0x08): 1 = closed, 0 = open. Reliable only when at least one/both buds are in-case.
        val lidStateReliable = primaryInCase || bothInCase
        val lidOpen = if (lidStateReliable) (lidByte and 0x08) == 0 else false
        val atLeastOneBudOutOfCase = anyInEar || !bothInCase
        val bothInClosedCase = bothInCase && lidStateReliable && !lidOpen

        // Compute full battery report (with optional ENC decryption) without ever failing wake parsing.
        // Skip BleContinuityParser's own reversed-only IRK check when we already verified via BleRpaResolver
        // (which also supports canonical IRK byte order).
        val report = if (modelId in AIRPODS_PRO_2_MODEL_IDS) {
            BleContinuityParser.parseAdvertisement(
                manufacturerData = manufacturerData,
                bleMacAddress = null,
                irk = null,
                encKey = encKey,
            )?.copy(verifiedByIrk = verified)
        } else {
            null
        }

        return BleProximityPacket(
            modelId = modelId,
            lidOpen = lidOpen,
            lidStateReliable = lidStateReliable,
            anyInEar = anyInEar,
            leftInEar = leftInEar,
            rightInEar = rightInEar,
            bothInCase = bothInCase,
            atLeastOneBudOutOfCase = atLeastOneBudOutOfCase,
            bothInClosedCase = bothInClosedCase,
            report = report,
        )
    }

    private fun findProximityPairingTlvOffset(data: ByteArray): Int? {
        if (data.size < 10) return null
        if (data[0] == PROXIMITY_PAIRING_TYPE) return 0

        var offset = 0
        while (offset + 2 <= data.size) {
            val type = data[offset]
            val len = data[offset + 1].toInt() and 0xFF
            if (type == PROXIMITY_PAIRING_TYPE && offset + 10 <= data.size) {
                return offset
            }
            if (len == 0) break
            offset += 2 + len
        }
        return null
    }
}
