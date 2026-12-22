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
import android.util.Log
import com.hcw7882.airpodsconnect.protocol.AirPodsState
import com.hcw7882.airpodsconnect.protocol.AutoHandoffEngine
import com.hcw7882.airpodsconnect.protocol.BleProximityReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Software Auto-Handoff controller (works on any AirPods firmware without VendorID 0x004C spoofing):
 * - Pull-on-Play / Pull-on-Call via AudioPlaybackCallback & OnModeChangedListener
 * - Idle Hand-Back timer releasing A2DP/HFP/AACP so paired Apple devices can reclaim audio
 */
class AutoHandoffController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val getState: () -> AirPodsState,
    private val findBondedAirPods: () -> BluetoothDevice?,
    private val onPullRequested: (device: BluetoothDevice, trigger: AutoHandoffEngine.HandoffTrigger, privilegedConnected: Boolean) -> Unit,
    private val onIdleReleaseRequested: (idleDurationMs: Long, privilegedDisconnected: Boolean) -> Unit,
) {
    companion object {
        private const val TAG = "AirPodsConnect"
    }

    private val engine = AutoHandoffEngine()
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val btAdapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackExecutor = Executors.newSingleThreadExecutor()

    private var a2dpProxy: BluetoothA2dp? = null
    private var hfpProxy: BluetoothHeadset? = null
    private var idleTimerJob: Job? = null
    private var started = false

    @Volatile private var lastVerifiedBleSeenMs: Long? = null
    @Volatile private var bleNearbyOrInEar: Boolean = false
    @Volatile private var playbackActiveFromCallback: Boolean = false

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
            val relevantActive = configs.any { cfg ->
                when (cfg.audioAttributes.usage) {
                    AudioAttributes.USAGE_MEDIA,
                    AudioAttributes.USAGE_GAME,
                    AudioAttributes.USAGE_ASSISTANT -> true
                    else -> false
                }
            }
            playbackActiveFromCallback = relevantActive
            onStateOrPrefsChanged()
        }
    }

    private val modeChangedListener = AudioManager.OnModeChangedListener {
        onStateOrPrefsChanged()
    }

    fun start() {
        if (started) return
        started = true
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
        audioManager?.unregisterAudioPlaybackCallback(playbackCallback)
        audioManager?.removeOnModeChangedListener(modeChangedListener)
        a2dpProxy?.let { btAdapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
        hfpProxy?.let { btAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        a2dpProxy = null
        hfpProxy = null
        callbackExecutor.shutdownNow()
        engine.reset()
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
        val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
        val isCallActive = mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        val isMediaPlaying = playbackActiveFromCallback || (audioManager?.isMusicActive == true)
        val isAudioConnectedHere = state.a2dpConnected || state.hfpConnected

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
