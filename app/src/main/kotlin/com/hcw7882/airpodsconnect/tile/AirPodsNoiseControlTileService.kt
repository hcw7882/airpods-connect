package com.hcw7882.airpodsconnect.tile

import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.hcw7882.airpodsconnect.protocol.BatteryState
import com.hcw7882.airpodsconnect.protocol.ListeningMode
import com.hcw7882.airpodsconnect.service.AirPodsForegroundService
import com.hcw7882.airpodsconnect.service.AirPodsServiceBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Material 3 Quick Settings tile cycling ANC -> Transparency -> Adaptive -> Off
 * and showing compact L/R battery summary as subtitle when AACP is active.
 */
class AirPodsNoiseControlTileService : TileService() {

    private var scope: CoroutineScope? = null
    private var collectJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        scope?.cancel()
        val activeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = activeScope
        collectJob = activeScope.launch {
            AirPodsServiceBus.state.collect { state ->
                val tile = qsTile ?: return@collect
                if (state.isAacpConnected) {
                    tile.label = state.listeningMode.label
                    tile.subtitle = formatCompactBattery(state.battery)
                    tile.state = Tile.STATE_ACTIVE
                } else {
                    tile.label = "AirPods"
                    tile.subtitle = "Disconnected"
                    tile.state = Tile.STATE_UNAVAILABLE
                }
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        collectJob?.cancel()
        collectJob = null
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val state = AirPodsServiceBus.state.value
        if (!state.isAacpConnected) {
            return
        }
        val next = nextTileMode(state.listeningMode)
        val handler = AirPodsServiceBus.commandHandler
        if (handler != null) {
            handler.setListeningMode(next)
        } else {
            val intent = Intent(this, AirPodsForegroundService::class.java).apply {
                action = AirPodsForegroundService.ACTION_SET_MODE
                putExtra(AirPodsForegroundService.EXTRA_LISTENING_MODE, next.name)
            }
            runCatching { startForegroundService(intent) }
        }
    }

    private fun nextTileMode(current: ListeningMode): ListeningMode = when (current) {
        ListeningMode.ANC -> ListeningMode.TRANSPARENCY
        ListeningMode.TRANSPARENCY -> ListeningMode.ADAPTIVE
        ListeningMode.ADAPTIVE -> ListeningMode.OFF
        ListeningMode.OFF -> ListeningMode.ANC
    }

    private fun formatCompactBattery(battery: BatteryState): String {
        val left = battery.leftPercent?.let { "L $it%" }
        val right = battery.rightPercent?.let { "R $it%" }
        return when {
            left != null && right != null -> "$left · $right"
            left != null -> "$left · R --"
            right != null -> "L -- · $right"
            battery.casePercent != null -> "Case ${battery.casePercent}%"
            else -> "AirPods Pro 2"
        }
    }
}
