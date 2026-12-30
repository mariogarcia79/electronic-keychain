package io.github.mariogarcia79.oledlink.adapter.outbound.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import io.github.mariogarcia79.oledlink.domain.model.FirmwarePackage
import io.github.mariogarcia79.oledlink.domain.model.UpdateProgress
import io.github.mariogarcia79.oledlink.domain.model.UpdateStage
import io.github.mariogarcia79.oledlink.domain.port.outbound.FirmwareUpdater
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Bluetooth update with the Adafruit loader (bootloader), OTAFIX version: the keychain restarts in update mode
 * and advertises Nordic's legacy DFU service with its address + 1 ("XIAO_DFU").
 */
@SuppressLint("MissingPermission")
class BleFirmwareUpdater(private val context: Context) : FirmwareUpdater {

    override suspend fun update(appAddress: String?, firmware: FirmwarePackage, onProgress: (UpdateProgress) -> Unit) {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw DeviceException(DeviceError.BLUETOOTH_UNAVAILABLE)
        if (!adapter.isEnabled) throw DeviceException(DeviceError.BLUETOOTH_OFF)

        var firstError: Exception? = null
        repeat(3) { attempt ->
            onProgress(UpdateProgress(UpdateStage.SEARCHING))
            val device = findBootloader(appAddress)
                ?: throw DeviceException(DeviceError.NOT_IN_UPDATE_MODE, "No aparece el llavero en modo actualización", firstError)
            onProgress(UpdateProgress(UpdateStage.CONNECTING))
            val gatt = GattClient(context, device)
            var control: android.bluetooth.BluetoothGattCharacteristic? = null
            try {
                gatt.connect(refreshCache = true)
                gatt.service(DFU_SERVICE) ?: throw DeviceException(DeviceError.UPDATE_FAILED, "Sin servicio de actualización")
                gatt.requestHighPriority()
                val ctrl = gatt.characteristic(DFU_SERVICE, DFU_CONTROL).also { control = it }
                val packet = gatt.characteristic(DFU_SERVICE, DFU_PACKET)
                gatt.enableNotifications(ctrl)
                val channel = object : DfuChannel {
                    override suspend fun control(bytes: ByteArray) = gatt.write(ctrl, bytes, withResponse = true)
                    override suspend fun packet(bytes: ByteArray) = gatt.write(packet, bytes, withResponse = false)
                    override suspend fun notification(timeoutMs: Long): ByteArray =
                        withTimeoutOrNull(timeoutMs) {
                            try {
                                gatt.notifications.receive().second
                            } catch (_: Exception) {
                                null
                            }
                        } ?: throw DeviceException(DeviceError.UPDATE_FAILED, "El llavero no contesta")
                }
                LegacyDfu(channel).run(firmware.application) { stage, f -> onProgress(UpdateProgress(stage, f)) }
                return
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (firstError == null) firstError = e
                // The loader does not allow starting again in the same session ("invalid state"): it is restarted.
                // If the old firmware is still intact, it boots that one and update mode must be requested again.
                control?.let { c ->
                    try {
                        gatt.write(c, byteArrayOf(LegacyDfu.OP_SYS_RESET), withResponse = true)
                    } catch (_: Exception) {
                    }
                }
            } finally {
                gatt.close()
            }
            if (attempt < 2) delay(3_000)
        }
        throw firstError as? DeviceException ?: DeviceException(DeviceError.UPDATE_FAILED, cause = firstError)
    }

    /** Looks for the loader: the keychain address + 1, or a device advertising the DFU service. */
    private suspend fun findBootloader(appAddress: String?): BluetoothDevice? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        val scanner = adapter.bluetoothLeScanner ?: return null
        val expected = appAddress?.let { addressPlusOne(it) }
        val exact = CompletableDeferred<BluetoothDevice>()
        var best: Pair<BluetoothDevice, Int>? = null
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val address = result.device.address
                if (address == expected || address == appAddress) {
                    if (looksLikeBootloader(result) || address == expected) exact.complete(result.device)
                    return
                }
                if (looksLikeBootloader(result) && (best == null || result.rssi > best!!.second)) {
                    best = result.device to result.rssi
                }
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, callback)
        try {
            return withTimeoutOrNull(SCAN_TIMEOUT_MS) { exact.await() } ?: best?.first
        } finally {
            try {
                scanner.stopScan(callback)
            } catch (_: Exception) {
            }
        }
    }

    private fun looksLikeBootloader(r: ScanResult): Boolean {
        val record = r.scanRecord ?: return false
        if (record.serviceUuids?.contains(ParcelUuid(DFU_SERVICE)) == true) return true
        val name = record.deviceName ?: r.device.name ?: return false
        return name.contains("DFU", ignoreCase = true)
    }

    companion object {
        val DFU_SERVICE: UUID = UUID.fromString("00001530-1212-efde-1523-785feabcd123")
        val DFU_CONTROL: UUID = UUID.fromString("00001531-1212-efde-1523-785feabcd123")
        val DFU_PACKET: UUID = UUID.fromString("00001532-1212-efde-1523-785feabcd123")
        const val SCAN_TIMEOUT_MS = 20_000L

        /** "AA:BB:CC:DD:EE:FF" + 1 (with carry into the last byte, as the loader does). */
        fun addressPlusOne(address: String): String {
            val bytes = address.split(":").map { it.toInt(16) }.toMutableList()
            bytes[5] = (bytes[5] + 1) and 0xFF
            return bytes.joinToString(":") { "%02X".format(it) }
        }
    }
}
