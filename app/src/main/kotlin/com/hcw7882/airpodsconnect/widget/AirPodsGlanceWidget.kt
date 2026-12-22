package com.hcw7882.airpodsconnect.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.hcw7882.airpodsconnect.MainActivity
import com.hcw7882.airpodsconnect.protocol.AirPodsState
import com.hcw7882.airpodsconnect.protocol.ConnectionSource
import com.hcw7882.airpodsconnect.protocol.ListeningMode
import com.hcw7882.airpodsconnect.service.AirPodsForegroundService
import com.hcw7882.airpodsconnect.service.AirPodsServiceBus
import com.hcw7882.airpodsconnect.storage.WidgetSnapshotStore

private val KEY_LISTENING_MODE = ActionParameters.Key<String>("listening_mode")

/**
 * Material You Jetpack Glance home-screen widget displaying Left/Right/Case battery levels
 * and quick Listening Mode controls (ANC / Transparency / Adaptive / Off).
 */
class AirPodsGlanceWidget : GlanceAppWidget() {

    companion object {
        suspend fun refreshAll(context: Context) {
            runCatching { AirPodsGlanceWidget().updateAll(context) }
        }
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val live = AirPodsServiceBus.state.value
        val state = if (live.serviceRunning) live else WidgetSnapshotStore.load(context)
        provideContent {
            GlanceTheme {
                AirPodsWidgetContent(state)
            }
        }
    }
}

@Composable
private fun AirPodsWidgetContent(state: AirPodsState) {
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(22.dp)
            .padding(12.dp)
            .clickable(actionStartActivity<MainActivity>()),
        verticalAlignment = Alignment.Vertical.CenterVertically,
    ) {
        // Header row
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.Vertical.CenterVertically,
        ) {
            Text(
                text = state.deviceName,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight(),
            )
            val statusText = when (state.connectionSource) {
                ConnectionSource.AACP_ACTIVE -> state.listeningMode.label
                ConnectionSource.BLE_PASSIVE -> if (state.bleBatteryPrecise) "BLE 1%" else "BLE"
                ConnectionSource.NONE -> "Idle"
            }
            Text(
                text = statusText,
                style = TextStyle(
                    color = GlanceTheme.colors.primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }

        Spacer(GlanceModifier.height(8.dp))

        // Battery trio row
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.Vertical.CenterVertically,
        ) {
            WidgetBatteryChip("L", state.battery.leftPercent, state.battery.leftCharging, GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(6.dp))
            WidgetBatteryChip("R", state.battery.rightPercent, state.battery.rightCharging, GlanceModifier.defaultWeight())
            Spacer(GlanceModifier.width(6.dp))
            WidgetBatteryChip("Case", state.battery.casePercent, state.battery.caseCharging, GlanceModifier.defaultWeight())
        }

        Spacer(GlanceModifier.height(8.dp))

        // Quick Noise Control bar
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.Vertical.CenterVertically,
        ) {
            val modes = listOf(
                ListeningMode.ANC to "ANC",
                ListeningMode.TRANSPARENCY to "Trans",
                ListeningMode.ADAPTIVE to "Adapt",
                ListeningMode.OFF to "Off",
            )
            modes.forEachIndexed { index, (mode, shortLabel) ->
                if (index > 0) Spacer(GlanceModifier.width(4.dp))
                val active = state.isAacpConnected && state.listeningMode == mode
                Column(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .background(
                            if (active) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer
                        )
                        .cornerRadius(12.dp)
                        .padding(vertical = 6.dp, horizontal = 4.dp)
                        .clickable(
                            actionRunCallback<SetListeningModeWidgetAction>(
                                actionParametersOf(KEY_LISTENING_MODE to mode.name)
                            )
                        ),
                    horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
                ) {
                    Text(
                        text = shortLabel,
                        style = TextStyle(
                            color = if (active) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSecondaryContainer,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetBatteryChip(
    label: String,
    percent: Int?,
    charging: Boolean,
    modifier: GlanceModifier,
) {
    Column(
        modifier = modifier
            .background(GlanceTheme.colors.surfaceVariant)
            .cornerRadius(14.dp)
            .padding(vertical = 6.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = 11.sp,
            ),
            maxLines = 1,
        )
        Text(
            text = if (percent != null) "$percent%${if (charging) "⚡" else ""}" else "--",
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
    }
}

class SetListeningModeWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val modeName = parameters[KEY_LISTENING_MODE] ?: return
        val mode = runCatching { ListeningMode.valueOf(modeName) }.getOrNull() ?: return
        val handler = AirPodsServiceBus.commandHandler
        if (handler != null && AirPodsServiceBus.state.value.isAacpConnected) {
            handler.setListeningMode(mode)
        } else {
            val intent = Intent(context, AirPodsForegroundService::class.java).apply {
                action = AirPodsForegroundService.ACTION_SET_MODE
                putExtra(AirPodsForegroundService.EXTRA_LISTENING_MODE, mode.name)
            }
            context.startForegroundService(intent)
        }
    }
}

class AirPodsGlanceWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = AirPodsGlanceWidget()
}
