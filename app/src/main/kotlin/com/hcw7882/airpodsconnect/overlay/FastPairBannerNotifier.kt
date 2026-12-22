package com.hcw7882.airpodsconnect.overlay

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.hcw7882.airpodsconnect.AirPodsApplication
import com.hcw7882.airpodsconnect.MainActivity
import com.hcw7882.airpodsconnect.protocol.AirPodsState
import com.hcw7882.airpodsconnect.protocol.ListeningMode
import com.hcw7882.airpodsconnect.service.AirPodsForegroundService

/**
 * Android Fast Pair-style heads-up notification banner and Multipoint takeover prompt.
 * Requires zero SYSTEM_ALERT_WINDOW permission and posts silently on CHANNEL_POPUP_BANNER.
 */
object FastPairBannerNotifier {
    const val NOTIFICATION_ID_FAST_PAIR = 1002
    const val NOTIFICATION_ID_TAKEOVER = 1003

    private const val BANNER_TIMEOUT_MS = 4_500L
    private const val TAKEOVER_TIMEOUT_MS = 8_000L

    private const val REQ_OPEN_APP = 100
    private const val REQ_MODE_ANC = 101
    private const val REQ_MODE_TRANSPARENCY = 102
    private const val REQ_TAKE_BACK = 103

    fun show(context: Context, state: AirPodsState, isPreview: Boolean = false) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val left = formatBattery(
            percent = state.battery.leftPercent ?: if (isPreview) 94 else null,
            charging = state.battery.leftCharging,
        )
        val right = formatBattery(
            percent = state.battery.rightPercent ?: if (isPreview) 91 else null,
            charging = state.battery.rightCharging,
        )
        val casePct = formatBattery(
            percent = state.battery.casePercent ?: if (isPreview) 76 else null,
            charging = state.battery.caseCharging,
        )
        val precisionTag = when {
            state.isAacpConnected -> "AACP · ${state.listeningMode.label}"
            state.bleBatteryPrecise -> "1% ENC"
            isPreview -> "Preview"
            else -> "BLE"
        }

        val openAppIntent = PendingIntent.getActivity(
            context,
            REQ_OPEN_APP,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val ancIntent = PendingIntent.getForegroundService(
            context,
            REQ_MODE_ANC,
            Intent(context, AirPodsForegroundService::class.java).apply {
                action = AirPodsForegroundService.ACTION_SET_MODE
                putExtra(AirPodsForegroundService.EXTRA_LISTENING_MODE, ListeningMode.ANC.name)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val transparencyIntent = PendingIntent.getForegroundService(
            context,
            REQ_MODE_TRANSPARENCY,
            Intent(context, AirPodsForegroundService::class.java).apply {
                action = AirPodsForegroundService.ACTION_SET_MODE
                putExtra(AirPodsForegroundService.EXTRA_LISTENING_MODE, ListeningMode.TRANSPARENCY.name)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // Do NOT call setSilent(true) so OxygenOS/ColorOS still peeks this as a heads-up banner;
        // silence and no-vibration are configured on CHANNEL_POPUP_BANNER itself.
        val notification = NotificationCompat.Builder(context, AirPodsApplication.CHANNEL_POPUP_BANNER)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(state.deviceName)
            .setContentText("L $left · R $right · Case $casePct · $precisionTag")
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(BANNER_TIMEOUT_MS)
            .setContentIntent(openAppIntent)
            .addAction(0, "ANC", ancIntent)
            .addAction(0, "Transparency", transparencyIntent)
            .build()

        runCatching { nm.notify(NOTIFICATION_ID_FAST_PAIR, notification) }
    }

    fun showTakeover(context: Context, state: AirPodsState) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val openAppIntent = PendingIntent.getActivity(
            context,
            REQ_OPEN_APP,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val takeBackIntent = PendingIntent.getForegroundService(
            context,
            REQ_TAKE_BACK,
            Intent(context, AirPodsForegroundService::class.java).apply {
                action = AirPodsForegroundService.ACTION_TAKE_BACK_AUDIO
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notification = NotificationCompat.Builder(context, AirPodsApplication.CHANNEL_POPUP_BANNER)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Audio switched to another device")
            .setContentText("${state.deviceName} is playing on another host")
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(TAKEOVER_TIMEOUT_MS)
            .setContentIntent(openAppIntent)
            .addAction(0, "Take Back", takeBackIntent)
            .build()

        runCatching { nm.notify(NOTIFICATION_ID_TAKEOVER, notification) }
    }

    fun cancelTakeover(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(NOTIFICATION_ID_TAKEOVER) }
    }

    private fun formatBattery(percent: Int?, charging: Boolean): String =
        if (percent != null) "$percent%${if (charging) "⚡" else ""}" else "--"
}
