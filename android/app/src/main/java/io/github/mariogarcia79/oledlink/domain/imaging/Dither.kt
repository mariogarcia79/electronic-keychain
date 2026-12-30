package io.github.mariogarcia79.oledlink.domain.imaging

import io.github.mariogarcia79.oledlink.domain.model.DitherMode
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap

/** Grey to 1-bit conversion with dithering. */
object Dither {
    /** 4x4 Bayer matrix for the regular dot pattern. */
    private val BAYER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5).map { (it + 0.5f) * 16f }.toFloatArray()

    fun toMono(src: GrayImage, mode: DitherMode, invert: Boolean = false): MonoBitmap {
        val w = src.width
        val h = src.height
        val buf = src.pixels.copyOf()
        val out = MonoBitmap(w, h)

        fun spread(x: Int, y: Int, amount: Float) {
            if (x in 0 until w && y in 0 until h) buf[y * w + x] += amount
        }

        for (y in 0 until h) {
            for (x in 0 until w) {
                val old = buf[y * w + x].coerceIn(0f, 255f)
                val threshold = if (mode == DitherMode.ORDERED) BAYER[(y and 3) * 4 + (x and 3)] else 128f
                val on = old >= threshold
                if (on != invert) out[x, y] = true
                val err = old - if (on) 255f else 0f
                when (mode) {
                    DitherMode.THRESHOLD -> Unit
                    DitherMode.ORDERED -> Unit
                    DitherMode.FLOYD_STEINBERG -> {
                        spread(x + 1, y, err * 7f / 16f)
                        spread(x - 1, y + 1, err * 3f / 16f)
                        spread(x, y + 1, err * 5f / 16f)
                        spread(x + 1, y + 1, err * 1f / 16f)
                    }
                    DitherMode.ATKINSON -> {
                        val e = err / 8f
                        spread(x + 1, y, e)
                        spread(x + 2, y, e)
                        spread(x - 1, y + 1, e)
                        spread(x, y + 1, e)
                        spread(x + 1, y + 1, e)
                        spread(x, y + 2, e)
                    }
                }
            }
        }
        return out
    }
}
