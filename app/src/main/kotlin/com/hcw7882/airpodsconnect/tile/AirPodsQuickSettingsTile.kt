package com.hcw7882.airpodsconnect.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.hcw7882.airpodsconnect.protocol.ListeningMode
import com.hcw7882.airpodsconnect.service.AirPodsForegroundService
import com.hcw7882.airpodsconnect.service.AirPodsServiceBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class AirPodsQuickSettingsTile : TileService() {

    private var collectJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        collectJob?.cancel()
        collectJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            AirPodsServiceBus.state.collect { state ->
                val tile = qsTile ?: return@collect
                tile.label = "AirPods"
                tile.subtitle = if (state.isAacpConnected) state.listeningMode.label else "Disconnected"
                tile.state = when {
                    !state.isAacpConnected -> Tile.STATE_INACTIVE
                    state.listeningMode == ListeningMode.OFF -> Tile.STATE_INACTIVE
                    else -> Tile.STATE_ACTIVE
                }
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        collectJob?.cancel()
        collectJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val handler = AirPodsServiceBus.commandHandler
        if (handler != null && AirPodsServiceBus.state.value.isAacpConnected) {
            handler.cycleListeningMode()
        } else {
            AirPodsForegroundService.startAndConnect(this)
        }
    }
}
