package com.hcw7882.airpodsconnect.transport

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import com.hcw7882.airpodsconnect.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * A2DP/HFP-aware AACP L2CAP PSM 0x1001 session manager:
 * - Uses AacpStreamFramer to cleanly split coalesced/fragmented frames.
 * - Guards all OutputStream writes with a coroutine Mutex to prevent interleaved frames.
 * - Supports Firmware 9A348+ v8 handshake with v2 (+ 0x004D) fallback.
 * - Releases the ACL link cleanly after a 3.5-second grace period when both A2DP & HFP disconnect
 *   (unless EarDetectionRouter initiated an internal speaker-reroute suspension).
 */
class AacpSessionManager(
    private val context: Context,
    private val socketFactory: L2capSocketFactory = L2capSocketFactory(),
    private val scope: CoroutineScope,
    private val getHandshakeProfile: () -> HandshakeProfile,
    private val isAppleVendorIdActive: () -> Boolean = { OplusConflictDetector.isAppleVendorIdActive() },
    private val onConnected: (BluetoothDevice, Int) -> Unit,
    private val onHandshakeComplete: () -> Unit = {},
    private val onDisconnected: (String?) -> Unit,
    private val onEvent: (AacpEvent) -> Unit,
    private val onTrace: (direction: String, summary: String, bytes: ByteArray) -> Unit,
    private val onSystemTrace: (summary: String, detail: String) -> Unit = { _, _ -> },
) {
    companion object {
        private const val TAG = "AirPodsConnect"
        private const val AUDIO_RELEASE_GRACE_MS = 3_500L
        private const val SILENT_V8_RX_TIMEOUT_MS = 3_000L
    }

    private val framer = AacpStreamFramer()
    private val writeMutex = Mutex()
    private var socket: BluetoothSocket? = null
    private var sessionJob: Job? = null
    private var releaseGraceJob: Job? = null

    @Volatile private var activeDevice: BluetoothDevice? = null
    @Volatile private var allowAutoReconnect: Boolean = true
    @Volatile private var internalAudioSuspension: Boolean = false
    @Volatile private var handshakeFallbackedToV2: Boolean = false
    @Volatile private var rxBytesReceivedInSession: Long = 0L

    fun setInternalAudioSuspension(suspended: Boolean) {
        internalAudioSuspension = suspended
        if (suspended) {
            releaseGraceJob?.cancel()
        }
    }

    fun onAudioProfilesDisconnected() {
        if (internalAudioSuspension) {
            Log.i(TAG, "Ignoring audio profile drop during ear-detection speaker reroute")
            return
        }
        releaseGraceJob?.cancel()
        releaseGraceJob = scope.launch {
            delay(AUDIO_RELEASE_GRACE_MS)
            if (!internalAudioSuspension) {
                Log.i(TAG, "A2DP & HFP remained disconnected for ${AUDIO_RELEASE_GRACE_MS}ms; releasing AACP to free ACL link")
                disconnect(stopAutoReconnect = true)
            }
        }
    }

    fun onAudioProfileConnected(device: BluetoothDevice) {
        releaseGraceJob?.cancel()
        if (activeDevice?.address == device.address && (socket?.isConnected == true || sessionJob?.isActive == true)) {
            return
        }
        connect(device)
    }

    fun connect(device: BluetoothDevice) {
        releaseGraceJob?.cancel()
        disconnect(stopAutoReconnect = false)
        activeDevice = device
        allowAutoReconnect = true
        handshakeFallbackedToV2 = false

        sessionJob = scope.launch(Dispatchers.IO) {
            var backoffMs = 1_000L
            while (isActive && allowAutoReconnect) {
                var v8WatchdogJob: Job? = null
                try {
                    framer.reset()
                    rxBytesReceivedInSession = 0L
                    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                        ?: throw IllegalStateException("BluetoothAdapter unavailable (BluetoothManager.adapter is null)")
                    val result = socketFactory.createBrEdrSocket(adapter, device, AacpCodec.PSM_AACP, secure = true).getOrThrow()
                    val sock = result.socket
                    try {
                        sock.connect()
                    } catch (e: CancellationException) {
                        runCatching { sock.close() }
                        throw e
                    } catch (e: Exception) {
                        runCatching { sock.close() }
                        val detail = "L2CAP connect() failed (ctor #${result.matchedSignatureIndex}, PSM 0x1001): ${e.toDetailedString()}"
                        Log.e(TAG, detail, e)
                        throw IOException(detail, e)
                    }
                    socket = sock
                    backoffMs = 1_000L

                    onConnected(device, result.matchedSignatureIndex)
                    val usedV8 = performHandshakeSequence()
                    onHandshakeComplete()

                    if (usedV8 && getHandshakeProfile() == HandshakeProfile.AUTO_V8_WITH_V2_FALLBACK) {
                        v8WatchdogJob = launch {
                            delay(SILENT_V8_RX_TIMEOUT_MS)
                            if (rxBytesReceivedInSession == 0L && socket === sock && sock.isConnected) {
                                handshakeFallbackedToV2 = true
                                Log.w(TAG, "Silent v8 RX timeout (${SILENT_V8_RX_TIMEOUT_MS}ms); falling back to v2 + 0x004D + FF FF FF FF")
                                onSystemTrace("Silent v8 RX timeout (3s)", "Sending v2 + 0x004D + FF FF FF FF fallback")
                                sendLegacyV2Sequence()
                            }
                        }
                    }

                    try {
                        readLoop(sock)
                    } finally {
                        v8WatchdogJob?.cancel()
                    }
                } catch (e: CancellationException) {
                    v8WatchdogJob?.cancel()
                    throw e
                } catch (e: Exception) {
                    v8WatchdogJob?.cancel()
                    val detail = if (e is IOException && e.message?.startsWith("L2CAP connect() failed") == true) {
                        e.message!!
                    } else {
                        val d = e.toDetailedString()
                        Log.w(TAG, "AACP session dropped: $d", e)
                        d
                    }
                    closeSocketQuietly()
                    onDisconnected(detail)
                    if (!allowAutoReconnect) break

                    // If v8 handshake dropped quickly on older firmware, fall back to v2 on next retry
                    if (getHandshakeProfile() == HandshakeProfile.AUTO_V8_WITH_V2_FALLBACK && !handshakeFallbackedToV2) {
                        handshakeFallbackedToV2 = true
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(12_000L)
                }
            }
        }
    }

    fun disconnect(stopAutoReconnect: Boolean = true) {
        if (stopAutoReconnect) allowAutoReconnect = false
        releaseGraceJob?.cancel()
        sessionJob?.cancel()
        sessionJob = null
        closeSocketQuietly()
        if (stopAutoReconnect) activeDevice = null
        onDisconnected(null)
    }

    fun getActiveDevice(): BluetoothDevice? = activeDevice

    fun sendListeningMode(mode: ListeningMode, allowOffConfirmed: Boolean) {
        scope.launch(Dispatchers.IO) {
            if (mode == ListeningMode.OFF && !allowOffConfirmed) {
                writePacket("AllowOffOption(true)", AacpCodec.encodeAllowOffOption(true))
                delay(80)
            }
            writePacket("ListeningMode(${mode.label})", AacpCodec.encodeListeningMode(mode))
        }
    }

    fun sendFeatureToggle(cmdId: Byte, enabled: Boolean) {
        scope.launch(Dispatchers.IO) {
            writePacket("Cmd(0x${cmdId.toInt().and(0xFF).toString(16)}=$enabled)", AacpCodec.encodeToggle(cmdId, enabled))
        }
    }

    fun sendAutoAncStrength(strength: Int) {
        scope.launch(Dispatchers.IO) {
            writePacket("AutoAnc($strength%)", AacpCodec.encodeAutoAncStrength(strength))
        }
    }

    fun sendToneVolume(volume: Int) {
        scope.launch(Dispatchers.IO) {
            writePacket("ToneVolume($volume%)", AacpCodec.encodeToneVolume(volume))
        }
    }

    fun sendMicSelection(mic: MicSelection) {
        scope.launch(Dispatchers.IO) {
            writePacket("Mic(${mic.label})", AacpCodec.encodeMicSelection(mic))
        }
    }

    fun sendListeningModeCycleMask(mask: Int) {
        scope.launch(Dispatchers.IO) {
            writePacket("CycleMask(0x${mask.toString(16)})", AacpCodec.encodeListeningModeCycleMask(mask))
        }
    }

    fun sendRename(newName: String) {
        scope.launch(Dispatchers.IO) {
            writePacket("Rename($newName)", AacpCodec.encodeRename(newName))
        }
    }

    fun sendClickHoldMode(right: ClickHoldAction, left: ClickHoldAction) {
        scope.launch(Dispatchers.IO) {
            writePacket(
                "ClickHold(R=${right.label}, L=${left.label})",
                AacpCodec.encodeClickHoldMode(right, left),
            )
        }
    }

    fun sendPressSpeed(speed: PressSpeed) {
        scope.launch(Dispatchers.IO) {
            writePacket("PressSpeed(${speed.label})", AacpCodec.encodePressSpeed(speed))
        }
    }

    fun sendHoldDuration(duration: HoldDuration) {
        scope.launch(Dispatchers.IO) {
            writePacket("HoldDuration(${duration.label})", AacpCodec.encodeHoldDuration(duration))
        }
    }

    fun sendVolumeSwipeSpeed(speed: VolumeSwipeSpeed) {
        scope.launch(Dispatchers.IO) {
            writePacket("VolumeSwipeSpeed(${speed.label})", AacpCodec.encodeVolumeSwipeSpeed(speed))
        }
    }

    fun sendCallControlMode(mode: CallControlMode) {
        scope.launch(Dispatchers.IO) {
            writePacket("CallControls(${mode.label})", AacpCodec.encodeCallControlMode(mode))
        }
    }

    fun sendOwnsConnection(owns: Boolean) {
        scope.launch(Dispatchers.IO) {
            writePacket("OwnsConnection($owns)", AacpCodec.encodeOwnsConnection(owns))
        }
    }

    fun sendClaimAudio() = sendOwnsConnection(true)

    fun sendHearingAidControl(enrolled: Boolean, enabled: Boolean) {
        scope.launch(Dispatchers.IO) {
            writePacket("HearingAid(enrolled=$enrolled, enabled=$enabled)", AacpCodec.encodeHearingAidControl(enrolled, enabled))
        }
    }

    fun sendHearingAssist(enabled: Boolean) {
        scope.launch(Dispatchers.IO) {
            writePacket("HearingAssist($enabled)", AacpCodec.encodeHearingAssist(enabled))
        }
    }

    fun sendHearingAccommodation(packet140: ByteArray) {
        scope.launch(Dispatchers.IO) {
            writePacket("HearingAccommodation(0x0053, ${packet140.size}B)", packet140)
        }
    }

    private suspend fun performHandshakeSequence(): Boolean {
        val profile = getHandshakeProfile()
        if (profile == HandshakeProfile.AUTO_V8_WITH_V2_FALLBACK && VendorIdStatusClient.latestRawStatus == null) {
            VendorIdStatusClient.queryStatus(context)
            withTimeoutOrNull(150L) {
                VendorIdStatusClient.rawStatus.first { it != null }
            }
        }
        val useV8 = when (profile) {
            HandshakeProfile.FIRMWARE_9A348_V8 -> true
            HandshakeProfile.LEGACY_V2 -> false
            HandshakeProfile.AUTO_V8_WITH_V2_FALLBACK -> isAppleVendorIdActive() && !handshakeFallbackedToV2
        }
        if (useV8) {
            writePacket("Handshake(v8/9A348+)", AacpCodec.HANDSHAKE_V8_PACKET)
            delay(120)
            writePacket("EnableNotifications(FF FF FF FF)", AacpCodec.ENABLE_NOTIFICATIONS_PACKET)
            delay(120)
            writePacket("MagicKeyQuery(0x0030)", AacpCodec.MAGIC_KEY_QUERY_PACKET)
        } else {
            sendLegacyV2Sequence()
        }
        return useV8
    }

    private suspend fun sendLegacyV2Sequence() {
        writePacket("Handshake(v2)", AacpCodec.HANDSHAKE_V2_PACKET)
        delay(100)
        writePacket("SetFeatureFlags(0x004D)", AacpCodec.SET_FEATURE_FLAGS_PACKET)
        delay(120)
        writePacket("EnableNotifications(FF FF FF FF)", AacpCodec.ENABLE_NOTIFICATIONS_PACKET)
        delay(120)
        writePacket("MagicKeyQuery(0x0030)", AacpCodec.MAGIC_KEY_QUERY_PACKET)
    }

    private suspend fun writePacket(label: String, bytes: ByteArray) {
        writeMutex.withLock {
            val out = socket?.outputStream ?: return
            try {
                out.write(bytes)
                out.flush()
                onTrace("TX", label, bytes)
            } catch (e: IOException) {
                Log.e(TAG, "AACP write failed ($label): ${e.message}")
            }
        }
    }

    private fun readLoop(sock: BluetoothSocket) {
        val input = sock.inputStream
        val buffer = ByteArray(1024)
        while (sock.isConnected) {
            val read = input.read(buffer)
            if (read <= 0) break
            rxBytesReceivedInSession += read
            val frames = framer.feed(buffer, read)
            if (frames.isEmpty()) {
                onTrace("RX-RAW", "Unframed ($read B)", buffer.copyOfRange(0, read))
            }
            for (frame in frames) {
                val event = AacpCodec.decodeNotification(frame)
                val summary = when (event) {
                    is AacpEvent.ConnectedDevicesChanged -> "ConnectedDevices(${event.activeDeviceCount} peer(s))"
                    is AacpEvent.AudioOwnershipChanged ->
                        "AudioOwnership(${event.activeSourceMac ?: "flag"}, type=${event.sourceType})"
                    is AacpEvent.PeerStatusChanged -> "PeerStatus(0x${event.statusCode.toString(16)})"
                    else -> event::class.simpleName ?: "Event"
                }
                onTrace("RX", summary, frame)
                onEvent(event)
            }
        }
    }

    private fun closeSocketQuietly() {
        runCatching { socket?.close() }
        socket = null
    }
}
