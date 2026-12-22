package com.hcw7882.airpodsconnect.protocol

import kotlin.math.abs

data class BleProximityReport(
    val modelId: Int,
    val battery: BatteryState,
    val lidOpen: Boolean,
    val verifiedByIrk: Boolean,
    val preciseBattery: Boolean = false,
    val lidStateReliable: Boolean = true,
    val leftInEar: Boolean = false,
    val rightInEar: Boolean = false,
    val leftInCase: Boolean = false,
    val rightInCase: Boolean = false,
)

/**
 * Passive Apple BLE Continuity Proximity Pairing (0x07) parser for AirPods Pro 2
 * (Lightning 0x2014 / USB-C 0x2024) with:
 * - Multi-TLV Continuity frame scanning
 * - IRK RPA ownership verification
 * - Corrected status bit 5 (primary-is-left), in-ear/in-case flags, and lid bit 3 reliability guard
 * - AES-128-ECB ENC-key decryption of bytes 11..26 for 1% battery precision (with safe fallback)
 */
object BleContinuityParser {
    const val APPLE_COMPANY_ID: Int = 0x004C
    const val PROXIMITY_PAIRING_TYPE: Byte = 0x07
    val AIRPODS_PRO_2_IDS = setOf(0x2014, 0x2024)

    fun parseAdvertisement(
        manufacturerData: ByteArray,
        bleMacAddress: String? = null,
        irk: ByteArray? = null,
        encKey: ByteArray? = null,
    ): BleProximityReport? {
        val tlvOffset = findProximityPairingTlvOffset(manufacturerData) ?: return null
        if (tlvOffset + 10 > manufacturerData.size) return null

        val modelId = ((manufacturerData[tlvOffset + 3].toInt() and 0xFF) shl 8) or
            (manufacturerData[tlvOffset + 4].toInt() and 0xFF)
        if (modelId !in AIRPODS_PRO_2_IDS) return null

        val verified = if (irk != null && bleMacAddress != null) {
            val ok = BleCrypto.verifyRpa(bleMacAddress, irk)
            if (!ok) return null // Reject nearby strangers' AirPods immediately when IRK is known
            true
        } else {
            false
        }

        val statusByte = manufacturerData[tlvOffset + 5].toInt() and 0xFF
        // Status bit 5 (0x20): 1 => primary (broadcasting) pod is Left; 0 => primary is Right (flipped)
        val primaryIsLeft = (statusByte and 0x20) != 0
        val bothInCase = (statusByte and 0x04) != 0
        val oneInCase = (statusByte and 0x10) != 0
        val primaryInCase = (statusByte and 0x40) != 0

        // Status bit 1 = primary in-ear, bit 3 = secondary in-ear
        // Apple applies an extra inversion on ear-presence ordering when the broadcasting pod is in-case
        val rawPrimaryInEar = (statusByte and 0x02) != 0
        val rawSecondaryInEar = (statusByte and 0x08) != 0
        val earOrderIsLeftPrimary = primaryIsLeft xor primaryInCase
        val leftInEar = if (earOrderIsLeftPrimary) rawPrimaryInEar else rawSecondaryInEar
        val rightInEar = if (earOrderIsLeftPrimary) rawSecondaryInEar else rawPrimaryInEar

        val leftInCase = when {
            bothInCase -> true
            primaryIsLeft -> primaryInCase
            else -> oneInCase && !primaryInCase
        }
        val rightInCase = when {
            bothInCase -> true
            !primaryIsLeft -> primaryInCase
            else -> oneInCase && !primaryInCase
        }

        // Cleartext battery nibbles: offset 6 low nibble = primary pod, high nibble = secondary pod
        val podsByte = manufacturerData[tlvOffset + 6].toInt() and 0xFF
        val caseAndChargeByte = manufacturerData[tlvOffset + 7].toInt() and 0xFF
        val lidByte = manufacturerData[tlvOffset + 8].toInt() and 0xFF

        val rawPrimaryNibble = podsByte and 0x0F
        val rawSecondaryNibble = (podsByte ushr 4) and 0x0F
        val rawCaseNibble = caseAndChargeByte and 0x0F

        val chargeFlags = (caseAndChargeByte ushr 4) and 0x0F
        val primaryChgClear = (chargeFlags and 0x01) != 0
        val secondaryChgClear = (chargeFlags and 0x02) != 0
        val caseChgClear = (chargeFlags and 0x04) != 0

        val cleartextLeft = nibbleToPercent(if (primaryIsLeft) rawPrimaryNibble else rawSecondaryNibble)
        val cleartextRight = nibbleToPercent(if (primaryIsLeft) rawSecondaryNibble else rawPrimaryNibble)
        val cleartextCase = nibbleToPercent(rawCaseNibble)

        val cleartextBattery = BatteryState(
            leftPercent = cleartextLeft,
            rightPercent = cleartextRight,
            casePercent = cleartextCase,
            leftCharging = if (primaryIsLeft) primaryChgClear else secondaryChgClear,
            rightCharging = if (primaryIsLeft) secondaryChgClear else primaryChgClear,
            caseCharging = caseChgClear,
        )

        // Lid bit 3 (0x08): 1 = lid closed, 0 = lid open.
        // Only trustworthy when at least the broadcasting pod or both pods are inside the case.
        val lidStateReliable = primaryInCase || bothInCase
        val lidOpen = if (lidStateReliable) (lidByte and 0x08) == 0 else false

        // Attempt 1% precision decryption of the 16-byte encrypted tail (offsets 11..26)
        var finalBattery = cleartextBattery
        var precise = false
        if (encKey != null && tlvOffset + 27 <= manufacturerData.size) {
            val tail16 = manufacturerData.copyOfRange(tlvOffset + 11, tlvOffset + 27)
            val decrypted = decodeEncryptedBattery(
                encrypted16 = tail16,
                encKey = encKey,
                primaryIsLeft = primaryIsLeft,
                cleartext = cleartextBattery,
            )
            if (decrypted != null) {
                finalBattery = decrypted
                precise = true
            }
        }

        return BleProximityReport(
            modelId = modelId,
            battery = finalBattery,
            lidOpen = lidOpen,
            verifiedByIrk = verified,
            preciseBattery = precise,
            lidStateReliable = lidStateReliable,
            leftInEar = leftInEar,
            rightInEar = rightInEar,
            leftInCase = leftInCase,
            rightInCase = rightInCase,
        )
    }

    /**
     * Scans Apple Continuity `[type][length][value...]` TLV entries to locate Proximity Pairing (`0x07`).
     * Supports both full 27-byte advertisements (type=0x07, len=0x19) and truncated 10-byte cleartext fixtures.
     */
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

    private fun decodeEncryptedBattery(
        encrypted16: ByteArray,
        encKey: ByteArray,
        primaryIsLeft: Boolean,
        cleartext: BatteryState,
    ): BatteryState? {
        val plain = BleCrypto.decryptProximityPayload(encrypted16, encKey) ?: return null
        // Decrypted layout: plain[1] = primary pod, plain[2] = secondary pod, plain[3] = case.
        // Bit 7 (0x80) = charging, bits 0..6 (0x7F) = 0..100% or 0x7F (disconnected/absent).
        val p1 = decodeEncBatteryByte(plain[1]) ?: return null
        val p2 = decodeEncBatteryByte(plain[2]) ?: return null
        val pCase = decodeEncBatteryByte(plain[3]) ?: return null

        val leftPct = if (primaryIsLeft) p1.percent else p2.percent
        val rightPct = if (primaryIsLeft) p2.percent else p1.percent
        val leftChg = if (primaryIsLeft) p1.charging else p2.charging
        val rightChg = if (primaryIsLeft) p2.charging else p1.charging

        // Sanity-check decrypted values against cleartext 10% nibbles to reject wrong/stale keys cleanly
        if (!matchesCleartext(leftPct, cleartext.leftPercent)) return null
        if (!matchesCleartext(rightPct, cleartext.rightPercent)) return null
        if (!matchesCleartext(pCase.percent, cleartext.casePercent)) return null

        // Require at least one valid component percentage to mark as decrypted
        if (leftPct == null && rightPct == null && pCase.percent == null) return null

        return BatteryState(
            leftPercent = leftPct ?: cleartext.leftPercent,
            rightPercent = rightPct ?: cleartext.rightPercent,
            casePercent = pCase.percent ?: cleartext.casePercent,
            leftCharging = if (leftPct != null) leftChg else cleartext.leftCharging,
            rightCharging = if (rightPct != null) rightChg else cleartext.rightCharging,
            caseCharging = if (pCase.percent != null) pCase.charging else cleartext.caseCharging,
        )
    }

    private data class DecodedEncComponent(val percent: Int?, val charging: Boolean)

    private fun decodeEncBatteryByte(raw: Byte): DecodedEncComponent? {
        val u = raw.toInt() and 0xFF
        val level = u and 0x7F
        val charging = (u and 0x80) != 0
        return when {
            level in 0..100 -> DecodedEncComponent(level, charging)
            level == 0x7F -> DecodedEncComponent(null, false)
            else -> null // Out of spec (101..126) indicates wrong key or corrupted payload
        }
    }

    private fun matchesCleartext(precise: Int?, cleartextRounded: Int?): Boolean {
        if (precise == null || cleartextRounded == null) return true
        // Apple rounds 1% levels to nearest/floor 10% nibble; allow +/-12% margin
        return abs(precise - cleartextRounded) <= 12
    }

    private fun nibbleToPercent(nibble: Int): Int? =
        if (nibble in 0..10) (nibble * 10).coerceAtMost(100) else null
}
