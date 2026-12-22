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

    fun buildAttReadRequest(handle: Int): ByteArray = byteArrayOf(
        ATT_OP_READ_REQ,
        (handle and 0xFF).toByte(),
        ((handle ushr 8) and 0xFF).toByte(),
    )

    fun buildAttWriteRequest(handle: Int, value: ByteArray): ByteArray {
        val out = ByteArray(3 + value.size)
        out[0] = ATT_OP_WRITE_REQ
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
}
