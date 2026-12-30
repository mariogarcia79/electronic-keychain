package io.github.mariogarcia79.oledlink.domain.imaging

import io.github.mariogarcia79.oledlink.domain.model.GrayImage

/** Tone adjustments: automatic levels, brightness and contrast. */
object Tone {
    data class Levels(val low: Float, val high: Float)

    /**
     * Computes the levels with percentiles over all frames at once,
     * so an animation does not flicker between frames.
     */
    fun measure(images: List<GrayImage>, lowFraction: Double = 0.01, highFraction: Double = 0.99): Levels {
        val histogram = LongArray(256)
        var total = 0L
        for (img in images) {
            for (v in img.pixels) {
                histogram[v.toInt().coerceIn(0, 255)]++
                total++
            }
        }
        if (total == 0L) return Levels(0f, 255f)
        val lowTarget = (total * lowFraction).toLong()
        val highTarget = (total * highFraction).toLong()
        var acc = 0L
        var low = 0
        var high = 255
        var lowFound = false
        for (i in 0..255) {
            acc += histogram[i]
            if (!lowFound && acc > lowTarget) {
                low = i
                lowFound = true
            }
            if (acc >= highTarget) {
                high = i
                break
            }
        }
        return Levels(low.toFloat(), high.toFloat())
    }

    fun apply(src: GrayImage, levels: Levels?, brightness: Int, contrast: Int): GrayImage {
        val range = levels?.let { it.high - it.low } ?: 0f
        val useLevels = levels != null && range >= 8f
        val contrastFactor = (100 + contrast.coerceIn(-100, 100)) / 100f
        val brightnessOffset = brightness.coerceIn(-100, 100) * 1.28f
        val out = FloatArray(src.pixels.size)
        for (i in out.indices) {
            var v = src.pixels[i]
            if (useLevels) v = (v - levels!!.low) * 255f / range
            v = (v - 128f) * contrastFactor + 128f + brightnessOffset
            out[i] = v.coerceIn(0f, 255f)
        }
        return GrayImage(src.width, src.height, out)
    }
}
