package io.github.mariogarcia79.oledlink.domain.cloud

import io.github.mariogarcia79.oledlink.domain.model.DisplayGeometry
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class GiftCodecTest {
    private fun bmp(w: Int, seed: Int) = MonoBitmap(w, 64, ByteArray(w / 8 * 64) { (it * seed).toByte() })

    @Test
    fun `round trip of static, animation and scrolling text`() {
        val cases = listOf(
            DisplayContent("Foto ♥", ItemKind.STATIC, listOf(bmp(128, 3))),
            DisplayContent("Gif", ItemKind.ANIMATION, listOf(bmp(128, 1), bmp(128, 7)), delaysMs = listOf(100, 250)),
            DisplayContent("Te quiero", ItemKind.SCROLL, listOf(bmp(512, 5)), scrollSpeed = 40),
            DisplayContent("txt:Carta", ItemKind.VSCROLL, listOf(MonoBitmap(128, 200, ByteArray(16 * 200) { it.toByte() })), scrollSpeed = 30),
        )
        for (c in cases) {
            val d = GiftCodec.decode(GiftCodec.encode(c))
            assertEquals(c.name, d.name)
            assertEquals(c.kind, d.kind)
            assertEquals(c.delaysMs, d.delaysMs)
            assertEquals(c.scrollSpeed, d.scrollSpeed)
            assertEquals(c.frames.size, d.frames.size)
            for (i in c.frames.indices) assertArrayEquals(c.frames[i].bytes, d.frames[i].bytes)
        }
    }

    @Test
    fun `vertical text must be 128 wide and taller than the screen`() {
        try {
            DisplayContent("x", ItemKind.VSCROLL, listOf(MonoBitmap(128, 64, ByteArray(1024))), scrollSpeed = 30)
            fail("should fail")
        } catch (_: IllegalArgumentException) {
        }
        val tall = MonoBitmap(128, DisplayGeometry.MAX_VSCROLL_HEIGHT + 8, ByteArray(16 * (DisplayGeometry.MAX_VSCROLL_HEIGHT + 8)))
        try {
            DisplayContent("x", ItemKind.VSCROLL, listOf(tall), scrollSpeed = 30)
            fail("should fail")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun `rejects malformed data without crashing`() {
        val good = GiftCodec.encode(DisplayContent("x", ItemKind.STATIC, listOf(bmp(128, 3))))
        val bad = listOf(
            ByteArray(0), "NOPE".toByteArray(), good.copyOf(good.size - 1), good + byteArrayOf(0),
            good.copyOf().also { it[4] = 9 },                     // unknown kind
            good.copyOf().also { it[7] = 0; it[8] = 0 },          // height 0
            good.copyOf().also { it[5] = 0xFF.toByte(); it[6] = 0x7F },  // huge width
        )
        for (b in bad) {
            try {
                GiftCodec.decode(b)
                fail("should fail")
            } catch (_: GiftException) {
            }
        }
    }
}
