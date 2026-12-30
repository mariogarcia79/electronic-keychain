package io.github.mariogarcia79.oledlink.adapter.outbound.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import io.github.mariogarcia79.oledlink.adapter.outbound.protocol.ByteTransport
import io.github.mariogarcia79.oledlink.adapter.outbound.protocol.OledLinkClient
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import io.github.mariogarcia79.oledlink.domain.model.FoundKeychain
import io.github.mariogarcia79.oledlink.domain.model.LinkKind
import io.github.mariogarcia79.oledlink.domain.port.outbound.BluetoothLinks
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Constants of the Bluetooth link with the keychain (see firmware/ojos/radar.cpp). */
object OjosBle {
    private fun uuid(short: Int): UUID = UUID.fromString("e3a0%04x-6d2f-4b8e-a1c7-0f4b2d9c5e71".format(short))
    val SERVICE: UUID = uuid(0x0010)
    val RX: UUID = uuid(0x0011)
    val TX: UUID = uuid(0x0012)
    val INFO: UUID = uuid(0x0013)
    const val COMPANY_ID = 0xFFFF
    const val VERSION = 2

    /** Manufacturer data (without the company ID): 'O' 'J' version couple(4) keychain(4). */
    fun parseAdvertisement(data: ByteArray?): Pair<Long, Long>? {
        if (data == null || data.size < 11) return null
        if (data[0] != 'O'.code.toByte() || data[1] != 'J'.code.toByte() || (data[2].toInt() and 0x0F) != VERSION) return null
        return u32(data, 3) to u32(data, 7)
    }

    private fun u32(d: ByteArray, o: Int): Long =
        (d[o].toLong() and 0xFF) or ((d[o + 1].toLong() and 0xFF) shl 8) or
            ((d[o + 2].toLong() and 0xFF) shl 16) or ((d[o + 3].toLong() and 0xFF) shl 24)
}

/** Outbound adapter: keychains over Bluetooth Low Energy with the framework API (no libraries). */
@SuppressLint("MissingPermission")
class BleLinks(private val context: Context, private val scope: CoroutineScope) : BluetoothLinks {
    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val _enabled = MutableStateFlow(adapter?.isEnabled == true)
    override val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _found = MutableStateFlow<List<FoundKeychain>>(emptyList())
    override val found: StateFlow<List<FoundKeychain>> = _found.asStateFlow()

    private val seen = LinkedHashMap<String, Pair<FoundKeychain, Long>>()
    private var scanCallback: ScanCallback? = null
    private var pruneJob: Job? = null

    init {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF)
                _enabled.value = state == BluetoothAdapter.STATE_ON
                if (state != BluetoothAdapter.STATE_ON) {
                    scanCallback = null
                    pruneJob?.cancel()
                }
            }
        }
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
    }

    override fun readiness(): DeviceError? {
        val a = adapter ?: return DeviceError.BLUETOOTH_UNAVAILABLE
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        for (p in permissions) {
            if (context.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return DeviceError.NO_PERMISSION
        }
        _enabled.value = a.isEnabled
        return if (a.isEnabled) null else DeviceError.BLUETOOTH_OFF
    }

    // ------------------------------------------------------------------ search

    override fun startScan() {
        if (scanCallback != null || readiness() != null) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result)
            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (r in results) handle(r)
            }
            override fun onScanFailed(errorCode: Int) {
                scanCallback = null
            }
        }
        val filter = ScanFilter.Builder()
            .setManufacturerData(OjosBle.COMPANY_ID, byteArrayOf('O'.code.toByte(), 'J'.code.toByte()), byteArrayOf(-1, -1))
            .build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(listOf(filter), settings, callback)
        } catch (_: Exception) {
            return
        }
        scanCallback = callback
        pruneJob = scope.launch {
            while (isActive) {
                delay(2_000)
                prune()
            }
        }
    }

    override fun stopScan() {
        val callback = scanCallback ?: return
        scanCallback = null
        pruneJob?.cancel()
        try {
            adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (_: Exception) {
        }
    }

    private fun handle(result: ScanResult) {
        val record = result.scanRecord ?: return
        val (couple, device) = OjosBle.parseAdvertisement(record.getManufacturerSpecificData(OjosBle.COMPANY_ID)) ?: return
        val name = record.deviceName ?: "Ojos-%04X".format(device and 0xFFFF)
        synchronized(seen) {
            seen[result.device.address] = FoundKeychain(result.device.address, device, couple, name, result.rssi) to
                SystemClock.elapsedRealtime()
            publish()
        }
    }

    private fun prune() {
        val limit = SystemClock.elapsedRealtime() - FORGET_AFTER_MS
        synchronized(seen) {
            if (seen.values.removeAll { it.second < limit }) publish()
        }
    }

    private fun publish() {
        _found.value = seen.values.map { it.first }.sortedByDescending { it.rssi }
    }

    // ------------------------------------------------------------------ bond and connection

    override suspend fun pair(address: String) {
        readiness()?.let { throw DeviceException(it) }
        val device = adapter!!.getRemoteDevice(address)
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            // Old bond (from another version or another owner): the keychain no longer has those keys
            forget(address)
            withTimeoutOrNull(5_000) { while (device.bondState != BluetoothDevice.BOND_NONE) delay(100) }
        }
        val ok = withTimeoutOrNull(BOND_TIMEOUT_MS) {
            suspendCancellableCoroutine<Unit> { cont ->
                var sawBonding = false
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        val d = bondDevice(intent) ?: return
                        if (d.address != device.address) return
                        when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                            BluetoothDevice.BOND_BONDING -> sawBonding = true
                            BluetoothDevice.BOND_BONDED -> finish(null)
                            BluetoothDevice.BOND_NONE -> if (sawBonding) finish(DeviceException(DeviceError.PAIRING_FAILED))
                        }
                    }

                    fun finish(error: Throwable?) {
                        try {
                            context.unregisterReceiver(this)
                        } catch (_: IllegalArgumentException) {
                        }
                        if (!cont.isActive) return
                        if (error == null) cont.resume(Unit) else cont.resumeWithException(error)
                    }
                }
                val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                } else {
                    context.registerReceiver(receiver, filter)
                }
                cont.invokeOnCancellation {
                    try {
                        context.unregisterReceiver(receiver)
                    } catch (_: IllegalArgumentException) {
                    }
                }
                if (!device.createBond() && device.bondState != BluetoothDevice.BOND_BONDING) {
                    receiver.finish(DeviceException(DeviceError.PAIRING_FAILED))
                }
            }
        }
        if (ok == null) throw DeviceException(DeviceError.TIMEOUT, "Vinculación sin respuesta")
    }

    @Suppress("DEPRECATION")
    private fun bondDevice(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }

    override suspend fun open(address: String): KeychainLink {
        readiness()?.let { throw DeviceException(it) }
        val device = adapter!!.getRemoteDevice(address)
        var gatt = GattClient(context, device)
        try {
            try {
                gatt.connect()
            } catch (e: DeviceException) {
                // The first attempt often fails on Android (status 133): retried once
                gatt.close()
                delay(600)
                gatt = GattClient(context, device)
                gatt.connect()
            }
            gatt.service(OjosBle.SERVICE) ?: throw DeviceException(DeviceError.NOT_A_KEYCHAIN)
            gatt.requestMtu(247)
            gatt.requestHighPriority()
            val tx = gatt.characteristic(OjosBle.SERVICE, OjosBle.TX)
            val rx = gatt.characteristic(OjosBle.SERVICE, OjosBle.RX)
            gatt.enableNotifications(tx)    // needs the encrypted link: fails if the keychain does not know us
            return OledLinkClient(BlePipeTransport(gatt, rx), LinkKind.BLUETOOTH, OledLinkClient.BLE_CHUNK_SIZE)
        } catch (e: Exception) {
            gatt.close()
            throw if (e is DeviceException) e else DeviceException(DeviceError.IO, cause = e)
        }
    }

    override fun forget(address: String) {
        try {
            val device = adapter?.getRemoteDevice(address) ?: return
            device.javaClass.getMethod("removeBond").invoke(device)
        } catch (_: Exception) {
        }
    }

    private companion object {
        const val FORGET_AFTER_MS = 10_000L
        const val BOND_TIMEOUT_MS = 90_000L
    }
}

/** Byte channel over the keychain service: writes go to RX and data comes back as TX notifications. */
class BlePipeTransport(
    private val gatt: GattClient,
    private val rx: android.bluetooth.BluetoothGattCharacteristic,
) : ByteTransport {
    private var pending = ByteArray(0)

    override fun setFast(fast: Boolean) = gatt.requestPriority(fast)

    override suspend fun write(data: ByteArray) {
        val chunk = (gatt.mtu - 3).coerceIn(20, 244)
        var off = 0
        while (off < data.size) {
            val n = minOf(chunk, data.size - off)
            gatt.write(rx, data.copyOfRange(off, off + n), withResponse = false)
            off += n
        }
    }

    override suspend fun read(buffer: ByteArray, timeoutMs: Int): Int {
        if (pending.isEmpty()) {
            if (gatt.disconnected.isCompleted) throw DeviceException(DeviceError.IO, "Desconectado")
            val next = withTimeoutOrNull(timeoutMs.toLong()) {
                try {
                    gatt.notifications.receive()
                } catch (_: Exception) {
                    null
                }
            } ?: return if (gatt.disconnected.isCompleted) throw DeviceException(DeviceError.IO, "Desconectado") else 0
            pending = next.second
        }
        val n = minOf(buffer.size, pending.size)
        pending.copyInto(buffer, 0, 0, n)
        pending = pending.copyOfRange(n, pending.size)
        return n
    }

    override fun close() {
        gatt.close()
    }
}
