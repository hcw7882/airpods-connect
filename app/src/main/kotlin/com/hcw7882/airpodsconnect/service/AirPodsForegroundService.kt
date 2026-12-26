package com.hcw7882.airpodsconnect.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.provider.Settings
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
import com.hcw7882.airpodsconnect.transport.BleAutoConnectScanner
import com.hcw7882.airpodsconnect.transport.BleContinuityScanner
import com.hcw7882.airpodsconnect.transport.BluetoothProfileConnector
import com.hcw7882.airpodsconnect.transport.OplusConflictDetector
import com.hcw7882.airpodsconnect.transport.VendorIdStatusClient
import com.hcw7882.airpodsconnect.transport.toDetailedString
import com.hcw7882.airpodsconnect.widget.AirPodsGlanceWidget
import kotlinx.coroutines.*

/**
 * Persistent foreground service coordinating AACP (0x1001), on-demand ATT (0x001f),
 * IRK-verified BLE background auto-connect (passive Peer-2 join), IRK+ENC 1% BLE Continuity fallback,
 * Fast Pair / Case-Open / Dynamic-Island popups, Conversational Awareness media ducking,
 * privileged ear-detection routing, Software Auto-Handoff, 2-Device Multipoint takeover handling,
 * smart battery alerts, and Jetpack Glance widget updates.
 */
class AirPodsForegroundService : Service(), AirPodsCommandHandler {

    companion object {
        private const val TAG = "AirPodsConnect"
        private const val NOTIFICATION_ID = 1001
        private const val ALERT_NOTIFICATION_BASE_ID = 2000
        private const val BLE_WAKE_NOTIFICATION_ID = 2050
        private const val OTA_DRIFT_NOTIFICATION_ID = 2060
        private const val RUNTIME_PREFS_NAME = "airpods_connect_runtime"
        private const val KEY_LAST_OTA_DRIFT_ALERT = "last_ota_drift_alert_key"
        private const val PENDING_MODE_TTL_MS = 15_000L
        private const val PASSIVE_JOIN_WINDOW_MS = 15_000L
        private const val BLE_CONNECT_TIMEOUT_MS = 12_000L
        private const val CLICK_HOLD_CONFIRM_TIMEOUT_MS = 1_800L

        const val ACTION_START_AND_CONNECT = "com.hcw7882.airpodsconnect.ACTION_START_AND_CONNECT"
        const val ACTION_PROFILE_STATE = "com.hcw7882.airpodsconnect.ACTION_PROFILE_STATE"
        const val ACTION_CYCLE_MODE = "com.hcw7882.airpodsconnect.ACTION_CYCLE_MODE"
        const val ACTION_SET_MODE = "com.hcw7882.airpodsconnect.ACTION_SET_MODE"
        const val ACTION_TAKE_BACK_AUDIO = "com.hcw7882.airpodsconnect.ACTION_TAKE_BACK_AUDIO"
        const val ACTION_CLAIM_AUDIO = "com.hcw7882.airpodsconnect.ACTION_CLAIM_AUDIO"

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
    private lateinit var profileConnector: BluetoothProfileConnector
    private lateinit var bleAutoConnectScanner: BleAutoConnectScanner
    private lateinit var bleScanner: BleContinuityScanner
    private lateinit var earRouter: EarDetectionRouter
    private lateinit var caDucker: ConversationalAwarenessDucker
    private lateinit var popupManager: PopupOverlayManager
    private lateinit var autoHandoff: AutoHandoffController
    private val inEarPlaybackController = InEarPlaybackController()
    private val popupTrigger = PopupTriggerEngine()
    private val batteryAlertEngine = BatteryAlertEngine()

    private var widgetRefreshJob: Job? = null
    private var clickHoldConfirmJob: Job? = null
    private var bleConnectTimeoutJob: Job? = null

    @Volatile private var cachedKeys: AirPodsKeys? = null
    @Volatile private var pendingListeningMode: Pair<ListeningMode, Long>? = null
    @Volatile private var pendingPassiveAutoConnectUntilMs: Long = 0L
    @Volatile private var internalDisconnectInProgress: Boolean = false

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                syncBleScanners()
            }
        }
    }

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
        profileConnector = BluetoothProfileConnector(context = this)
        profileConnector.start()
        caDucker = ConversationalAwarenessDucker(this, serviceScope)
        popupManager = PopupOverlayManager(this, serviceScope)
        earRouter = EarDetectionRouter(this) { suspended ->
            sessionManager.setInternalAudioSuspension(suspended)
        }

        VendorIdStatusClient.initialize(this)
        VendorIdStatusClient.queryStatus(this)
        serviceScope.launch {
            VendorIdStatusClient.rawStatus.collect { raw ->
                if (raw != null) {
                    AirPodsServiceBus.appendTrace("SYS", "VendorID IPC", raw)
                    maybePostOtaDriftAlert(raw)
                    autoHandoff.onStateOrPrefsChanged()
                }
            }
        }

        autoHandoff = AutoHandoffController(
            context = this,
            scope = serviceScope,
            getState = { AirPodsServiceBus.state.value },
            findBondedAirPods = { findBondedAirPods() },
            isAppleVendorIdActive = { OplusConflictDetector.isAppleVendorIdActive() },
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
                internalDisconnectInProgress = true
                sessionManager.setInternalAudioSuspension(false)
                serviceScope.launch {
                    delay(120)
                    sessionManager.disconnect(stopAutoReconnect = true)
                }
                val msg = "Yielded (0x06=0) & released idle link after ${idleMs / 1000}s"
                AirPodsServiceBus.updateState { it.copy(handoffStatus = msg) }
                AirPodsServiceBus.appendTrace("SYS", msg, "")
            },
            onOwnsConnectionRequested = { owns, reason ->
                if (owns) {
                    inEarPlaybackController.onLocalAudioResumedManually()
                }
                sessionManager.sendOwnsConnection(owns)
                val actionLabel = if (owns) "Claimed audio (0x06=1)" else "Yielded audio (0x06=0)"
                val msg = "$actionLabel: $reason"
                AirPodsServiceBus.updateState { it.copy(handoffStatus = msg) }
                AirPodsServiceBus.appendTrace("SYS", msg, "")
            },
            onMultipointFastReleaseRequested = { delaySec ->
                sessionManager.sendOwnsConnection(false)
                val msg = "Released audio (0x06=0) after ${delaySec}s pause (Multipoint ready)"
                AirPodsServiceBus.updateState { it.copy(handoffStatus = msg) }
                AirPodsServiceBus.appendTrace("SYS", msg, "")
            },
        )

        sessionManager = AacpSessionManager(
            context = this,
            scope = serviceScope,
            getHandshakeProfile = { AirPodsServiceBus.state.value.preferences.handshakeProfile },
            isAppleVendorIdActive = { OplusConflictDetector.isAppleVendorIdActive() },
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
                val passiveJoin = pendingPassiveAutoConnectUntilMs > System.currentTimeMillis()
                pendingPassiveAutoConnectUntilMs = 0L
                if (passiveJoin && !autoHandoff.isLocalAudioActive()) {
                    // Join silently as Peer 2 without stealing audio playing on iPhone
                    sessionManager.sendOwnsConnection(false)
                    autoHandoff.onOwnershipConfirmed(false)
                    val msg = "Joined passively as Peer 2 (0x06=0)"
                    AirPodsServiceBus.updateState {
                        it.copy(
                            handoffStatus = msg,
                            bleLastAutoConnectResult = "Connected passively as Peer 2 (0x06=0)",
                        )
                    }
                    AirPodsServiceBus.appendTrace("SYS", "Passive Peer-2 join: sent OwnsConnection(false) (0x06=0)", "")
                }
                flushPendingListeningModeIfValid()
            },
            onDisconnected = { error ->
                if (error != null) {
                    AirPodsServiceBus.appendTrace("SYS", "AACP Disconnected", error)
                }
                inEarPlaybackController.onDisconnected()
                earRouter.reset()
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
            onSystemTrace = { summary, detail ->
                AirPodsServiceBus.appendTrace("SYS", summary, detail)
            },
        )

        bleAutoConnectScanner = BleAutoConnectScanner(
            context = this,
            getPreferences = { AirPodsServiceBus.state.value.preferences },
            getIrk = { cachedKeys?.irk },
            getEncKey = { cachedKeys?.encKey },
            findBondedAirPods = { findBondedAirPods() },
            isAudioConnected = {
                val s = AirPodsServiceBus.state.value
                s.a2dpConnected || s.hfpConnected
            },
            onScannerStateChanged = { scannerState ->
                AirPodsServiceBus.updateState { it.copy(bleScannerState = scannerState) }
            },
            onProximityReport = { report -> handleBleReport(report) },
            onWakeTriggerConnect = { device, _, nowMs ->
                handleBleWakeTrigger(device, nowMs)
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
        runCatching {
            registerReceiver(btStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        }
        autoHandoff.start()
        syncConnectedAudioProfiles()
        syncBleScanners()
        scheduleWidgetRefresh()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CYCLE_MODE -> cycleListeningMode()
            ACTION_SET_MODE -> handleSetModeIntent(intent)
            ACTION_TAKE_BACK_AUDIO, ACTION_CLAIM_AUDIO -> claimAudioOwnership()
            ACTION_PROFILE_STATE -> handleProfileIntent(intent)
            ACTION_START_AND_CONNECT, null -> {
                val addr = intent?.getStringExtra(EXTRA_DEVICE_ADDRESS)
                if (addr != null) connectByAddress(addr) else connectPreferredAirPods()
            }
        }
        return START_STICKY
    }

    private fun maybePostOtaDriftAlert(rawStatus: String) {
        val hookState = OplusConflictDetector.parseHookState(rawStatus)
        if (hookState != com.hcw7882.airpodsconnect.transport.VendorIdHookState.FAIL_OPEN &&
            hookState != com.hcw7882.airpodsconnect.transport.VendorIdHookState.BYPASSED_CRASH_LOOP
        ) {
            return
        }
        val bootCount = runCatching {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        val pidToken = Regex("""pid=(\d+)""").find(rawStatus)?.groupValues?.getOrNull(1) ?: "nopid"
        val dedupeKey = "$bootCount:${hookState.name}:$pidToken"
        val runtimePrefs = getSharedPreferences(RUNTIME_PREFS_NAME, Context.MODE_PRIVATE)
        if (runtimePrefs.getString(KEY_LAST_OTA_DRIFT_ALERT, null) == dedupeKey) {
            return
        }
        runtimePrefs.edit().putString(KEY_LAST_OTA_DRIFT_ALERT, dedupeKey).apply()

        val nm = getSystemService(NotificationManager::class.java) ?: return
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_SYSTEM_READINESS, true)
        }
        val pi = PendingIntent.getActivity(
            this,
            OTA_DRIFT_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = if (hookState == com.hcw7882.airpodsconnect.transport.VendorIdHookState.BYPASSED_CRASH_LOOP) {
            "Multipoint Helper Auto-Disabled"
        } else {
            "Multipoint Helper Fell Back Safely"
        }
        val body = "A ColorOS update or Bluetooth restart triggered safe fallback. Tap to open System Readiness."
        val notif = NotificationCompat.Builder(this, AirPodsApplication.CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(OTA_DRIFT_NOTIFICATION_ID, notif) }
    }

    override fun onDestroy() {
        clickHoldConfirmJob?.cancel()
        widgetRefreshJob?.cancel()
        bleConnectTimeoutJob?.cancel()
        runCatching { unregisterReceiver(btStateReceiver) }
        popupManager.dismiss()
        FastPairBannerNotifier.cancelTakeover(this)
        caDucker.release()
        earRouter.release()
        autoHandoff.release()
        bleAutoConnectScanner.stop()
        bleScanner.stop()
        profileConnector.release()
        sessionManager.disconnect(stopAutoReconnect = true)
        AirPodsServiceBus.commandHandler = null
        AirPodsServiceBus.updateState {
            it.copy(
                serviceRunning = false,
                connectionSource = ConnectionSource.NONE,
                bleScannerState = BleAutoConnectScannerState.DISABLED,
            )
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
            bleConnectTimeoutJob?.cancel()
            bleConnectTimeoutJob = null
            getSystemService(NotificationManager::class.java)?.cancel(BLE_WAKE_NOTIFICATION_ID)
            FastPairBannerNotifier.cancelTakeover(this)
            AirPodsServiceBus.updateState { cur ->
                when (profileType) {
                    BluetoothProfile.A2DP -> cur.copy(a2dpConnected = true)
                    BluetoothProfile.HEADSET -> cur.copy(hfpConnected = true)
                    else -> cur
                }
            }
            bleAutoConnectScanner.notifyConnected(System.currentTimeMillis())
            syncBleScanners()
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
            if (!earRouter.isAudioSuspendedToSpeaker && !internalDisconnectInProgress) {
                bleAutoConnectScanner.notifyManualDisconnect(System.currentTimeMillis())
            }
            internalDisconnectInProgress = false
            syncBleScanners()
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
        bleAutoConnectScanner.notifyManualDisconnect(System.currentTimeMillis())
        syncBleScanners()
        sessionManager.disconnect(stopAutoReconnect = true)
    }

    override fun takeBackAudio() {
        claimAudioOwnership()
    }

    override fun claimAudioOwnership() {
        FastPairBannerNotifier.cancelTakeover(this)
        val bonded = findBondedAirPods()
        val state = AirPodsServiceBus.state.value
        if (state.isAacpConnected) {
            sessionManager.sendOwnsConnection(true)
            autoHandoff.onOwnershipConfirmed(true)
        }
        val privileged = bonded?.let { autoHandoff.connectAudioProfiles(it) } ?: false
        if (!state.isAacpConnected) {
            connectPreferredAirPods()
        }
        val msg = if (privileged || state.isAacpConnected) {
            "Manual audio claim (0x06=1)"
        } else {
            "Reconnect triggered (install system-app module for silent A2DP pull)"
        }
        AirPodsServiceBus.updateState { it.copy(handoffStatus = msg) }
        AirPodsServiceBus.appendTrace("SYS", "Manual audio claim (0x06=1)", bonded?.address ?: "")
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
        syncBleScanners()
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

    override suspend fun readLoudSoundReduction(): Result<Boolean> {
        val device = sessionManager.getActiveDevice()
            ?: return Result.failure(IllegalStateException("Connect AirPods over AACP first"))
        val res = attClient.readHandle(device, AttHandle.LOUD_SOUND_REDUCTION).mapCatching { bytes ->
            HearingAidCodec.decodeLoudSoundReductionAttValue(bytes)
                ?: error("Unexpected ATT 0x001B payload: ${bytes.toHexString()}")
        }
        res.onSuccess { enabled ->
            AirPodsServiceBus.appendTrace("RX", "ATT Loud Sound Reduction", if (enabled) "01" else "00")
            AirPodsServiceBus.updateState {
                it.copy(features = it.features.copy(loudSoundReductionEnabled = enabled))
            }
        }.onFailure { err ->
            val detail = err.toDetailedString()
            AirPodsServiceBus.appendTrace("SYS", "ATT 0x001B read failed", detail)
            AirPodsServiceBus.updateState { it.copy(lastError = detail) }
        }
        return res
    }

    override suspend fun setLoudSoundReduction(enabled: Boolean): Result<Unit> {
        val device = sessionManager.getActiveDevice()
            ?: return Result.failure(IllegalStateException("Connect AirPods over AACP first"))
        val payload = HearingAidCodec.encodeLoudSoundReductionAttValue(enabled)
        val res = attClient.writeHandle(device, AttHandle.LOUD_SOUND_REDUCTION, payload)
        res.onSuccess {
            AirPodsServiceBus.appendTrace("TX", "ATT Loud Sound Reduction", payload.toHexString())
            AirPodsServiceBus.updateState {
                it.copy(features = it.features.copy(loudSoundReductionEnabled = enabled))
            }
        }.onFailure { err ->
            val detail = err.toDetailedString()
            AirPodsServiceBus.appendTrace("SYS", "ATT 0x001B write failed", detail)
            AirPodsServiceBus.updateState { it.copy(lastError = detail) }
        }
        return res
    }

    override suspend fun readTransparencyCustomization(): Result<TransparencyCustomization> {
        val device = sessionManager.getActiveDevice()
            ?: return Result.failure(IllegalStateException("Connect AirPods over AACP first"))
        val res = attClient.readHandle(device, AttHandle.TRANSPARENCY).mapCatching { bytes ->
            HearingAidCodec.decodeTransparencyAttValue(bytes)
                ?: error("Unexpected ATT 0x0018 payload (${bytes.size}B)")
        }
        res.onSuccess { cfg ->
            AirPodsServiceBus.appendTrace("RX", "ATT Transparency", "enabled=${cfg.enabled}, amp=${"%.2f".format(cfg.amplification)}")
            AirPodsServiceBus.updateState {
                it.copy(features = it.features.copy(transparencyCustomization = cfg))
            }
        }.onFailure { err ->
            val detail = err.toDetailedString()
            AirPodsServiceBus.appendTrace("SYS", "ATT 0x0018 read failed", detail)
            AirPodsServiceBus.updateState { it.copy(lastError = detail) }
        }
        return res
    }

    override suspend fun applyTransparencyCustomization(config: TransparencyCustomization): Result<Unit> {
        val device = sessionManager.getActiveDevice()
            ?: return Result.failure(IllegalStateException("Connect AirPods over AACP first"))
        val payload = HearingAidCodec.encodeTransparencyAttValue(config)
        val res = attClient.writeHandle(device, AttHandle.TRANSPARENCY, payload)
        res.onSuccess {
            AirPodsServiceBus.appendTrace("TX", "ATT Transparency (${payload.size}B)", payload.toHexString())
            AirPodsServiceBus.updateState {
                it.copy(features = it.features.copy(transparencyCustomization = config))
            }
            if (AirPodsServiceBus.state.value.isAacpConnected) {
                val haCfg = AirPodsServiceBus.state.value.features.hearingAidConfig
                val pkt140 = HearingAidCodec.encodeHearingAccommodationPacket140(
                    phoneEnabled = haCfg?.phoneAccommodationEnabled ?: true,
                    mediaEnabled = haCfg?.mediaAccommodationEnabled ?: true,
                    leftEq = config.leftEq,
                    rightEq = config.rightEq,
                )
                sessionManager.sendHearingAccommodation(pkt140)
            }
        }.onFailure { err ->
            val detail = err.toDetailedString()
            AirPodsServiceBus.appendTrace("SYS", "ATT 0x0018 write failed", detail)
            AirPodsServiceBus.updateState { it.copy(lastError = detail) }
        }
        return res
    }

    override fun setHearingAidEnabled(enabled: Boolean) {
        val enrolled = AirPodsServiceBus.state.value.features.hearingAidEnrolled || enabled
        sessionManager.sendHearingAssist(enabled)
        sessionManager.sendHearingAidControl(enrolled = enrolled, enabled = enabled)
    }

    override fun setHearingAssistEnabled(enabled: Boolean) {
        val state = AirPodsServiceBus.state.value
        val haCfg = state.features.hearingAidConfig
        sessionManager.sendHearingAssist(enabled)
        val pkt140 = HearingAidCodec.encodeHearingAccommodationPacket140(
            phoneEnabled = enabled,
            mediaEnabled = enabled,
            leftEq = haCfg?.leftAudiogramDb ?: List(8) { 0f },
            rightEq = haCfg?.rightAudiogramDb ?: List(8) { 0f },
        )
        sessionManager.sendHearingAccommodation(pkt140)
    }

    @SuppressLint("MissingPermission")
    private fun syncConnectedAudioProfiles() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                try {
                    val existingMac = AirPodsServiceBus.state.value.macAddress
                    val connectedAirPods = runCatching {
                        proxy.connectedDevices.orEmpty().firstOrNull { dev ->
                            (existingMac != null && dev.address.equals(existingMac, ignoreCase = true)) ||
                                dev.name?.contains("AirPods", ignoreCase = true) == true
                        }
                    }.getOrNull()
                    if (connectedAirPods != null) {
                        AirPodsServiceBus.updateState { cur ->
                            when (profile) {
                                BluetoothProfile.A2DP -> cur.copy(
                                    a2dpConnected = true,
                                    macAddress = cur.macAddress ?: connectedAirPods.address,
                                )
                                BluetoothProfile.HEADSET -> cur.copy(
                                    hfpConnected = true,
                                    macAddress = cur.macAddress ?: connectedAirPods.address,
                                )
                                else -> cur
                            }
                        }
                        val label = if (profile == BluetoothProfile.A2DP) "A2DP" else "HFP"
                        AirPodsServiceBus.appendTrace("SYS", "Startup sync: $label connected", connectedAirPods.address)
                        bleConnectTimeoutJob?.cancel()
                        bleConnectTimeoutJob = null
                        getSystemService(NotificationManager::class.java)?.cancel(BLE_WAKE_NOTIFICATION_ID)
                        bleAutoConnectScanner.notifyConnected(System.currentTimeMillis())
                        syncBleScanners()
                        autoHandoff.onStateOrPrefsChanged()
                        sessionManager.onAudioProfileConnected(connectedAirPods)
                        refreshNotificationAndWidget()
                    }
                } finally {
                    runCatching { adapter.closeProfileProxy(profile, proxy) }
                }
            }

            override fun onServiceDisconnected(profile: Int) = Unit
        }
        runCatching { adapter.getProfileProxy(this, listener, BluetoothProfile.A2DP) }
        runCatching { adapter.getProfileProxy(this, listener, BluetoothProfile.HEADSET) }
    }

    private fun syncBleScanners() {
        val state = AirPodsServiceBus.state.value
        val audioConnected = state.a2dpConnected || state.hfpConnected
        bleAutoConnectScanner.syncState()
        if (audioConnected || bleAutoConnectScanner.isScanning()) {
            bleScanner.stop()
        } else {
            bleScanner.start()
        }
    }

    private fun handleBleWakeTrigger(device: BluetoothDevice, nowMs: Long) {
        AirPodsServiceBus.updateState {
            it.copy(
                bleWakeMatches = it.bleWakeMatches + 1,
                bleLastWakeMs = nowMs,
            )
        }
        when (val result = profileConnector.connectPassive(device)) {
            is BluetoothProfileConnector.ConnectResult.Initiated -> {
                pendingPassiveAutoConnectUntilMs = nowMs + PASSIVE_JOIN_WINDOW_MS
                val msg = "Initiated (${result.method})"
                AirPodsServiceBus.updateState { it.copy(bleLastAutoConnectResult = msg) }
                AirPodsServiceBus.appendTrace("BLE", "IRK-verified wake -> passive connect (${result.method})", "")
                bleConnectTimeoutJob?.cancel()
                bleConnectTimeoutJob = serviceScope.launch {
                    delay(BLE_CONNECT_TIMEOUT_MS)
                    val cur = AirPodsServiceBus.state.value
                    if (!cur.a2dpConnected && !cur.hfpConnected) {
                        bleAutoConnectScanner.notifyConnectFailed(System.currentTimeMillis())
                        val timeoutMsg = "Connect attempt timed out (backoff armed)"
                        AirPodsServiceBus.updateState { it.copy(bleLastAutoConnectResult = timeoutMsg) }
                        AirPodsServiceBus.appendTrace("BLE", timeoutMsg, "")
                    }
                }
            }
            BluetoothProfileConnector.ConnectResult.PrivilegedPermissionMissing -> {
                val msg = "Wake detected (install :ksu-systemapp for silent A2DP connect)"
                AirPodsServiceBus.updateState { it.copy(bleLastAutoConnectResult = msg) }
                AirPodsServiceBus.appendTrace(
                    "BLE",
                    "IRK-verified wake detected (privileged A2DP connect unavailable; install :ksu-systemapp)",
                    "",
                )
                postBleWakeNotification()
            }
            is BluetoothProfileConnector.ConnectResult.Failed -> {
                bleAutoConnectScanner.notifyConnectFailed(nowMs)
                val msg = "Connect failed: ${result.reason}"
                AirPodsServiceBus.updateState { it.copy(bleLastAutoConnectResult = msg) }
                AirPodsServiceBus.appendTrace("BLE", "Passive connect failed (${result.reason})", "")
            }
        }
    }

    private fun postBleWakeNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val btIntent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val pi = PendingIntent.getActivity(
            this,
            BLE_WAKE_NOTIFICATION_ID,
            btIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notif = NotificationCompat.Builder(this, AirPodsApplication.CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("AirPods Pro 2 Nearby (Wake Detected)")
            .setContentText("Tap to open Bluetooth settings, or flash :ksu-systemapp for silent Peer-2 join.")
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(BLE_WAKE_NOTIFICATION_ID, notif) }
    }

    private fun handleAacpEvent(event: AacpEvent) {
        if (event is AacpEvent.ControlStateChanged && event.commandId == AacpCodec.CMD_CLICK_HOLD_MODE) {
            clickHoldConfirmJob?.cancel()
        }
        if (event is AacpEvent.ControlStateChanged && event.commandId == AacpCodec.CMD_OWNS_CONNECTION) {
            autoHandoff.onOwnershipConfirmed(event.data1.toInt() == 1)
        }

        val prevMultipoint = AirPodsServiceBus.state.value.multipointState
        val localAudioActive = autoHandoff.isLocalAudioActive()
        AirPodsServiceBus.updateState { StateReducer.reduce(it, event, localAudioActive = localAudioActive) }
        val state = AirPodsServiceBus.state.value

        if (
            prevMultipoint != MultipointState.OTHER_DEVICE_ACTIVE &&
            state.multipointState == MultipointState.OTHER_DEVICE_ACTIVE
        ) {
            if (event is AacpEvent.AudioOwnershipChanged) {
                autoHandoff.onRemotePeerClaimed()
                sessionManager.sendOwnsConnection(false)
                val paused = autoHandoff.pauseLocalMediaPlayback()
                val msg = if (paused) {
                    "Yielded (0x06=0) & paused local media for remote peer"
                } else {
                    "Yielded (0x06=0) to remote peer"
                }
                AirPodsServiceBus.updateState { it.copy(handoffStatus = msg) }
                AirPodsServiceBus.appendTrace("SYS", msg, state.activeAudioOwnerMac ?: "")
            }
            showTakeoverPrompt(state)
        } else if (state.multipointState == MultipointState.THIS_DEVICE_ACTIVE) {
            FastPairBannerNotifier.cancelTakeover(this)
        }

        when (event) {
            is AacpEvent.ConnectedDevicesChanged -> {
                autoHandoff.onStateOrPrefsChanged()
            }
            is AacpEvent.EarDetectionReport -> {
                val remoteOwns = state.multipointState == MultipointState.OTHER_DEVICE_ACTIVE
                val localPlaying = autoHandoff.isLocalAudioActive()
                val earAction = inEarPlaybackController.onEarStateChanged(
                    nowMs = System.currentTimeMillis(),
                    earState = state.earState,
                    localAudioPlaying = localPlaying,
                    remotePeerOwnsAudio = remoteOwns,
                    enabled = state.preferences.inEarAutoPauseEnabled && state.features.earDetectionEnabled,
                )
                when (earAction) {
                    InEarPlaybackController.Action.PAUSE_MEDIA -> {
                        if (autoHandoff.dispatchMediaPause()) {
                            AirPodsServiceBus.appendTrace("EAR", "Auto-paused local media", "")
                        }
                    }
                    InEarPlaybackController.Action.RESUME_MEDIA -> {
                        if (autoHandoff.dispatchMediaPlay()) {
                            AirPodsServiceBus.appendTrace("EAR", "Auto-resumed local media", "")
                        }
                    }
                    InEarPlaybackController.Action.NONE -> Unit
                }
                autoHandoff.onStateOrPrefsChanged()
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
                syncBleScanners()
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
