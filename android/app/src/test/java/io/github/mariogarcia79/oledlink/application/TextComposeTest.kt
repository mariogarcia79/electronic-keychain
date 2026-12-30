package io.github.mariogarcia79.oledlink.application

import io.github.mariogarcia79.oledlink.domain.model.DisplayGeometry
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.MediaSource
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import io.github.mariogarcia79.oledlink.domain.model.TextOptions
import io.github.mariogarcia79.oledlink.domain.model.TextSize
import io.github.mariogarcia79.oledlink.domain.model.TextStyle
import io.github.mariogarcia79.oledlink.domain.port.outbound.MediaDecoder
import io.github.mariogarcia79.oledlink.domain.port.outbound.TextRasterizer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Text for the keychain: three sizes, bold/italic/underline. It is always broken into lines at the edge of the
 * screen; if the lines do not fit in 64 rows, it scrolls up (VSCROLL). Keychains with protocol < 3 only know the
 * old single moving line.
 */
class TextComposeTest {
    /** Each line of the fake layout is 20 px tall; [charsPerLine] characters fit in one. */
    private class FakeRasterizer(private val charsPerLine: Int = 10) : TextRasterizer {
        val calls = ArrayList<String>()
        override suspend fun renderWrapped(text: String, width: Int, minHeight: Int, fontSizePx: Int, style: TextStyle): GrayImage {
            calls += "wrapped:$width:$fontSizePx:${style.bold}:${style.italic}:${style.underline}"
            val lines = (text.length + charsPerLine - 1) / charsPerLine
            val h = maxOf(minHeight, lines * 20)
            return GrayImage(width, h, FloatArray(width * h) { 255f })
        }
        override suspend fun renderLine(text: String, height: Int, fontSizePx: Int, style: TextStyle, maxWidth: Int): GrayImage {
            calls += "line:$fontSizePx"
            return GrayImage(text.length * 10, height, FloatArray(text.length * 10 * height) { 255f })
        }
    }

    private val noMedia = object : MediaDecoder {
        override suspend fun decode(source: MediaSource, maxSize: Int): SourceMedia = error("not used")
    }

    @Test
    fun `short text stays still and uses the chosen size and style`() = runBlocking {
        val r = FakeRasterizer()
        val c = ContentPreparationService(noMedia, r).composeText("Hola", TextOptions(TextSize.LARGE, TextStyle(bold = false, italic = true, underline = true)))
        assertEquals(ItemKind.STATIC, c.kind)
        assertEquals(listOf("wrapped:128:${TextSize.LARGE.px}:false:true:true"), r.calls)
        assertEquals("txt:Hola", c.name)
        assertEquals(64, c.height)
    }

    @Test
    fun `text taller than the screen is wrapped and scrolls up`() = runBlocking {
        val r = FakeRasterizer(charsPerLine = 10)
        val text = "A fairly long message that needs several lines"     // 47 characters: 5 lines, 100 px
        val c = ContentPreparationService(noMedia, r).composeText(text, TextOptions(TextSize.SMALL))
        assertEquals(ItemKind.VSCROLL, c.kind)
        assertEquals(128, c.width)
        assertEquals(100, c.height)
        assertTrue(c.scrollSpeed > 0)
        assertTrue(r.calls.none { it.startsWith("line") })
        assertTrue(c.name.startsWith("txt:"))
    }

    @Test
    fun `an older keychain gets the single moving line`() = runBlocking {
        val r = FakeRasterizer(charsPerLine = 10)
        val c = ContentPreparationService(noMedia, r).composeText("A fairly long message that needs several lines", TextOptions(TextSize.SMALL), vertical = false)
        assertEquals(ItemKind.SCROLL, c.kind)
        assertEquals("line:${TextSize.SMALL.px}", r.calls.last())
    }

    @Test
    fun `text too long for the keychain is refused with a clear message`() = runBlocking {
        val r = FakeRasterizer(charsPerLine = 1)
        try {
            ContentPreparationService(noMedia, r).composeText("x".repeat(60), TextOptions(TextSize.SMALL))   // 1200 px
            throw AssertionError("should fail")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("largo"))
        }
    }

    @Test
    fun `vertical scroll timing is the same formula as the firmware`() {
        // Same numbers as firmware/host/player_test.cpp
        assertEquals(0, DisplayGeometry.vscrollOffset(0, 200, 40))
        assertEquals(0, DisplayGeometry.vscrollOffset(DisplayGeometry.VSCROLL_HOLD_MS - 1, 200, 40))
        assertEquals(40, DisplayGeometry.vscrollOffset(DisplayGeometry.VSCROLL_HOLD_MS + 1000, 200, 40))
        val cycle = DisplayGeometry.vscrollCycleMs(200, 40)
        assertEquals(DisplayGeometry.VSCROLL_HOLD_MS + (200 + DisplayGeometry.VSCROLL_GAP) * 1000L / 40, cycle)
        assertEquals(0, DisplayGeometry.vscrollOffset(cycle, 200, 40))
        assertTrue(DisplayGeometry.vscrollOffset(cycle - 1, 200, 40) > 200)
    }

    @Test
    fun `the three sizes grow`() {
        assertTrue(TextSize.SMALL.px < TextSize.MEDIUM.px && TextSize.MEDIUM.px < TextSize.LARGE.px)
    }
}
