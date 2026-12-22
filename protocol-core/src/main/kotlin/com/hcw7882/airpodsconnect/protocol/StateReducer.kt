package com.hcw7882.airpodsconnect.protocol

/**
 * Pure confirmation-driven reducer (invariant: UI never mutates feature state optimistically on write).
 */
object StateReducer {
    fun reduce(current: AirPodsState, event: AacpEvent, localHostMac: String? = null): AirPodsState = when (event) {
        is AacpEvent.BatteryReport -> current.copy(
            battery = current.battery.copy(
                leftPercent = when {
                    event.leftDisconnected -> null
                    event.leftPresent -> event.battery.leftPercent
                    else -> current.battery.leftPercent
                },
                rightPercent = when {
                    event.rightDisconnected -> null
                    event.rightPresent -> event.battery.rightPercent
                    else -> current.battery.rightPercent
                },
                casePercent = when {
                    event.caseDisconnected -> null
                    event.casePresent -> event.battery.casePercent
                    else -> current.battery.casePercent
                },
                leftCharging = when {
                    event.leftDisconnected -> false
                    event.leftPresent -> event.battery.leftCharging
                    else -> current.battery.leftCharging
                },
                rightCharging = when {
                    event.rightDisconnected -> false
                    event.rightPresent -> event.battery.rightCharging
                    else -> current.battery.rightCharging
                },
                caseCharging = when {
                    event.caseDisconnected -> false
                    event.casePresent -> event.battery.caseCharging
                    else -> current.battery.caseCharging
                },
            ),
        )

        is AacpEvent.EarDetectionReport -> {
            // Infer primaryIsLeft if only one bud has live battery or preserve existing mapping
            val primaryIsLeft = when {
                current.battery.leftPercent != null && current.battery.rightPercent == null -> true
                current.battery.rightPercent != null && current.battery.leftPercent == null -> false
                else -> current.earState.primaryIsLeft
            }
            current.copy(
                earState = EarState(
                    primary = event.primary,
                    secondary = event.secondary,
                    primaryIsLeft = primaryIsLeft,
                )
            )
        }

        is AacpEvent.ControlStateChanged -> reduceControl(current, event)

        is AacpEvent.ConversationalSpeechChanged -> current.copy(speechDetected = event.speaking)

        is AacpEvent.AudioOwnershipChanged -> {
            val owned = if (localHostMac != null && event.activeSourceMac != null) {
                event.activeSourceMac.equals(localHostMac, ignoreCase = true)
            } else {
                event.ownedByThisDevice
            }
            current.copy(
                multipointState = if (owned) MultipointState.THIS_DEVICE_ACTIVE else MultipointState.OTHER_DEVICE_ACTIVE,
                activeAudioOwnerMac = event.activeSourceMac ?: current.activeAudioOwnerMac,
            )
        }

        is AacpEvent.ConnectedDevicesChanged -> {
            val nextMultipoint = when {
                event.activeDeviceCount <= 1 && current.multipointState != MultipointState.OTHER_DEVICE_ACTIVE ->
                    MultipointState.SINGLE_DEVICE
                event.activeDeviceCount >= 2 && current.multipointState == MultipointState.SINGLE_DEVICE ->
                    if (current.a2dpConnected || current.hfpConnected) {
                        MultipointState.THIS_DEVICE_ACTIVE
                    } else {
                        MultipointState.OTHER_DEVICE_ACTIVE
                    }
                else -> current.multipointState
            }
            current.copy(
                connectedPeerCount = event.activeDeviceCount,
                multipointState = nextMultipoint,
            )
        }

        is AacpEvent.HearingAccommodationReceived -> {
            val baseConfig = current.features.hearingAidConfig ?: HearingAidConfig()
            current.copy(
                features = current.features.copy(
                    hearingAidConfig = baseConfig.copy(
                        leftAudiogramDb = event.leftEq,
                        rightAudiogramDb = event.rightEq,
                        phoneAccommodationEnabled = event.phoneEnabled,
                        mediaAccommodationEnabled = event.mediaEnabled,
                    ),
                ),
            )
        }

        is AacpEvent.KeysReceived -> current.copy(hasStoredKeys = true)

        is AacpEvent.DeviceInfoReceived -> current.copy(
            firmwareVersion = event.firmware ?: current.firmwareVersion
        )

        is AacpEvent.Unknown -> current
    }

    private fun reduceControl(current: AirPodsState, ev: AacpEvent.ControlStateChanged): AirPodsState {
        val enabled = ev.data1 == 0x01.toByte()
        return when (ev.commandId) {
            AacpCodec.CMD_LISTENING_MODE -> {
                val mode = ListeningMode.fromWire(ev.data1) ?: current.listeningMode
                current.copy(listeningMode = mode)
            }
            AacpCodec.CMD_OWNS_CONNECTION,
            AacpCodec.CMD_AUDIO_ROUTING_04,
            AacpCodec.CMD_AUDIO_ROUTING_14 -> when (ev.data1) {
                0x01.toByte() -> current.copy(multipointState = MultipointState.THIS_DEVICE_ACTIVE)
                0x00.toByte(), 0x02.toByte() -> current.copy(multipointState = MultipointState.OTHER_DEVICE_ACTIVE)
                else -> current
            }
            AacpCodec.CMD_CONNECT_AUTO -> current
            AacpCodec.CMD_ALLOW_OFF_OPTION -> current.copy(
                features = current.features.copy(allowOffOption = enabled)
            )
            AacpCodec.CMD_CONVERSATION_DETECT -> current.copy(
                features = current.features.copy(conversationalAwareness = enabled)
            )
            AacpCodec.CMD_ADAPTIVE_VOLUME -> current.copy(
                features = current.features.copy(adaptiveVolume = enabled)
            )
            AacpCodec.CMD_VOLUME_SWIPE -> current.copy(
                features = current.features.copy(volumeSwipeEnabled = enabled)
            )
            AacpCodec.CMD_ONE_BUD_ANC -> current.copy(
                features = current.features.copy(oneBudAncEnabled = enabled)
            )
            AacpCodec.CMD_EAR_DETECTION -> current.copy(
                features = current.features.copy(earDetectionEnabled = enabled)
            )
            AacpCodec.CMD_HEARING_AID -> current.copy(
                features = current.features.copy(
                    hearingAidEnrolled = ev.data1 == 0x01.toByte(),
                    hearingAidEnabled = ev.data2 == 0x01.toByte(),
                )
            )
            AacpCodec.CMD_HPS_GAIN_SWIPE -> current.copy(
                features = current.features.copy(hpsGainSwipeEnabled = enabled)
            )
            AacpCodec.CMD_HEARING_ASSIST -> current.copy(
                features = current.features.copy(hearingAssistEnabled = enabled)
            )
            AacpCodec.CMD_CASE_SOUNDS -> current.copy(
                features = current.features.copy(caseSoundsEnabled = enabled)
            )
            AacpCodec.CMD_SLEEP_DETECTION -> current.copy(
                features = current.features.copy(sleepDetectionEnabled = enabled)
            )
            AacpCodec.CMD_AUTO_ANC_STRENGTH -> current.copy(
                features = current.features.copy(autoAncStrength = ev.data1.toInt() and 0xFF)
            )
            AacpCodec.CMD_CHIME_VOLUME -> current.copy(
                features = current.features.copy(toneVolume = (ev.data1.toInt() and 0xFF).coerceIn(15, 100))
            )
            AacpCodec.CMD_MIC_MODE -> current.copy(
                features = current.features.copy(micSelection = MicSelection.fromWire(ev.data1))
            )
            AacpCodec.CMD_LISTENING_MODE_CYCLE_MASK -> current.copy(
                features = current.features.copy(listeningModeCycleMask = ev.data1.toInt() and 0x0F)
            )
            AacpCodec.CMD_CLICK_HOLD_MODE -> {
                // Wire order: data1 = right bud, data2 = left bud
                val right = ClickHoldAction.fromWire(ev.data1) ?: current.features.rightClickHoldAction
                val left = ClickHoldAction.fromWire(ev.data2) ?: current.features.leftClickHoldAction
                current.copy(
                    features = current.features.copy(
                        rightClickHoldAction = right,
                        leftClickHoldAction = left,
                    ),
                    clickHoldNotice = null,
                )
            }
            AacpCodec.CMD_PRESS_SPEED -> {
                val speed = PressSpeed.fromWire(ev.data1) ?: current.features.pressSpeed
                current.copy(features = current.features.copy(pressSpeed = speed))
            }
            AacpCodec.CMD_HOLD_DURATION -> {
                val duration = HoldDuration.fromWire(ev.data1) ?: current.features.holdDuration
                current.copy(features = current.features.copy(holdDuration = duration))
            }
            AacpCodec.CMD_VOLUME_SWIPE_SPEED -> {
                val speed = VolumeSwipeSpeed.fromWire(ev.data1) ?: current.features.volumeSwipeSpeed
                current.copy(features = current.features.copy(volumeSwipeSpeed = speed))
            }
            AacpCodec.CMD_CALL_CONTROLS -> {
                val mode = CallControlMode.fromWire(ev.data1) ?: current.features.callControlMode
                current.copy(features = current.features.copy(callControlMode = mode))
            }
            else -> current
        }
    }
}
