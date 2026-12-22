package com.hcw7882.airpodsconnect.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Raw ATT PDU helpers (L2CAP PSM 0x001f) and IEEE-754 float codecs for
 * Apple-gated Hearing Aid, Customized Transparency, and Conversation Boost.
 */
object HearingAidCodec {
    const val ATT_OP_READ_REQ: Byte = 0x0A
    const val ATT_OP_READ_RSP: Byte = 0x0B
    const val ATT_OP_WRITE_REQ: Byte = 0x12
    const val ATT_OP_WRITE_RSP: Byte = 0x13
    const val ATT_OP_WRITE_CMD: Byte = 0x52

    val AUDIOGRAM_FREQUENCIES_HZ: IntArray = intArrayOf(250, 500, 1000, 2000, 3000, 4000, 6000, 8000)

    const val HEARING_AID_ATT_VALUE_SIZE: Int = 104
    const val HEARING_AID_ATT_PDU_SIZE: Int = 107
    const val HEARING_ACCOMMODATION_PACKET_SIZE: Int = 140

    fun buildAttReadRequest(handle: Int): ByteArray = byteArrayOf(
        ATT_OP_READ_REQ,
        (handle and 0xFF).toByte(),
        ((handle ushr 8) and 0xFF).toByte(),
    )

    fun buildAttWriteRequest(handle: Int, value: ByteArray): ByteArray =
        buildAttWritePdu(ATT_OP_WRITE_REQ, handle, value)

    fun buildAttWriteCommand(handle: Int, value: ByteArray): ByteArray =
        buildAttWritePdu(ATT_OP_WRITE_CMD, handle, value)

    private fun buildAttWritePdu(opcode: Byte, handle: Int, value: ByteArray): ByteArray {
        val out = ByteArray(3 + value.size)
        out[0] = opcode
        out[1] = (handle and 0xFF).toByte()
        out[2] = ((handle ushr 8) and 0xFF).toByte()
        value.copyInto(out, destinationOffset = 3)
        return out
    }

    /** Conversation Boost IEEE-754 float: 1.0f = 00 00 80 3F (on), 0.0f = 00 00 00 00 (off). */
    fun encodeConversationBoostFloat(enabled: Boolean): ByteArray =
        encodeLeFloat(if (enabled) 1.0f else 0.0f)

    fun encodeLeFloat(value: Float): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array()

    fun decodeLeFloat(bytes: ByteArray, offset: Int = 0): Float {
        require(bytes.size >= offset + 4) { "Need 4 bytes to decode IEEE-754 float" }
        return ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).float
    }

    /**
     * Normalizes an arbitrary audiogram map (Hz -> dB HL) into the 8 canonical AirPods bands:
     * 250, 500, 1000, 2000, 3000, 4000, 6000, 8000 Hz.
     * Ignores 125 Hz and 750 Hz; linearly interpolates missing interior bands using neighboring
     * canonical samples (e.g., missing 3000 Hz = avg(2000, 4000)).
     */
    fun normalizeAudiogram8Bands(samplesByHz: Map<Int, Float>): List<Float> {
        val known = Array<Float?>(AUDIOGRAM_FREQUENCIES_HZ.size) { idx ->
            samplesByHz[AUDIOGRAM_FREQUENCIES_HZ[idx]]
        }
        if (known.all { it == null }) return List(8) { 0f }

        val result = FloatArray(AUDIOGRAM_FREQUENCIES_HZ.size)
        for (i in known.indices) {
            val direct = known[i]
            if (direct != null) {
                result[i] = direct
                continue
            }
            val prevIdx = (i - 1 downTo 0).firstOrNull { known[it] != null }
            val nextIdx = (i + 1 until known.size).firstOrNull { known[it] != null }
            result[i] = when {
                prevIdx != null && nextIdx != null -> {
                    val v0 = known[prevIdx]!!
                    val v1 = known[nextIdx]!!
                    val ratio = (i - prevIdx).toFloat() / (nextIdx - prevIdx).toFloat()
                    v0 + (v1 - v0) * ratio
                }
                prevIdx != null -> known[prevIdx]!!
                nextIdx != null -> known[nextIdx]!!
                else -> 0f
            }
        }
        return result.toList()
    }

    /**
     * Encodes the 104-byte Hearing Aid ATT value written to handle 0x002A:
     *   02 02 64 00
     *   [L 8-band dB HL floats] [L amp, tone, convBoost, ANR]
     *   [R 8-band dB HL floats] [R amp, tone, convBoost, ANR]
     *   [ownVoiceAmplification float (default 0.5f = 00 00 00 3F)]
     */
    fun encodeHearingAidAttValue(config: HearingAidConfig): ByteArray {
        val left = padTo8(config.leftAudiogramDb)
        val right = padTo8(config.rightAudiogramDb)
        val convFloat = if (config.conversationBoost) 1.0f else 0.0f
        val buf = ByteBuffer.allocate(HEARING_AID_ATT_VALUE_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x02)
        buf.put(0x02)
        buf.put(0x64)
        buf.put(0x00)
        for (v in left) buf.putFloat(v)
        buf.putFloat(config.leftAmplification)
        buf.putFloat(config.tone)
        buf.putFloat(convFloat)
        buf.putFloat(config.ambientNoiseReduction)
        for (v in right) buf.putFloat(v)
        buf.putFloat(config.rightAmplification)
        buf.putFloat(config.tone)
        buf.putFloat(convFloat)
        buf.putFloat(config.ambientNoiseReduction)
        buf.putFloat(config.ownVoiceAmplification)
        return buf.array()
    }

    /** Full 107-byte ATT WRITE_CMD PDU for handle 0x002A (52 2A 00 + 104B value). */
    fun encodeHearingAidPacket107(config: HearingAidConfig): ByteArray =
        buildAttWriteCommand(AttHandle.HEARING_AID.handle, encodeHearingAidAttValue(config))

    /** Accepts either the 107-byte ATT PDU (52 2A 00 ...) or raw 100/104-byte ATT value. */
    fun decodeHearingAidPacket(bytes: ByteArray): HearingAidConfig? {
        val payloadOffset = when {
            bytes.size == HEARING_AID_ATT_PDU_SIZE && bytes[1] == 0x2A.toByte() && bytes[2] == 0x00.toByte() -> 3
            bytes.size >= HEARING_AID_ATT_VALUE_SIZE -> 0
            bytes.size == 100 -> 0
            else -> return null
        }
        val len = bytes.size - payloadOffset
        if (len < 100) return null
        val buf = ByteBuffer.wrap(bytes, payloadOffset, len).order(ByteOrder.LITTLE_ENDIAN)
        // Skip 4-byte header (02 02 64/60 00)
        buf.get(); buf.get(); buf.get(); buf.get()

        val leftEq = List(8) { buf.float }
        val leftAmp = buf.float
        val leftTone = buf.float
        val leftConv = buf.float
        val leftAnr = buf.float

        val rightEq = List(8) { buf.float }
        val rightAmp = buf.float
        val rightTone = buf.float
        val rightConv = buf.float
        val rightAnr = buf.float

        val ownVoice = if (buf.remaining() >= 4) buf.float else 0.5f

        val netAmp = (leftAmp + rightAmp) * 0.5f
        val balance = rightAmp - leftAmp
        val avgTone = (leftTone + rightTone) * 0.5f
        val avgAnr = (leftAnr + rightAnr) * 0.5f
        val convBoost = leftConv > 0.5f || rightConv > 0.5f

        return HearingAidConfig(
            leftAudiogramDb = leftEq,
            rightAudiogramDb = rightEq,
            amplification = netAmp,
            balance = balance,
            tone = avgTone,
            conversationBoost = convBoost,
            ambientNoiseReduction = avgAnr,
            ownVoiceAmplification = ownVoice,
        )
    }

    /**
     * Encodes the 140-byte AACP opcode 0x0053 Headphone / Hearing Accommodation packet:
     *   04 00 04 00 53 00 84 00 02 <modeFlag> <phone:01/02> <media:01/02>
     *   [left 8 floats] [left 8 floats] [right 8 floats] [right 8 floats]
     */
    fun encodeHearingAccommodationPacket140(
        phoneEnabled: Boolean,
        mediaEnabled: Boolean,
        leftEq: List<Float> = List(8) { 0f },
        rightEq: List<Float> = leftEq,
        modeFlag: Byte = 0x02,
    ): ByteArray {
        val left = padTo8(leftEq)
        val right = padTo8(rightEq)
        val buf = ByteBuffer.allocate(HEARING_ACCOMMODATION_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x53, 0x00, 0x84.toByte(), 0x00, 0x02, modeFlag))
        buf.put(if (phoneEnabled) 0x01 else 0x02)
        buf.put(if (mediaEnabled) 0x01 else 0x02)
        repeat(2) { for (v in left) buf.putFloat(v) }
        repeat(2) { for (v in right) buf.putFloat(v) }
        return buf.array()
    }

    fun decodeHearingAccommodationPacket140(frame: ByteArray): AacpEvent.HearingAccommodationReceived? {
        if (frame.size < HEARING_ACCOMMODATION_PACKET_SIZE) return null
        val opcode = (frame[4].toInt() and 0xFF) or ((frame[5].toInt() and 0xFF) shl 8)
        if (opcode != AacpCodec.OPCODE_HEARING_ACCOMMODATION) return null
        val bodyLen = (frame[6].toInt() and 0xFF) or ((frame[7].toInt() and 0xFF) shl 8)
        if (bodyLen != 0x0084) return null

        val phoneEnabled = frame[10] == 0x01.toByte()
        val mediaEnabled = frame[11] == 0x01.toByte()
        val buf = ByteBuffer.wrap(frame, 12, 128).order(ByteOrder.LITTLE_ENDIAN)
        val leftEq = List(8) { buf.float }
        // Skip duplicate left block (8 floats)
        repeat(8) { buf.float }
        val rightEq = List(8) { buf.float }
        return AacpEvent.HearingAccommodationReceived(
            phoneEnabled = phoneEnabled,
            mediaEnabled = mediaEnabled,
            leftEq = leftEq,
            rightEq = rightEq,
        )
    }

    /**
     * Encodes the ATT 0x0018 Customized Transparency value (100 bytes, or 104 bytes when
     * ownVoiceAmplification is included):
     *   [enabled:float]
     *   [L 8-band EQ] [L amp, tone, convBoost, ANR]
     *   [R 8-band EQ] [R amp, tone, convBoost, ANR]
     *   [optional ownVoiceAmplification:float]
     */
    fun encodeTransparencyAttValue(cfg: TransparencyCustomization): ByteArray {
        val left = padTo8(cfg.leftEq)
        val right = padTo8(cfg.rightEq)
        val size = if (cfg.ownVoiceAmplification != null) 104 else 100
        val buf = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putFloat(if (cfg.enabled) 1.0f else 0.0f)
        for (v in left) buf.putFloat(v)
        buf.putFloat(cfg.leftAmplification)
        buf.putFloat(cfg.leftTone)
        buf.putFloat(if (cfg.leftConversationBoost) 1.0f else 0.0f)
        buf.putFloat(cfg.leftAmbientNoiseReduction)
        for (v in right) buf.putFloat(v)
        buf.putFloat(cfg.rightAmplification)
        buf.putFloat(cfg.rightTone)
        buf.putFloat(if (cfg.rightConversationBoost) 1.0f else 0.0f)
        buf.putFloat(cfg.rightAmbientNoiseReduction)
        cfg.ownVoiceAmplification?.let { buf.putFloat(it) }
        return buf.array()
    }

    /** Accepts raw 100/104-byte ATT value or 103/107-byte ATT PDU for handle 0x0018. */
    fun decodeTransparencyAttValue(bytes: ByteArray): TransparencyCustomization? {
        val offset = when {
            (bytes.size == 103 || bytes.size == 107) && bytes[1] == 0x18.toByte() && bytes[2] == 0x00.toByte() -> 3
            bytes.size >= 100 -> 0
            else -> return null
        }
        val len = bytes.size - offset
        if (len < 100) return null
        val buf = ByteBuffer.wrap(bytes, offset, len).order(ByteOrder.LITTLE_ENDIAN)
        val enabled = buf.float > 0.5f
        val leftEq = List(8) { buf.float }
        val leftAmp = buf.float
        val leftTone = buf.float
        val leftConv = buf.float > 0.5f
        val leftAnr = buf.float
        val rightEq = List(8) { buf.float }
        val rightAmp = buf.float
        val rightTone = buf.float
        val rightConv = buf.float > 0.5f
        val rightAnr = buf.float
        val ownVoice = if (buf.remaining() >= 4) buf.float else null
        return TransparencyCustomization(
            enabled = enabled,
            leftEq = leftEq,
            rightEq = rightEq,
            leftAmplification = leftAmp,
            rightAmplification = rightAmp,
            leftTone = leftTone,
            rightTone = rightTone,
            leftConversationBoost = leftConv,
            rightConversationBoost = rightConv,
            leftAmbientNoiseReduction = leftAnr,
            rightAmbientNoiseReduction = rightAnr,
            ownVoiceAmplification = ownVoice,
        )
    }

    /** ATT 0x001B Loud Sound Reduction value: 0x01 (on) / 0x00 (off). */
    fun encodeLoudSoundReductionAttValue(enabled: Boolean): ByteArray =
        byteArrayOf(if (enabled) 0x01 else 0x00)

    fun decodeLoudSoundReductionAttValue(bytes: ByteArray): Boolean? = when (bytes.firstOrNull()) {
        0x01.toByte() -> true
        0x00.toByte() -> false
        else -> null
    }

    private fun padTo8(values: List<Float>): List<Float> =
        if (values.size >= 8) values.take(8) else values + List(8 - values.size) { 0f }
}
