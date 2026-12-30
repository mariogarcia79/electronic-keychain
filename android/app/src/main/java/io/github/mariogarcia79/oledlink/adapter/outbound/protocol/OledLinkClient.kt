package io.github.mariogarcia79.oledlink.adapter.outbound.protocol

import io.github.mariogarcia79.oledlink.domain.eyes.Mood
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.DisplayGeometry
import io.github.mariogarcia79.oledlink.domain.model.DisplayItem
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.KeychainIdentity
import io.github.mariogarcia79.oledlink.domain.model.KeychainSettings
import io.github.mariogarcia79.oledlink.domain.model.KeychainStatus
import io.github.mariogarcia79.oledlink.domain.model.LinkKind
import io.github.mariogarcia79.oledlink.domain.model.Show
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainLink
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.zip.CRC32

/**
 * Adapter for the [KeychainLink] port: speaks the keychain frame protocol over any [ByteTransport]
 * (USB or Bluetooth). See docs/PROTOCOL.md.
 */
class OledLinkClient(
    private val transport: ByteTransport,
    override val kind: LinkKind,
    private val chunkSize: Int = CHUNK_SIZE,
    private val clock: () -> Long = System::currentTimeMillis,
    private val requestTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val commitTimeoutMs: Long = COMMIT_TIMEOUT_MS,
) : KeychainLink {
    private val mutex = Mutex()
    private val decoder = FrameDecoder()
    private val rx = ByteArray(RX_BUFFER)
    private var nextSeq = 0

    override fun setFast(fast: Boolean) = transport.setFast(fast)

    override suspend fun hello(): KeychainIdentity {
        val r = ByteReader(request(Wire.CMD_HELLO))
        val protocol = r.u8()
        r.u16() // width
        r.u16() // height
        val total = r.u32()
        val used = r.u32()
        val maxItems = r.u16()
        r.u16() // number of memes
        r.u16() // maximum frames
        r.u16() // maximum scrolling text width
        val firmware = r.bytes(r.u8()).toString(Charsets.UTF_8)
        if (protocol < 2 || r.remaining < 8) {
            throw DeviceException(DeviceError.INCOMPATIBLE_FIRMWARE, "Firmware $firmware (protocolo $protocol)")
        }
        val deviceId = r.u32()
        val coupleId = r.u32()
        return KeychainIdentity(protocol, firmware, deviceId, coupleId, total, used, maxItems)
    }

    override suspend fun listMemes(): List<DisplayItem> = decodeList(request(Wire.CMD_LIST))

    private fun decodeList(payload: ByteArray): List<DisplayItem> {
        val r = ByteReader(payload)
        val count = r.u16()
        return List(count) {
            val id = r.u16()
            val kind = ItemKind.fromCode(r.u8())
            val width = r.u16()
            val height = r.u16()
            val frames = r.u16()
            val size = r.u32()
            val name = r.bytes(r.u8()).toString(Charsets.UTF_8)
            DisplayItem(id, name, kind, width, height, frames, size)
        }
    }

    override suspend fun upload(content: DisplayContent, onProgress: (Float) -> Unit): Int {
        val data = serialize(content)
        val name = truncateUtf8(content.name, DisplayGeometry.MAX_NAME_BYTES)
        val begin = ByteWriter()
            .u8(content.kind.code)
            .u16(content.width)
            .u16(content.height)
            .u16(content.frames.size)
            .u16(content.scrollSpeed)
            .u32(data.size.toLong())
            .u8(name.size)
            .bytes(name)
            .toByteArray()
        val id = ByteReader(request(Wire.CMD_BEGIN, begin)).u16()

        var offset = 0
        onProgress(0f)
        while (offset < data.size) {
            val n = minOf(chunkSize, data.size - offset)
            val chunk = ByteWriter(n + 4).u32(offset.toLong()).bytes(data, offset, n).toByteArray()
            request(Wire.CMD_DATA, chunk)
            offset += n
            onProgress(offset.toFloat() / data.size)
        }

        val crc = CRC32().apply { update(data) }.value
        request(Wire.CMD_COMMIT, ByteWriter().u32(crc).toByteArray(), commitTimeoutMs) { e ->
            // A retried commit after a lost answer: older firmware no longer has the upload open.
            // If the item is there with the right size, the first commit worked.
            val stored = decodeList(exchange(Wire.CMD_LIST, EMPTY, requestTimeoutMs))
            if (e.error == DeviceError.REJECTED && stored.any { it.id == id && it.sizeBytes == data.size.toLong() }) EMPTY
            else null
        }
        return id
    }

    override suspend fun delete(itemId: Int) {
        // If the first answer was lost, the retry finds it already deleted.
        request(Wire.CMD_DELETE, ByteWriter().u16(itemId).toByteArray()) { e -> if (e.error == DeviceError.NOT_FOUND) EMPTY else null }
    }

    override suspend fun read(itemId: Int, offset: Long, length: Int): ByteArray =
        request(Wire.CMD_READ, ByteWriter().u16(itemId).u32(offset).u16(length.coerceIn(1, MAX_READ)).toByteArray())

    override suspend fun status(): KeychainStatus = decodeStatus(request(Wire.CMD_STATUS))

    override suspend fun settings(): KeychainSettings = decodeSettings(request(Wire.CMD_GET_KCONFIG))

    override suspend fun saveSettings(settings: KeychainSettings) {
        request(Wire.CMD_SET_KCONFIG, encodeSettings(settings))
    }

    override suspend fun testMood(mood: Int, seconds: Int) {
        request(Wire.CMD_TEST_MOOD, byteArrayOf(mood.coerceIn(0, 3).toByte(), seconds.coerceIn(1, 255).toByte()))
    }

    override suspend fun unpair() {
        request(Wire.CMD_UNPAIR)
    }

    override suspend fun enterUpdateMode() {
        request(Wire.CMD_ENTER_DFU, retries = 0)   // the keychain restarts: there is nothing to retry
    }

    override suspend fun wake() {
        request(Wire.CMD_WAKE)
    }

    override suspend fun showGift(itemId: Int) {
        request(Wire.CMD_SHOW_GIFT, ByteWriter().u16(itemId).toByteArray())
    }

    override fun close() {
        transport.close()
    }

    /**
     * Sends a request and waits for its answer. A lost frame, a lost answer or a frame that arrives corrupted
     * (TIMEOUT, BAD_CRC, PROTOCOL) is retried [retries] times before giving up: every command is safe to repeat
     * (the firmware acknowledges repeated data blocks without writing them twice). If a retry fails with another
     * error, [afterRetry] can decide that the first attempt worked after all (its answer was the one lost).
     */
    private suspend fun request(
        cmd: Int,
        payload: ByteArray = EMPTY,
        timeoutMs: Long = requestTimeoutMs,
        retries: Int = RETRIES,
        afterRetry: (suspend (DeviceException) -> ByteArray?)? = null,
    ): ByteArray = mutex.withLock {
        var attempt = 0
        while (true) {
            try {
                return@withLock exchange(cmd, payload, timeoutMs)
            } catch (e: DeviceException) {
                if (attempt > 0 && afterRetry != null && !e.error.transient) {
                    afterRetry(e)?.let { return@withLock it }
                }
                if (!e.error.transient || attempt >= retries) throw e
                attempt++
            }
        }
        @Suppress("UNREACHABLE_CODE")
        EMPTY
    }

    /** One attempt, with the mutex already held. */
    private suspend fun exchange(cmd: Int, payload: ByteArray, timeoutMs: Long): ByteArray {
        val seq = nextSeq
        nextSeq = (nextSeq + 1) and 0xFF
        transport.write(FrameEncoder.encode(cmd, seq, payload))
        return interpret(awaitResponse(cmd or Wire.RESPONSE_FLAG, seq, timeoutMs))
    }

    private val DeviceError.transient: Boolean
        get() = this == DeviceError.TIMEOUT || this == DeviceError.BAD_CRC || this == DeviceError.PROTOCOL

    private suspend fun awaitResponse(cmd: Int, seq: Int, timeoutMs: Long): Frame {
        val deadline = clock() + timeoutMs
        while (true) {
            while (true) {
                val frame = decoder.poll() ?: break
                // Late responses to earlier requests are ignored.
                if (frame.cmd == cmd && frame.seq == seq) return frame
            }
            val remaining = deadline - clock()
            if (remaining <= 0) throw DeviceException(DeviceError.TIMEOUT, "Sin respuesta al comando 0x%02X".format(cmd))
            val n = transport.read(rx, remaining.coerceAtMost(READ_SLICE_MS).toInt())
            if (n > 0) decoder.feed(rx, 0, n)
        }
    }

    private fun interpret(frame: Frame): ByteArray {
        if (frame.payload.isEmpty()) throw DeviceException(DeviceError.PROTOCOL, "Respuesta sin estado")
        val status = frame.payload[0].toInt() and 0xFF
        if (status != Wire.ST_OK) throw DeviceException(statusToError(status), "Estado $status")
        return frame.payload.copyOfRange(1, frame.payload.size)
    }

    companion object {
        const val CHUNK_SIZE = 2048
        /** Over Bluetooth, smaller chunks: each frame is split into ~240-byte packets. */
        const val BLE_CHUNK_SIZE = 1024
        const val MAX_READ = 2048
        const val DEFAULT_TIMEOUT_MS = 3_000L
        const val COMMIT_TIMEOUT_MS = 15_000L
        /** Extra attempts after a lost or corrupted frame. */
        const val RETRIES = 2
        private const val READ_SLICE_MS = 250L
        private const val RX_BUFFER = 4096
        private const val FLAG_ROTATE180 = 0x02
        private const val STF_NEAR = 1
        private const val STF_USB = 4
        private const val STF_CHARGING = 8
        private const val STF_BATT_LOW = 16
        private const val STF_IMU = 32
        private const val STF_OLED = 64
        private const val STF_AWAKE = 128
        private const val APART_UNKNOWN = 0xFFFFFFFFL

        fun encodeSettings(s: KeychainSettings): ByteArray {
            val c = s.sanitized()
            return ByteWriter(12)
                .u8(c.show.code)
                .u16(c.memeId)
                .u16(c.intervalSeconds)
                .u8(c.brightness)
                .u8(c.motion)
                .u8(c.eyeStyle)
                .u8(c.happyAnimation)
                .u8(c.sadAnimation)
                .u8(if (c.rotated180) FLAG_ROTATE180 else 0)
                .u8(c.dizzyAnimation)
                .toByteArray()
        }

        fun decodeSettings(data: ByteArray): KeychainSettings {
            val r = ByteReader(data)
            return KeychainSettings(
                show = Show.fromCode(r.u8()),
                memeId = r.u16(),
                intervalSeconds = r.u16(),
                brightness = r.u8(),
                motion = r.u8(),
                eyeStyle = r.u8(),
                happyAnimation = r.u8(),
                sadAnimation = r.u8(),
                rotated180 = r.u8() and FLAG_ROTATE180 != 0,
                dizzyAnimation = if (r.remaining > 0) r.u8() else 0,
            ).sanitized()
        }

        fun decodeStatus(data: ByteArray): KeychainStatus {
            val r = ByteReader(data)
            val mood = Mood.fromCode(r.u8())
            val flags = r.u8()
            val apart = r.u32()
            val mv = r.u16()
            val pct = r.u8()
            val rssi = r.u8().toByte().toInt()
            val uptime = r.u32()
            return KeychainStatus(
                mood = mood,
                together = flags and STF_NEAR != 0,
                usb = flags and STF_USB != 0,
                charging = flags and STF_CHARGING != 0,
                batteryLow = flags and STF_BATT_LOW != 0,
                imuOk = flags and STF_IMU != 0,
                oledOk = flags and STF_OLED != 0,
                awake = flags and STF_AWAKE != 0,
                secondsApart = if (apart == APART_UNKNOWN) null else apart,
                batteryMv = mv,
                batteryPercent = pct,
                partnerRssi = rssi,
                uptimeSeconds = uptime,
            )
        }
        private val EMPTY = ByteArray(0)

        /** Format on the keychain: delays u16 (animations only) followed by the bitmaps. */
        fun serialize(content: DisplayContent): ByteArray {
            val w = ByteWriter(content.sizeBytes)
            if (content.kind == ItemKind.ANIMATION) content.delaysMs.forEach { w.u16(it) }
            content.frames.forEach { w.bytes(it.bytes) }
            return w.toByteArray()
        }

        fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
            var end = text.length
            while (end > 0) {
                val bytes = text.substring(0, end).toByteArray(Charsets.UTF_8)
                if (bytes.size <= maxBytes) return bytes
                end--
                if (end > 0 && Character.isLowSurrogate(text[end])) end--
            }
            return ByteArray(0)
        }

        internal fun statusToError(status: Int): DeviceError = when (status) {
            Wire.ST_BAD_CRC -> DeviceError.BAD_CRC
            Wire.ST_NO_SPACE -> DeviceError.NO_SPACE
            Wire.ST_TOO_MANY -> DeviceError.TOO_MANY_ITEMS
            Wire.ST_LOW_BATTERY -> DeviceError.LOW_BATTERY
            Wire.ST_NOT_FOUND -> DeviceError.NOT_FOUND
            Wire.ST_IO_ERROR -> DeviceError.STORAGE
            else -> DeviceError.REJECTED
        }
    }
}
