package io.github.mariogarcia79.oledlink.domain.imaging

import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap
import io.github.mariogarcia79.oledlink.domain.model.ImageStyle
import io.github.mariogarcia79.oledlink.domain.model.Background
import io.github.mariogarcia79.oledlink.domain.model.DisplayGeometry
import io.github.mariogarcia79.oledlink.domain.model.DitherMode
import io.github.mariogarcia79.oledlink.domain.model.FitMode
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import io.github.mariogarcia79.oledlink.domain.model.ImageOptions
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.SourceFrame
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import kotlin.math.ceil

/**
 * Turns images and already rasterised text into [DisplayContent] ready for the OLED:
 * resizes, adjusts tones, removes the background if asked and converts to 1 bit.
 * Everything happens on the phone, so on the keychain each frame takes only 1 KB.
 */
class ContentComposer(
    private val screenWidth: Int = DisplayGeometry.WIDTH,
    private val screenHeight: Int = DisplayGeometry.HEIGHT,
    private val maxFrames: Int = DisplayGeometry.MAX_FRAMES,
    val maxScrollWidth: Int = DisplayGeometry.MAX_SCROLL_WIDTH,
) {
    fun composeImage(media: SourceMedia, name: String, options: ImageOptions): DisplayContent {
        val frames = limitFrames(media.frames)
        val levels = if (options.autoLevels) Tone.measure(frames.map { it.image }) else null
        val mono = frames.map { frame ->
            val toned = Tone.apply(frame.image, levels, options.brightness, options.contrast)
            // The background is found on the picture itself (never on the bars added to fit it), at about twice the
            // screen size for cleaner contours; then it is placed with bars of the same colour
            val big = if (options.background == Background.ORIGINAL) {
                ImageOps.place(toned, screenWidth * 2, screenHeight * 2, options.fit)
            } else {
                val (w, h) = ImageOps.fitInside(toned.width, toned.height, screenWidth * 2, screenWidth * 2)
                val work = if (w == toned.width && h == toned.height) toned else ImageOps.resample(toned, w, h)
                val cleaned = Segmenter.foreground(work)?.let { applyBackground(work, it, options) } ?: work
                val bars = if (options.background == Background.DARK) 0f else 255f
                ImageOps.place(cleaned, screenWidth * 2, screenHeight * 2, options.fit, background = bars)
            }
            render(ImageOps.resample(big, screenWidth, screenHeight), options)
        }
        return if (mono.size > 1) {
            DisplayContent(
                name = name,
                kind = ItemKind.ANIMATION,
                frames = mono,
                delaysMs = frames.map { normalizeDelay(it.delayMs) },
            )
        } else {
            DisplayContent(name = name, kind = ItemKind.STATIC, frames = mono)
        }
    }

    private fun applyBackground(img: GrayImage, foreground: BooleanArray, o: ImageOptions): GrayImage {
        val bg = if (o.background == Background.DARK) 0f else 255f
        val fill = 255f - bg
        return GrayImage(img.width, img.height, FloatArray(img.pixels.size) { i ->
            when {
                !foreground[i] -> bg
                o.fillObjects -> fill
                else -> img.pixels[i]
            }
        })
    }

    private fun render(img: GrayImage, o: ImageOptions): MonoBitmap = when (o.style) {
        ImageStyle.PHOTO -> Dither.toMono(img, DitherMode.FLOYD_STEINBERG, o.invert)
        ImageStyle.DOTS -> Dither.toMono(img, DitherMode.ORDERED, o.invert)
        ImageStyle.CONTRAST -> Dither.toMono(img, DitherMode.THRESHOLD, o.invert)
        ImageStyle.DRAWING -> {
            // Lines lit on a dark background, or dark lines on a light one
            val lines = Segmenter.outlines(img)
            val lightBackground = o.background == Background.LIGHT
            MonoBitmap(img.width, img.height).also { out ->
                for (y in 0 until img.height) for (x in 0 until img.width) {
                    if ((lines[y * img.width + x] != lightBackground) != o.invert) out[x, y] = true
                }
            }
        }
    }

    /** Text already laid out at screen size. */
    fun composeFittedText(image: GrayImage, name: String, invert: Boolean): DisplayContent {
        val placed = if (image.width == screenWidth && image.height == screenHeight) {
            image
        } else {
            ImageOps.place(image, screenWidth, screenHeight, FitMode.FIT)
        }
        return DisplayContent(name, ItemKind.STATIC, listOf(Dither.toMono(placed, DitherMode.THRESHOLD, invert)))
    }

    /** Text broken into lines, taller than the screen, that the keychain scrolls up. */
    fun composeVerticalText(image: GrayImage, name: String, speed: Int, invert: Boolean): DisplayContent {
        require(image.width == screenWidth) { "Vertical text must be $screenWidth wide" }
        require(image.height <= DisplayGeometry.MAX_VSCROLL_HEIGHT) {
            "El texto es demasiado largo para el llavero: acórtalo o usa una letra más pequeña"
        }
        return DisplayContent(
            name = name,
            kind = ItemKind.VSCROLL,
            frames = listOf(Dither.toMono(image, DitherMode.THRESHOLD, invert)),
            scrollSpeed = speed.coerceIn(5, 500),
        )
    }

    /** Single-line text, wider than the screen, that the keychain scrolls (keychains with protocol < 3). */
    fun composeScrollingText(image: GrayImage, name: String, speed: Int, invert: Boolean): DisplayContent {
        val width = ((image.width + 7) / 8 * 8).coerceIn(8, maxScrollWidth)
        val source = if (image.height == screenHeight) {
            image
        } else {
            val (w, h) = ImageOps.fitInside(image.width, image.height, maxScrollWidth, screenHeight)
            ImageOps.resample(image, w, h)
        }
        val canvas = GrayImage(width, screenHeight)
        ImageOps.blit(source, canvas, 0, (screenHeight - source.height) / 2)
        return DisplayContent(
            name = name,
            kind = ItemKind.SCROLL,
            frames = listOf(Dither.toMono(canvas, DitherMode.THRESHOLD, invert)),
            scrollSpeed = speed.coerceIn(5, 500),
        )
    }

    /** With too many frames, they are merged N by N adding up their times. */
    fun limitFrames(frames: List<SourceFrame>): List<SourceFrame> {
        if (frames.size <= maxFrames) return frames
        val step = ceil(frames.size / maxFrames.toDouble()).toInt()
        return frames.chunked(step) { chunk -> SourceFrame(chunk.first().image, chunk.sumOf { it.delayMs }) }
    }

    private fun normalizeDelay(ms: Int): Int =
        ms.coerceIn(DisplayGeometry.MIN_FRAME_DELAY_MS, DisplayGeometry.MAX_FRAME_DELAY_MS)
}
