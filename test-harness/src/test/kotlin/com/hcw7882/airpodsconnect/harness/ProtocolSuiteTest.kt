package com.hcw7882.airpodsconnect.harness

import com.hcw7882.airpodsconnect.protocol.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ProtocolSuiteTest {

    @Test
    fun `handshakes, feature flags, and notification mask match AirPods Pro 2 specs`() {
        assertArrayEquals(
            byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x0F, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()),
            AacpCodec.ENABLE_NOTIFICATIONS_PACKET,
        )
        assertArrayEquals(
            byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x4D, 0x00, 0xFF.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            AacpCodec.SET_FEATURE_FLAGS_PACKET,
        )
        assertEquals(0x08.toByte(), AacpCodec.HANDSHAKE_V8_PACKET[6])
        assertEquals(0x02.toByte(), AacpCodec.HANDSHAKE_V2_PACKET[6])
        assertArrayEquals(
            byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x30, 0x00, 0x05, 0x00),
            AacpCodec.MAGIC_KEY_QUERY_PACKET,
        )
    }

    @Test
    fun `stream framer strips leading garbage and splits coalesced ear-detection and control packets cleanly`() {
        val framer = AacpStreamFramer()
        val earPacket = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x06, 0x00, 0x00, 0x01)
        val ancPacket = AacpCodec.encodeListeningMode(ListeningMode.ANC)
        val coalesced = byteArrayOf(0xDE.toByte(), 0xAD.toByte()) + earPacket + ancPacket

        val frames = framer.feed(coalesced)
        assertEquals(2, frames.size)
        assertArrayEquals(earPacket, frames[0])
        assertArrayEquals(ancPacket, frames[1])
    }

    @Test
    fun `stream framer reassembles a fragmented 11-byte control frame across two reads`() {
        val framer = AacpStreamFramer()
        val ancPacket = AacpCodec.encodeListeningMode(ListeningMode.ADAPTIVE)
        val part1 = ancPacket.copyOfRange(0, 7)
        val part2 = ancPacket.copyOfRange(7, 11)

        assertTrue(framer.feed(part1).isEmpty())
        val frames = framer.feed(part2)
        assertEquals(1, frames.size)
        assertArrayEquals(ancPacket, frames[0])
    }

    @Test
    fun `stream framer reassembles fragmented 0x0004 battery and 0x0031 magic key packets across arbitrary chunks`() {
        val framer = AacpStreamFramer()
        val batteryPacket = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x04, 0x00, 0x03,
            0x02, 0x01, 0x64, 0x02, 0x01, // Right 100% discharging
            0x04, 0x01, 0x63, 0x01, 0x01, // Left 99% charging
            0x08, 0x01, 0x11, 0x02, 0x01, // Case 17% discharging
        )
        val irk = ByteArray(16) { (it + 0x10).toByte() }
        val enc = ByteArray(16) { (it + 0xA0).toByte() }
        val keysPacket = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x31, 0x00, 0x02,
            0x01, 0x00, 0x10, 0x00,
        ) + irk + byteArrayOf(0x04, 0x00, 0x10, 0x00) + enc

        val stream = batteryPacket + keysPacket
        val collected = mutableListOf<ByteArray>()
        var offset = 0
        val chunkSizes = intArrayOf(3, 4, 5, 2, 7, 11, 6, 13, 19)
        var step = 0
        while (offset < stream.size) {
            val len = chunkSizes[step % chunkSizes.size].coerceAtMost(stream.size - offset)
            collected += framer.feed(stream.copyOfRange(offset, offset + len))
            offset += len
            step++
        }

        assertEquals(2, collected.size)
        assertArrayEquals(batteryPacket, collected[0])
        assertArrayEquals(keysPacket, collected[1])

        val batEv = AacpCodec.decodeNotification(collected[0]) as AacpEvent.BatteryReport
        assertEquals(99, batEv.battery.leftPercent)
        assertTrue(batEv.battery.leftCharging)
        assertEquals(100, batEv.battery.rightPercent)
        assertFalse(batEv.battery.rightCharging)
        assertEquals(17, batEv.battery.casePercent)

        val keysEv = AacpCodec.decodeNotification(collected[1]) as AacpEvent.KeysReceived
        assertArrayEquals(irk, keysEv.keys.irk)
        assertArrayEquals(enc, keysEv.keys.encKey)
    }

    @Test
    fun `AacpCodec decodes NUL-delimited 0x001D DeviceInfo and encodes 0x001A Rename`() {
        val deviceInfoPayload = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x1D, 0x00) +
            "AirPods Pro\u0000A3047\u00009A348\u0000".toByteArray(Charsets.ISO_8859_1)
        val info = AacpCodec.decodeNotification(deviceInfoPayload) as AacpEvent.DeviceInfoReceived
        assertEquals("A3047", info.model)
        assertEquals("9A348", info.firmware)

        val renameFrame = AacpCodec.encodeRename("OnePlus Pods")
        assertEquals(0x1A.toByte(), renameFrame[4])
        assertEquals(12.toByte(), renameFrame[7])
        assertEquals("OnePlus Pods", String(renameFrame.copyOfRange(9, renameFrame.size), Charsets.UTF_8))
    }

    @Test
    fun `BleCrypto verifies valid Apple reversed-IRK RPA and rejects stranger MAC`() {
        val irk = ByteArray(16) { (it + 0x11).toByte() }
        val prand = byteArrayOf(0x5A, 0x12, 0x34)
        val validRpa = BleCrypto.generateRpa(prand, irk)

        assertTrue(BleCrypto.verifyRpa(validRpa, irk))
        assertFalse(BleCrypto.verifyRpa("5A:12:34:00:00:00", irk))
    }

    @Test
    fun `BleContinuityParser decrypts 1 percent ENC payload, maps primary-is-left bit 5, and handles flipped pods`() {
        val myIrk = ByteArray(16) { (it + 1).toByte() }
        val encKey = ByteArray(16) { (0x40 + it).toByte() }
        val myRpa = BleCrypto.generateRpa(byteArrayOf(0x61, 0x22, 0x33), myIrk)
        val strangerRpa = BleCrypto.generateRpa(byteArrayOf(0x61, 0x22, 0x33), ByteArray(16) { 0x7F })

        // Golden plaintext layout: plain[1]=0xE3 (99% charging primary), plain[2]=0xE2 (98% charging secondary), plain[3]=0x32 (50% discharging case)
        val goldenPlain = byteArrayOf(
            0x14, 0xE3.toByte(), 0xE2.toByte(), 0x32,
            0x0D, 0x2D, 0x73, 0xC2.toByte(),
            0x05, 0x5B, 0x00, 0x03,
            0xF2.toByte(), 0xB2.toByte(), 0xCB.toByte(), 0x4B,
        )
        val encryptedTail = BleCrypto.encryptProximityPayload(goldenPlain, encKey)

        // Status 0x64: bit 6 (primary in case) + bit 5 (primary is Left) + bit 2 (both in case)
        // Pods byte 0xAA: low=10 (100% primary), high=10 (100% secondary); Case byte 0x35: L/R charging, case=50%
        // Lid byte 0x01: bit 3 == 0 -> lidOpen = true (reliable because bothInCase/primaryInCase)
        val headerLeftPrimary = byteArrayOf(
            0x07, 0x19, 0x01,
            0x20, 0x24, // AirPods Pro 2 USB-C
            0x64,
            0xAA.toByte(),
            0x35,
            0x01,
            0x00, 0x00,
        )
        val fullLeftPrimary = headerLeftPrimary + encryptedTail

        val decodedLeftPrimary = BleContinuityParser.parseAdvertisement(fullLeftPrimary, myRpa, myIrk, encKey)
        assertNotNull(decodedLeftPrimary)
        assertTrue(decodedLeftPrimary!!.verifiedByIrk)
        assertTrue(decodedLeftPrimary.preciseBattery)
        assertTrue(decodedLeftPrimary.lidStateReliable)
        assertTrue(decodedLeftPrimary.lidOpen)
        assertEquals(99, decodedLeftPrimary.battery.leftPercent)
        assertEquals(98, decodedLeftPrimary.battery.rightPercent)
        assertEquals(50, decodedLeftPrimary.battery.casePercent)
        assertTrue(decodedLeftPrimary.battery.leftCharging)
        assertTrue(decodedLeftPrimary.battery.rightCharging)
        assertFalse(decodedLeftPrimary.battery.caseCharging)

        // Flip primaryIsLeft (bit 5 = 0 -> primary is Right, status = 0x44)
        val fullRightPrimary = fullLeftPrimary.copyOf().apply { this[5] = 0x44 }
        val decodedRightPrimary = BleContinuityParser.parseAdvertisement(fullRightPrimary, myRpa, myIrk, encKey)
        assertNotNull(decodedRightPrimary)
        assertTrue(decodedRightPrimary!!.preciseBattery)
        assertEquals(98, decodedRightPrimary.battery.leftPercent)
        assertEquals(99, decodedRightPrimary.battery.rightPercent)
        assertEquals(50, decodedRightPrimary.battery.casePercent)

        // Wrong ENC key falls back cleanly to 10% cleartext nibbles instead of garbage
        val wrongKey = ByteArray(16) { 0x55 }
        val fallback = BleContinuityParser.parseAdvertisement(fullLeftPrimary, myRpa, myIrk, wrongKey)
        assertNotNull(fallback)
        assertFalse(fallback!!.preciseBattery)
        assertEquals(100, fallback.battery.leftPercent)
        assertEquals(100, fallback.battery.rightPercent)
        assertEquals(50, fallback.battery.casePercent)

        // Stranger RPA rejected when IRK is stored
        assertNull(BleContinuityParser.parseAdvertisement(fullLeftPrimary, strangerRpa, myIrk, encKey))

        // Multi-TLV Continuity frame: prefix an unrelated TLV (type 0x10, len 0x03) before 0x07
        val multiTlv = byteArrayOf(0x10, 0x03, 0x01, 0x02, 0x03) + fullLeftPrimary
        val fromMultiTlv = BleContinuityParser.parseAdvertisement(multiTlv, myRpa, myIrk, encKey)
        assertNotNull(fromMultiTlv)
        assertEquals(99, fromMultiTlv!!.battery.leftPercent)
    }

    @Test
    fun `BleContinuityParser handles 0x7F absent component and unreliable out-of-case lid state`() {
        val myIrk = ByteArray(16) { (it + 3).toByte() }
        val encKey = ByteArray(16) { (0x20 + it).toByte() }
        val myRpa = BleCrypto.generateRpa(byteArrayOf(0x52, 0x44, 0x55), myIrk)

        // Primary = 84% discharging, Secondary = 81% discharging, Case = 0x7F (absent while wearing both buds)
        val plain = ByteArray(16).apply {
            this[1] = 84.toByte()
            this[2] = 81.toByte()
            this[3] = 0x7F
        }
        val encTail = BleCrypto.encryptProximityPayload(plain, encKey)

        // Status 0x2A: primaryIsLeft (bit 5) + primary in-ear (bit 1) + secondary in-ear (bit 3); neither in case -> lidStateReliable = false
        val pkt = byteArrayOf(
            0x07, 0x19, 0x01,
            0x20, 0x14, // AirPods Pro 2 Lightning
            0x2A,
            0x88.toByte(), // primary=80%, secondary=80%
            0x0F,          // case=0xF (unknown), not charging
            0x00,          // bit 3 == 0 (would look "open" if unreliable guard were missing!)
            0x00, 0x00,
        ) + encTail

        val report = BleContinuityParser.parseAdvertisement(pkt, myRpa, myIrk, encKey)
        assertNotNull(report)
        assertTrue(report!!.preciseBattery)
        assertEquals(84, report.battery.leftPercent)
        assertEquals(81, report.battery.rightPercent)
        assertNull(report.battery.casePercent)
        assertFalse(report.lidStateReliable)
        assertFalse(report.lidOpen)
        assertTrue(report.leftInEar)
        assertTrue(report.rightInEar)
    }

    @Test
    fun `PopupTriggerEngine enforces IRK ownership, lidStateReliable, lid-open edge, cooldown, and screen-off guard`() {
        val engine = PopupTriggerEngine(cooldownMs = 12_000L, absenceResetMs = 15_000L)
        val prefs = AppPreferences(popupStyle = PopupStyle.BOTTOM_SHEET, suppressPopupWhenScreenOff = true)

        val unverified = BleProximityReport(0x2024, BatteryState(90, 90, 80), lidOpen = true, verifiedByIrk = false)
        assertFalse(engine.onBleReport(unverified, nowMs = 1_000L, screenInteractive = true, prefs = prefs))

        // Unreliable out-of-case advertisement must NEVER fire phantom popup even if lidOpen=true
        val unreliablePocketAd = BleProximityReport(
            modelId = 0x2024,
            battery = BatteryState(90, 90, null),
            lidOpen = true,
            verifiedByIrk = true,
            lidStateReliable = false,
        )
        assertFalse(engine.onBleReport(unreliablePocketAd, nowMs = 1_500L, screenInteractive = true, prefs = prefs))

        val verifiedClosed = BleProximityReport(0x2024, BatteryState(90, 90, 80), lidOpen = false, verifiedByIrk = true, lidStateReliable = true)
        val verifiedOpen = verifiedClosed.copy(lidOpen = true)

        // Screen off -> suppressed
        assertFalse(engine.onBleReport(verifiedOpen, nowMs = 2_000L, screenInteractive = false, prefs = prefs))

        // Closed -> Open edge with screen on -> fires once
        assertFalse(engine.onBleReport(verifiedClosed, nowMs = 3_000L, screenInteractive = true, prefs = prefs))
        assertTrue(engine.onBleReport(verifiedOpen, nowMs = 4_000L, screenInteractive = true, prefs = prefs))

        // Staying open within cooldown -> suppressed
        assertFalse(engine.onBleReport(verifiedOpen, nowMs = 6_000L, screenInteractive = true, prefs = prefs))

        // Close and reopen after cooldown -> fires again
        assertFalse(engine.onBleReport(verifiedClosed, nowMs = 17_000L, screenInteractive = true, prefs = prefs))
        assertTrue(engine.onBleReport(verifiedOpen, nowMs = 18_000L, screenInteractive = true, prefs = prefs))
    }

    @Test
    fun `Conversational Awareness speech opcode 0x004B decodes speaking and ended`() {
        val speakingFrame = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x4B, 0x00, 0x02, 0x00, 0x01, 0x01)
        val endedFrame = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x4B, 0x00, 0x02, 0x00, 0x01, 0x09)

        val ev1 = AacpCodec.decodeNotification(speakingFrame) as AacpEvent.ConversationalSpeechChanged
        val ev2 = AacpCodec.decodeNotification(endedFrame) as AacpEvent.ConversationalSpeechChanged
        assertTrue(ev1.speaking)
        assertFalse(ev2.speaking)
    }

    @Test
    fun `ListeningMode cycle respects 0x1A bitmask`() {
        val ancAndTransMask = ListeningMode.ANC.cycleBit or ListeningMode.TRANSPARENCY.cycleBit
        assertEquals(ListeningMode.TRANSPARENCY, ListeningMode.ANC.nextCycleMode(ancAndTransMask))
        assertEquals(ListeningMode.ANC, ListeningMode.TRANSPARENCY.nextCycleMode(ancAndTransMask))
    }

    @Test
    fun `StateReducer updates v0_4 stem, timing, call controls, and clears clickHoldNotice from confirmed events`() {
        val clickHoldPkt = AacpCodec.encodeClickHoldMode(
            right = ClickHoldAction.VOICE_ASSISTANT,
            left = ClickHoldAction.NOISE_CONTROL,
        )
        assertArrayEquals(
            byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x16, 0x05, 0x01, 0x00, 0x00),
            clickHoldPkt,
        )
        assertEquals(0x01.toByte(), AacpCodec.encodePressSpeed(PressSpeed.SLOWER)[7])
        assertEquals(0x02.toByte(), AacpCodec.encodeHoldDuration(HoldDuration.SHORTEST)[7])
        assertEquals(0x01.toByte(), AacpCodec.encodeVolumeSwipeSpeed(VolumeSwipeSpeed.LONGER)[7])
        assertEquals(0x03.toByte(), AacpCodec.encodeCallControlMode(CallControlMode.MUTE_TWICE_END_ONCE)[7])

        var state = AirPodsState(clickHoldNotice = "No confirmation echo")
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(clickHoldPkt))
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(AacpCodec.encodePressSpeed(PressSpeed.SLOWER)))
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(AacpCodec.encodeHoldDuration(HoldDuration.SHORTEST)))
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(AacpCodec.encodeVolumeSwipeSpeed(VolumeSwipeSpeed.LONGER)))
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(AacpCodec.encodeCallControlMode(CallControlMode.MUTE_TWICE_END_ONCE)))
        state = StateReducer.reduce(state, AacpEvent.ControlStateChanged(AacpCodec.CMD_LISTENING_MODE, ListeningMode.ANC.wireValue, 0))
        state = StateReducer.reduce(state, AacpEvent.ControlStateChanged(AacpCodec.CMD_MIC_MODE, MicSelection.LEFT_ONLY.wireValue, 0))
        state = StateReducer.reduce(state, AacpEvent.ControlStateChanged(AacpCodec.CMD_CHIME_VOLUME, 65.toByte(), 0))

        assertNull(state.clickHoldNotice)
        assertEquals(ClickHoldAction.VOICE_ASSISTANT, state.features.rightClickHoldAction)
        assertEquals(ClickHoldAction.NOISE_CONTROL, state.features.leftClickHoldAction)
        assertEquals(PressSpeed.SLOWER, state.features.pressSpeed)
        assertEquals(HoldDuration.SHORTEST, state.features.holdDuration)
        assertEquals(VolumeSwipeSpeed.LONGER, state.features.volumeSwipeSpeed)
        assertEquals(CallControlMode.MUTE_TWICE_END_ONCE, state.features.callControlMode)
        assertEquals(ListeningMode.ANC, state.listeningMode)
        assertEquals(MicSelection.LEFT_ONLY, state.features.micSelection)
        assertEquals(65, state.features.toneVolume)
    }

    @Test
    fun `BatteryAlertEngine seeds silently and enforces hysteresis for low battery and full charge transitions`() {
        val engine = BatteryAlertEngine(lowThresholdPercent = 15, lowResetPercent = 25, fullResetPercent = 95)

        // Initial morning case-open observation at 100% charging must NOT spam FullyCharged
        assertTrue(
            engine.evaluate(
                BatteryState(leftPercent = 100, rightPercent = 99, casePercent = 30, leftCharging = true, rightCharging = true),
                alertsEnabled = true,
            ).isEmpty()
        )

        // Right transitions 99% -> 100% while charging -> fires once; Case drops 30% -> 14% discharging -> fires once
        val alerts1 = engine.evaluate(
            BatteryState(leftPercent = 100, rightPercent = 100, casePercent = 14, leftCharging = true, rightCharging = true),
            alertsEnabled = true,
        )
        assertEquals(2, alerts1.size)
        assertTrue(alerts1.contains(BatteryAlert.FullyCharged(BatteryComponent.RIGHT)))
        assertTrue(alerts1.contains(BatteryAlert.LowBattery(BatteryComponent.CASE, 14)))

        // Duplicate readings stay suppressed
        assertTrue(
            engine.evaluate(
                BatteryState(leftPercent = 100, rightPercent = 100, casePercent = 13, leftCharging = true, rightCharging = true),
                alertsEnabled = true,
            ).isEmpty()
        )

        // Re-arm after recovery (case >= 25%, right drops <= 95% and unplugged)
        assertTrue(
            engine.evaluate(
                BatteryState(leftPercent = 94, rightPercent = 94, casePercent = 28, leftCharging = false, rightCharging = false),
                alertsEnabled = true,
            ).isEmpty()
        )

        // Subsequent transition triggers again
        val alerts2 = engine.evaluate(
            BatteryState(leftPercent = 94, rightPercent = 100, casePercent = 15, leftCharging = false, rightCharging = true),
            alertsEnabled = true,
        )
        assertEquals(2, alerts2.size)
        assertTrue(alerts2.contains(BatteryAlert.FullyCharged(BatteryComponent.RIGHT)))
        assertTrue(alerts2.contains(BatteryAlert.LowBattery(BatteryComponent.CASE, 15)))
    }

    @Test
    fun `conversation boost IEEE-754 float matches golden bytes`() {
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x80.toByte(), 0x3F), HearingAidCodec.encodeConversationBoostFloat(true))
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x00), HearingAidCodec.encodeConversationBoostFloat(false))
        assertEquals(1.0f, HearingAidCodec.decodeLeFloat(HearingAidCodec.encodeConversationBoostFloat(true)))
    }

    @Test
    fun `AutoHandoffEngine handles pull-on-play, staleness, cooldown, call priority, and idle hand-back timer`() {
        val engine = AutoHandoffEngine(cooldownMs = 15_000L)

        // Rejected when BLE report is stale (> 60s)
        assertEquals(
            AutoHandoffEngine.HandoffAction.None,
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 100_000L,
                    isBonded = true,
                    isAudioConnectedHere = false,
                    isMediaPlaying = true,
                    isCallActive = false,
                    lastVerifiedBleSeenMs = 39_999L,
                    bleNearbyOrInEar = true,
                    pullEnabled = true,
                    recencyWindowMs = 60_000L,
                )
            )
        )

        // Rejected when nearby/in-ear flag is false even if timestamp is fresh
        assertEquals(
            AutoHandoffEngine.HandoffAction.None,
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 100_000L,
                    isBonded = true,
                    isAudioConnectedHere = false,
                    isMediaPlaying = true,
                    isCallActive = false,
                    lastVerifiedBleSeenMs = 95_000L,
                    bleNearbyOrInEar = false,
                    pullEnabled = true,
                    recencyWindowMs = 60_000L,
                )
            )
        )

        // Pull-on-play succeeds when bonded, disconnected, media playing, and verified BLE seen within 60s
        assertEquals(
            AutoHandoffEngine.HandoffAction.PullAudioToThisPhone(AutoHandoffEngine.HandoffTrigger.MEDIA_PLAYBACK),
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 100_000L,
                    isBonded = true,
                    isAudioConnectedHere = false,
                    isMediaPlaying = true,
                    isCallActive = false,
                    lastVerifiedBleSeenMs = 40_000L,
                    bleNearbyOrInEar = true,
                    pullEnabled = true,
                    recencyWindowMs = 60_000L,
                )
            )
        )

        // Repeated media pull within 15s cooldown is suppressed
        assertEquals(
            AutoHandoffEngine.HandoffAction.None,
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 110_000L,
                    isBonded = true,
                    isAudioConnectedHere = false,
                    isMediaPlaying = true,
                    isCallActive = false,
                    lastVerifiedBleSeenMs = 105_000L,
                    bleNearbyOrInEar = true,
                    pullEnabled = true,
                    recencyWindowMs = 60_000L,
                )
            )
        )

        // Voice call overrides a recent media-pull cooldown once
        assertEquals(
            AutoHandoffEngine.HandoffAction.PullAudioToThisPhone(AutoHandoffEngine.HandoffTrigger.VOICE_CALL),
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 111_000L,
                    isBonded = true,
                    isAudioConnectedHere = false,
                    isMediaPlaying = false,
                    isCallActive = true,
                    lastVerifiedBleSeenMs = 105_000L,
                    bleNearbyOrInEar = true,
                    pullEnabled = true,
                    recencyWindowMs = 60_000L,
                )
            )
        )

        // Repeated voice call within cooldown is suppressed
        assertEquals(
            AutoHandoffEngine.HandoffAction.None,
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 120_000L,
                    isBonded = true,
                    isAudioConnectedHere = false,
                    isMediaPlaying = false,
                    isCallActive = true,
                    lastVerifiedBleSeenMs = 115_000L,
                    bleNearbyOrInEar = true,
                    pullEnabled = true,
                    recencyWindowMs = 60_000L,
                )
            )
        )

        // Idle hand-back timer starts when audio stops while connected
        assertEquals(
            AutoHandoffEngine.HandoffAction.None,
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 200_000L,
                    isBonded = true,
                    isAudioConnectedHere = true,
                    isMediaPlaying = false,
                    isCallActive = false,
                    lastVerifiedBleSeenMs = 190_000L,
                    pullEnabled = false,
                    idleHandBackTimeoutMs = 60_000L,
                )
            )
        )
        assertEquals(40_000L, engine.remainingIdleMs(220_000L, 60_000L))

        // Resuming media before timeout resets the idle timer
        assertEquals(
            AutoHandoffEngine.HandoffAction.None,
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 250_000L,
                    isBonded = true,
                    isAudioConnectedHere = true,
                    isMediaPlaying = true,
                    isCallActive = false,
                    lastVerifiedBleSeenMs = 240_000L,
                    pullEnabled = false,
                    idleHandBackTimeoutMs = 60_000L,
                )
            )
        )
        assertNull(engine.remainingIdleMs(255_000L, 60_000L))

        // Stop media again -> restart timer and fire ReleaseIdleAudio once when elapsed >= timeout
        assertEquals(
            AutoHandoffEngine.HandoffAction.None,
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 300_000L,
                    isBonded = true,
                    isAudioConnectedHere = true,
                    isMediaPlaying = false,
                    isCallActive = false,
                    lastVerifiedBleSeenMs = 290_000L,
                    pullEnabled = false,
                    idleHandBackTimeoutMs = 60_000L,
                )
            )
        )
        assertEquals(
            AutoHandoffEngine.HandoffAction.ReleaseIdleAudio(60_000L),
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 360_000L,
                    isBonded = true,
                    isAudioConnectedHere = true,
                    isMediaPlaying = false,
                    isCallActive = false,
                    lastVerifiedBleSeenMs = 350_000L,
                    pullEnabled = false,
                    idleHandBackTimeoutMs = 60_000L,
                )
            )
        )

        // Does not repeat release while still connected and idle
        assertEquals(
            AutoHandoffEngine.HandoffAction.None,
            engine.evaluate(
                AutoHandoffEngine.HandoffSnapshot(
                    nowMs = 420_000L,
                    isBonded = true,
                    isAudioConnectedHere = true,
                    isMediaPlaying = false,
                    isCallActive = false,
                    lastVerifiedBleSeenMs = 410_000L,
                    pullEnabled = false,
                    idleHandBackTimeoutMs = 60_000L,
                )
            )
        )
        assertNull(engine.remainingIdleMs(425_000L, 60_000L))
    }

    @Test
    fun `AacpCodec and StateReducer handle Multipoint ownership, connected devices, claim audio, and Unknown fallbacks`() {
        assertArrayEquals(
            byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x06, 0x01, 0x00, 0x00, 0x00),
            AacpCodec.encodeClaimAudio(),
        )

        val localMac = "AA:BB:CC:11:22:33"
        val peerMac = "DE:AD:BE:EF:00:01"

        var state = AirPodsState(a2dpConnected = true)

        // 0x0009 cmd 0x06 (owns connection): 0x00 -> OTHER_DEVICE_ACTIVE, 0x01 -> THIS_DEVICE_ACTIVE
        val notOwned06 = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x06, 0x00, 0x00, 0x00, 0x00)
        val owned06 = AacpCodec.encodeClaimAudio()
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(notOwned06), localHostMac = localMac)
        assertEquals(MultipointState.OTHER_DEVICE_ACTIVE, state.multipointState)
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(owned06), localHostMac = localMac)
        assertEquals(MultipointState.THIS_DEVICE_ACTIVE, state.multipointState)

        // 0x0009 cmd 0x04 and 0x14 ownership flags
        val routing04Other = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x04, 0x02, 0x00, 0x00, 0x00)
        val routing14This = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x14, 0x01, 0x00, 0x00, 0x00)
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(routing04Other), localHostMac = localMac)
        assertEquals(MultipointState.OTHER_DEVICE_ACTIVE, state.multipointState)
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(routing14This), localHostMac = localMac)
        assertEquals(MultipointState.THIS_DEVICE_ACTIVE, state.multipointState)

        // 0x000E audio source transmits 6-byte host MAC in reversed byte order (e.g. 01 00 EF BE AD DE -> DE:AD:BE:EF:00:01)
        val sourcePeer = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x0E, 0x00,
            0x01, 0x00, 0xEF.toByte(), 0xBE.toByte(), 0xAD.toByte(), 0xDE.toByte(),
            0x00,
        )
        val sourceLocal = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x0E, 0x00,
            0x33, 0x22, 0x11, 0xCC.toByte(), 0xBB.toByte(), 0xAA.toByte(),
            0x01,
        )
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(sourcePeer), localHostMac = localMac.lowercase())
        assertEquals(MultipointState.OTHER_DEVICE_ACTIVE, state.multipointState)
        assertEquals(peerMac, state.activeAudioOwnerMac)

        state = StateReducer.reduce(state, AacpCodec.decodeNotification(sourceLocal), localHostMac = localMac.lowercase())
        assertEquals(MultipointState.THIS_DEVICE_ACTIVE, state.multipointState)
        assertEquals(localMac, state.activeAudioOwnerMac)

        // 0x002E connected devices (2 active -> count=2, then 1 active -> SINGLE_DEVICE)
        val twoDevices = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x2E, 0x00, 0x00, 0x02,
            0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0x11, 0x22, 0x33, 0x01, 0x00,
            0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(), 0x00, 0x01, 0x02, 0x00,
        )
        val oneDevice = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x2E, 0x00, 0x00, 0x01,
            0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0x11, 0x22, 0x33, 0x01, 0x00,
        )
        state = StateReducer.reduce(state.copy(multipointState = MultipointState.SINGLE_DEVICE), AacpCodec.decodeNotification(twoDevices))
        assertEquals(2, state.connectedPeerCount)
        assertEquals(MultipointState.THIS_DEVICE_ACTIVE, state.multipointState)

        state = StateReducer.reduce(state, AacpCodec.decodeNotification(oneDevice))
        assertEquals(1, state.connectedPeerCount)
        assertEquals(MultipointState.SINGLE_DEVICE, state.multipointState)

        // 0x0033 / 0x0034 ownership flags + Unknown fallback on invalid/short payloads
        val routing33Other = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x33, 0x00, 0x00)
        val routing34This = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x34, 0x00, 0x01)
        val routing33Invalid = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x33, 0x00, 0x09)
        val sourceShort = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x0E, 0x00, 0x01, 0x02)
        val devicesShort = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x2E, 0x00, 0x00, 0x02, 0x01)

        state = StateReducer.reduce(state, AacpCodec.decodeNotification(routing33Other))
        assertEquals(MultipointState.OTHER_DEVICE_ACTIVE, state.multipointState)
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(routing34This))
        assertEquals(MultipointState.THIS_DEVICE_ACTIVE, state.multipointState)
        assertTrue(AacpCodec.decodeNotification(routing33Invalid) is AacpEvent.Unknown)
        assertTrue(AacpCodec.decodeNotification(sourceShort) is AacpEvent.Unknown)
        assertTrue(AacpCodec.decodeNotification(devicesShort) is AacpEvent.Unknown)
    }

    @Test
    fun `PopupStyle FAST_PAIR_BANNER requires no overlay permission and fires in PopupTriggerEngine`() {
        assertFalse(PopupStyle.FAST_PAIR_BANNER.requiresOverlayPermission)
        assertFalse(PopupStyle.OFF.requiresOverlayPermission)
        assertTrue(PopupStyle.BOTTOM_SHEET.requiresOverlayPermission)
        assertTrue(PopupStyle.DYNAMIC_ISLAND.requiresOverlayPermission)
        assertEquals(PopupStyle.FAST_PAIR_BANNER, AppPreferences().popupStyle)

        val engine = PopupTriggerEngine(cooldownMs = 12_000L, absenceResetMs = 15_000L)
        val prefs = AppPreferences(popupStyle = PopupStyle.FAST_PAIR_BANNER, suppressPopupWhenScreenOff = true)
        val closed = BleProximityReport(0x2024, BatteryState(90, 90, 80), lidOpen = false, verifiedByIrk = true, lidStateReliable = true)
        val open = closed.copy(lidOpen = true)

        assertFalse(engine.onBleReport(closed, nowMs = 1_000L, screenInteractive = true, prefs = prefs))
        assertTrue(engine.onBleReport(open, nowMs = 2_000L, screenInteractive = true, prefs = prefs))
        assertTrue(engine.onActiveConnect(nowMs = 20_000L, screenInteractive = true, prefs = prefs))
    }

    @Test
    fun `DebugTraceFormatter redacts MACs and 0x0031 Magic Keys while preserving diagnostic context`() {
        assertEquals(
            "Peer AA:BB:CC:**:**:** switched from 11:22:33:**:**:**",
            DebugTraceFormatter.redactBluetoothMacs("Peer AA:BB:CC:DD:EE:FF switched from 11:22:33:44:55:66"),
        )

        val keysHex = "04 00 04 00 31 00 02 01 00 10 00 AA BB CC DD EE FF 01 02 03 04 05 06 07 08 09 0A"
        assertEquals("<REDACTED_MAGIC_KEYS>", DebugTraceFormatter.sanitizeTraceHex("MagicKeys", keysHex))
        assertEquals("<REDACTED_MAGIC_KEYS>", DebugTraceFormatter.sanitizeTraceHex("KeysReceived", "11 22 33"))
        assertEquals("04 00 04 00 09 00 0D 02 00 00 00", DebugTraceFormatter.sanitizeTraceHex("Control", "04 00 04 00 09 00 0D 02 00 00 00"))

        val state = AirPodsState(
            deviceName = "AirPods Pro 2",
            macAddress = "AA:BB:CC:DD:EE:FF",
            firmwareVersion = "9A348",
            connectionSource = ConnectionSource.AACP_ACTIVE,
            serviceRunning = true,
            a2dpConnected = true,
            hfpConnected = false,
            hasStoredKeys = true,
            lastError = "L2CAP connect() failed for AA:BB:CC:DD:EE:FF",
        )
        val traces = listOf(
            TraceEntry(1_700_000_000_000L, "RX", "KeysReceived", keysHex),
            TraceEntry(1_700_000_000_100L, "SYS", "Connect AA:BB:CC:DD:EE:FF", "DE:AD:BE:EF:00:01"),
        )
        val report = DebugTraceFormatter.formatDiagnosticSummary(
            appVersion = "0.5.1 (6)",
            deviceSummary = "OnePlus CPH2653 / Android 17 (API 37)",
            overlayStatus = "DISABLED_OK",
            ignoringBatteryOptimizations = true,
            canDrawOverlays = false,
            hasBluetoothPrivileged = false,
            vendorIdHelperSummary = "installed=false, toggleActive=false",
            state = state,
            traces = traces,
        )

        assertTrue(report.contains("App Version: 0.5.1 (6)"))
        assertTrue(report.contains("OPlus Overlay: DISABLED_OK"))
        assertTrue(report.contains("a2dp=true, hfp=false, aacp=true"))
        assertTrue(report.contains("Handshake Profile: ${state.preferences.handshakeProfile.label}"))
        assertTrue(report.contains("Firmware: 9A348"))
        assertTrue(report.contains("AA:BB:CC:**:**:**"))
        assertTrue(report.contains("DE:AD:BE:**:**:**"))
        assertTrue(report.contains("<REDACTED_MAGIC_KEYS>"))
        assertFalse(report.contains("DD:EE:FF"))
        assertFalse(report.contains("EF:00:01"))
        assertFalse(report.contains("01 02 03 04 05 06"))
    }

    @Test
    fun `decodeBattery and StateReducer treat status 0x04, 0x7F, and over-100 as null and clear stale cached levels`() {
        val initial = AirPodsState(
            battery = BatteryState(leftPercent = 85, rightPercent = 90, casePercent = 60, leftCharging = true, rightCharging = false, caseCharging = true)
        )
        // Right reports status=0x04 (disconnected) level=0x00; Case reports level=0x7F; Left omitted (preserve 85%!)
        val pkt = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x04, 0x00, 0x02,
            0x02, 0x01, 0x00, 0x04, 0x01, // Right disconnected (0x00, status 0x04)
            0x08, 0x01, 0x7F, 0x02, 0x01, // Case unknown (0x7F)
        )
        val ev = AacpCodec.decodeNotification(pkt) as AacpEvent.BatteryReport
        assertNull(ev.battery.rightPercent)
        assertFalse(ev.battery.rightCharging)
        assertTrue(ev.rightDisconnected)
        assertNull(ev.battery.casePercent)
        assertTrue(ev.casePresent)
        assertFalse(ev.leftPresent)

        val reduced = StateReducer.reduce(initial, ev)
        assertEquals(85, reduced.battery.leftPercent)
        assertTrue(reduced.battery.leftCharging)
        assertNull(reduced.battery.rightPercent)
        assertFalse(reduced.battery.rightCharging)
        assertNull(reduced.battery.casePercent)

        // level > 100 maps to null
        val over100Pkt = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x04, 0x00, 0x01, 0x04, 0x01, 105, 0x02, 0x01)
        val overEv = AacpCodec.decodeNotification(over100Pkt) as AacpEvent.BatteryReport
        assertNull(overEv.battery.leftPercent)
        assertNull(StateReducer.reduce(reduced, overEv).battery.leftPercent)
    }

    @Test
    fun `isAppleVendorIdValue recognizes hex and decimal 0x004C representations only`() {
        assertTrue(isAppleVendorIdValue("0x004C"))
        assertTrue(isAppleVendorIdValue("0x4c"))
        assertTrue(isAppleVendorIdValue("004C"))
        assertTrue(isAppleVendorIdValue("4c"))
        assertTrue(isAppleVendorIdValue("76"))
        assertFalse(isAppleVendorIdValue("0x001D"))
        assertFalse(isAppleVendorIdValue("29"))
        assertFalse(isAppleVendorIdValue(""))
        assertFalse(isAppleVendorIdValue(null))
    }

    @Test
    fun `HearingAidCodec matches aap_md Audiogram 1 107B packet, Audiogram 2 interpolation, and 0x0053 140B framing`() {
        // Audiogram 1 from rithvikvibhu/aap.md: 125 Hz and 750 Hz ignored
        val leftBands = HearingAidCodec.normalizeAudiogram8Bands(
            mapOf(
                125 to 30f, 250 to 31f, 500 to 32f, 750 to 33f,
                1000 to 34f, 2000 to 36f, 3000 to 37f, 4000 to 38f, 6000 to 39f, 8000 to 40f,
            )
        )
        val rightBands = HearingAidCodec.normalizeAudiogram8Bands(
            mapOf(
                125 to 50f, 250 to 51f, 500 to 52f, 750 to 53f,
                1000 to 54f, 2000 to 56f, 3000 to 57f, 4000 to 58f, 6000 to 59f, 8000 to 60f,
            )
        )
        val cfg = HearingAidConfig(
            leftAudiogramDb = leftBands,
            rightAudiogramDb = rightBands,
            amplification = 0f,
            balance = 0f,
            tone = 0f,
            conversationBoost = false,
            ambientNoiseReduction = 0f,
            ownVoiceAmplification = 0.5f,
        )
        val pkt107 = HearingAidCodec.encodeHearingAidPacket107(cfg)
        assertEquals(107, pkt107.size)
        // Header: 52 2A 00 02 02 64 00
        assertArrayEquals(
            byteArrayOf(0x52, 0x2A, 0x00, 0x02, 0x02, 0x64, 0x00),
            pkt107.copyOfRange(0, 7),
        )
        // Left 250 Hz = 31.0f (00 00 F8 41), Left 8000 Hz = 40.0f (00 00 20 42)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0xF8.toByte(), 0x41), pkt107.copyOfRange(7, 11))
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x20, 0x42), pkt107.copyOfRange(35, 39))
        // Right 250 Hz = 51.0f (00 00 4C 42), Right 8000 Hz = 60.0f (00 00 70 42)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x4C, 0x42), pkt107.copyOfRange(55, 59))
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x70, 0x42), pkt107.copyOfRange(83, 87))
        // Trailing ownVoice constant: 0.5f (00 00 00 3F)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x3F), pkt107.copyOfRange(103, 107))

        // Conversation Boost & Balance round-trip (L = amp - bal*0.5, R = amp + bal*0.5)
        val boosted = cfg.copy(amplification = 0.0f, balance = -1.0f, conversationBoost = true)
        assertEquals(0.5f, boosted.leftAmplification, 1e-4f)
        assertEquals(-0.5f, boosted.rightAmplification, 1e-4f)
        val boosted107 = HearingAidCodec.encodeHearingAidPacket107(boosted)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x80.toByte(), 0x3F), boosted107.copyOfRange(47, 51))
        val decodedBoosted = HearingAidCodec.decodeHearingAidPacket(boosted107)
        assertNotNull(decodedBoosted)
        assertEquals(0.0f, decodedBoosted!!.amplification, 1e-4f)
        assertEquals(-1.0f, decodedBoosted.balance, 1e-4f)
        assertTrue(decodedBoosted.conversationBoost)
        assertEquals(leftBands, decodedBoosted.leftAudiogramDb)
        assertEquals(rightBands, decodedBoosted.rightAudiogramDb)

        // Audiogram 2 interpolation from rithvikvibhu/aap.md: missing 3000 Hz = avg(2000, 4000)
        val leftInterp = HearingAidCodec.normalizeAudiogram8Bands(
            mapOf(250 to 65f, 500 to 70f, 1000 to 70f, 2000 to 70f, 4000 to 85f, 6000 to 85f, 8000 to 90f)
        )
        assertEquals(77.5f, leftInterp[4], 1e-4f)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x9B.toByte(), 0x42), HearingAidCodec.encodeLeFloat(leftInterp[4]))
        val rightInterp = HearingAidCodec.normalizeAudiogram8Bands(
            mapOf(250 to 20f, 500 to 20f, 1000 to 20f, 2000 to 20f, 4000 to 25f, 6000 to 35f, 8000 to 50f)
        )
        assertEquals(22.5f, rightInterp[4], 1e-4f)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0xB4.toByte(), 0x41), HearingAidCodec.encodeLeFloat(rightInterp[4]))

        // 140-byte 0x0053 Headphone Accommodation round-trip through AacpStreamFramer + AacpCodec + StateReducer
        val pkt140 = HearingAidCodec.encodeHearingAccommodationPacket140(
            phoneEnabled = true,
            mediaEnabled = false,
            leftEq = leftBands,
            rightEq = rightBands,
        )
        assertEquals(140, pkt140.size)
        assertEquals(0x84.toByte(), pkt140[6])
        assertEquals(0x00.toByte(), pkt140[7])
        assertEquals(0x01.toByte(), pkt140[10])
        assertEquals(0x02.toByte(), pkt140[11])

        val framer = AacpStreamFramer()
        assertTrue(framer.feed(pkt140.copyOfRange(0, 60)).isEmpty())
        val frames = framer.feed(pkt140.copyOfRange(60, 140))
        assertEquals(1, frames.size)
        assertArrayEquals(pkt140, frames[0])

        val ev = AacpCodec.decodeNotification(frames[0]) as AacpEvent.HearingAccommodationReceived
        assertTrue(ev.phoneEnabled)
        assertFalse(ev.mediaEnabled)
        assertEquals(leftBands, ev.leftEq)
        assertEquals(rightBands, ev.rightEq)

        val stateAfterAcc = StateReducer.reduce(AirPodsState(), ev)
        assertEquals(true, stateAfterAcc.features.hearingAidConfig?.phoneAccommodationEnabled)
        assertEquals(false, stateAfterAcc.features.hearingAidConfig?.mediaAccommodationEnabled)
        assertEquals(leftBands, stateAfterAcc.features.hearingAidConfig?.leftAudiogramDb)
    }

    @Test
    fun `HearingAidCodec Transparency 0x0018, Loud Sound Reduction 0x001B, and 0x2C 0x2F 0x33 control round-trips`() {
        val transp = TransparencyCustomization.fromSliders(
            enabled = true,
            amplification = 1.0f,
            balance = 0.5f,
            tone = 0.75f,
            conversationBoost = true,
            ambientNoiseReduction = 0.4f,
            leftEq = List(8) { it.toFloat() },
            rightEq = List(8) { (it + 10).toFloat() },
            ownVoiceAmplification = 0.6f,
        )
        val raw104 = HearingAidCodec.encodeTransparencyAttValue(transp)
        assertEquals(104, raw104.size)
        val decoded104 = HearingAidCodec.decodeTransparencyAttValue(raw104)
        assertNotNull(decoded104)
        assertTrue(decoded104!!.enabled)
        assertTrue(decoded104.conversationBoost)
        assertEquals(0.75f, decoded104.leftAmplification, 1e-4f)
        assertEquals(1.25f, decoded104.rightAmplification, 1e-4f)
        assertEquals(0.75f, decoded104.tone, 1e-4f)
        assertEquals(0.4f, decoded104.ambientNoiseReduction, 1e-4f)
        assertEquals(0.6f, decoded104.ownVoiceAmplification!!, 1e-4f)

        val raw100 = HearingAidCodec.encodeTransparencyAttValue(transp.copy(ownVoiceAmplification = null))
        assertEquals(100, raw100.size)
        assertNull(HearingAidCodec.decodeTransparencyAttValue(raw100)!!.ownVoiceAmplification)

        assertArrayEquals(byteArrayOf(0x01), HearingAidCodec.encodeLoudSoundReductionAttValue(true))
        assertArrayEquals(byteArrayOf(0x00), HearingAidCodec.encodeLoudSoundReductionAttValue(false))
        assertEquals(true, HearingAidCodec.decodeLoudSoundReductionAttValue(byteArrayOf(0x01)))
        assertEquals(false, HearingAidCodec.decodeLoudSoundReductionAttValue(byteArrayOf(0x00)))
        assertNull(HearingAidCodec.decodeLoudSoundReductionAttValue(byteArrayOf(0x09)))

        val haCtrl = AacpCodec.encodeHearingAidControl(enrolled = true, enabled = false)
        assertArrayEquals(byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x2C, 0x01, 0x02, 0x00, 0x00), haCtrl)
        val hpsCtrl = AacpCodec.encodeHpsGainSwipe(true)
        assertArrayEquals(byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x2F, 0x01, 0x00, 0x00, 0x00), hpsCtrl)
        val assistCtrl = AacpCodec.encodeHearingAssist(true)
        assertArrayEquals(byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x33, 0x01, 0x00, 0x00, 0x00), assistCtrl)

        var state = AirPodsState()
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(haCtrl))
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(hpsCtrl))
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(assistCtrl))
        assertTrue(state.features.hearingAidEnrolled)
        assertFalse(state.features.hearingAidEnabled)
        assertTrue(state.features.hpsGainSwipeEnabled)
        assertTrue(state.features.hearingAssistEnabled)
    }

    @Test
    fun `AacpCodec and StateReducer decode live 3-byte-header 0x002E, 0x000C PeerStatus, reversed 0x000E with local MAC inference, and 0x06 OwnsConnection`() {
        // Control Command 0x06 OwnsConnection claim (0x01) and yield (0x00)
        assertArrayEquals(
            byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x06, 0x01, 0x00, 0x00, 0x00),
            AacpCodec.encodeOwnsConnection(true),
        )
        assertArrayEquals(
            byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x06, 0x00, 0x00, 0x00, 0x00),
            AacpCodec.encodeOwnsConnection(false),
        )

        // Live OnePlus 15 0x002E format (3-byte header [01 00 01] + 6B MAC + status0 + status1 = 17 bytes)
        // Uses synthetic sanitized MACs AA:11:22:33:44:55 (local phone) and BB:66:77:88:99:00 (external peer)
        val liveSinglePeer2E = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x2E, 0x00, 0x01, 0x00, 0x01,
            0xAA.toByte(), 0x11, 0x22, 0x33, 0x44, 0x55, 0x02, 0x06,
        )
        val framer = AacpStreamFramer()
        assertTrue(framer.feed(liveSinglePeer2E.copyOfRange(0, 10)).isEmpty())
        val framed2E = framer.feed(liveSinglePeer2E.copyOfRange(10, 17))
        assertEquals(1, framed2E.size)
        assertArrayEquals(liveSinglePeer2E, framed2E[0])

        val ev2E = AacpCodec.decodeNotification(framed2E[0]) as AacpEvent.ConnectedDevicesChanged
        assertEquals(1, ev2E.activeDeviceCount)
        assertEquals(listOf("AA:11:22:33:44:55"), ev2E.deviceMacs)
        assertEquals(1, ev2E.peers.size)
        assertEquals(0x02, ev2E.peers[0].status0)
        assertEquals(0x06, ev2E.peers[0].status1)

        // Android restricts BluetoothAdapter.address -> returns dummy 02:00:00:00:00:00; reducer infers local MAC from single active 0x002E peer
        var state = AirPodsState(connectionSource = ConnectionSource.AACP_ACTIVE, a2dpConnected = true)
        state = StateReducer.reduce(state, ev2E, localHostMac = "02:00:00:00:00:00", localAudioActive = true)
        assertEquals(1, state.connectedPeerCount)
        assertEquals(1, state.connectedPeers.size)
        assertEquals("AA:11:22:33:44:55", state.inferredLocalHostMac)
        assertEquals(MultipointState.SINGLE_DEVICE, state.multipointState)

        // Second peer (e.g., iPhone) joins in 0x002E -> count = 2, inferred local MAC preserved
        val liveTwoPeers2E = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x2E, 0x00, 0x01, 0x00, 0x02,
            0xAA.toByte(), 0x11, 0x22, 0x33, 0x44, 0x55, 0x02, 0x06,
            0xBB.toByte(), 0x66, 0x77, 0x88.toByte(), 0x99.toByte(), 0x00, 0x01, 0x02,
        )
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(liveTwoPeers2E), localHostMac = "02:00:00:00:00:00")
        assertEquals(2, state.connectedPeerCount)
        assertEquals(2, state.connectedPeers.size)
        assertEquals(MultipointState.THIS_DEVICE_ACTIVE, state.multipointState)

        // 0x000E with reversed local MAC (55 44 33 22 11 AA -> AA:11:22:33:44:55) stays THIS_DEVICE_ACTIVE
        val sourceLocalReversed = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x0E, 0x00,
            0x55, 0x44, 0x33, 0x22, 0x11, 0xAA.toByte(), 0x02,
        )
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(sourceLocalReversed), localHostMac = "02:00:00:00:00:00")
        assertEquals("AA:11:22:33:44:55", state.activeAudioOwnerMac)
        assertEquals(MultipointState.THIS_DEVICE_ACTIVE, state.multipointState)

        // 0x000E with reversed external peer MAC (00 99 88 77 66 BB -> BB:66:77:88:99:00) switches to OTHER_DEVICE_ACTIVE
        val sourceRemoteReversed = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x0E, 0x00,
            0x00, 0x99.toByte(), 0x88.toByte(), 0x77, 0x66, 0xBB.toByte(), 0x02,
        )
        state = StateReducer.reduce(state, AacpCodec.decodeNotification(sourceRemoteReversed), localHostMac = "02:00:00:00:00:00")
        assertEquals("BB:66:77:88:99:00", state.activeAudioOwnerMac)
        assertEquals(MultipointState.OTHER_DEVICE_ACTIVE, state.multipointState)

        // 0x000C PeerStatus decodes cleanly instead of Unknown
        val peerStatusPkt = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x0C, 0x00, 0x01, 0x00)
        val peerEv = AacpCodec.decodeNotification(peerStatusPkt) as AacpEvent.PeerStatusChanged
        assertEquals(0x01, peerEv.statusCode)
    }

    @Test
    fun `MultipointOwnershipEngine decouples fast 0x06=0 pause release from legacy A2DP idle hand-back`() {
        assertEquals(3, AppPreferences().multipointReleaseDelaySec)
        assertEquals(listOf(2, 3, 5, 0), MULTIPOINT_RELEASE_DELAY_OPTIONS_SEC)

        val ownership = MultipointOwnershipEngine()
        val legacyHandoff = AutoHandoffEngine()

        fun snap(
            nowMs: Long,
            isMediaPlaying: Boolean,
            isCallActive: Boolean = false,
            isMultipointLive: Boolean = true,
            isAacpConnected: Boolean = true,
            isInEarOrConnected: Boolean = true,
            multipointState: MultipointState = MultipointState.THIS_DEVICE_ACTIVE,
            releaseDelaySec: Int = 3,
        ) = MultipointOwnershipEngine.OwnershipSnapshot(
            nowMs = nowMs,
            isAacpConnected = isAacpConnected,
            isMultipointLive = isMultipointLive,
            isInEarOrConnected = isInEarOrConnected,
            isMediaPlaying = isMediaPlaying,
            isCallActive = isCallActive,
            multipointState = multipointState,
            releaseDelaySec = releaseDelaySec,
        )

        fun legacySnap(nowMs: Long, isMediaPlaying: Boolean) = AutoHandoffEngine.HandoffSnapshot(
            nowMs = nowMs,
            isBonded = true,
            isAudioConnectedHere = true,
            isMediaPlaying = isMediaPlaying,
            isCallActive = false,
            lastVerifiedBleSeenMs = nowMs,
            pullEnabled = false,
            idleHandBackTimeoutMs = 0L, // Off!
        )

        // 1. Playback starts -> claim 0x06=1 immediately; repeated ticks while playing do not re-claim
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.ClaimOwnership("local media playback started"),
            ownership.evaluate(snap(nowMs = 1_000L, isMediaPlaying = true)),
        )
        assertEquals(AutoHandoffEngine.HandoffAction.None, legacyHandoff.evaluate(legacySnap(1_000L, true)))
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 2_000L, isMediaPlaying = true)),
        )

        // 2. Pause -> starts 3s debounce; quick resume at +2s cancels debounce without flapping
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 10_000L, isMediaPlaying = false)),
        )
        assertEquals(3_000L, ownership.remainingReleaseMs(10_000L, 3))
        assertEquals(1_000L, ownership.remainingReleaseMs(12_000L, 3))
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 12_000L, isMediaPlaying = true)),
        )
        assertNull(ownership.remainingReleaseMs(12_500L, 3))

        // 3. Pause again -> at +2.999s still None; at +3.000s emits ReleaseOwnership ONCE; legacy stays None
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 20_000L, isMediaPlaying = false)),
        )
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 22_999L, isMediaPlaying = false)),
        )
        assertEquals(1L, ownership.remainingReleaseMs(22_999L, 3))
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.ReleaseOwnership(3_000L, 3),
            ownership.evaluate(snap(nowMs = 23_000L, isMediaPlaying = false)),
        )
        assertEquals(AutoHandoffEngine.HandoffAction.None, legacyHandoff.evaluate(legacySnap(23_000L, false)))
        assertTrue(ownership.isReleased())
        // No duplicate 0x06=0 while remaining paused
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 30_000L, isMediaPlaying = false)),
        )
        assertEquals(AutoHandoffEngine.HandoffAction.None, legacyHandoff.evaluate(legacySnap(30_000L, false)))

        // 4. Resume after release -> claims 0x06=1 again; test 2s and 5s options
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.ClaimOwnership("local call started"),
            ownership.evaluate(snap(nowMs = 40_000L, isMediaPlaying = false, isCallActive = true, releaseDelaySec = 2)),
        )
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 50_000L, isMediaPlaying = false, releaseDelaySec = 2)),
        )
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.ReleaseOwnership(2_000L, 2),
            ownership.evaluate(snap(nowMs = 52_000L, isMediaPlaying = false, releaseDelaySec = 2)),
        )

        ownership.evaluate(snap(nowMs = 60_000L, isMediaPlaying = true, releaseDelaySec = 5))
        ownership.evaluate(snap(nowMs = 70_000L, isMediaPlaying = false, releaseDelaySec = 5))
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 74_999L, isMediaPlaying = false, releaseDelaySec = 5)),
        )
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.ReleaseOwnership(5_000L, 5),
            ownership.evaluate(snap(nowMs = 75_000L, isMediaPlaying = false, releaseDelaySec = 5)),
        )

        // 5. Off (0s) and non-Multipoint (isMultipointLive = false) do not emit ReleaseOwnership
        ownership.evaluate(snap(nowMs = 80_000L, isMediaPlaying = true, releaseDelaySec = 0))
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 90_000L, isMediaPlaying = false, releaseDelaySec = 0)),
        )
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 100_000L, isMediaPlaying = false, isMultipointLive = false, releaseDelaySec = 3)),
        )

        // 6. onRemotePeerClaimed cancels pending release and avoids duplicate 0x06=0
        ownership.onOwnershipConfirmed(true)
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 110_000L, isMediaPlaying = false, releaseDelaySec = 3)),
        )
        ownership.onRemotePeerClaimed()
        assertTrue(ownership.isReleased())
        assertNull(ownership.remainingReleaseMs(111_000L, 3))
        assertEquals(
            MultipointOwnershipEngine.OwnershipAction.None,
            ownership.evaluate(snap(nowMs = 115_000L, isMediaPlaying = false, releaseDelaySec = 3)),
        )
    }

    @Test
    fun `BleRpaResolver verifies reversed and canonical IRK orientations, caches match, and rejects non-RPA and stranger MACs`() {
        val irk = ByteArray(16) { (it * 7 + 0x13).toByte() }
        val strangerIrk = ByteArray(16) { (it * 3 + 0x55).toByte() }
        val prand = byteArrayOf(0x5B, 0x24, 0x68)

        val reversedRpa = BleRpaResolver.generateRpa(prand, irk, IrkByteOrder.REVERSED)
        val canonicalRpa = BleRpaResolver.generateRpa(prand, irk, IrkByteOrder.CANONICAL)
        val strangerRpa = BleRpaResolver.generateRpa(prand, strangerIrk, IrkByteOrder.REVERSED)

        val resolver = BleRpaResolver()
        val revMatch = resolver.resolve(reversedRpa.lowercase(), irk)
        assertTrue(revMatch.matched)
        assertEquals(IrkByteOrder.REVERSED, revMatch.matchedByteOrder)
        assertEquals(IrkByteOrder.REVERSED, resolver.cachedByteOrder())

        resolver.resetCache()
        assertNull(resolver.cachedByteOrder())

        val canMatch = resolver.resolve(canonicalRpa, irk)
        assertTrue(canMatch.matched)
        assertEquals(IrkByteOrder.CANONICAL, canMatch.matchedByteOrder)
        assertEquals(IrkByteOrder.CANONICAL, resolver.cachedByteOrder())

        // Cached canonical order still falls back properly for a reversed RPA if encountered
        assertTrue(resolver.matches(reversedRpa, irk))
        assertEquals(IrkByteOrder.REVERSED, resolver.cachedByteOrder())

        assertFalse(resolver.matches(strangerRpa, irk))

        // Reject non-RPA addresses (top two MSB bits != 01) and malformed strings
        assertFalse(BleRpaResolver.isResolvablePrivateAddress("00:11:22:33:44:55")) // public/non-resolvable
        assertFalse(BleRpaResolver.isResolvablePrivateAddress("C0:11:22:33:44:55")) // static random
        assertFalse(BleRpaResolver.isResolvablePrivateAddress("80:11:22:33:44:55")) // reserved
        assertFalse(BleRpaResolver.isResolvablePrivateAddress("not-a-mac"))
        assertFalse(resolver.matches("C0:11:22:33:44:55", irk))
        assertFalse(resolver.matches(reversedRpa, ByteArray(15)))
    }

    @Test
    fun `BleProximityParser extracts wake states safely for Pro 2 Lightning and USB-C and ignores closed case`() {
        val irk = ByteArray(16) { (it + 0x21).toByte() }
        val rpa = BleRpaResolver.generateRpa(byteArrayOf(0x4D, 0xAA.toByte(), 0x11), irk, IrkByteOrder.CANONICAL)
        val strangerRpa = BleRpaResolver.generateRpa(byteArrayOf(0x4D, 0xAA.toByte(), 0x11), ByteArray(16) { 0x09 })
        val resolver = BleRpaResolver()

        // Both buds in CLOSED case (0x64 = primaryInCase | primaryIsLeft | bothInCase, lidByte 0x09 -> bit 3 = 1 closed)
        val closedCase = byteArrayOf(0x07, 0x19, 0x01, 0x20, 0x24, 0x64, 0x88.toByte(), 0x08, 0x09, 0x00, 0x00)
        val parsedClosed = BleProximityParser.parse(closedCase, rpa, irk, encKey = null, rpaResolver = resolver)
        assertNotNull(parsedClosed)
        assertTrue(parsedClosed!!.bothInClosedCase)
        assertFalse(parsedClosed.atLeastOneBudOutOfCase)
        assertFalse(parsedClosed.matchesTrigger(BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE))
        assertFalse(parsedClosed.matchesTrigger(BleAutoConnectTriggerMode.LID_OPEN))
        assertFalse(parsedClosed.matchesTrigger(BleAutoConnectTriggerMode.OFF))

        // Both buds in OPEN case (lidByte 0x01 -> bit 3 = 0 open)
        val lidOpen = closedCase.copyOf().apply { this[8] = 0x01 }
        val parsedLidOpen = BleProximityParser.parse(lidOpen, rpa, irk, rpaResolver = resolver)
        assertNotNull(parsedLidOpen)
        assertTrue(parsedLidOpen!!.lidStateReliable)
        assertTrue(parsedLidOpen.lidOpen)
        assertFalse(parsedLidOpen.bothInClosedCase)
        assertFalse(parsedLidOpen.matchesTrigger(BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE))
        assertTrue(parsedLidOpen.matchesTrigger(BleAutoConnectTriggerMode.LID_OPEN))

        // One bud out of case / in-ear on AirPods Pro 2 Lightning (0x2014), status 0x22 = primaryIsLeft | primaryInEar
        val outOfCase = byteArrayOf(0x07, 0x19, 0x01, 0x20, 0x14, 0x22, 0x88.toByte(), 0x08, 0x09, 0x00, 0x00)
        val wrongEnc = ByteArray(16) { 0x33 }
        val parsedOut = BleProximityParser.parse(outOfCase + ByteArray(16), rpa, irk, encKey = wrongEnc, rpaResolver = resolver)
        assertNotNull(parsedOut)
        assertEquals(0x2014, parsedOut!!.modelId)
        assertTrue(parsedOut.anyInEar)
        assertTrue(parsedOut.leftInEar)
        assertTrue(parsedOut.atLeastOneBudOutOfCase)
        assertTrue(parsedOut.matchesTrigger(BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE))
        assertTrue(parsedOut.matchesTrigger(BleAutoConnectTriggerMode.LID_OPEN))
        assertNotNull(parsedOut.report)
        assertTrue(parsedOut.report!!.verifiedByIrk)

        // Stranger RPA rejected & non-AirPods Apple model rejected
        assertNull(BleProximityParser.parse(outOfCase, strangerRpa, irk, rpaResolver = resolver))
        val nonAirPods = outOfCase.copyOf().apply { this[3] = 0x12; this[4] = 0x34 }
        assertNull(BleProximityParser.parse(nonAirPods, rpa, irk, rpaResolver = resolver))
    }

    @Test
    fun `BleAutoConnectPolicy enforces cooldown, 60s failure backoff, and 5m manual-disconnect suppression`() {
        assertTrue(AppPreferences().bleAutoConnectEnabled)
        assertEquals(BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, AppPreferences().bleAutoConnectTriggerMode)

        val policy = BleAutoConnectPolicy()
        val closedPkt = BleProximityPacket(
            modelId = 0x2024, lidOpen = false, lidStateReliable = true,
            anyInEar = false, leftInEar = false, rightInEar = false,
            bothInCase = true, atLeastOneBudOutOfCase = false, bothInClosedCase = true,
        )
        val awakePkt = BleProximityPacket(
            modelId = 0x2024, lidOpen = false, lidStateReliable = false,
            anyInEar = true, leftInEar = true, rightInEar = false,
            bothInCase = false, atLeastOneBudOutOfCase = true, bothInClosedCase = false,
        )

        // First wake triggers connect; repeat within 25s hits COOLDOWN_ACTIVE; +25s triggers again
        assertEquals(
            BleAutoConnectPolicy.Decision.TriggerConnect,
            policy.evaluate(1_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
        )
        assertEquals(
            BleAutoConnectPolicy.Decision.Skip(BleAutoConnectPolicy.SkipReason.COOLDOWN_ACTIVE),
            policy.evaluate(10_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
        )
        assertEquals(
            BleAutoConnectPolicy.Decision.TriggerConnect,
            policy.evaluate(26_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
        )

        // 2 consecutive failures arm 60s backoff
        policy.onConnectAttemptFailed(27_000L) // failure 1
        policy.onConnectAttemptFailed(28_000L) // failure 2 -> backoff until 88_000L
        assertEquals(
            BleAutoConnectPolicy.Decision.Skip(BleAutoConnectPolicy.SkipReason.FAILURE_BACKOFF_ACTIVE),
            policy.evaluate(40_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
        )
        assertEquals(
            BleAutoConnectPolicy.Decision.TriggerConnect,
            policy.evaluate(88_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
        )

        // Fresh state transition (closed -> awake) resets failure backoff immediately
        policy.onConnectAttemptFailed(89_000L)
        policy.onConnectAttemptFailed(90_000L)
        assertEquals(
            BleAutoConnectPolicy.Decision.Skip(BleAutoConnectPolicy.SkipReason.NOT_AWAKE),
            policy.evaluate(95_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, closedPkt),
        )
        assertEquals(
            BleAutoConnectPolicy.Decision.TriggerConnect,
            policy.evaluate(120_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
        )

        // Manual disconnect suppresses reconnect for 5 minutes while continuously seen
        policy.onManualDisconnect(200_000L)
        assertTrue(policy.isManuallySuppressed(200_001L))
        for (t in 210_000L..490_000L step 10_000L) {
            assertEquals(
                BleAutoConnectPolicy.Decision.Skip(BleAutoConnectPolicy.SkipReason.MANUAL_DISCONNECT_SUPPRESSED),
                policy.evaluate(t, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
            )
        }
        assertEquals(
            BleAutoConnectPolicy.Decision.TriggerConnect,
            policy.evaluate(500_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
        )

        // >15s absence + wake resets manual-disconnect suppression immediately
        policy.onManualDisconnect(600_000L)
        assertEquals(
            BleAutoConnectPolicy.Decision.TriggerConnect,
            policy.evaluate(616_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
        )

        // Disabled / OFF / Already-connected guards
        assertEquals(
            BleAutoConnectPolicy.Decision.Skip(BleAutoConnectPolicy.SkipReason.DISABLED),
            policy.evaluate(620_000L, false, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, false, awakePkt),
        )
        assertEquals(
            BleAutoConnectPolicy.Decision.Skip(BleAutoConnectPolicy.SkipReason.DISABLED),
            policy.evaluate(621_000L, true, BleAutoConnectTriggerMode.OFF, false, awakePkt),
        )
        assertEquals(
            BleAutoConnectPolicy.Decision.Skip(BleAutoConnectPolicy.SkipReason.ALREADY_CONNECTED),
            policy.evaluate(622_000L, true, BleAutoConnectTriggerMode.IN_EAR_OR_OUT_OF_CASE, true, awakePkt),
        )

        // DebugTraceFormatter includes BLE Auto-Connect summary and redacts RPAs/keys
        val diag = DebugTraceFormatter.formatDiagnosticSummary(
            appVersion = "0.6.4 (12)",
            deviceSummary = "OnePlus / Android 17",
            overlayStatus = "DISABLED_OK",
            ignoringBatteryOptimizations = true,
            canDrawOverlays = false,
            hasBluetoothPrivileged = false,
            vendorIdHelperSummary = "hookState=ACTIVE",
            state = AirPodsState(
                bleScannerState = BleAutoConnectScannerState.WATCHING,
                bleWakeMatches = 3,
                bleLastAutoConnectResult = "Wake on 5B:24:68:11:22:33",
            ),
            traces = listOf(TraceEntry(1L, "BLE", "IRK test", "0102030405060708090A0B0C0D0E0F10")),
        )
        assertTrue(diag.contains("bleAutoConnect=IN_EAR_OR_OUT_OF_CASE"))
        assertTrue(diag.contains("bleScannerState=WATCHING"))
        assertTrue(diag.contains("bleWakeMatches=3"))
        assertTrue(diag.contains("5B:24:68:**:**:**"))
        assertFalse(diag.contains("11:22:33"))
        assertTrue(diag.contains("<REDACTED_MAGIC_KEYS>"))
    }

    @Test
    fun `InEarPlaybackController handles local pause, 30s resume grace, remote-peer guard, disable, and resets`() {
        assertTrue(AppPreferences().inEarAutoPauseEnabled)
        val controller = InEarPlaybackController(graceWindowMs = 30_000L)

        // Initial observation seeds silently
        assertEquals(
            InEarPlaybackController.Action.NONE,
            controller.onEarStateChanged(1_000L, leftInEar = true, rightInEar = true, localAudioPlaying = true, remotePeerOwnsAudio = false, enabled = true),
        )

        // Remove one bud during local playback -> PAUSE_MEDIA
        assertEquals(
            InEarPlaybackController.Action.PAUSE_MEDIA,
            controller.onEarStateChanged(5_000L, leftInEar = true, rightInEar = false, localAudioPlaying = true, remotePeerOwnsAudio = false, enabled = true),
        )
        assertTrue(controller.hasPendingResume(20_000L))

        // Return both buds within 30 s -> RESUME_MEDIA
        assertEquals(
            InEarPlaybackController.Action.RESUME_MEDIA,
            controller.onEarStateChanged(20_000L, leftInEar = true, rightInEar = true, localAudioPlaying = false, remotePeerOwnsAudio = false, enabled = true),
        )
        assertFalse(controller.hasPendingResume(20_500L))

        // Remove bud again, wait >30 s, return both -> NONE (grace window expired)
        assertEquals(
            InEarPlaybackController.Action.PAUSE_MEDIA,
            controller.onEarStateChanged(30_000L, leftInEar = false, rightInEar = true, localAudioPlaying = true, remotePeerOwnsAudio = false, enabled = true),
        )
        assertFalse(controller.hasPendingResume(61_000L))
        assertEquals(
            InEarPlaybackController.Action.NONE,
            controller.onEarStateChanged(61_000L, leftInEar = true, rightInEar = true, localAudioPlaying = false, remotePeerOwnsAudio = false, enabled = true),
        )

        // Suppressed while remote peer owns audio (e.g., iPhone playback)
        assertEquals(
            InEarPlaybackController.Action.NONE,
            controller.onEarStateChanged(70_000L, leftInEar = true, rightInEar = false, localAudioPlaying = true, remotePeerOwnsAudio = true, enabled = true),
        )
        assertEquals(
            InEarPlaybackController.Action.NONE,
            controller.onEarStateChanged(72_000L, leftInEar = true, rightInEar = true, localAudioPlaying = false, remotePeerOwnsAudio = true, enabled = true),
        )

        // Suppressed when disabled
        assertEquals(
            InEarPlaybackController.Action.NONE,
            controller.onEarStateChanged(80_000L, leftInEar = false, rightInEar = true, localAudioPlaying = true, remotePeerOwnsAudio = false, enabled = false),
        )

        // Cleared on manual resume
        controller.onEarStateChanged(85_000L, leftInEar = true, rightInEar = true, localAudioPlaying = true, remotePeerOwnsAudio = false, enabled = true)
        assertEquals(
            InEarPlaybackController.Action.PAUSE_MEDIA,
            controller.onEarStateChanged(90_000L, leftInEar = true, rightInEar = false, localAudioPlaying = true, remotePeerOwnsAudio = false, enabled = true),
        )
        controller.onLocalAudioResumedManually()
        assertFalse(controller.hasPendingResume(91_000L))
        assertEquals(
            InEarPlaybackController.Action.NONE,
            controller.onEarStateChanged(95_000L, leftInEar = true, rightInEar = true, localAudioPlaying = false, remotePeerOwnsAudio = false, enabled = true),
        )

        // Cleared on disconnect (next event seeds silently instead of triggering PAUSE_MEDIA)
        assertEquals(
            InEarPlaybackController.Action.PAUSE_MEDIA,
            controller.onEarStateChanged(100_000L, leftInEar = true, rightInEar = false, localAudioPlaying = true, remotePeerOwnsAudio = false, enabled = true),
        )
        controller.onDisconnected()
        assertFalse(controller.hasPendingResume(101_000L))
        assertEquals(
            InEarPlaybackController.Action.NONE,
            controller.onEarStateChanged(102_000L, leftInEar = false, rightInEar = false, localAudioPlaying = true, remotePeerOwnsAudio = false, enabled = true),
        )
    }

    @Test
    fun `resolvePeerDisplayName prefers aliases case-insensitively with clean defaults`() {
        val aliases = mapOf(
            "aa:11:22:33:44:55" to "OnePlus 15",
            "BB:66:77:88:99:00" to "iPhone 16 Pro",
        )
        assertEquals("OnePlus 15", resolvePeerDisplayName("AA:11:22:33:44:55", isLocal = true, aliases = aliases))
        assertEquals("iPhone 16 Pro", resolvePeerDisplayName("bb:66:77:88:99:00", isLocal = false, aliases = aliases))
        assertEquals("This Phone", resolvePeerDisplayName("11:22:33:44:55:66", isLocal = true, aliases = emptyMap()))
        assertEquals("Connected Device (44:55)", resolvePeerDisplayName("AA:11:22:33:44:55", isLocal = false, aliases = emptyMap()))
    }
}
