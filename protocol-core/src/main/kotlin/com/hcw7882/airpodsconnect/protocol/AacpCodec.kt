package com.hcw7882.airpodsconnect.protocol

/**
 * Clean-room pure-JVM Apple Accessory Communication Protocol (AACP) codec for AirPods Pro 2.
 *
 * Zero android.* imports. Covers:
 * - Handshake v8 (firmware 9A348+) & legacy v2 + SET_FEATURE_FLAGS (0x004D)
 * - Notification subscription mask (FF FF FE FF)
 * - Magic Cloud Keys query (0x0030) & count-prefixed TLV response (0x0031)
 * - Full AirPods Pro 2 control commands (0x0009) & Rename (0x001A)
 * - Battery (0x0004), Ear Detection (0x0006), Device Info (0x001D), Conversational Speech (0x004B)
 */
object AacpCodec {
    const val PSM_AACP: Int = 0x1001
    const val PSM_ATT: Int = 0x001F

    // Top-level AACP opcodes (little-endian u16 at frame[4..5])
    const val OPCODE_HANDSHAKE: Int = 0x0001
    const val OPCODE_BATTERY: Int = 0x0004
    const val OPCODE_EAR_DETECTION: Int = 0x0006
    const val OPCODE_CONTROL: Int = 0x0009
    const val OPCODE_PEER_STATUS: Int = 0x000C
    const val OPCODE_AUDIO_SOURCE_REQ: Int = 0x000D
    const val OPCODE_AUDIO_SOURCE_RESP: Int = 0x000E
    const val OPCODE_ENABLE_NOTIFICATIONS: Int = 0x000F
    const val OPCODE_RENAME: Int = 0x001A
    const val OPCODE_DEVICE_INFO: Int = 0x001D
    const val OPCODE_CONNECTED_DEVICES_REQ: Int = 0x002D
    const val OPCODE_CONNECTED_DEVICES: Int = 0x002E
    const val OPCODE_MAGIC_KEYS_REQ: Int = 0x0030
    const val OPCODE_MAGIC_KEYS_RESP: Int = 0x0031
    const val OPCODE_AUDIO_ROUTING_33: Int = 0x0033
    const val OPCODE_AUDIO_ROUTING_34: Int = 0x0034
    const val OPCODE_CONVERSATION_SPEECH: Int = 0x004B
    const val OPCODE_SET_FEATURE_FLAGS: Int = 0x004D
    const val OPCODE_HEARING_ACCOMMODATION: Int = 0x0053

    // Control command IDs (opcode 0x0009)
    const val CMD_MIC_MODE: Byte = 0x01
    const val CMD_AUDIO_ROUTING_04: Byte = 0x04
    const val CMD_OWNS_CONNECTION: Byte = 0x06
    const val CMD_EAR_DETECTION: Byte = 0x0A
    const val CMD_LISTENING_MODE: Byte = 0x0D
    const val CMD_AUDIO_ROUTING_14: Byte = 0x14
    const val CMD_CLICK_HOLD_MODE: Byte = 0x16
    const val CMD_PRESS_SPEED: Byte = 0x17
    const val CMD_HOLD_DURATION: Byte = 0x18
    const val CMD_LISTENING_MODE_CYCLE_MASK: Byte = 0x1A
    const val CMD_ONE_BUD_ANC: Byte = 0x1B
    const val CMD_CHIME_VOLUME: Byte = 0x1F
    const val CMD_CONNECT_AUTO: Byte = 0x20
    const val CMD_VOLUME_SWIPE_SPEED: Byte = 0x23
    const val CMD_CALL_CONTROLS: Byte = 0x24
    const val CMD_VOLUME_SWIPE: Byte = 0x25
    const val CMD_ADAPTIVE_VOLUME: Byte = 0x26
    const val CMD_CONVERSATION_DETECT: Byte = 0x28
    const val CMD_HEARING_AID: Byte = 0x2C
    const val CMD_AUTO_ANC_STRENGTH: Byte = 0x2E
    const val CMD_HPS_GAIN_SWIPE: Byte = 0x2F
    const val CMD_CASE_SOUNDS: Byte = 0x31
    const val CMD_HEARING_ASSIST: Byte = 0x33
    const val CMD_ALLOW_OFF_OPTION: Byte = 0x34
    const val CMD_SLEEP_DETECTION: Byte = 0x35

    /** Legacy AACP v2 handshake (pre-9A348 firmware). */
    val HANDSHAKE_V2_PACKET: ByteArray = byteArrayOf(
        0x00, 0x00, 0x04, 0x00, 0x01, 0x00, 0x02, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    )

    /** Updated AACP v8 handshake introduced for AirPods Pro 2 firmware 9A348+ (late 2026). */
    val HANDSHAKE_V8_PACKET: ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00, 0x01, 0x00, 0x08, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    )

    /** Host capabilities bitmask (0x004D) required by pre-9A348 firmware for CA during playback & Adaptive Transparency. */
    val SET_FEATURE_FLAGS_PACKET: ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00, 0x4D, 0x00,
        0xFF.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    )

    /** Full notification subscription mask (FF FF FF FF). */
    val ENABLE_NOTIFICATIONS_PACKET: ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00, 0x0F, 0x00,
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
    )

    /** Direct Magic Cloud Key query (opcode 0x0030) valid immediately post-handshake. */
    val MAGIC_KEY_QUERY_PACKET: ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00, 0x30, 0x00, 0x05, 0x00,
    )

    /** Fixed 11-byte AACP control command (opcode 0x0009). */
    fun encodeControlCommand(cmdId: Byte, data1: Byte, data2: Byte = 0x00): ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00,
        0x09, 0x00,
        cmdId, data1, data2, 0x00, 0x00,
    )

    fun encodeListeningMode(mode: ListeningMode): ByteArray =
        encodeControlCommand(CMD_LISTENING_MODE, mode.wireValue)

    fun encodeAllowOffOption(enabled: Boolean): ByteArray =
        encodeControlCommand(CMD_ALLOW_OFF_OPTION, if (enabled) 0x01 else 0x02)

    fun encodeToggle(cmdId: Byte, enabled: Boolean): ByteArray =
        encodeControlCommand(cmdId, if (enabled) 0x01 else 0x02)

    fun encodeMicSelection(mic: MicSelection): ByteArray =
        encodeControlCommand(CMD_MIC_MODE, mic.wireValue)

    fun encodeListeningModeCycleMask(mask: Int): ByteArray =
        encodeControlCommand(CMD_LISTENING_MODE_CYCLE_MASK, (mask and 0x0F).toByte())

    fun encodeAutoAncStrength(strength: Int): ByteArray =
        encodeControlCommand(CMD_AUTO_ANC_STRENGTH, strength.coerceIn(0, 100).toByte())

    fun encodeToneVolume(volume: Int): ByteArray =
        encodeControlCommand(CMD_CHIME_VOLUME, volume.coerceIn(15, 100).toByte())

    /** ClickHoldMode (0x16): data1 = right bud action, data2 = left bud action. */
    fun encodeClickHoldMode(right: ClickHoldAction, left: ClickHoldAction): ByteArray =
        encodeControlCommand(CMD_CLICK_HOLD_MODE, right.wireValue, left.wireValue)

    fun encodePressSpeed(speed: PressSpeed): ByteArray =
        encodeControlCommand(CMD_PRESS_SPEED, speed.wireValue)

    fun encodeHoldDuration(duration: HoldDuration): ByteArray =
        encodeControlCommand(CMD_HOLD_DURATION, duration.wireValue)

    fun encodeVolumeSwipeSpeed(speed: VolumeSwipeSpeed): ByteArray =
        encodeControlCommand(CMD_VOLUME_SWIPE_SPEED, speed.wireValue)

    fun encodeCallControlMode(mode: CallControlMode): ByteArray =
        encodeControlCommand(CMD_CALL_CONTROLS, mode.wireValue)

    /** Hearing Aid (0x2C): data1 = enrolled, data2 = enabled (0x01 = on, 0x02 = off). */
    fun encodeHearingAidControl(enrolled: Boolean, enabled: Boolean): ByteArray =
        encodeControlCommand(
            CMD_HEARING_AID,
            if (enrolled) 0x01 else 0x02,
            if (enabled) 0x01 else 0x02,
        )

    /** Hearing Assist / Media Assist (0x33): 0x01 = on, 0x02 = off. */
    fun encodeHearingAssist(enabled: Boolean): ByteArray =
        encodeToggle(CMD_HEARING_ASSIST, enabled)

    /** HPS Gain Swipe (0x2F): 0x01 = on, 0x02 = off. */
    fun encodeHpsGainSwipe(enabled: Boolean): ByteArray =
        encodeToggle(CMD_HPS_GAIN_SWIPE, enabled)

    /** Claims (owns=true -> 0x01) or yields (owns=false -> 0x00) audio connection ownership over AACP (0x0009 cmd 0x06). */
    fun encodeOwnsConnection(owns: Boolean): ByteArray =
        encodeControlCommand(CMD_OWNS_CONNECTION, if (owns) 0x01 else 0x00)

    /** Requests audio ownership back over AACP (0x0009 cmd 0x06 = 0x01). */
    fun encodeClaimAudio(): ByteArray = encodeOwnsConnection(true)

    fun encodeRename(newName: String): ByteArray {
        val utf8 = newName.trim().take(32).toByteArray(Charsets.UTF_8)
        val out = ByteArray(9 + utf8.size)
        out[0] = 0x04; out[1] = 0x00; out[2] = 0x04; out[3] = 0x00
        out[4] = 0x1A; out[5] = 0x00
        out[6] = 0x01
        out[7] = (utf8.size and 0xFF).toByte()
        out[8] = ((utf8.size ushr 8) and 0xFF).toByte()
        utf8.copyInto(out, destinationOffset = 9)
        return out
    }

    fun decodeNotification(frame: ByteArray): AacpEvent {
        if (frame.size < 6) return AacpEvent.Unknown(-1, frame.copyOf())
        val opcode = (frame[4].toInt() and 0xFF) or ((frame[5].toInt() and 0xFF) shl 8)

        return when (opcode) {
            OPCODE_BATTERY -> decodeBattery(frame)
            OPCODE_EAR_DETECTION -> decodeEarDetection(frame)
            OPCODE_CONTROL -> {
                if (frame.size >= 9) {
                    AacpEvent.ControlStateChanged(frame[6], frame[7], frame[8])
                } else {
                    AacpEvent.Unknown(opcode, frame.copyOf())
                }
            }
            OPCODE_PEER_STATUS -> decodePeerStatus(frame)
            OPCODE_AUDIO_SOURCE_RESP -> decodeAudioSource(frame)
            OPCODE_CONNECTED_DEVICES -> decodeConnectedDevices(frame)
            OPCODE_AUDIO_ROUTING_33, OPCODE_AUDIO_ROUTING_34 -> decodeAudioRoutingFlag(opcode, frame)
            OPCODE_CONVERSATION_SPEECH -> decodeConversationalSpeech(frame)
            OPCODE_HEARING_ACCOMMODATION ->
                HearingAidCodec.decodeHearingAccommodationPacket140(frame)
                    ?: AacpEvent.Unknown(opcode, frame.copyOf())
            OPCODE_MAGIC_KEYS_RESP -> decodeMagicKeys(frame)
            OPCODE_DEVICE_INFO -> decodeDeviceInfo(frame)
            else -> AacpEvent.Unknown(opcode, frame.copyOf())
        }
    }

    private fun decodePeerStatus(frame: ByteArray): AacpEvent {
        if (frame.size < 7) return AacpEvent.Unknown(OPCODE_PEER_STATUS, frame.copyOf())
        val statusCode = frame[6].toInt() and 0xFF
        val peerMac = if (frame.size >= 13) {
            val candidate = formatMacReversed(frame, 6)
            if (candidate != "00:00:00:00:00:00") candidate else null
        } else {
            null
        }
        return AacpEvent.PeerStatusChanged(
            statusCode = statusCode,
            peerMac = peerMac,
            rawPayload = frame.copyOfRange(6, frame.size),
        )
    }

    private fun decodeAudioSource(frame: ByteArray): AacpEvent {
        if (frame.size < 13) return AacpEvent.Unknown(OPCODE_AUDIO_SOURCE_RESP, frame.copyOf())
        // AirPods transmit the 6-byte host MAC in reversed byte order in 0x000E (e.g. 70 AE 52 B1 16 10 -> 10:16:B1:52:AE:70)
        val mac = formatMacReversed(frame, 6)
        val sourceType = frame[12].toInt() and 0xFF
        return AacpEvent.AudioOwnershipChanged(
            ownedByThisDevice = (sourceType == 0),
            activeSourceMac = mac,
            sourceType = sourceType,
        )
    }

    private fun decodeConnectedDevices(frame: ByteArray): AacpEvent {
        // Live AirPods Pro 2 format: 04 00 04 00 2E 00 <hdr0> <hdr1> <count> [<mac:6B> <status0> <status1>]... (9 + 8*count)
        // Also accept 2-byte header (8 + 8*count) and 1-byte count-only header (7 + 8*count).
        val countOffset = when {
            frame.size >= 9 && (frame[8].toInt() and 0xFF).let { c -> c in 0..8 && frame.size == 9 + c * 8 } -> 8
            frame.size >= 8 && (frame[7].toInt() and 0xFF).let { c -> c in 0..8 && frame.size == 8 + c * 8 } -> 7
            frame.size >= 7 && (frame[6].toInt() and 0xFF).let { c -> c in 0..8 && frame.size == 7 + c * 8 } -> 6
            else -> return AacpEvent.Unknown(OPCODE_CONNECTED_DEVICES, frame.copyOf())
        }
        val count = frame[countOffset].toInt() and 0xFF
        val activePeers = mutableListOf<ConnectedPeer>()
        var offset = countOffset + 1
        repeat(count) {
            if (offset + 8 > frame.size) return AacpEvent.Unknown(OPCODE_CONNECTED_DEVICES, frame.copyOf())
            val mac = formatMac(frame, offset)
            val status0 = frame[offset + 6].toInt() and 0xFF
            val status1 = frame[offset + 7].toInt() and 0xFF
            val peer = ConnectedPeer(macAddress = mac, status0 = status0, status1 = status1)
            if (peer.isActive) {
                activePeers.add(peer)
            }
            offset += 8
        }
        return AacpEvent.ConnectedDevicesChanged(
            activeDeviceCount = activePeers.size,
            deviceMacs = activePeers.map { it.macAddress },
            peers = activePeers,
        )
    }

    private fun decodeAudioRoutingFlag(opcode: Int, frame: ByteArray): AacpEvent {
        if (frame.size < 7) return AacpEvent.Unknown(opcode, frame.copyOf())
        val flag = frame[6]
        return when (flag) {
            0x00.toByte(), 0x01.toByte(), 0x02.toByte() ->
                AacpEvent.AudioOwnershipChanged(ownedByThisDevice = (flag == 0x01.toByte()))
            else -> AacpEvent.Unknown(opcode, frame.copyOf())
        }
    }

    private fun formatMac(frame: ByteArray, offset: Int): String =
        (0 until 6).joinToString(":") { idx -> "%02X".format(frame[offset + idx].toInt() and 0xFF) }

    private fun formatMacReversed(frame: ByteArray, offset: Int): String =
        (5 downTo 0).joinToString(":") { idx -> "%02X".format(frame[offset + idx].toInt() and 0xFF) }

    private fun decodeBattery(frame: ByteArray): AacpEvent {
        if (frame.size < 7) return AacpEvent.Unknown(OPCODE_BATTERY, frame.copyOf())
        val count = frame[6].toInt() and 0xFF
        var left: Int? = null
        var right: Int? = null
        var caseBat: Int? = null
        var leftChg = false
        var rightChg = false
        var caseChg = false
        var leftPresent = false
        var rightPresent = false
        var casePresent = false
        var leftDisconnected = false
        var rightDisconnected = false
        var caseDisconnected = false

        var offset = 7
        repeat(count) {
            if (offset + 4 >= frame.size) return@repeat
            val component = frame[offset].toInt() and 0xFF
            val level = frame[offset + 2].toInt() and 0xFF
            val status = frame[offset + 3].toInt() and 0xFF
            val isDisconnected = status == 0x04
            val validLevel = if (isDisconnected || level == 0x7F || level > 100) null else level
            val isCharging = !isDisconnected && status == 0x01

            when (component) {
                0x02 -> {
                    rightPresent = true
                    rightDisconnected = isDisconnected
                    right = validLevel
                    rightChg = isCharging
                }
                0x04 -> {
                    leftPresent = true
                    leftDisconnected = isDisconnected
                    left = validLevel
                    leftChg = isCharging
                }
                0x08 -> {
                    casePresent = true
                    caseDisconnected = isDisconnected
                    caseBat = validLevel
                    caseChg = isCharging
                }
            }
            offset += 5
        }
        return AacpEvent.BatteryReport(
            battery = BatteryState(left, right, caseBat, leftChg, rightChg, caseChg),
            leftPresent = leftPresent,
            rightPresent = rightPresent,
            casePresent = casePresent,
            leftDisconnected = leftDisconnected,
            rightDisconnected = rightDisconnected,
            caseDisconnected = caseDisconnected,
        )
    }

    private fun decodeEarDetection(frame: ByteArray): AacpEvent {
        if (frame.size < 8) return AacpEvent.Unknown(OPCODE_EAR_DETECTION, frame.copyOf())
        val primary = EarPlacement.fromWire(frame[6])
        val secondary = EarPlacement.fromWire(frame[7])
        return AacpEvent.EarDetectionReport(primary, secondary)
    }

    private fun decodeConversationalSpeech(frame: ByteArray): AacpEvent {
        // Opcode 0x004B payload: [04 00 04 00 4B 00 02 00 01 <level>] (0x01..0x04 = speaking, 0x08/0x09 = ended)
        if (frame.size < 10) return AacpEvent.Unknown(OPCODE_CONVERSATION_SPEECH, frame.copyOf())
        val stateByte = frame[9].toInt() and 0xFF
        val speaking = stateByte in 0x01..0x04
        return AacpEvent.ConversationalSpeechChanged(speaking)
    }

    /**
     * Parses opcode 0x0031 Magic Cloud Keys response.
     * Standard firmware layout:
     *   04 00 04 00 31 00 <count:1B> [<type:u16LE> <len:u16LE> <keyBytes>]...
     *   (type 0x0001 = MagicAccIRK, type 0x0004 = MagicAccEncKey)
     * Also tolerates uncounted TLV layout starting at offset 6 and legacy packed layout.
     */
    private fun decodeMagicKeys(frame: ByteArray): AacpEvent {
        parseMagicKeyTlvs(frame, startOffset = 7)?.let { return AacpEvent.KeysReceived(it) }
        parseMagicKeyTlvs(frame, startOffset = 6)?.let { return AacpEvent.KeysReceived(it) }

        if (frame.size >= 40) {
            return AacpEvent.KeysReceived(
                AirPodsKeys(frame.copyOfRange(8, 24), frame.copyOfRange(24, 40))
            )
        }
        return AacpEvent.Unknown(OPCODE_MAGIC_KEYS_RESP, frame.copyOf())
    }

    private fun parseMagicKeyTlvs(frame: ByteArray, startOffset: Int): AirPodsKeys? {
        var irk: ByteArray? = null
        var enc: ByteArray? = null
        var i = startOffset
        while (i + 4 <= frame.size) {
            val type = (frame[i].toInt() and 0xFF) or ((frame[i + 1].toInt() and 0xFF) shl 8)
            val len = (frame[i + 2].toInt() and 0xFF) or ((frame[i + 3].toInt() and 0xFF) shl 8)
            if (len <= 0 || i + 4 + len > frame.size) break
            if (len == 16) {
                val slice = frame.copyOfRange(i + 4, i + 4 + 16)
                when (type) {
                    0x0001 -> irk = slice
                    0x0004 -> enc = slice
                }
            }
            i += 4 + len
        }
        return if (irk != null && enc != null) AirPodsKeys(irk, enc) else null
    }

    private fun decodeDeviceInfo(frame: ByteArray): AacpEvent {
        // Extract printable ASCII tokens delimited by NUL bytes (e.g., model A3047/A2698 and firmware 7B21/9A348)
        val ascii = String(frame.copyOfRange(6, frame.size), Charsets.ISO_8859_1)
        val tokens = ascii.split('\u0000')
            .map { it.trim() }
            .filter { it.length in 3..24 && it.all { c -> c in ' '..'~' } }
        val model = tokens.firstOrNull { it.startsWith("A") && it.length == 5 }
        val firmware = tokens.firstOrNull { it.matches(Regex("^[0-9][A-Z][0-9A-Z]{2,5}$")) }
        return AacpEvent.DeviceInfoReceived(model = model, firmware = firmware)
    }
}
