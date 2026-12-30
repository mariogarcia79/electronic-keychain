package io.github.mariogarcia79.oledlink.adapter.outbound.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import io.github.mariogarcia79.oledlink.adapter.outbound.protocol.OledLinkClient
import io.github.mariogarcia79.oledlink.domain.model.LinkKind
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainLink
import io.github.mariogarcia79.oledlink.domain.port.outbound.UsbLinks
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * USB host adapter: detects the keychain (CDC serial port of the XIAO nRF52840), asks the user for permission and
 * opens the data channel.
 */
class UsbDeviceConnector(context: Context) : UsbLinks {
    private val appContext = context.applicationContext
    private val usbManager: UsbManager = requireNotNull(appContext.getSystemService(UsbManager::class.java)) {
        "Este móvil no tiene USB host"
    }

    private val _attached = MutableStateFlow(false)
    override val attached: StateFlow<Boolean> = _attached.asStateFlow()

    @Volatile
    private var pendingPermission: CancellableContinuation<Boolean>? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    pendingPermission?.let { if (it.isActive) it.resume(granted) }
                    pendingPermission = null
                }
                // No need to know which device it was: the whole list is checked again.
                UsbManager.ACTION_USB_DEVICE_ATTACHED, UsbManager.ACTION_USB_DEVICE_DETACHED -> refresh()
            }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(receiver, filter)
        }
        refresh()
    }

    override fun refresh() {
        _attached.value = findDevice() != null
    }

    override suspend fun open(): KeychainLink {
        val device = findDevice() ?: throw DeviceException(DeviceError.NO_DEVICE)
        if (!usbManager.hasPermission(device) && !requestPermission(device)) {
            throw DeviceException(DeviceError.PERMISSION_DENIED)
        }
        val transport = withContext(Dispatchers.IO) { open(device) }
        return OledLinkClient(transport, LinkKind.USB)
    }

    private fun findDevice(): UsbDevice? =
        // Only the keychain firmware (PID 0x80xx), not the loader (0x00xx), which also has a serial port
        usbManager.deviceList.values.firstOrNull { it.vendorId in VENDOR_IDS && it.productId and 0x8000 != 0 && findCdc(it) != null }

    private suspend fun requestPermission(device: UsbDevice): Boolean =
        suspendCancellableCoroutine { continuation ->
            pendingPermission = continuation
            continuation.invokeOnCancellation { pendingPermission = null }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
            val pendingIntent = PendingIntent.getBroadcast(appContext, 0, intent, flags)
            usbManager.requestPermission(device, pendingIntent)
        }

    private fun open(device: UsbDevice): UsbCdcTransport {
        val cdc = findCdc(device) ?: throw DeviceException(DeviceError.OPEN_FAILED, "Sin interfaz CDC")
        val connection = usbManager.openDevice(device) ?: throw DeviceException(DeviceError.OPEN_FAILED)
        val claimed = mutableListOf<UsbInterface>()
        try {
            if (!connection.claimInterface(cdc.data, true)) throw DeviceException(DeviceError.OPEN_FAILED, "Interfaz ocupada")
            claimed += cdc.data
            cdc.control?.let { if (connection.claimInterface(it, true)) claimed += it }

            val controlIndex = cdc.control?.id ?: 0
            // 115200 8N1. Never 1200 baud: in the Adafruit core that restarts the board into the loader.
            val lineCoding = byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0x00, 0x00, 0x08)
            connection.controlTransfer(REQUEST_TYPE_CLASS_INTERFACE, SET_LINE_CODING, 0, controlIndex, lineCoding, lineCoding.size, CONTROL_TIMEOUT_MS)
            connection.controlTransfer(REQUEST_TYPE_CLASS_INTERFACE, SET_CONTROL_LINE_STATE, DTR or RTS, controlIndex, null, 0, CONTROL_TIMEOUT_MS)

            return UsbCdcTransport(connection, claimed, cdc.bulkIn, cdc.bulkOut) {
                usbManager.deviceList.containsKey(device.deviceName)
            }
        } catch (e: Exception) {
            claimed.forEach { runCatching { connection.releaseInterface(it) } }
            connection.close()
            throw if (e is DeviceException) e else DeviceException(DeviceError.OPEN_FAILED, cause = e)
        }
    }

    private class Cdc(val control: UsbInterface?, val data: UsbInterface, val bulkIn: UsbEndpoint, val bulkOut: UsbEndpoint)

    private fun findCdc(device: UsbDevice): Cdc? {
        var control: UsbInterface? = null
        var data: Cdc? = null
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            when (iface.interfaceClass) {
                UsbConstants.USB_CLASS_COMM -> if (control == null) control = iface
                UsbConstants.USB_CLASS_CDC_DATA -> if (data == null) {
                    var bulkIn: UsbEndpoint? = null
                    var bulkOut: UsbEndpoint? = null
                    for (e in 0 until iface.endpointCount) {
                        val ep = iface.getEndpoint(e)
                        if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                        if (ep.direction == UsbConstants.USB_DIR_IN) bulkIn = ep else bulkOut = ep
                    }
                    if (bulkIn != null && bulkOut != null) data = Cdc(null, iface, bulkIn, bulkOut)
                }
            }
        }
        return data?.let { Cdc(control, it.data, it.bulkIn, it.bulkOut) }
    }

    private companion object {
        const val ACTION_USB_PERMISSION = "io.github.mariogarcia79.oledlink.USB_PERMISSION"
        /** Seeed Studio (XIAO) and Adafruit, in case the core uses its VID. */
        val VENDOR_IDS = setOf(0x2886, 0x239A)
        const val REQUEST_TYPE_CLASS_INTERFACE = 0x21
        const val SET_LINE_CODING = 0x20
        const val SET_CONTROL_LINE_STATE = 0x22
        const val DTR = 0x01
        const val RTS = 0x02
        const val CONTROL_TIMEOUT_MS = 1_000
    }
}
