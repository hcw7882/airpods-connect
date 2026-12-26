package com.hcw7882.airpodsconnect.audio

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.hcw7882.airpodsconnect.protocol.AirPodsState
import com.hcw7882.airpodsconnect.protocol.AutoHandoffEngine
import com.hcw7882.airpodsconnect.protocol.BleProximityReport
import com.hcw7882.airpodsconnect.protocol.EarPlacement
import com.hcw7882.airpodsconnect.protocol.MultipointOwnershipEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Software Auto-Handoff + decoupled Fast Multipoint 0x06 OwnsConnection controller:
 * - True 2-Device Multipoint: claims 0x06=1 immediately when local playback/call starts and
 *   debounces pause/stop by multipointReleaseDelaySec (default 3s) before releasing 0x06=0
 *   without disconnecting A2DP or tearing down ACL.
 * - Legacy Software Auto-Handoff: Pull-on-Play / Pull-on-Call + optional 1/3/5 min A2DP release.
 */
class AutoHandoffController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val getState: () -> AirPodsState,
    private val findBondedAirPods: () -> BluetoothDevice?,
    private val isAppleVendorIdActive: () -> Boolean,
    private val onPullRequested: (device: BluetoothDevice, trigger: AutoHandoffEngine.HandoffTrigger, privilegedConnected: Boolean) -> Unit,
    private val onIdleReleaseRequested: (idleDurationMs: Long, privilegedDisconnected: Boolean) -> Unit,
    private val onOwnsConnectionRequested: (owns: Boolean, reason: String) -> Unit = { _, _ -> },
    private val onMultipointFastReleaseRequested: (delaySec: Int) -> Unit = {},
) {
    companion object {
        private const val TAG = "AirPodsConnect"
        private const val DRAIN_GRACE_MS = 5_000L
        private const val DRAIN_POLL_MS = 1_000L
    }

    private val engine = AutoHandoffEngine()
    private val ownershipEngine = MultipointOwnershipEngine()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val btAdapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    private var a2dpProxy: BluetoothA2dp? = null
    private var hfpProxy: BluetoothHeadset? = null
    private var idleTimerJob: Job? = null
    private var multipointReleaseJob: Job? = null
    private var audioDrainWatchJob: Job? = null
    private var started = false

    @Volatile private var lastVerifiedBleSeenMs: Long? = null
    @Volatile private var bleNearbyOrInEar: Boolean = false
    @Volatile private var playbackActiveFromCallback: Boolean = false
    @Volatile private var callbackPausedAtMs: Long = 0L

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = proxy as? BluetoothA2dp
                BluetoothProfile.HEADSET -> hfpProxy = proxy as? BluetoothHeadset
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                BluetoothProfile.A2DP -> a2dpProxy = null
                BluetoothProfile.HEADSET -> hfpProxy = null
            }
        }
    }

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            val nowMs = System.currentTimeMillis()
            val relevantActive = configs.any { isRelevantPlaybackConfig(it) }
            val wasActive = playbackActiveFromCallback
            playbackActiveFromCallback = relevantActive
            if (relevantActive) {
                callbackPausedAtMs = 0L
            } else if (wasActive) {
                callbackPausedAtMs = nowMs
            }
            onStateOrPrefsChanged(nowMs)
        }
    }

    private val modeChangedListener = AudioManager.OnModeChangedListener {
        onStateOrPrefsChanged()
    }

    private fun isRelevantPlaybackConfig(cfg: AudioPlaybackConfiguration): Boolean =
        when (cfg.audioAttributes.usage) {
            AudioAttributes.USAGE_MEDIA,
            AudioAttributes.USAGE_GAME,
            AudioAttributes.USAGE_ASSISTANT,
            AudioAttributes.USAGE_UNKNOWN -> true
            else -> false
        }

    fun start() {
        if (started) return
        started = true
        val initialActive = runCatching {
            audioManager?.activePlaybackConfigurations.orEmpty().any { isRelevantPlaybackConfig(it) }
        }.getOrDefault(false)
        playbackActiveFromCallback = initialActive
        callbackPausedAtMs = 0L
        btAdapter?.getProfileProxy(context, profileListener, BluetoothProfile.A2DP)
        btAdapter?.getProfileProxy(context, profileListener, BluetoothProfile.HEADSET)
        audioManager?.registerAudioPlaybackCallback(playbackCallback, mainHandler)
        audioManager?.addOnModeChangedListener(callbackExecutor, modeChangedListener)
    }

    fun release() {
        if (!started) return
        started = false
        idleTimerJob?.cancel()
        idleTimerJob = null
        multipointReleaseJob?.cancel()
        multipointReleaseJob = null
        audioDrainWatchJob?.cancel()
        audioDrainWatchJob = null
        audioManager?.unregisterAudioPlaybackCallback(playbackCallback)
        audioManager?.removeOnModeChangedListener(modeChangedListener)
        a2dpProxy?.let { btAdapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
        hfpProxy?.let { btAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        a2dpProxy = null
        hfpProxy = null
        callbackExecutor.shutdownNow()
        callbackPausedAtMs = 0L
        playbackActiveFromCallback = false
        ownershipEngine.reset()
        engine.reset()
    }

    private fun isMediaCurrentlyPlaying(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (playbackActiveFromCallback) return true
        val musicActive = audioManager?.isMusicActive == true
        if (!musicActive) {
            callbackPausedAtMs = 0L
            return false
        }
        val pausedAt = callbackPausedAtMs
        if (pausedAt != 0L && (nowMs - pausedAt) in 0L..DRAIN_GRACE_MS) {
            // AudioFlinger / BT A2DP offload drain can keep isMusicActive true briefly after pause
            return false
        }
        return true
    }

    private fun isCallCurrentlyActive(): Boolean {
        val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }

    fun isLocalAudioActive(): Boolean = isCallCurrentlyActive() || isMediaCurrentlyPlaying()

    fun onRemotePeerClaimed() {
        multipointReleaseJob?.cancel()
        multipointReleaseJob = null
        ownershipEngine.onRemotePeerClaimed()
    }

    fun onOwnershipConfirmed(owns: Boolean) {
        ownershipEngine.onOwnershipConfirmed(owns)
        val nowMs = System.currentTimeMillis()
        if (owns) {
            scheduleMultipointReleaseIfNeeded(nowMs, getState().preferences.multipointReleaseDelaySec)
        } else {
            multipointReleaseJob?.cancel()
            multipointReleaseJob = null
        }
    }

    fun pauseLocalMediaPlayback(): Boolean {
        val am = audioManager ?: return false
        if (!am.isMusicActive && !playbackActiveFromCallback) return false
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        Log.i(TAG, "AutoHandoff: dispatched KEYCODE_MEDIA_PAUSE after remote audio claim")
        return true
    }

    fun dispatchMediaPause(): Boolean {
        audioManager ?: return false
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        return true
    }

    fun dispatchMediaPlay(): Boolean {
        audioManager ?: return false
        dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        return true
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val am = audioManager ?: return
        val eventTime = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_UP, keyCode, 0))
    }

    fun onVerifiedBleReport(report: BleProximityReport, nowMs: Long = System.currentTimeMillis()) {
        if (!report.verifiedByIrk) return
        lastVerifiedBleSeenMs = nowMs
        bleNearbyOrInEar = report.leftInEar ||
            report.rightInEar ||
            !report.leftInCase ||
            !report.rightInCase ||
            report.lidOpen
        onStateOrPrefsChanged(nowMs)
    }

    fun onStateOrPrefsChanged(nowMs: Long = System.currentTimeMillis()) {
        if (!started) return
        val state = getState()
        val prefs = state.preferences
        val bondedDevice = findBondedAirPods()
        val isCallActive = isCallCurrentlyActive()
        val isMediaPlaying = isMediaCurrentlyPlaying(nowMs)
        val isAudioConnectedHere = state.a2dpConnected || state.hfpConnected
        val isMultipointLive = isAppleVendorIdActive() ||
            state.connectedPeers.size >= 2 ||
            state.connectedPeerCount >= 2
        val bothInCase = state.earState.left == EarPlacement.IN_CASE &&
            state.earState.right == EarPlacement.IN_CASE
        val isInEarOrConnected = state.earState.anyInEar ||
            (!bothInCase && (state.a2dpConnected || state.hfpConnected || state.isAacpConnected))

        // Poll AudioManager.isMusicActive for players that omit AudioPlaybackConfiguration callbacks
        if (!playbackActiveFromCallback && callbackPausedAtMs == 0L && (audioManager?.isMusicActive == true)) {
            startAudioDrainWatcher()
        } else if (audioDrainWatchJob != null && (!isMediaPlaying || playbackActiveFromCallback)) {
            audioDrainWatchJob?.cancel()
            audioDrainWatchJob = null
        }

        // Fast Multipoint ownership engine (decoupled from legacy A2DP idle hand-back)
        val ownershipSnapshot = MultipointOwnershipEngine.OwnershipSnapshot(
            nowMs = nowMs,
            isAacpConnected = state.isAacpConnected,
            isMultipointLive = isMultipointLive,
            isInEarOrConnected = isInEarOrConnected,
            isMediaPlaying = isMediaPlaying,
            isCallActive = isCallActive,
            multipointState = state.multipointState,
            releaseDelaySec = prefs.multipointReleaseDelaySec,
        )
        when (val ownershipAction = ownershipEngine.evaluate(ownershipSnapshot)) {
            is MultipointOwnershipEngine.OwnershipAction.ClaimOwnership -> {
                multipointReleaseJob?.cancel()
                multipointReleaseJob = null
                onOwnsConnectionRequested(true, ownershipAction.reason)
            }
            is MultipointOwnershipEngine.OwnershipAction.ReleaseOwnership -> {
                multipointReleaseJob?.cancel()
                multipointReleaseJob = null
                onMultipointFastReleaseRequested(ownershipAction.delaySec)
            }
            MultipointOwnershipEngine.OwnershipAction.None -> {
                scheduleMultipointReleaseIfNeeded(nowMs, prefs.multipointReleaseDelaySec)
            }
        }

        // Legacy Software Auto-Handoff engine (pull-on-play / optional 1/3/5 min A2DP release)
        val snapshot = AutoHandoffEngine.HandoffSnapshot(
            nowMs = nowMs,
            isBonded = bondedDevice != null,
            isAudioConnectedHere = isAudioConnectedHere,
            isMediaPlaying = isMediaPlaying,
            isCallActive = isCallActive,
            lastVerifiedBleSeenMs = lastVerifiedBleSeenMs,
            bleNearbyOrInEar = bleNearbyOrInEar,
            pullEnabled = prefs.autoHandoffPullOnPlay,
            recencyWindowMs = prefs.autoHandoffRecencySec.coerceAtLeast(10) * 1_000L,
            idleHandBackTimeoutMs = prefs.idleHandBackTimeout.durationMs,
        )

        when (val action = engine.evaluate(snapshot)) {
            is AutoHandoffEngine.HandoffAction.PullAudioToThisPhone -> {
                idleTimerJob?.cancel()
                val device = bondedDevice ?: return
                val connected = connectAudioProfiles(device)
                Log.i(TAG, "AutoHandoff: pull requested (${action.trigger}), privilegedConnected=$connected")
                onPullRequested(device, action.trigger, connected)
            }
            is AutoHandoffEngine.HandoffAction.ReleaseIdleAudio -> {
                idleTimerJob?.cancel()
                if (state.isAacpConnected && !ownershipEngine.isReleased()) {
                    onOwnsConnectionRequested(false, "idle timeout (${action.idleDurationMs / 1000}s)")
                }
                val disconnected = bondedDevice?.let { disconnectAudioProfiles(it) } ?: false
                Log.i(TAG, "AutoHandoff: idle release after ${action.idleDurationMs}ms, privilegedDisconnected=$disconnected")
                onIdleReleaseRequested(action.idleDurationMs, disconnected)
            }
            AutoHandoffEngine.HandoffAction.None -> {
                scheduleIdleTimerIfNeeded(nowMs, prefs.idleHandBackTimeout.durationMs)
            }
        }
    }

    fun connectAudioProfiles(device: BluetoothDevice): Boolean {
        val okA2dp = invokeProfileMethod(a2dpProxy, "connect", device)
        val okHfp = invokeProfileMethod(hfpProxy, "connect", device)
        return okA2dp || okHfp
    }

    fun disconnectAudioProfiles(device: BluetoothDevice): Boolean {
        val okA2dp = invokeProfileMethod(a2dpProxy, "disconnect", device)
        val okHfp = invokeProfileMethod(hfpProxy, "disconnect", device)
        return okA2dp || okHfp
    }

    private fun startAudioDrainWatcher() {
        if (audioDrainWatchJob?.isActive == true) return
        audioDrainWatchJob = scope.launch {
            while (isActive && started) {
                delay(DRAIN_POLL_MS)
                val musicActive = audioManager?.isMusicActive == true
                if (!musicActive) {
                    audioDrainWatchJob = null
                    onStateOrPrefsChanged(System.currentTimeMillis())
                    break
                }
            }
        }
    }

    private fun scheduleMultipointReleaseIfNeeded(nowMs: Long, delaySec: Int) {
        multipointReleaseJob?.cancel()
        val remaining = ownershipEngine.remainingReleaseMs(nowMs, delaySec) ?: return
        multipointReleaseJob = scope.launch {
            delay(remaining.coerceAtLeast(100L))
            onStateOrPrefsChanged(System.currentTimeMillis())
        }
    }

    private fun scheduleIdleTimerIfNeeded(nowMs: Long, timeoutMs: Long) {
        idleTimerJob?.cancel()
        val remaining = engine.remainingIdleMs(nowMs, timeoutMs) ?: return
        idleTimerJob = scope.launch {
            delay(remaining.coerceAtLeast(500L))
            onStateOrPrefsChanged(System.currentTimeMillis())
        }
    }

    private fun invokeProfileMethod(proxy: Any?, methodName: String, device: BluetoothDevice): Boolean {
        if (proxy == null) return false
        return runCatching {
            val m = proxy.javaClass.getMethod(methodName, BluetoothDevice::class.java)
            (m.invoke(proxy, device) as? Boolean) ?: true
        }.onFailure {
            Log.d(TAG, "AutoHandoff profile $methodName skipped (requires BLUETOOTH_PRIVILEGED): ${it.message}")
        }.getOrDefault(false)
    }
}
