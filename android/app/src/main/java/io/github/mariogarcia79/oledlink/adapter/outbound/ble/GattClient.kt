package io.github.mariogarcia79.oledlink.adapter.outbound.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * GATT connection with coroutines: operations go one at a time, as Android's Bluetooth stack requires, and
 * notifications arrive through [notifications].
 */
@SuppressLint("MissingPermission")
class GattClient(private val context: Context, val device: BluetoothDevice) {
    private var gatt: BluetoothGatt? = null
    private val lock = Mutex()
    private val connected = CompletableDeferred<Unit>()
    private val discovered = CompletableDeferred<Unit>()
    val disconnected = CompletableDeferred<Int>()

    @Volatile
    private var pending: CompletableDeferred<Any?>? = null

    /** Notifications received: (characteristic, value). */
    val notifications = Channel<Pair<UUID, ByteArray>>(Channel.UNLIMITED)

    var mtu = 23
        private set

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val e = DeviceException(DeviceError.IO, "Desconectado (estado $status)")
                connected.completeExceptionally(e)
                discovered.completeExceptionally(e)
                pending?.completeExceptionally(e)
                disconnected.complete(status)
                notifications.close()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) discovered.complete(Unit)
            else discovered.completeExceptionally(DeviceException(DeviceError.IO, "Servicios: $status"))
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) this@GattClient.mtu = mtu
            pending?.complete(mtu)
        }

        @Deprecated("API antigua, Android 12 o anterior")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            finish(status, c.value ?: ByteArray(0))
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            finish(status, value)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            finish(status, Unit)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            finish(status, Unit)
        }

        @Deprecated("API antigua, Android 12 o anterior")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            notifications.trySend(c.uuid to (c.value?.copyOf() ?: ByteArray(0)))
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            notifications.trySend(c.uuid to value)
        }
    }

    private fun finish(status: Int, value: Any?) {
        if (status == BluetoothGatt.GATT_SUCCESS) pending?.complete(value) else pending?.completeExceptionally(statusError(status))
    }

    private fun statusError(status: Int): DeviceException =
        if (status == GATT_INSUFFICIENT_AUTHENTICATION || status == GATT_INSUFFICIENT_ENCRYPTION) {
            DeviceException(DeviceError.PAIRING_FAILED, "Sin cifrar (estado $status)")
        } else {
            DeviceException(DeviceError.IO, "Estado GATT $status")
        }

    suspend fun connect(refreshCache: Boolean = false) {
        val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw DeviceException(DeviceError.OPEN_FAILED)
        gatt = g
        withTimeoutOrNull(CONNECT_TIMEOUT_MS) { connected.await() } ?: throw DeviceException(DeviceError.TIMEOUT, "Sin conexión")
        if (refreshCache) {
            // The loader and the application have different services at the same address: the cache is dropped
            try {
                g.javaClass.getMethod("refresh").invoke(g)
            } catch (_: Exception) {
            }
            delay(300)
        }
        if (!g.discoverServices()) throw DeviceException(DeviceError.IO, "No se pueden buscar los servicios")
        withTimeoutOrNull(CONNECT_TIMEOUT_MS) { discovered.await() } ?: throw DeviceException(DeviceError.TIMEOUT, "Sin servicios")
    }

    fun service(uuid: UUID): BluetoothGattService? = gatt?.getService(uuid)

    fun characteristic(service: UUID, uuid: UUID): BluetoothGattCharacteristic =
        service(service)?.getCharacteristic(uuid) ?: throw DeviceException(DeviceError.NOT_A_KEYCHAIN, "Falta $uuid")

    suspend fun requestMtu(desired: Int): Int = try {
        operation { it.requestMtu(desired) }
        mtu
    } catch (_: DeviceException) {
        mtu
    }

    fun requestHighPriority() {
        gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
    }

    /** High: short intervals for transfers. Balanced: the radio wakes less often (battery). */
    fun requestPriority(high: Boolean) {
        try {
            gatt?.requestConnectionPriority(
                if (high) BluetoothGatt.CONNECTION_PRIORITY_HIGH else BluetoothGatt.CONNECTION_PRIORITY_BALANCED,
            )
        } catch (_: Exception) {
        }
    }

    suspend fun read(c: BluetoothGattCharacteristic): ByteArray = operation { it.readCharacteristic(c) } as ByteArray

    suspend fun write(c: BluetoothGattCharacteristic, value: ByteArray, withResponse: Boolean) {
        val type = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        operation { g ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                var r = g.writeCharacteristic(c, value, type)
                var tries = 0
                // The stack queue is full: wait a little and retry
                while (r == BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY && tries++ < 50) {
                    Thread.sleep(5)
                    r = g.writeCharacteristic(c, value, type)
                }
                r == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                c.value = value
                c.writeType = type
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
        }
    }

    /** Enables notifications on a characteristic (writes its CCCD descriptor). */
    suspend fun enableNotifications(c: BluetoothGattCharacteristic) {
        val g = gatt ?: throw DeviceException(DeviceError.NOT_CONNECTED)
        if (!g.setCharacteristicNotification(c, true)) throw DeviceException(DeviceError.IO, "Sin avisos")
        val d = c.getDescriptor(CCCD) ?: throw DeviceException(DeviceError.NOT_A_KEYCHAIN, "Sin CCCD")
        val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        operation { gg ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gg.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                d.value = value
                @Suppress("DEPRECATION")
                gg.writeDescriptor(d)
            }
        }
    }

    /** Starts a GATT operation and waits for its callback. If it fails for lack of encryption, Android encrypts and it is retried. */
    private suspend fun operation(start: (BluetoothGatt) -> Boolean): Any? = lock.withLock {
        try {
            runOnce(start)
        } catch (e: DeviceException) {
            if (e.error != DeviceError.PAIRING_FAILED) throw e
            delay(1_500)
            runOnce(start)
        }
    }

    private suspend fun runOnce(start: (BluetoothGatt) -> Boolean): Any? {
        val g = gatt ?: throw DeviceException(DeviceError.NOT_CONNECTED)
        if (disconnected.isCompleted) throw DeviceException(DeviceError.IO, "Desconectado")
        val result = CompletableDeferred<Any?>()
        pending = result
        try {
            // Android refuses a new operation while its queue is busy (sending a long upload, for example):
            // that is not a broken link, so wait a little and try again instead of dropping the connection.
            val rejectDeadline = System.currentTimeMillis() + REJECTED_RETRY_MS
            while (!start(g)) {
                if (disconnected.isCompleted) throw DeviceException(DeviceError.IO, "Desconectado")
                if (System.currentTimeMillis() > rejectDeadline) {
                    throw DeviceException(DeviceError.IO, "La pila Bluetooth rechazó la operación")
                }
                delay(REJECTED_PAUSE_MS)
            }
            val done = withTimeoutOrNull(OPERATION_TIMEOUT_MS) { result.await() ?: NULL_MARK }
                ?: throw DeviceException(DeviceError.TIMEOUT, "Operación Bluetooth sin respuesta")
            return if (done === NULL_MARK) null else done
        } finally {
            pending = null
        }
    }

    fun close() {
        val g = gatt ?: return
        gatt = null
        try {
            g.disconnect()
        } catch (_: Exception) {
        }
        g.close()
        notifications.close()
    }

    companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val OPERATION_TIMEOUT_MS = 10_000L
        /** How long a busy Bluetooth queue is waited for before giving up on the link. */
        const val REJECTED_RETRY_MS = 3_000L
        const val REJECTED_PAUSE_MS = 15L
        const val GATT_INSUFFICIENT_AUTHENTICATION = 5
        const val GATT_INSUFFICIENT_ENCRYPTION = 15
        private val NULL_MARK = Any()
    }
}
