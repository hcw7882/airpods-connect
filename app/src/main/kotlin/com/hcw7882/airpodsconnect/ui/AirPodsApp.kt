package com.hcw7882.airpodsconnect.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hcw7882.airpodsconnect.protocol.AirPodsState
import com.hcw7882.airpodsconnect.protocol.TraceEntry
import com.hcw7882.airpodsconnect.transport.OnePlusDiagnostics
import com.hcw7882.airpodsconnect.ui.icons.AirPodsIcons
import com.hcw7882.airpodsconnect.ui.theme.AirPodsTheme

private enum class AirPodsTab(val label: String, val icon: ImageVector) {
    AIRPODS("AirPods", AirPodsIcons.Earbuds),
    SOUND("Sound", AirPodsIcons.SoundWave),
    SYSTEM("System", AirPodsIcons.SystemTune),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AirPodsApp(
    state: AirPodsState,
    traces: List<TraceEntry>,
    diagnostics: OnePlusDiagnostics,
    attOutput: String?,
    openSystemReadinessSignal: Int,
    actions: AirPodsUiActions,
) {
    var selectedTab by rememberSaveable { mutableStateOf(AirPodsTab.AIRPODS) }
    var showReadinessSheet by remember { mutableStateOf(false) }
    var showRenameAirPodsDialog by remember { mutableStateOf(false) }
    var peerRenameTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(openSystemReadinessSignal) {
        if (openSystemReadinessSignal > 0) {
            selectedTab = AirPodsTab.SYSTEM
            showReadinessSheet = true
        }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    AirPodsTheme {
        if (showRenameAirPodsDialog) {
            RenameAirPodsDialog(
                currentName = state.deviceName,
                onDismiss = { showRenameAirPodsDialog = false },
                onConfirm = { newName ->
                    actions.onRenameAirPods(newName)
                    showRenameAirPodsDialog = false
                },
            )
        }

        peerRenameTarget?.let { (mac, currentLabel) ->
            RenamePeerDialog(
                currentName = currentLabel,
                onDismiss = { peerRenameTarget = null },
                onConfirm = { alias ->
                    actions.onSavePeerAlias(mac, alias)
                    peerRenameTarget = null
                },
            )
        }

        Scaffold(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = when (selectedTab) {
                                AirPodsTab.AIRPODS -> "AirPods"
                                AirPodsTab.SOUND -> "Sound & Hearing"
                                AirPodsTab.SYSTEM -> "Switching & System"
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    actions = {
                        if (selectedTab == AirPodsTab.SYSTEM) {
                            IconButton(onClick = actions.onRefreshDiagnostics) {
                                Icon(
                                    imageVector = AirPodsIcons.Refresh,
                                    contentDescription = "Refresh status",
                                )
                            }
                        }
                    },
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                )
            },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    AirPodsTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            icon = { Icon(imageVector = tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label, maxLines = 1) },
                        )
                    }
                }
            },
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                when (selectedTab) {
                    AirPodsTab.AIRPODS -> AirPodsHomeScreen(
                        state = state,
                        actions = actions,
                        onRequestRenameAirPods = { showRenameAirPodsDialog = true },
                        onRequestRenamePeer = { mac, current -> peerRenameTarget = mac to current },
                    )
                    AirPodsTab.SOUND -> SoundHearingScreen(
                        state = state,
                        diagnostics = diagnostics,
                        attOutput = attOutput,
                        actions = actions,
                    )
                    AirPodsTab.SYSTEM -> SwitchingSystemScreen(
                        state = state,
                        traces = traces,
                        diagnostics = diagnostics,
                        attOutput = attOutput,
                        showReadinessSheet = showReadinessSheet,
                        onShowReadinessSheetChange = { showReadinessSheet = it },
                        actions = actions,
                    )
                }
            }
        }
    }
}

@Composable
private fun RenameAirPodsDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember(currentName) { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename AirPods") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Updates your AirPods Bluetooth name (up to 32 characters). Reconnect to confirm.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 32) draft = it },
                    singleLine = true,
                    label = { Text("AirPods Name") },
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(draft) },
                enabled = draft.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun RenamePeerDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember(currentName) { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename Connected Device") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Give this device a friendly label (for example, OnePlus 15 or iPhone). Leave blank to reset.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 32) draft = it },
                    singleLine = true,
                    label = { Text("Device Name") },
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(draft) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
