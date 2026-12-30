package io.github.mariogarcia79.oledlink.domain.imaging

import io.github.mariogarcia79.oledlink.domain.model.DitherMode
import io.github.mariogarcia79.oledlink.domain.model.FitMode
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import io.github.mariogarcia79.oledlink.domain.model.ImageOptions
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.SourceFrame
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ImagingTest {
    private fun solid(w: Int, h: Int, v: Float) = GrayImage(w, h, FloatArray(w * h) { v })

    @Test
    fun resampleAveragesAreas() {
        // Ajedrezado 2x2 blanco/negro reducido a 1x1 -> gris medio
        val img = GrayImage(2, 2, floatArrayOf(255f, 0f, 0f, 255f))
        val out = ImageOps.resample(img, 1, 1)
        assertEquals(127.5f, out[0, 0], 0.01f)
    }

    @Test
    fun resampleKeepsFlatImagesFlat() {
        val out = ImageOps.resample(solid(333, 177, 200f), 128, 64)
        assertTrue(out.pixels.all { abs(it - 200f) < 0.01f })
    }

    @Test
    fun fitLetterboxesTallImages() {
        val placed = ImageOps.place(solid(100, 200, 255f), 128, 64, FitMode.FIT)
        assertEquals(128, placed.width)
        assertEquals(64, placed.height)
        // 100x200 scaled to 32x64, centred: columns 48..79 white, the rest black
        assertEquals(0f, placed[10, 32], 0.01f)
        assertEquals(255f, placed[64, 32], 0.01f)
        assertEquals(0f, placed[100, 32], 0.01f)
    }

    @Test
    fun fillCropsToScreenAspect() {
        val img = GrayImage(200, 100) // mitad izquierda negra, derecha blanca
        for (y in 0 until 100) for (x in 100 until 200) img[x, y] = 255f
        val placed = ImageOps.place(img, 128, 64, FitMode.FILL)
        assertEquals(0f, placed[0, 0], 0.5f)
        assertEquals(255f, placed[127, 63], 0.5f)
    }

    @Test
    fun ditherProducesExpectedDensity() {
        val white = Dither.toMono(solid(128, 64, 255f), DitherMode.FLOYD_STEINBERG)
        val black = Dither.toMono(solid(128, 64, 0f), DitherMode.FLOYD_STEINBERG)
        val gray = Dither.toMono(solid(128, 64, 128f), DitherMode.FLOYD_STEINBERG)
        assertEquals(128 * 64, white.litPixels())
        assertEquals(0, black.litPixels())
        assertTrue(abs(gray.litPixels() - 4096) < 200)
        assertEquals(0, Dither.toMono(solid(128, 64, 255f), DitherMode.THRESHOLD, invert = true).litPixels())
    }

    @Test
    fun ditherUsesSsd1306BitOrder() {
        val img = GrayImage(8, 1)
        img[0, 0] = 255f
        val mono = Dither.toMono(img, DitherMode.THRESHOLD)
        assertEquals(0x80.toByte(), mono.bytes[0])
    }

    @Test
    fun composerBuildsStaticAndAnimatedContent() {
        val composer = ContentComposer()
        val still = composer.composeImage(SourceMedia(listOf(SourceFrame(solid(50, 50, 255f), 0))), "a", ImageOptions())
        assertEquals(ItemKind.STATIC, still.kind)
        assertEquals(1024, still.sizeBytes)

        val frames = List(3) { SourceFrame(solid(64, 64, it * 100f), 0) }
        val anim = composer.composeImage(SourceMedia(frames), "b", ImageOptions())
        assertEquals(ItemKind.ANIMATION, anim.kind)
        assertEquals(listOf(20, 20, 20), anim.delaysMs) // 0 ms is raised to the minimum
        assertEquals(3 * 1024 + 3 * 2, anim.sizeBytes)
    }

    @Test
    fun composerLimitsFrameCountAndKeepsTotalDuration() {
        val composer = ContentComposer(maxFrames = 120)
        val frames = List(300) { SourceFrame(solid(8, 8, 0f), 50) }
        val limited = composer.limitFrames(frames)
        assertTrue(limited.size <= 120)
        assertEquals(300 * 50, limited.sumOf { it.delayMs })
    }

    @Test
    fun scrollingTextIsPaddedToByteWidth() {
        val composer = ContentComposer()
        val content = composer.composeScrollingText(solid(301, 64, 255f), "t", 40, invert = false)
        assertEquals(ItemKind.SCROLL, content.kind)
        assertEquals(304, content.width)
        assertFalse(content.frames[0][303, 10])
        assertTrue(content.frames[0][300, 10])
    }

    @Test
    fun argbConversionCompositesAlphaOnBlack() {
        val gray = ImageOps.fromArgb(intArrayOf(0xFFFFFFFF.toInt(), 0x00FFFFFF, 0x80FFFFFF.toInt()), 3, 1)
        assertEquals(255f, gray[0, 0], 0.5f)
        assertEquals(0f, gray[1, 0], 0.5f)
        assertEquals(128f, gray[2, 0], 1f)
    }
}
