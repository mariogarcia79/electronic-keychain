package io.github.mariogarcia79.oledlink.domain.model

/** Greyscale image: each pixel goes from 0 (black) to 255 (white). */
class GrayImage(
    val width: Int,
    val height: Int,
    val pixels: FloatArray = FloatArray(width * height),
) {
    init {
        require(width > 0 && height > 0) { "Invalid size: ${width}x$height" }
        require(pixels.size == width * height) { "Pixel count does not match the size" }
    }

    operator fun get(x: Int, y: Int): Float = pixels[y * width + x]

    operator fun set(x: Int, y: Int, value: Float) {
        pixels[y * width + x] = value
    }

    fun copy(): GrayImage = GrayImage(width, height, pixels.copyOf())
}

/**
 * 1-bit-per-pixel bitmap in the SSD1306 / Adafruit GFX format:
 * rows from top to bottom, each byte is 8 pixels with the most significant bit on the left.
 */
class MonoBitmap(
    val width: Int,
    val height: Int,
    val bytes: ByteArray = ByteArray(width / 8 * height),
) {
    init {
        require(width > 0 && width % 8 == 0 && height > 0) { "Invalid size: ${width}x$height" }
        require(bytes.size == width / 8 * height) { "Byte count does not match the size" }
    }

    val stride: Int get() = width / 8

    operator fun get(x: Int, y: Int): Boolean =
        (bytes[y * stride + (x shr 3)].toInt() and (0x80 ushr (x and 7))) != 0

    operator fun set(x: Int, y: Int, on: Boolean) {
        val index = y * stride + (x shr 3)
        val mask = 0x80 ushr (x and 7)
        val current = bytes[index].toInt()
        bytes[index] = (if (on) current or mask else current and mask.inv()).toByte()
    }

    /** Window of [windowWidth] pixels starting at [startX] (may go past the sides). */
    fun window(startX: Int, windowWidth: Int): MonoBitmap {
        val out = MonoBitmap(windowWidth, height)
        for (y in 0 until height) {
            for (x in 0 until windowWidth) {
                val sx = startX + x
                if (sx in 0 until width && this[sx, y]) out[x, y] = true
            }
        }
        return out
    }

    /**
     * The 64 rows of the screen for vertical text whose top row is [top]: rows past the end are a blank gap of
     * [gap] rows and then the beginning again (DisplayGeometry.vscrollOffset).
     */
    fun verticalWindow(top: Int, windowHeight: Int, gap: Int): MonoBitmap {
        val out = MonoBitmap(width, windowHeight)
        val total = height + gap
        for (y in 0 until windowHeight) {
            val sy = (top + y) % total
            if (sy >= height) continue
            System.arraycopy(bytes, sy * (width / 8), out.bytes, y * (width / 8), width / 8)
        }
        return out
    }

    fun litPixels(): Int = bytes.sumOf { Integer.bitCount(it.toInt() and 0xFF) }

    override fun equals(other: Any?): Boolean =
        other is MonoBitmap && other.width == width && other.height == height && other.bytes.contentEquals(bytes)

    override fun hashCode(): Int = 31 * (31 * width + height) + bytes.contentHashCode()
}

/** Source frame (already decoded and reduced to a working size). */
class SourceFrame(val image: GrayImage, val delayMs: Int)

/** Source image or animation as delivered by a [MediaDecoder]. */
class SourceMedia(val frames: List<SourceFrame>) {
    init {
        require(frames.isNotEmpty()) { "No frames" }
    }

    val isAnimated: Boolean get() = frames.size > 1
}

/** Reference to a file chosen by the user (on Android, a content URI). */
data class MediaSource(val uri: String, val displayName: String)

enum class FitMode { FIT, FILL, STRETCH }

enum class DitherMode { FLOYD_STEINBERG, ATKINSON, THRESHOLD, ORDERED }

/** Look of the picture on the 1-bit screen. */
enum class ImageStyle { PHOTO, DOTS, CONTRAST, DRAWING }

/** What to do with the background: keep it, or remove it (by object contours) and make it dark or light. */
enum class Background { ORIGINAL, DARK, LIGHT }

data class ImageOptions(
    val fit: FitMode = FitMode.FIT,
    val style: ImageStyle = ImageStyle.PHOTO,
    val background: Background = Background.ORIGINAL,
    /** With the background removed, paint the objects as solid silhouettes. */
    val fillObjects: Boolean = false,
    val autoLevels: Boolean = true,
    /** -100..100 */
    val brightness: Int = 0,
    /** -100..100 */
    val contrast: Int = 0,
    val invert: Boolean = false,
)

/** Three font sizes (pixels on the 64-pixel-high screen). */
enum class TextSize(val px: Int) { SMALL(14), MEDIUM(22), LARGE(34) }

data class TextStyle(val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false)

/** Text for the keychain: still if it fits on the screen at that size, otherwise scrolling on one line. */
data class TextOptions(
    val size: TextSize = TextSize.MEDIUM,
    val style: TextStyle = TextStyle(bold = true),
    val invert: Boolean = false,
    /** Pixels per second when it scrolls. */
    val scrollSpeed: Int = 40,
)
