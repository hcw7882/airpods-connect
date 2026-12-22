package com.hcw7882.airpodsconnect.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.hcw7882.airpodsconnect.protocol.AirPodsState
import com.hcw7882.airpodsconnect.protocol.ListeningMode
import com.hcw7882.airpodsconnect.protocol.PopupStyle
import com.hcw7882.airpodsconnect.service.AirPodsServiceBus
import kotlinx.coroutines.*

/**
 * Renders native-feeling Case-Open Bottom Sheet and expandable Dynamic Island Pill overlays
 * via SYSTEM_ALERT_WINDOW with auto-dismiss, real ACTION_OUTSIDE tap dismissal, and swipe-to-dismiss.
 */
class PopupOverlayManager(
    private val context: Context,
    private val mainScope: CoroutineScope,
) {
    companion object {
        private const val TAG = "AirPodsConnect"
        private const val AUTO_DISMISS_SHEET_MS = 6_000L
        private const val AUTO_DISMISS_ISLAND_MS = 4_000L
        private const val AUTO_DISMISS_ISLAND_EXPANDED_MS = 7_000L
        private const val AUTO_DISMISS_TAKEOVER_MS = 7_000L
    }

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private var currentView: View? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var dismissJob: Job? = null

    fun isScreenInteractive(): Boolean {
        val pm = context.getSystemService(PowerManager::class.java)
        return pm?.isInteractive ?: true
    }

    fun show(style: PopupStyle, forcePreview: Boolean = false) {
        if (style == PopupStyle.OFF) return
        if (style == PopupStyle.FAST_PAIR_BANNER) {
            FastPairBannerNotifier.show(context, AirPodsServiceBus.state.value, forcePreview)
            return
        }
        if (!Settings.canDrawOverlays(context)) {
            Log.w(TAG, "PopupOverlayManager: SYSTEM_ALERT_WINDOW permission not granted")
            return
        }
        mainScope.launch(Dispatchers.Main.immediate) {
            dismissInternal()

            val owner = OverlayLifecycleOwner().also { it.onCreate() }
            lifecycleOwner = owner

            val composeView = ComposeView(context).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setContent {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        val state by AirPodsServiceBus.state.collectAsState()
                        var visible by remember { mutableStateOf(false) }
                        var islandExpanded by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { visible = true }

                        when (style) {
                            PopupStyle.BOTTOM_SHEET -> CaseOpenBottomSheet(
                                state = state,
                                visible = visible,
                                isPreview = forcePreview,
                                onSelectMode = {
                                    AirPodsServiceBus.commandHandler?.setListeningMode(it)
                                    rescheduleDismiss(AUTO_DISMISS_SHEET_MS)
                                },
                                onDismiss = { dismiss() },
                            )
                            PopupStyle.DYNAMIC_ISLAND -> DynamicIslandPill(
                                state = state,
                                visible = visible,
                                expanded = islandExpanded,
                                isPreview = forcePreview,
                                onToggleExpand = {
                                    islandExpanded = !islandExpanded
                                    rescheduleDismiss(
                                        if (islandExpanded) AUTO_DISMISS_ISLAND_EXPANDED_MS else AUTO_DISMISS_ISLAND_MS
                                    )
                                },
                                onSelectMode = {
                                    AirPodsServiceBus.commandHandler?.setListeningMode(it)
                                    rescheduleDismiss(AUTO_DISMISS_ISLAND_EXPANDED_MS)
                                },
                                onDismiss = { dismiss() },
                            )
                            PopupStyle.FAST_PAIR_BANNER, PopupStyle.OFF -> Unit
                        }
                    }
                }
            }

            // FrameLayout wrapper reliably intercepts MotionEvent.ACTION_OUTSIDE before ComposeView consumes touch flow
            val rootContainer = wrapWithOutsideTouchDismiss(owner, composeView)

            val gravity = if (style == PopupStyle.DYNAMIC_ISLAND) {
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            } else {
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            }

            val params = WindowManager.LayoutParams(
                if (style == PopupStyle.BOTTOM_SHEET) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT,
            ).apply {
                this.gravity = gravity
                y = if (style == PopupStyle.DYNAMIC_ISLAND) 24 else 36
            }

            runCatching {
                windowManager.addView(rootContainer, params)
                currentView = rootContainer
                rescheduleDismiss(if (style == PopupStyle.BOTTOM_SHEET) AUTO_DISMISS_SHEET_MS else AUTO_DISMISS_ISLAND_MS)
            }.onFailure {
                Log.e(TAG, "Failed to attach popup overlay: ${it.message}")
                owner.onDestroy()
                lifecycleOwner = null
            }
        }
    }

    fun showTakeoverPill(deviceName: String, onTakeBack: () -> Unit) {
        if (!Settings.canDrawOverlays(context)) {
            FastPairBannerNotifier.showTakeover(context, AirPodsServiceBus.state.value)
            return
        }
        mainScope.launch(Dispatchers.Main.immediate) {
            dismissInternal()

            val owner = OverlayLifecycleOwner().also { it.onCreate() }
            lifecycleOwner = owner

            val composeView = ComposeView(context).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setContent {
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        var visible by remember { mutableStateOf(false) }
                        LaunchedEffect(Unit) { visible = true }
                        TakeoverDynamicIslandPill(
                            deviceName = deviceName,
                            visible = visible,
                            onTakeBack = {
                                onTakeBack()
                                dismiss()
                            },
                            onDismiss = { dismiss() },
                        )
                    }
                }
            }

            val rootContainer = wrapWithOutsideTouchDismiss(owner, composeView)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = 24
            }

            runCatching {
                windowManager.addView(rootContainer, params)
                currentView = rootContainer
                rescheduleDismiss(AUTO_DISMISS_TAKEOVER_MS)
            }.onFailure {
                Log.e(TAG, "Failed to attach takeover pill: ${it.message}")
                owner.onDestroy()
                lifecycleOwner = null
                FastPairBannerNotifier.showTakeover(context, AirPodsServiceBus.state.value)
            }
        }
    }

    private fun wrapWithOutsideTouchDismiss(owner: OverlayLifecycleOwner, composeView: ComposeView): View =
        object : FrameLayout(context) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                    dismiss()
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            addView(
                composeView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

    fun dismiss() {
        mainScope.launch(Dispatchers.Main.immediate) { dismissInternal() }
    }

    private fun rescheduleDismiss(delayMs: Long) {
        dismissJob?.cancel()
        dismissJob = mainScope.launch(Dispatchers.Main.immediate) {
            delay(delayMs)
            dismissInternal()
        }
    }

    private fun dismissInternal() {
        dismissJob?.cancel()
        dismissJob = null
        currentView?.let { v ->
            runCatching { windowManager.removeViewImmediate(v) }
        }
        currentView = null
        lifecycleOwner?.onDestroy()
        lifecycleOwner = null
    }
}

@Composable
private fun CaseOpenBottomSheet(
    state: AirPodsState,
    visible: Boolean,
    isPreview: Boolean,
    onSelectMode: (ListeningMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            initialOffsetY = { it },
            animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        ) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, dragAmount ->
                        if (dragAmount > 24f) onDismiss()
                    }
                },
            shape = RoundedCornerShape(28.dp),
            color = Color(0xF5181A20),
            tonalElevation = 12.dp,
            shadowElevation = 16.dp,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Drag handle
                Box(
                    Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.25f))
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = state.deviceName,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                        Text(
                            text = when {
                                state.isAacpConnected -> "Connected · ${state.listeningMode.label}"
                                state.bleVerifiedByIrk && state.bleBatteryPrecise -> "Verified Case Open · 1% ENC"
                                state.bleVerifiedByIrk -> "Verified Case Open · BLE"
                                isPreview -> "Preview Overlay (OnePlus 15)"
                                else -> "Nearby AirPods Pro 2"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFB0B7C3),
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Dismiss", color = Color(0xFFB0B7C3))
                    }
                }

                // Visual Battery Trio with clean-room vector artwork & animated rings
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PopupBatteryRingTile(
                        label = "Left",
                        percent = state.battery.leftPercent ?: if (isPreview) 94 else null,
                        charging = state.battery.leftCharging,
                        modifier = Modifier.weight(1f),
                    ) {
                        AirPodsEarbudGlyph(
                            isLeft = true,
                            dimmed = state.battery.leftPercent == null && !isPreview,
                        )
                    }
                    PopupBatteryRingTile(
                        label = "Right",
                        percent = state.battery.rightPercent ?: if (isPreview) 91 else null,
                        charging = state.battery.rightCharging,
                        modifier = Modifier.weight(1f),
                    ) {
                        AirPodsEarbudGlyph(
                            isLeft = false,
                            dimmed = state.battery.rightPercent == null && !isPreview,
                        )
                    }
                    PopupBatteryRingTile(
                        label = "Case",
                        percent = state.battery.casePercent ?: if (isPreview) 76 else null,
                        charging = state.battery.caseCharging,
                        modifier = Modifier.weight(1f),
                    ) {
                        val casePct = state.battery.casePercent ?: if (isPreview) 76 else null
                        AirPodsCaseGlyph(
                            lidOpen = state.lidOpen || isPreview,
                            charging = state.battery.caseCharging,
                            lowBattery = casePct != null && casePct <= 15,
                        )
                    }
                }

                // Quick Noise Control Bar (active when AACP connected or in Preview)
                if (state.isAacpConnected || isPreview) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(ListeningMode.ANC, ListeningMode.TRANSPARENCY, ListeningMode.ADAPTIVE, ListeningMode.OFF).forEach { mode ->
                            val selected = state.listeningMode == mode
                            FilledTonalButton(
                                onClick = { onSelectMode(mode) },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF282C34),
                                    contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
                                ),
                            ) {
                                Text(mode.label.take(6), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PopupBatteryRingTile(
    label: String,
    percent: Int?,
    charging: Boolean,
    modifier: Modifier,
    glyph: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF232730),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AnimatedBatteryRing(
                percent = percent,
                charging = charging,
                size = 62.dp,
                strokeWidth = 4.dp,
            ) {
                glyph()
            }
            Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFFA0A8B5))
            Text(
                text = if (percent != null) "$percent%${if (charging) " ⚡" else ""}" else "--",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = when {
                    percent == null -> Color.White
                    percent <= 15 -> Color(0xFFFF6B6B)
                    charging -> Color(0xFF5CE68A)
                    else -> Color.White
                },
            )
        }
    }
}

@Composable
private fun DynamicIslandPill(
    state: AirPodsState,
    visible: Boolean,
    expanded: Boolean,
    isPreview: Boolean,
    onToggleExpand: () -> Unit,
    onSelectMode: (ListeningMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .animateContentSize(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium,
                    )
                )
                .clickable(onClick = onToggleExpand)
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, dragAmount ->
                        if (dragAmount < -18f) onDismiss()
                    }
                },
            shape = RoundedCornerShape(if (expanded) 26.dp else 999.dp),
            color = Color(0xFA0E1014),
            shadowElevation = 14.dp,
        ) {
            if (!expanded) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AirPodsEarbudGlyph(isLeft = true, modifier = Modifier.size(18.dp))
                    val l = state.battery.leftPercent?.let { "${it}%" } ?: if (isPreview) "94%" else "--"
                    val r = state.battery.rightPercent?.let { "${it}%" } ?: if (isPreview) "91%" else "--"
                    Text(
                        state.deviceName,
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text("L $l · R $r", color = Color(0xFF7DE2A8), style = MaterialTheme.typography.labelMedium)
                    Text(state.listeningMode.label, color = Color(0xFF9FB4FF), style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Column(
                    modifier = Modifier
                        .widthIn(min = 310.dp, max = 360.dp)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AirPodsCaseGlyph(
                                lidOpen = state.lidOpen || isPreview,
                                charging = state.battery.caseCharging,
                                lowBattery = (state.battery.casePercent ?: 100) <= 15,
                                modifier = Modifier.size(22.dp),
                            )
                            Column {
                                Text(
                                    state.deviceName,
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    if (state.isAacpConnected) "Tap mode · Swipe up to close" else "Tap to collapse",
                                    color = Color(0xFF9AA4B4),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        val l = state.battery.leftPercent?.let { "${it}%" } ?: if (isPreview) "94%" else "--"
                        val r = state.battery.rightPercent?.let { "${it}%" } ?: if (isPreview) "91%" else "--"
                        val c = state.battery.casePercent?.let { "${it}%" } ?: if (isPreview) "76%" else "--"
                        Text("L $l · R $r · C $c", color = Color(0xFF7DE2A8), style = MaterialTheme.typography.labelMedium)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(ListeningMode.ANC, ListeningMode.TRANSPARENCY, ListeningMode.ADAPTIVE, ListeningMode.OFF).forEach { mode ->
                            val selected = state.listeningMode == mode
                            FilledTonalButton(
                                onClick = { onSelectMode(mode) },
                                enabled = state.isAacpConnected || isPreview,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = if (selected) MaterialTheme.colorScheme.primary else Color(0xFF232730),
                                    contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
                                ),
                            ) {
                                Text(mode.label.take(5), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TakeoverDynamicIslandPill(
    deviceName: String,
    visible: Boolean,
    onTakeBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
    ) {
        Surface(
            modifier = Modifier
                .padding(horizontal = 12.dp)
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, dragAmount ->
                        if (dragAmount < -18f) onDismiss()
                    }
                },
            shape = CircleShape,
            color = Color(0xFA0E1014),
            shadowElevation = 14.dp,
        ) {
            Row(
                modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AirPodsEarbudGlyph(isLeft = true, dimmed = true, modifier = Modifier.size(18.dp))
                Column(modifier = Modifier.widthIn(max = 190.dp)) {
                    Text(
                        text = "Audio switched to another device",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = deviceName,
                        color = Color(0xFF9AA4B4),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
                FilledTonalButton(
                    onClick = onTakeBack,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Text("Take Back", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}

