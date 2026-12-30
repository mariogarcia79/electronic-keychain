package io.github.mariogarcia79.oledlink.domain.imaging

import io.github.mariogarcia79.oledlink.domain.model.Background
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.FitMode
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import io.github.mariogarcia79.oledlink.domain.model.ImageOptions
import io.github.mariogarcia79.oledlink.domain.model.ImageStyle
import io.github.mariogarcia79.oledlink.domain.model.SourceFrame
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Image editor: background removal by object contours, filled objects, dark/light background and styles. */
class EditorTest {
    private val w = 128
    private val h = 64

    /** Light background with a dark disc (or ring) in the middle. Values 0..255. */
    private fun scene(bg: Float = 230f, fg: Float = 50f, ring: Boolean = false, r: Double = 20.0, cx: Double = 64.0, cy: Double = 32.0) =
        GrayImage(w, h, FloatArray(w * h) { i ->
            val d = hypot(i % w - cx, i / w - cy)
            val inside = if (ring) d in (r - 3)..r else d <= r
            if (inside) fg else bg
        })

    private fun fraction(mask: BooleanArray) = mask.count { it }.toDouble() / mask.size

    @Test
    fun `finds a solid object on a plain background`() {
        val mask = Segmenter.foreground(scene())
        assertNotNull(mask)
        mask!!
        assertTrue(mask[32 * w + 64])                        // centre of the disc
        assertTrue(!mask[0] && !mask[w - 1] && !mask[(h - 1) * w])  // corners are background
        assertEquals(Math.PI * 400 / (w * h), fraction(mask), 0.05)
    }

    @Test
    fun `the inside of a closed outline belongs to the object`() {
        val mask = Segmenter.foreground(scene(ring = true))!!
        assertTrue(mask[32 * w + 64])
        assertTrue(!mask[2 * w + 2])
    }

    @Test
    fun `an object touching the border is not taken for background`() {
        val img = GrayImage(w, h, FloatArray(w * h) { i -> if (i / w >= 40 && i % w in 40..90) 60f else 220f })
        val mask = Segmenter.foreground(img)!!
        assertTrue(mask[(h - 1) * w + 64])
        assertTrue(mask[50 * w + 64])
        assertTrue(!mask[10 * w + 10])
    }

    @Test
    fun `copes with a gradient background and small noise`() {
        val img = GrayImage(w, h, FloatArray(w * h) { i ->
            val x = i % w; val y = i / w
            val bg = 170f + 60f * x / w + if ((x * 7 + y * 13) % 97 == 0) 40f else 0f
            if (x in 50..80 && y in 20..45) 30f else bg
        })
        val mask = Segmenter.foreground(img)!!
        assertTrue(mask[32 * w + 64])
        assertTrue(fraction(mask) < 0.15)
    }

    @Test
    fun `gives up on images with nothing to separate`() {
        assertNull(Segmenter.foreground(GrayImage(w, h, FloatArray(w * h) { 120f })))
    }

    private val composer = ContentComposer()
    private fun compose(img: GrayImage, o: ImageOptions): DisplayContent =
        composer.composeImage(SourceMedia(listOf(SourceFrame(img, 0))), "x", o.copy(fit = FitMode.STRETCH, autoLevels = false))
    private fun on(c: DisplayContent, x: Int, y: Int) = c.frames[0][x, y]

    @Test
    fun `dark background with filled objects gives a light silhouette`() {
        val c = compose(scene(), ImageOptions(background = Background.DARK, fillObjects = true, style = ImageStyle.CONTRAST))
        assertTrue(on(c, 64, 32))
        assertTrue(!on(c, 2, 2) && !on(c, 125, 60))
    }

    @Test
    fun `light background with filled objects gives a dark silhouette`() {
        val c = compose(scene(fg = 200f, bg = 40f), ImageOptions(background = Background.LIGHT, fillObjects = true, style = ImageStyle.CONTRAST))
        assertTrue(!on(c, 64, 32))
        assertTrue(on(c, 2, 2) && on(c, 125, 60))
    }

    @Test
    fun `without filling, the object keeps its own pixels and the background turns dark`() {
        // Light disc on a mid-grey background: the disc stays lit, the background goes black
        val c = compose(scene(bg = 140f, fg = 250f), ImageOptions(background = Background.DARK, style = ImageStyle.CONTRAST))
        assertTrue(on(c, 64, 32))
        assertTrue(!on(c, 2, 2))
    }

    @Test
    fun `works on the picture itself, not on the bars added to fit it on the screen`() {
        // Square photo with a light background: when fitted, black bars appear on both sides
        val sq = GrayImage(64, 64, FloatArray(64 * 64) { i -> if (hypot(i % 64 - 32.0, i / 64 - 32.0) <= 14) 40f else 225f })
        val c = composer.composeImage(SourceMedia(listOf(SourceFrame(sq, 0))), "x",
            ImageOptions(fit = FitMode.FIT, autoLevels = false, background = Background.LIGHT, fillObjects = true, style = ImageStyle.CONTRAST))
        assertTrue(!on(c, 64, 32))                       // the object is a dark silhouette
        assertTrue(on(c, 64, 3) && on(c, 40, 32))        // its own background turned light
        assertTrue(on(c, 2, 32) && on(c, 125, 32))       // and so do the bars
    }

    @Test
    fun `original background is left untouched`() {
        val c = compose(scene(), ImageOptions(style = ImageStyle.CONTRAST))
        assertTrue(on(c, 2, 2))          // light background stays lit
        assertTrue(!on(c, 64, 32))
    }

    @Test
    fun `drawing style keeps only the outlines`() {
        val c = compose(scene(), ImageOptions(style = ImageStyle.DRAWING))
        assertTrue(!on(c, 64, 32))                          // inside of the disc: empty
        assertTrue(!on(c, 2, 2))                            // background: empty
        assertTrue((0 until w).any { x -> on(c, x, 32) })   // there is a line where the edge is
    }

    @Test
    fun `dot style shows mid grey as roughly half the pixels`() {
        val c = compose(GrayImage(w, h, FloatArray(w * h) { 128f }), ImageOptions(style = ImageStyle.DOTS))
        val lit = c.frames[0].litPixels().toDouble() / (w * h)
        assertEquals(0.5, lit, 0.1)
    }
}
