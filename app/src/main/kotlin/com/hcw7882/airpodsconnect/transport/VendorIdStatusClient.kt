package com.hcw7882.airpodsconnect.transport

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SELinux-safe IPC client for querying live VendorID helper status from com.android.bluetooth
 * without touching /data/local/tmp or any root-only filesystem path.
 */
object VendorIdStatusClient {
    const val ACTION_QUERY_VENDORID_STATUS = "com.hcw7882.airpodsconnect.ACTION_QUERY_VENDORID_STATUS"
    const val ACTION_VENDORID_STATUS = "com.hcw7882.airpodsconnect.ACTION_VENDORID_STATUS"
    const val EXTRA_STATUS = "status"
    const val BLUETOOTH_PACKAGE = "com.android.bluetooth"
    private const val MAX_STATUS_LEN = 256

    private val initialized = AtomicBoolean(false)
    private val _rawStatus = MutableStateFlow<String?>(null)
    val rawStatus: StateFlow<String?> = _rawStatus.asStateFlow()

    val latestRawStatus: String?
        get() = _rawStatus.value

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_VENDORID_STATUS) return
            val value = intent.getStringExtra(EXTRA_STATUS)
                ?.trim()
                ?.take(MAX_STATUS_LEN)
                ?.takeIf { it.isNotEmpty() }
                ?: return
            _rawStatus.value = value
        }
    }

    fun initialize(context: Context) {
        val appContext = context.applicationContext ?: context
        if (initialized.compareAndSet(false, true)) {
            val filter = IntentFilter(ACTION_VENDORID_STATUS)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.registerReceiver(statusReceiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    @Suppress("DEPRECATION")
                    appContext.registerReceiver(statusReceiver, filter)
                }
            }.onFailure {
                initialized.set(false)
            }
        }
        queryStatus(appContext)
    }

    fun queryStatus(context: Context) {
        runCatching {
            val intent = Intent(ACTION_QUERY_VENDORID_STATUS).apply {
                setPackage(BLUETOOTH_PACKAGE)
            }
            context.sendBroadcast(intent)
        }
    }
}
