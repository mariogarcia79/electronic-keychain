package io.github.mariogarcia79.oledlink.adapter.outbound.ble

import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import io.github.mariogarcia79.oledlink.domain.model.UpdateStage

/** Characteristics of Nordic's "legacy" DFU service (SDK 11), the one the Adafruit bootloader uses. */
interface DfuChannel {
    /** Writes to the control point (0x1531), with response. */
    suspend fun control(bytes: ByteArray)
    /** Writes to the packet characteristic (0x1532), without response. */
    suspend fun packet(bytes: ByteArray)
    /** Next notification from the control point. */
    suspend fun notification(timeoutMs: Long): ByteArray
}

/**
 * Client for Nordic's legacy DFU protocol: the bootloader checks the init packet CRC before accepting
 * the image, so an incomplete or corrupt firmware never boots.
 */
class LegacyDfu(private val channel: DfuChannel, private val receiptEvery: Int = 10) {

    suspend fun run(application: ByteArray, onProgress: (UpdateStage, Float) -> Unit) {
        require(application.isNotEmpty()) { "Firmware vacío" }
        onProgress(UpdateStage.SENDING, 0f)

        // 1. Start: "application" type and sizes [softdevice, bootloader, application]
        channel.control(byteArrayOf(OP_START, IMAGE_APPLICATION))
        channel.packet(le32(0) + le32(0) + le32(application.size.toLong()))
        expect(OP_START)

        // 2. Init packet: board type, accepted SoftDevice version and image CRC
        channel.control(byteArrayOf(OP_INIT, 0x00))
        for (piece in initPacket(application).chunked(PACKET_SIZE)) channel.packet(piece)
        channel.control(byteArrayOf(OP_INIT, 0x01))
        expect(OP_INIT)

        // 3. Receipt notification every [receiptEvery] packets (flow control)
        channel.control(byteArrayOf(OP_RECEIPT_REQUEST, (receiptEvery and 0xFF).toByte(), (receiptEvery shr 8).toByte()))
        channel.control(byteArrayOf(OP_RECEIVE))

        // 4. The image in 20-byte packets
        var sent = 0
        var packets = 0
        while (sent < application.size) {
            val n = minOf(PACKET_SIZE, application.size - sent)
            channel.packet(application.copyOfRange(sent, sent + n))
            sent += n
            packets++
            if (receiptEvery > 0 && packets % receiptEvery == 0 && sent < application.size) {
                val confirmed = awaitReceipt()
                if (confirmed != sent.toLong()) {
                    throw DeviceException(DeviceError.UPDATE_FAILED, "El llavero ha recibido $confirmed de $sent bytes")
                }
                onProgress(UpdateStage.SENDING, sent.toFloat() / application.size)
            }
        }
        onProgress(UpdateStage.SENDING, 1f)
        expect(OP_RECEIVE)

        // 5. Validate (CRC) and boot the new firmware
        onProgress(UpdateStage.VALIDATING, 1f)
        channel.control(byteArrayOf(OP_VALIDATE))
        expect(OP_VALIDATE)
        onProgress(UpdateStage.RESTARTING, 1f)
        try {
            channel.control(byteArrayOf(OP_ACTIVATE_AND_RESET))
        } catch (_: DeviceException) {
            // The keychain restarts and drops the connection: that is expected.
        }
    }

    /** Waits for the response to [op], skipping late receipt notifications. */
    private suspend fun expect(op: Byte) {
        while (true) {
            val n = channel.notification(RESPONSE_TIMEOUT_MS)
            if (n.isNotEmpty() && n[0] == OP_RECEIPT) continue
            if (n.size < 3 || n[0] != OP_RESPONSE || n[1] != op) {
                throw DeviceException(DeviceError.UPDATE_FAILED, "Respuesta inesperada ${n.hex()}")
            }
            val status = n[2].toInt()
            if (status != STATUS_SUCCESS) throw DeviceException(DeviceError.UPDATE_FAILED, describe(op, status))
            return
        }
    }

    private suspend fun awaitReceipt(): Long {
        val n = channel.notification(RESPONSE_TIMEOUT_MS)
        if (n.size >= 5 && n[0] == OP_RECEIPT) {
            return (n[1].toLong() and 0xFF) or ((n[2].toLong() and 0xFF) shl 8) or
                ((n[3].toLong() and 0xFF) shl 16) or ((n[4].toLong() and 0xFF) shl 24)
        }
        if (n.size >= 3 && n[0] == OP_RESPONSE) throw DeviceException(DeviceError.UPDATE_FAILED, describe(n[1], n[2].toInt()))
        throw DeviceException(DeviceError.UPDATE_FAILED, "Respuesta inesperada ${n.hex()}")
    }

    companion object {
        const val PACKET_SIZE = 20
        const val RESPONSE_TIMEOUT_MS = 20_000L
        const val OP_START: Byte = 0x01
        const val OP_INIT: Byte = 0x02
        const val OP_RECEIVE: Byte = 0x03
        const val OP_VALIDATE: Byte = 0x04
        const val OP_ACTIVATE_AND_RESET: Byte = 0x05
        const val OP_SYS_RESET: Byte = 0x06
        const val OP_RECEIPT_REQUEST: Byte = 0x08
        const val OP_RESPONSE: Byte = 0x10
        const val OP_RECEIPT: Byte = 0x11
        const val IMAGE_APPLICATION: Byte = 0x04
        const val STATUS_SUCCESS = 1

        /** Device type the Adafruit bootloader expects for the nRF52840. */
        private const val DEVICE_TYPE = 0x0052
        /** "Any SoftDevice": the application is not tied to a particular SoftDevice version. */
        private const val SD_ANY = 0xFFFE

        /** Init packet (SDK 11 format generated by adafruit-nrfutil): 14 bytes. */
        fun initPacket(application: ByteArray): ByteArray =
            le16(DEVICE_TYPE) + le16(0xFFFF) + le32(0xFFFFFFFFL) + le16(1) + le16(SD_ANY) + le16(crc16(application))

        /** CRC-16/CCITT-FALSE, the crc16_compute of Nordic's SDK. */
        fun crc16(data: ByteArray): Int {
            var crc = 0xFFFF
            for (b in data) {
                crc = ((crc ushr 8) or (crc shl 8)) and 0xFFFF
                crc = crc xor (b.toInt() and 0xFF)
                crc = crc xor ((crc and 0xFF) ushr 4)
                crc = crc xor ((crc shl 12) and 0xFFFF)
                crc = crc xor (((crc and 0xFF) shl 5) and 0xFFFF)
            }
            return crc
        }

        private fun describe(op: Byte, status: Int): String = "Paso $op rechazado: " + when (status) {
            2 -> "estado no válido"
            3 -> "no admitido"
            4 -> "el firmware no cabe"
            5 -> "CRC incorrecto"
            6 -> "fallo en el llavero"
            else -> "código $status"
        }

        private fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
        private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        private fun ByteArray.chunked(size: Int): List<ByteArray> =
            (indices step size).map { copyOfRange(it, minOf(it + size, this.size)) }
        private fun ByteArray.hex(): String = joinToString(" ") { "%02X".format(it) }
    }
}
