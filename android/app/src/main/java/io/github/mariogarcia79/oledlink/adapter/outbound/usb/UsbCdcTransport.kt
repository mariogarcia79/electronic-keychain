package io.github.mariogarcia79.oledlink.adapter.outbound.usb

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import io.github.mariogarcia79.oledlink.adapter.outbound.protocol.ByteTransport
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Byte channel over the CDC-ACM data interface (USB serial port) of the keychain. */
internal class UsbCdcTransport(
    private val connection: UsbDeviceConnection,
    private val interfaces: List<UsbInterface>,
    private val inEndpoint: UsbEndpoint,
    private val outEndpoint: UsbEndpoint,
    private val isAttached: () -> Boolean,
) : ByteTransport {
    @Volatile
    private var closed = false

    override suspend fun write(data: ByteArray) {
        withContext(Dispatchers.IO) {
            var offset = 0
            while (offset < data.size) {
                ensureOpen()
                val length = minOf(MAX_TRANSFER, data.size - offset)
                val sent = connection.bulkTransfer(outEndpoint, data, offset, length, WRITE_TIMEOUT_MS)
                if (sent <= 0) throw DeviceException(DeviceError.IO, "Fallo al escribir por USB")
                offset += sent
            }
        }
    }

    override suspend fun read(buffer: ByteArray, timeoutMs: Int): Int =
        withContext(Dispatchers.IO) {
            ensureOpen()
            val n = connection.bulkTransfer(inEndpoint, buffer, buffer.size, timeoutMs.coerceAtLeast(1))
            when {
                n > 0 -> n
                // bulkTransfer returns -1 both on timeout and on disconnection.
                !isAttached() -> throw DeviceException(DeviceError.IO, "Dispositivo desconectado")
                else -> 0
            }
        }

    private fun ensureOpen() {
        if (closed) throw DeviceException(DeviceError.IO, "Conexión cerrada")
    }

    override fun close() {
        if (closed) return
        closed = true
        interfaces.forEach { runCatching { connection.releaseInterface(it) } }
        connection.close()
    }

    private companion object {
        const val MAX_TRANSFER = 16 * 1024
        const val WRITE_TIMEOUT_MS = 2_000
    }
}
