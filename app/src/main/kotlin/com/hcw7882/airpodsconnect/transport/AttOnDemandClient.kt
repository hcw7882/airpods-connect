package com.hcw7882.airpodsconnect.transport

import android.bluetooth.BluetoothDevice
import com.hcw7882.airpodsconnect.protocol.AacpCodec
import com.hcw7882.airpodsconnect.protocol.AttHandle
import com.hcw7882.airpodsconnect.protocol.HearingAidCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * On-demand ATT over BR/EDR (L2CAP PSM 0x001f) client.
 * Invariant: never hold PSM 0x001f open permanently; open, transact, and close <= 5000 ms.
 */
class AttOnDemandClient(
    private val socketFactory: L2capSocketFactory = L2capSocketFactory(),
) {
    suspend fun readHandle(
        device: BluetoothDevice,
        target: AttHandle,
        timeoutMs: Long = 5_000L,
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            withTimeout(timeoutMs) {
                val sock = socketFactory.createBrEdrSocket(device, AacpCodec.PSM_ATT, secure = true).getOrThrow().socket
                sock.use { s ->
                    s.connect()
                    val req = HearingAidCodec.buildAttReadRequest(target.handle)
                    s.outputStream.write(req)
                    s.outputStream.flush()

                    val buf = ByteArray(512)
                    val read = s.inputStream.read(buf)
                    if (read <= 1) error("Empty ATT response for ${target.label} (0x${target.handle.toString(16)})")
                    if (buf[0] != HearingAidCodec.ATT_OP_READ_RSP) {
                        error("ATT error opcode 0x${buf[0].toInt().and(0xFF).toString(16)} (VendorID 0x004C may be required)")
                    }
                    buf.copyOfRange(1, read)
                }
            }
        }
    }

    suspend fun writeHandle(
        device: BluetoothDevice,
        target: AttHandle,
        payload: ByteArray,
        timeoutMs: Long = 5_000L,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            withTimeout(timeoutMs) {
                val sock = socketFactory.createBrEdrSocket(device, AacpCodec.PSM_ATT, secure = true).getOrThrow().socket
                sock.use { s ->
                    s.connect()
                    val req = HearingAidCodec.buildAttWriteRequest(target.handle, payload)
                    s.outputStream.write(req)
                    s.outputStream.flush()

                    val buf = ByteArray(64)
                    val read = s.inputStream.read(buf)
                    if (read <= 0 || buf[0] != HearingAidCodec.ATT_OP_WRITE_RSP) {
                        error("ATT write rejected for ${target.label} (opcode 0x${buf.getOrNull(0)?.toInt()?.and(0xFF)?.toString(16)})")
                    }
                }
            }
        }
    }
}
