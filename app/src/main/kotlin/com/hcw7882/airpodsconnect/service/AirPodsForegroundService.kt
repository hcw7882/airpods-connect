package com.hcw7882.airpodsconnect.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.hcw7882.airpodsconnect.AirPodsApplication
import com.hcw7882.airpodsconnect.MainActivity
import com.hcw7882.airpodsconnect.audio.AutoHandoffController
import com.hcw7882.airpodsconnect.audio.ConversationalAwarenessDucker
import com.hcw7882.airpodsconnect.audio.EarDetectionRouter
import com.hcw7882.airpodsconnect.overlay.FastPairBannerNotifier
import com.hcw7882.airpodsconnect.overlay.PopupOverlayManager
import com.hcw7882.airpodsconnect.protocol.*
import com.hcw7882.airpodsconnect.storage.AppPreferencesStore
import com.hcw7882.airpodsconnect.storage.KeyStoreKeyManager
import com.hcw7882.airpodsconnect.storage.WidgetSnapshotStore
import com.hcw7882.airpodsconnect.system.SystemMetadataPublisher
import com.hcw7882.airpodsconnect.transport.AacpSessionManager
import com.hcw7882.airpodsconnect.transport.AttOnDemandClient
import com.hcw7882.airpodsconnect.transport.BleContinuityScanner
import com.hcw7882.airpodsconnect.transport.toDetailedString
import com.hcw7882.airpodsconnect.widget.AirPodsGlanceWidget
import kotlinx.coroutines.*

/**
 * Persistent foreground service coordinating AACP (0x1001), on-demand ATT (0x001f),
 * IRK+ENC-backed 1% BLE Continuity fallback, Fast Pair / Case-Open / Dynamic-Island popups,
 * Conversational Awareness media ducking, privileged ear-detection routing,
 * Software Auto-Handoff, 2-Device Multipoint takeover handling, smart battery alerts,
 * and Jetpack Glance widget updates.
 */
class AirPodsForegroundService : Service(), AirPodsCommandHandler {

    companion object {
        private const val TAG = "AirPodsConnect"
        private const val NOTIFICATION_ID = 1001
        private const val ALERT_NOTIFICATION_BASE_ID = 2000
        private const val PENDING_MODE_TTL_MS = 15_000L
        private const val CLICK_HOLD_CONFIRM_TIMEOUT_MS = 1_800L

        const val ACTION_START_AND_CONNECT = "com.hcw7882.airpodsconnect.ACTION_START_AND_CONNECT"
        const val ACTION_PROFILE_STATE = "com.hcw7882.airpodsconnect.ACTION_PROFILE_STATE"
        const val ACTION_CYCLE_MODE = "com.hcw7882.airpodsconnect.ACTION_CYCLE_MODE"
        const val ACTION_SET_MODE = "com.hcw7882.airpodsconnect.ACTION_SET_MODE"
        const val ACTION_TAKE_BACK_AUDIO = "com.hcw7882.airpodsconnect.ACTION_TAKE_BACK_AUDIO"

        const val EXTRA_DEVICE_ADDRESS = "extra_device_address"
        const val EXTRA_PROFILE_TYPE = "extra_profile_type"
        const val EXTRA_PROFILE_CONNECTED = "extra_profile_connected"
        const val EXTRA_LISTENING_MODE = "extra_listening_mode"

        fun startAndConnect(context: Context, macAddress: String? = null) {
            val intent = Intent(context, AirPodsForegroundService::class.java).apply {
                action = ACTION_START_AND_CONNECT
                if (macAddress != null) putExtra(EXTRA_DEVICE_ADDRESS, macAddress)
            }
            context.startForegroundService(intent)
        }

        fun notifyProfileState(context: Context, macAddress: String, profileType: Int, connected: Boolean) {
            val intent = Intent(context, AirPodsForegroundService::class.java).apply {
                action = ACTION_PROFILE_STATE
                putExtra(EXTRA_DEVICE_ADDRESS, macAddress)
                putExtra(EXTRA_PROFILE_TYPE, profileType)
                putExtra(EXTRA_PROFILE_CONNECTED, connected)
            }
            context.startForegroundService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var prefsStore: AppPreferencesStore
    private lateinit var keyManager: KeyStoreKeyManager
    private lateinit var sessionManager: AacpSessionManager
    private lateinit var attClient: AttOnDemandClient
    private lateinit var bleScanner: BleContinuityScanner
    private lateinit var earRouter: EarDetectionRouter
    private lateinit var caDucker: ConversationalAwarenessDucker
    private lateinit var popupManager: PopupOverlayManager
    private lateinit var autoHandoff: AutoHandoffController
    private val popupTrigger = PopupTriggerEngine()
    private val batteryAlertEngine = BatteryAlertEngine()

    private var widgetRefreshJob: Job? = null
    private var clickHoldConfirmJob: Job? = null

    @Volatile private var cachedKeys: AirPodsKeys? = null
    @Volatile private var pendingListeningMode: Pair<ListeningMode, Long>? = null

    override fun onCreate() {
        super.onCreate()
        prefsStore = AppPreferencesStore(this)
        keyManager = KeyStoreKeyManager(this)
        cachedKeys = keyManager.loadKeys()

        val initialPrefs = prefsStore.load()
        AirPodsServiceBus.updateState {
            it.copy(
                serviceRunning = true,
                hasStoredKeys = cachedKeys != null,
                preferences = initialPrefs,
            )
        }

        attClient = AttOnDemandClient(context = this)
        caDucker = ConversationalAwarenessDucker(this, serviceScope)
        popupManager = PopupOverlayManager(this, serviceScope)
        earRouter = EarDetectionRouter(this) { suspended ->
            sessionManager.setInternalAudioSuspension(suspended)
        }

        autoHandoff = AutoHandoffController(
            context = this,
            scope = serviceScope,
            getState = { AirPodsServiceBus.state.value },
            findBondedAirPods = { findBondedAirPods() },
            onPullRequested = { device, trigger, privilegedConnected ->
                sessionManager.connect(device)
                val statusMsg = if (privilegedConnected) {
                    "Auto-pulled (${trigger.name.lowercase()})"
                } else {
                    "Requested connect (install :ksu-systemapp for silent A2DP pull)"
                }
                AirPodsServiceBus.updateState { it.copy(handoffStatus = statusMsg) }
                AirPodsServiceBus.appendTrace("SYS", statusMsg, device.address)
            },
            onIdleReleaseRequested = { idleMs, _ ->
                // Preserve ADR-004: ensure internal suspension is false so ACL releases cleanly
                sessionManager.setInternalAudioSuspension(false)
                sessionManager.disconnect(stopAutoReconnect = true)
                val msg = "Released idle link after ${idleMs / 1000}s"
                AirPodsServiceBus.updateState { it.copy(handoffStatus = msg) }
                AirPodsServiceBus.appendTrace("SYS", msg, "")
            },
        )

        sessionManager = AacpSessionManager(
            context = this,
            scope = serviceScope,
            getHandshakeProfile = { AirPodsServiceBus.state.value.preferences.handshakeProfile },
            onConnected = { device, ctorIdx ->
                @SuppressLint("MissingPermission")
                val name = runCatching { device.name }.getOrNull() ?: "AirPods Pro 2"
                AirPodsServiceBus.appendTrace("SYS", "AACP Connected (ctor #$ctorIdx)", device.address)
                AirPodsServiceBus.updateState {
                    it.copy(
                        deviceName = name,
                        macAddress = device.address,
                        connectionSource = ConnectionSource.AACP_ACTIVE,
                        lastError = null,
                    )
                }
                val prefs = AirPodsServiceBus.state.value.preferences
                if (popupTrigger.onActiveConnect(System.currentTimeMillis(), popupManager.isScreenInteractive(), prefs)) {
                    popupManager.show(prefs.popupStyle)
                }
                autoHandoff.onStateOrPrefsChanged()
                refreshNotificationAndWidget()
            },
            onHandshakeComplete = {
                flushPendingListeningModeIfValid()
            },
            onDisconnected = { error ->
                if (error != null) {
                    AirPodsServiceBus.appendTrace("SYS", "AACP Disconnected", error)
                }
                caDucker.release()
                AirPodsServiceBus.updateState {
                    it.copy(
                        connectionSource = if (it.battery.casePercent != null) ConnectionSource.BLE_PASSIVE else ConnectionSource.NONE,
                        speechDetected = false,
                        lastError = error,
                    )
                }
                autoHandoff.onStateOrPrefsChanged()
                refreshNotificationAndWidget()
            },
            onEvent = { event -> handleAacpEvent(event) },
            onTrace = { dir, summary, bytes ->
                AirPodsServiceBus.appendTrace(dir, summary, bytes.toHexString())
            },
        )

        bleScanner = BleContinuityScanner(
            context = this,
            getIrk = { cachedKeys?.irk },
            getEncKey = { cachedKeys?.encKey },
            onReport = { report -> handleBleReport(report) },
        )

        AirPodsServiceBus.commandHandler = this

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        bleScanner.start()
        autoHandoff.start()
        scheduleWidgetRefresh()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CYCLE_MODE -> cycleListeningMode()
            ACTION_SET_MODE -> handleSetModeIntent(intent)
            ACTION_TAKE_BACK_AUDIO -> takeBackAudio()
            ACTION_PROFILE_STATE -> handleProfileIntent(intent)
            ACTION_START_AND_CONNECT, null -> {
                val addr = intent?.getStringExtra(EXTRA_DEVICE_ADDRESS)
                if (addr != null) connectByAddress(addr) else connectPreferredAirPods()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        clickHoldConfirmJob?.cancel()
        widgetRefreshJob?.cancel()
        popupManager.dismiss()
        FastPairBannerNotifier.cancelTakeover(this)
        caDucker.release()
        earRouter.release()
        autoHandoff.release()
        bleScanner.stop()
        sessionManager.disconnect(stopAutoReconnect = true)
        AirPodsServiceBus.commandHandler = null
        AirPodsServiceBus.updateState {
            it.copy(serviceRunning = false, connectionSource = ConnectionSource.NONE)
        }
        WidgetSnapshotStore.save(this, AirPodsServiceBus.state.value)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleSetModeIntent(intent: Intent) {
        val modeName = intent.getStringExtra(EXTRA_LISTENING_MODE) ?: return
        val mode = runCatching { ListeningMode.valueOf(modeName) }.getOrNull() ?: return
        if (AirPodsServiceBus.state.value.isAacpConnected) {
            setListeningMode(mode)
        } else {
            // Queue requested mode with short TTL so Glance widget / Fast Pair banner cold-start taps apply post-handshake
            pendingListeningMode = mode to (System.currentTimeMillis() + PENDING_MODE_TTL_MS)
            AirPodsServiceBus.appendTrace("SYS", "Queued ListeningMode(${mode.label}) pending AACP connect", "")
            connectPreferredAirPods()
        }
    }

    private fun flushPendingListeningModeIfValid() {
        val queued = pendingListeningMode ?: return
        pendingListeningMode = null
        val (mode, expiresAtMs) = queued
        if (System.currentTimeMillis() <= expiresAtMs) {
            AirPodsServiceBus.appendTrace("SYS", "Flushing queued ListeningMode(${mode.label})", "")
            setListeningMode(mode)
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleProfileIntent(intent: Intent) {
        val address = intent.getStringExtra(EXTRA_DEVICE_ADDRESS) ?: return
        val profileType = intent.getIntExtra(EXTRA_PROFILE_TYPE, -1)
        val connected = intent.getBooleanExtra(EXTRA_PROFILE_CONNECTED, false)

        if (connected) {
            FastPairBannerNotifier.cancelTakeover(this)
            AirPodsServiceBus.updateState { cur ->
                when (profileType) {
                    BluetoothProfile.A2DP -> cur.copy(a2dpConnected = true)
                    BluetoothProfile.HEADSET -> cur.copy(hfpConnected = true)
                    else -> cur
                }
            }
            val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
            val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: return
            sessionManager.onAudioProfileConnected(device)
            autoHandoff.onStateOrPrefsChanged()
        } else {
            onProfileDisconnected(address, profileType)
        }
    }

    override fun onProfileDisconnected(macAddress: String, profileType: Int) {
        val prevState = AirPodsServiceBus.state.value
        AirPodsServiceBus.updateState { cur ->
            when (profileType) {
                BluetoothProfile.A2DP -> cur.copy(a2dpConnected = false)
                BluetoothProfile.HEADSET -> cur.copy(hfpConnected = false)
                else -> cur.copy(a2dpConnected = false, hfpConnected = false)
            }
        }
        val state = AirPodsServiceBus.state.value

        if (
            profileType == BluetoothProfile.A2DP &&
            prevState.isAacpConnected &&
            !earRouter.isAudioSuspendedToSpeaker &&
            state.connectedPeerCount >= 2
        ) {
            AirPodsServiceBus.updateState { it.copy(multipointState = MultipointState.OTHER_DEVICE_ACTIVE) }
            showTakeoverPrompt(AirPodsServiceBus.state.value)
        }

        autoHandoff.onStateOrPrefsChanged()
        if (!state.a2dpConnected && !state.hfpConnected) {
            // Both audio profiles dropped -> trigger 3.5s multi-device ACL release timer (ADR-004)
            sessionManager.onAudioProfilesDisconnected()
        }
    }

    private fun handleBleReport(report: BleProximityReport) {
        val nowMs = System.currentTimeMillis()
        val prefs = AirPodsServiceBus.state.value.preferences
        if (!AirPodsServiceBus.state.value.isAacpConnected) {
            AirPodsServiceBus.updateState {
                it.copy(
                    connectionSource = ConnectionSource.BLE_PASSIVE,
                    battery = report.battery,
                    lidOpen = if (report.lidStateReliable) report.lidOpen else it.lidOpen,
                    bleVerifiedByIrk = report.verifiedByIrk,
                    bleBatteryPrecise = report.preciseBattery,
                )
            }
            if (report.verifiedByIrk) {
                dispatchBatteryAlerts(report.battery, prefs.batteryAlertsEnabled)
            }
            refreshNotificationAndWidget()
        } else {
            AirPodsServiceBus.updateState {
                it.copy(
                    lidOpen = if (report.lidStateReliable) report.lidOpen else it.lidOpen,
                    bleVerifiedByIrk = report.verifiedByIrk,
                    bleBatteryPrecise = report.preciseBattery,
                )
            }
        }

        if (report.verifiedByIrk) {
            autoHandoff.onVerifiedBleReport(report, nowMs)
        }

        if (popupTrigger.onBleReport(report, nowMs, popupManager.isScreenInteractive(), prefs)) {
            popupManager.show(prefs.popupStyle)
        }
    }

    @SuppressLint("MissingPermission")
    private fun findBondedAirPods(): BluetoothDevice? {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        return adapter.bondedDevices.orEmpty().firstOrNull {
            it.name?.contains("AirPods", ignoreCase = true) == true
        }
    }

    override fun connectPreferredAirPods() {
        val target = findBondedAirPods()
        if (target != null) {
            sessionManager.connect(target)
        } else {
            AirPodsServiceBus.updateState {
                it.copy(lastError = "No bonded AirPods found in Bluetooth settings")
            }
        }
    }

    override fun disconnectAndReleaseAcl() {
        sessionManager.disconnect(stopAutoReconnect = true)
    }

    override fun takeBackAudio() {
        FastPairBannerNotifier.cancelTakeover(this)
        val bonded = findBondedAirPods()
        val state = AirPodsServiceBus.state.value
        if (state.isAacpConnected) {
            sessionManager.sendClaimAudio()
        }
        val privileged = bonded?.let { autoHandoff.connectAudioProfiles(it) } ?: false
        if (!state.isAacpConnected) {
            connectPreferredAirPods()
        }
        AirPodsServiceBus.updateState {
            it.copy(
                handoffStatus = if (privileged || state.isAacpConnected) {
                    "Requested audio ownership back"
                } else {
                    "Reconnect triggered (install :ksu-systemapp for silent A2DP pull)"
                }
            )
        }
        AirPodsServiceBus.appendTrace("SYS", "Take Back audio requested", bonded?.address ?: "")
    }

    @SuppressLint("MissingPermission")
    private fun connectByAddress(address: String) {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: return
        sessionManager.connect(device)
    }

    override fun setListeningMode(mode: ListeningMode) {
        val allowOffConfirmed = AirPodsServiceBus.state.value.features.allowOffOption
        sessionManager.sendListeningMode(mode, allowOffConfirmed)
    }

    override fun cycleListeningMode() {
        val state = AirPodsServiceBus.state.value
        val next = state.listeningMode.nextCycleMode(state.features.listeningModeCycleMask)
        setListeningMode(next)
    }

    override fun setFeatureToggle(cmdId: Byte, enabled: Boolean) =
        sessionManager.sendFeatureToggle(cmdId, enabled)

    override fun setAutoAncStrength(strength: Int) =
        sessionManager.sendAutoAncStrength(strength)

    override fun setToneVolume(volume: Int) =
        sessionManager.sendToneVolume(volume)

    override fun setMicSelection(mic: MicSelection) =
        sessionManager.sendMicSelection(mic)

    override fun setListeningModeCycleMask(mask: Int) =
        sessionManager.sendListeningModeCycleMask(mask)

    override fun renameAirPods(newName: String) {
        val trimmed = newName.trim().take(32)
        if (trimmed.isNotBlank()) {
            sessionManager.sendRename(trimmed)
        }
    }

    override fun setClickHoldMode(right: ClickHoldAction, left: ClickHoldAction) {
        AirPodsServiceBus.updateState { it.copy(clickHoldNotice = null) }
        sessionManager.sendClickHoldMode(right, left)

        // Confirmation-guarded timeout: never mutate state optimistically; warn if firmware ignores 0x16
        clickHoldConfirmJob?.cancel()
        clickHoldConfirmJob = serviceScope.launch {
            delay(CLICK_HOLD_CONFIRM_TIMEOUT_MS)
            val cur = AirPodsServiceBus.state.value.features
            if (cur.rightClickHoldAction != right || cur.leftClickHoldAction != left) {
                AirPodsServiceBus.updateState {
                    it.copy(
                        clickHoldNotice = "No confirmation echo for 0x16 — your current AirPods firmware may ignore press-and-hold remaps."
                    )
                }
            }
        }
    }

    override fun setPressSpeed(speed: PressSpeed) =
        sessionManager.sendPressSpeed(speed)

    override fun setHoldDuration(duration: HoldDuration) =
        sessionManager.sendHoldDuration(duration)

    override fun setVolumeSwipeSpeed(speed: VolumeSwipeSpeed) =
        sessionManager.sendVolumeSwipeSpeed(speed)

    override fun setCallControlMode(mode: CallControlMode) =
        sessionManager.sendCallControlMode(mode)

    override fun updatePreferences(prefs: AppPreferences) {
        prefsStore.save(prefs)
        AirPodsServiceBus.updateState { it.copy(preferences = prefs) }
        autoHandoff.onStateOrPrefsChanged()
    }

    override fun previewPopup(style: PopupStyle) {
        popupManager.show(style, forcePreview = true)
    }

    override suspend fun readAttHandle(handle: AttHandle): Result<ByteArray> {
        val device = sessionManager.getActiveDevice()
            ?: return Result.failure(IllegalStateException("Connect AirPods over AACP first"))
        val res = attClient.readHandle(device, handle)
        res.onSuccess { bytes ->
            AirPodsServiceBus.appendTrace("RX", "ATT ${handle.label} (0x${handle.handle.toString(16)})", bytes.toHexString())
        }.onFailure { err ->
            val detail = if (err.message?.startsWith("ATT L2CAP connect() failed") == true) {
                err.message!!
            } else {
                err.toDetailedString()
            }
            AirPodsServiceBus.appendTrace("SYS", "ATT ${handle.label} failed", detail)
            AirPodsServiceBus.updateState { it.copy(lastError = detail) }
        }
        return res
    }

    private fun handleAacpEvent(event: AacpEvent) {
        if (event is AacpEvent.ControlStateChanged && event.commandId == AacpCodec.CMD_CLICK_HOLD_MODE) {
            clickHoldConfirmJob?.cancel()
        }

        val prevMultipoint = AirPodsServiceBus.state.value.multipointState
        AirPodsServiceBus.updateState { StateReducer.reduce(it, event) }
        val state = AirPodsServiceBus.state.value

        if (
            prevMultipoint != MultipointState.OTHER_DEVICE_ACTIVE &&
            state.multipointState == MultipointState.OTHER_DEVICE_ACTIVE
        ) {
            showTakeoverPrompt(state)
        } else if (state.multipointState == MultipointState.THIS_DEVICE_ACTIVE) {
            FastPairBannerNotifier.cancelTakeover(this)
        }

        when (event) {
            is AacpEvent.EarDetectionReport -> {
                serviceScope.launch {
                    earRouter.onEarStateChanged(
                        device = sessionManager.getActiveDevice(),
                        newState = state.earState,
                        earDetectionEnabled = state.features.earDetectionEnabled,
                        privilegedSpeakerReroute = state.preferences.privilegedSpeakerRerouteEnabled,
                    )
                }
            }
            is AacpEvent.ConversationalSpeechChanged -> {
                caDucker.onSpeechStateChanged(
                    speaking = event.speaking,
                    enabled = state.preferences.conversationalDuckingEnabled,
                    bothInEar = state.earState.bothInEar,
                    requireBothInEar = state.preferences.conversationalDuckOnlyBothInEar,
                )
            }
            is AacpEvent.BatteryReport -> {
                sessionManager.getActiveDevice()?.let { dev ->
                    SystemMetadataPublisher.publishBattery(dev, state.battery)
                }
                dispatchBatteryAlerts(state.battery, state.preferences.batteryAlertsEnabled)
            }
            is AacpEvent.KeysReceived -> {
                cachedKeys = event.keys
                runCatching { keyManager.saveKeys(event.keys) }
                    .onSuccess { Log.i(TAG, "Saved AirPods IRK/ENC keys into Android Keystore") }
            }
            else -> Unit
        }
        refreshNotificationAndWidget()
    }

    private fun showTakeoverPrompt(state: AirPodsState) {
        if (state.preferences.popupStyle == PopupStyle.DYNAMIC_ISLAND) {
            popupManager.showTakeoverPill(state.deviceName) { takeBackAudio() }
        } else {
            FastPairBannerNotifier.showTakeover(this, state)
        }
    }

    private fun dispatchBatteryAlerts(battery: BatteryState, enabled: Boolean) {
        val alerts = batteryAlertEngine.evaluate(battery, enabled)
        if (alerts.isEmpty()) return

        val nm = getSystemService(NotificationManager::class.java) ?: return
        val openAppIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        for (alert in alerts) {
            val (idOffset, title, body) = when (alert) {
                is BatteryAlert.LowBattery -> Triple(
                    alert.component.ordinal + 1,
                    "${alert.component.label} Low (${alert.percent}%)",
                    "Consider charging your ${alert.component.label.lowercase()} soon.",
                )
                is BatteryAlert.FullyCharged -> Triple(
                    alert.component.ordinal + 10,
                    "${alert.component.label} Fully Charged",
                    "${alert.component.label} reached 100%.",
                )
            }
            val notif = NotificationCompat.Builder(this, AirPodsApplication.CHANNEL_ALERTS)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent)
                .build()
            runCatching { nm.notify(ALERT_NOTIFICATION_BASE_ID + idOffset, notif) }
        }
    }

    private fun refreshNotificationAndWidget() {
        val state = AirPodsServiceBus.state.value
        WidgetSnapshotStore.save(this, state)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
        scheduleWidgetRefresh()
    }

    private fun scheduleWidgetRefresh() {
        widgetRefreshJob?.cancel()
        widgetRefreshJob = serviceScope.launch(Dispatchers.IO) {
            delay(250)
            AirPodsGlanceWidget.refreshAll(this@AirPodsForegroundService)
        }
    }

    private fun buildNotification(): Notification {
        val state = AirPodsServiceBus.state.value
        val openAppIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cycleIntent = PendingIntent.getForegroundService(
            this, 1,
            Intent(this, AirPodsForegroundService::class.java).apply { action = ACTION_CYCLE_MODE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val l = state.battery.leftPercent?.let { "$it%" } ?: "--"
        val r = state.battery.rightPercent?.let { "$it%" } ?: "--"
        val c = state.battery.casePercent?.let { "$it%" } ?: "--"
        val subtitle = when (state.connectionSource) {
            ConnectionSource.AACP_ACTIVE -> "L:$l  R:$r  Case:$c  ·  ${state.listeningMode.label}"
            ConnectionSource.BLE_PASSIVE -> {
                val tag = if (state.bleBatteryPrecise) "BLE 1%" else "BLE Idle"
                "$tag  ·  L:$l  R:$r  Case:$c"
            }
            ConnectionSource.NONE -> "Listening for AirPods Pro 2..."
        }

        return NotificationCompat.Builder(this, AirPodsApplication.CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(state.deviceName)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Cycle Mode", cycleIntent)
            .build()
    }
}
