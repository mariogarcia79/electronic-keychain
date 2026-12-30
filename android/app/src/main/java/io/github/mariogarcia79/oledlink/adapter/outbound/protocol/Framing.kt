package io.github.mariogarcia79.oledlink.adapter.outbound.protocol

import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException

/** Protocol constants (see docs/PROTOCOL.md and firmware/ojos/Protocol.h). */
internal object Wire {
    const val SYNC0 = 0xA5
    const val SYNC1 = 0x5A
    const val RESPONSE_FLAG = 0x80
    const val MAX_PAYLOAD = 4096
    const val OVERHEAD = 8

    const val CMD_HELLO = 0x01
    const val CMD_LIST = 0x02
    const val CMD_BEGIN = 0x03
    const val CMD_DATA = 0x04
    const val CMD_COMMIT = 0x05
    const val CMD_DELETE = 0x06
    const val CMD_STATUS = 0x09
    const val CMD_GET_KCONFIG = 0x0A
    const val CMD_SET_KCONFIG = 0x0B
    const val CMD_TEST_MOOD = 0x0C
    const val CMD_READ = 0x0D
    const val CMD_UNPAIR = 0x0E
    const val CMD_ENTER_DFU = 0x0F
    const val CMD_WAKE = 0x10
    const val CMD_SHOW_GIFT = 0x11

    const val ST_OK = 0
    const val ST_BAD_CRC = 1
    const val ST_UNKNOWN_CMD = 2
    const val ST_BAD_ARGS = 3
    const val ST_NO_SPACE = 4
    const val ST_NOT_FOUND = 5
    const val ST_IO_ERROR = 6
    const val ST_BAD_STATE = 7
    const val ST_TOO_MANY = 8
    const val ST_LOW_BATTERY = 9

    const val ID_ALL = 0xFFFF
}

/** CRC-16/CCITT-FALSE (polynomial 0x1021, initial value 0xFFFF), as in the firmware. */
internal object Crc16 {
    fun update(crc: Int, b: Int): Int {
        var c = crc xor ((b and 0xFF) shl 8)
        repeat(8) {
            c = if (c and 0x8000 != 0) (c shl 1) xor 0x1021 else c shl 1
        }
        return c and 0xFFFF
    }

    fun of(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0xFFFF
        for (i in offset until offset + length) crc = update(crc, data[i].toInt())
        return crc
    }
}

internal class Frame(val cmd: Int, val seq: Int, val payload: ByteArray)

internal object FrameEncoder {
    fun encode(cmd: Int, seq: Int, payload: ByteArray): ByteArray {
        require(payload.size <= Wire.MAX_PAYLOAD) { "Trama demasiado grande: ${payload.size}" }
        val out = ByteArray(Wire.OVERHEAD + payload.size)
        out[0] = Wire.SYNC0.toByte()
        out[1] = Wire.SYNC1.toByte()
        out[2] = cmd.toByte()
        out[3] = seq.toByte()
        out[4] = (payload.size and 0xFF).toByte()
        out[5] = (payload.size ushr 8).toByte()
        payload.copyInto(out, 6)
        val crc = Crc16.of(out, 2, 4 + payload.size)
        out[6 + payload.size] = (crc and 0xFF).toByte()
        out[7 + payload.size] = (crc ushr 8).toByte()
        return out
    }
}

/** Rebuilds frames from a byte stream; drops those that arrive with a wrong CRC. */
internal class FrameDecoder {
    private enum class State { SYNC0, SYNC1, CMD, SEQ, LEN0, LEN1, PAYLOAD, CRC0, CRC1 }

    private var state = State.SYNC0
    private var cmd = 0
    private var seq = 0
    private var len = 0
    private var pos = 0
    private var crc = 0xFFFF
    private var rxCrc = 0
    private var payload = ByteArray(0)
    private val ready = ArrayDeque<Frame>()

    var droppedFrames: Int = 0
        private set

    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
        for (i in offset until offset + length) feedByte(data[i].toInt() and 0xFF)
    }

    fun poll(): Frame? = ready.removeFirstOrNull()

    fun reset() {
        state = State.SYNC0
        ready.clear()
    }

    private fun feedByte(b: Int) {
        when (state) {
            State.SYNC0 -> if (b == Wire.SYNC0) state = State.SYNC1
            State.SYNC1 -> state = when (b) {
                Wire.SYNC1 -> State.CMD
                Wire.SYNC0 -> State.SYNC1
                else -> State.SYNC0
            }
            State.CMD -> {
                cmd = b
                crc = Crc16.update(0xFFFF, b)
                state = State.SEQ
            }
            State.SEQ -> {
                seq = b
                crc = Crc16.update(crc, b)
                state = State.LEN0
            }
            State.LEN0 -> {
                len = b
                crc = Crc16.update(crc, b)
                state = State.LEN1
            }
            State.LEN1 -> {
                len = len or (b shl 8)
                crc = Crc16.update(crc, b)
                if (len > Wire.MAX_PAYLOAD) {
                    state = State.SYNC0
                } else {
                    payload = ByteArray(len)
                    pos = 0
                    state = if (len == 0) State.CRC0 else State.PAYLOAD
                }
            }
            State.PAYLOAD -> {
                payload[pos++] = b.toByte()
                crc = Crc16.update(crc, b)
                if (pos == len) state = State.CRC0
            }
            State.CRC0 -> {
                rxCrc = b
                state = State.CRC1
            }
            State.CRC1 -> {
                rxCrc = rxCrc or (b shl 8)
                state = State.SYNC0
                if (rxCrc == crc) ready.addLast(Frame(cmd, seq, payload)) else droppedFrames++
            }
        }
    }
}

/** Escritura little endian. */
internal class ByteWriter(capacity: Int = 64) {
    private var buf = ByteArray(capacity)
    private var size = 0

    private fun ensure(extra: Int) {
        if (size + extra > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + extra))
    }

    fun u8(v: Int) = apply {
        ensure(1)
        buf[size++] = v.toByte()
    }

    fun u16(v: Int) = apply {
        u8(v and 0xFF)
        u8((v ushr 8) and 0xFF)
    }

    fun u32(v: Long) = apply {
        for (i in 0 until 4) u8(((v ushr (8 * i)) and 0xFF).toInt())
    }

    fun bytes(src: ByteArray, offset: Int = 0, length: Int = src.size - offset) = apply {
        ensure(length)
        src.copyInto(buf, size, offset, offset + length)
        size += length
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

/** Little-endian reading; if the response is too short it throws DeviceException(PROTOCOL). */
internal class ByteReader(private val data: ByteArray) {
    private var pos = 0

    val remaining: Int get() = data.size - pos

    private fun need(n: Int) {
        if (pos + n > data.size) throw DeviceException(DeviceError.PROTOCOL, "Respuesta demasiado corta")
    }

    fun u8(): Int {
        need(1)
        return data[pos++].toInt() and 0xFF
    }

    fun u16(): Int = u8() or (u8() shl 8)

    fun u32(): Long = u16().toLong() or (u16().toLong() shl 16)

    fun bytes(n: Int): ByteArray {
        need(n)
        return data.copyOfRange(pos, pos + n).also { pos += n }
    }
}
