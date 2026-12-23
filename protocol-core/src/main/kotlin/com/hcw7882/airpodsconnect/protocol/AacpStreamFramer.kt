package com.hcw7882.airpodsconnect.protocol

/**
 * Splits coalesced or fragmented L2CAP byte streams into discrete AACP frames.
 * Recognizes both standard AACP headers [04 00 04 00] and handshake headers [00 00 04 00].
 *
 * Uses a non-recursive drain loop and computes exact expected lengths for fixed and
 * variable-length opcodes (0x0004, 0x0006, 0x0009, 0x0031, 0x004B) so fragmented reads
 * are never prematurely flushed.
 */
class AacpStreamFramer(private val maxBufferSize: Int = 8192) {
    private val buffer = ArrayList<Byte>(512)

    private sealed interface ExpectedLength {
        data class Exact(val bytes: Int) : ExpectedLength
        data object NeedMoreBytes : ExpectedLength
        data object UnknownOpaque : ExpectedLength
    }

    fun feed(chunk: ByteArray, length: Int = chunk.size): List<ByteArray> {
        if (length > 0) {
            val safeLen = length.coerceAtMost(chunk.size)
            for (i in 0 until safeLen) {
                buffer.add(chunk[i])
            }
            if (buffer.size > maxBufferSize) {
                val trim = buffer.size - maxBufferSize
                buffer.subList(0, trim).clear()
            }
        }
        return drainFrames()
    }

    fun reset() {
        buffer.clear()
    }

    private fun drainFrames(): List<ByteArray> {
        val frames = mutableListOf<ByteArray>()
        while (buffer.size >= 4) {
            val headerOffsets = findHeaderOffsets()
            if (headerOffsets.isEmpty()) {
                // Keep up to the last 3 bytes in case an AACP header is split across chunk boundaries
                if (buffer.size > 3) {
                    buffer.subList(0, buffer.size - 3).clear()
                }
                break
            }

            // Discard any leading garbage bytes before the first valid AACP header without recursing
            val first = headerOffsets.first()
            if (first > 0) {
                buffer.subList(0, first).clear()
                continue
            }

            // If a second header already exists in the buffer, the frame up to that header is bounded.
            // However, for opcodes with a known exact length, validate we have the full frame in case
            // a payload happens to contain 04 00 04 00 bytes.
            if (headerOffsets.size >= 2) {
                val nextHeader = headerOffsets[1]
                when (val expected = computeExpectedLength(buffer)) {
                    is ExpectedLength.Exact -> {
                        if (buffer.size < expected.bytes) break
                        frames.add(sliceBuffer(0, expected.bytes))
                        buffer.subList(0, expected.bytes).clear()
                    }
                    ExpectedLength.NeedMoreBytes -> break
                    ExpectedLength.UnknownOpaque -> {
                        frames.add(sliceBuffer(0, nextHeader))
                        buffer.subList(0, nextHeader).clear()
                    }
                }
                continue
            }

            // Single header at offset 0: check whether the trailing frame is complete
            if (buffer.size < 6) break
            when (val expected = computeExpectedLength(buffer)) {
                is ExpectedLength.Exact -> {
                    if (buffer.size >= expected.bytes) {
                        frames.add(sliceBuffer(0, expected.bytes))
                        buffer.subList(0, expected.bytes).clear()
                    } else {
                        break
                    }
                }
                ExpectedLength.NeedMoreBytes -> break
                ExpectedLength.UnknownOpaque -> {
                    // Opaque variable opcode (e.g., 0x001D DeviceInfo) delivered as a single L2CAP SDU
                    frames.add(sliceBuffer(0, buffer.size))
                    buffer.clear()
                }
            }
        }
        return frames
    }

    private fun findHeaderOffsets(): List<Int> {
        val offsets = mutableListOf<Int>()
        var i = 0
        while (i + 3 < buffer.size) {
            val b0 = buffer[i]
            val b1 = buffer[i + 1]
            val b2 = buffer[i + 2]
            val b3 = buffer[i + 3]
            val isStandard = b0 == 0x04.toByte() && b1 == 0x00.toByte() && b2 == 0x04.toByte() && b3 == 0x00.toByte()
            val isHandshake = b0 == 0x00.toByte() && b1 == 0x00.toByte() && b2 == 0x04.toByte() && b3 == 0x00.toByte()
            if (isStandard || isHandshake) {
                offsets.add(i)
                i += 4
            } else {
                i++
            }
        }
        return offsets
    }

    private fun computeExpectedLength(buf: List<Byte>): ExpectedLength {
        if (buf.size < 6) return ExpectedLength.NeedMoreBytes
        val opcode = (buf[4].toInt() and 0xFF) or ((buf[5].toInt() and 0xFF) shl 8)
        return when (opcode) {
            AacpCodec.OPCODE_EAR_DETECTION -> ExpectedLength.Exact(8)
            AacpCodec.OPCODE_CONTROL -> ExpectedLength.Exact(11)
            AacpCodec.OPCODE_AUDIO_SOURCE_RESP -> ExpectedLength.Exact(13)
            AacpCodec.OPCODE_CONVERSATION_SPEECH -> ExpectedLength.Exact(10)
            AacpCodec.OPCODE_BATTERY -> {
                if (buf.size < 7) return ExpectedLength.NeedMoreBytes
                val count = buf[6].toInt() and 0xFF
                ExpectedLength.Exact(7 + 5 * count)
            }
            AacpCodec.OPCODE_CONNECTED_DEVICES -> {
                if (buf.size < 9) return ExpectedLength.NeedMoreBytes
                val b6 = buf[6].toInt() and 0xFF
                val b7 = buf[7].toInt() and 0xFF
                val b8 = buf[8].toInt() and 0xFF
                when {
                    // Live AirPods Pro 2 3-byte header: [01 00 <count>] + 8 * count
                    b6 == 0x01 && b7 == 0x00 && b8 in 0..8 -> ExpectedLength.Exact(9 + 8 * b8)
                    // 2-byte header: [00 <count>] + 8 * count
                    b6 == 0x00 && b7 in 0..8 -> ExpectedLength.Exact(8 + 8 * b7)
                    else -> ExpectedLength.UnknownOpaque
                }
            }
            AacpCodec.OPCODE_MAGIC_KEYS_RESP -> computeMagicKeysLength(buf)
            AacpCodec.OPCODE_HEARING_ACCOMMODATION -> {
                if (buf.size < 8) return ExpectedLength.NeedMoreBytes
                val bodyLen = (buf[6].toInt() and 0xFF) or ((buf[7].toInt() and 0xFF) shl 8)
                if (bodyLen in 4..1024) ExpectedLength.Exact(8 + bodyLen) else ExpectedLength.UnknownOpaque
            }
            else -> ExpectedLength.UnknownOpaque
        }
    }

    /**
     * Computes exact byte length for opcode 0x0031 Magic Cloud Keys response:
     *   04 00 04 00 31 00 <count:1B> [<type:u16LE> <len:u16LE> <len bytes>]...
     */
    private fun computeMagicKeysLength(buf: List<Byte>): ExpectedLength {
        if (buf.size < 7) return ExpectedLength.NeedMoreBytes
        val count = buf[6].toInt() and 0xFF
        if (count == 0 || count > 8) return ExpectedLength.UnknownOpaque

        var offset = 7
        repeat(count) {
            if (offset + 4 > buf.size) return ExpectedLength.NeedMoreBytes
            val tlvLen = (buf[offset + 2].toInt() and 0xFF) or ((buf[offset + 3].toInt() and 0xFF) shl 8)
            if (tlvLen <= 0 || tlvLen > 256) return ExpectedLength.UnknownOpaque
            offset += 4 + tlvLen
        }
        return ExpectedLength.Exact(offset)
    }

    private fun sliceBuffer(start: Int, end: Int): ByteArray {
        val out = ByteArray(end - start)
        for (i in start until end) {
            out[i - start] = buffer[i]
        }
        return out
    }
}
