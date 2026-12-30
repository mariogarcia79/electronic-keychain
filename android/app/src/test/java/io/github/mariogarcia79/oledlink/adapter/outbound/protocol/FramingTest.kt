package io.github.mariogarcia79.oledlink.adapter.outbound.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FramingTest {
    @Test
    fun crc16MatchesCcittFalseCheckValue() {
        assertEquals(0x29B1, Crc16.of("123456789".toByteArray()))
    }

    @Test
    fun encodedFrameDecodesBack() {
        val payload = ByteArray(300) { it.toByte() }
        val decoder = FrameDecoder()
        decoder.feed(FrameEncoder.encode(0x04, 7, payload))
        val frame = decoder.poll()!!
        assertEquals(0x04, frame.cmd)
        assertEquals(7, frame.seq)
        assertArrayEquals(payload, frame.payload)
        assertNull(decoder.poll())
    }

    @Test
    fun decoderSkipsGarbageAndCorruptFrames() {
        val good = FrameEncoder.encode(0x81, 1, byteArrayOf(0, 1, 2))
        val bad = FrameEncoder.encode(0x81, 2, byteArrayOf(0, 1, 2)).also { it[7] = 99 }
        val decoder = FrameDecoder()
        decoder.feed(byteArrayOf(0x13, 0xA5.toByte(), 0x00) + bad + byteArrayOf(0xA5.toByte()) + good)
        val frame = decoder.poll()!!
        assertEquals(1, frame.seq)
        assertNull(decoder.poll())
        assertEquals(1, decoder.droppedFrames)
    }

    @Test
    fun decoderHandlesFramesSplitAcrossReads() {
        val bytes = FrameEncoder.encode(0x82, 3, ByteArray(1000) { (it * 7).toByte() })
        val decoder = FrameDecoder()
        bytes.toList().chunked(13).forEach { decoder.feed(it.toByteArray()) }
        assertEquals(1000, decoder.poll()!!.payload.size)
    }

    @Test
    fun utf8NamesAreTruncatedOnCharacterBoundaries() {
        val bytes = OledLinkClient.truncateUtf8("ñandú with accents and more text", 10)
        assertEquals("ñandú wi", bytes.toString(Charsets.UTF_8))
        assertEquals(10, bytes.size)
    }
}
