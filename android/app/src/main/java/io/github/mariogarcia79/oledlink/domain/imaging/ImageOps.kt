package io.github.mariogarcia79.oledlink.domain.imaging

import io.github.mariogarcia79.oledlink.domain.model.FitMode
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Geometric operations on [GrayImage]. No Android dependencies. */
object ImageOps {
    /** Converts ARGB pixels (not premultiplied) to grey, compositing transparency over black. */
    fun fromArgb(argb: IntArray, width: Int, height: Int): GrayImage {
        require(argb.size >= width * height)
        val out = FloatArray(width * height)
        for (i in out.indices) {
            val c = argb[i]
            val a = (c ushr 24) and 0xFF
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            out[i] = (0.299f * r + 0.587f * g + 0.114f * b) * (a / 255f)
        }
        return GrayImage(width, height, out)
    }

    /** Size that fits in maxW x maxH keeping the aspect ratio (never smaller than 1x1). */
    fun fitInside(srcW: Int, srcH: Int, maxW: Int, maxH: Int): Pair<Int, Int> {
        val scale = min(maxW.toDouble() / srcW, maxH.toDouble() / srcH)
        val w = (srcW * scale).roundToInt().coerceIn(1, maxW)
        val h = (srcH * scale).roundToInt().coerceIn(1, maxH)
        return w to h
    }

    /** Scales down or up by area averaging (no detail loss or aliasing when reducing). */
    fun resample(src: GrayImage, dstW: Int, dstH: Int): GrayImage {
        if (dstW == src.width && dstH == src.height) return src.copy()
        val xw = weights(src.width, dstW)
        val yw = weights(src.height, dstH)

        val tmp = FloatArray(dstW * src.height)
        for (y in 0 until src.height) {
            val row = y * src.width
            for (x in 0 until dstW) {
                val (idx, w) = xw[x]
                var acc = 0f
                for (k in idx.indices) acc += src.pixels[row + idx[k]] * w[k]
                tmp[y * dstW + x] = acc
            }
        }

        val out = FloatArray(dstW * dstH)
        for (y in 0 until dstH) {
            val (idx, w) = yw[y]
            for (x in 0 until dstW) {
                var acc = 0f
                for (k in idx.indices) acc += tmp[idx[k] * dstW + x] * w[k]
                out[y * dstW + x] = acc
            }
        }
        return GrayImage(dstW, dstH, out)
    }

    private fun weights(srcLen: Int, dstLen: Int): Array<Pair<IntArray, FloatArray>> {
        val scale = srcLen.toDouble() / dstLen
        return Array(dstLen) { d ->
            val start = d * scale
            val end = (d + 1) * scale
            val i0 = floor(start).toInt().coerceIn(0, srcLen - 1)
            val i1 = ceil(end).toInt().coerceIn(i0 + 1, srcLen)
            val idx = IntArray(i1 - i0) { i0 + it }
            val w = FloatArray(i1 - i0)
            var total = 0.0
            for (k in idx.indices) {
                val i = idx[k]
                val overlap = max(0.0, min(end, i + 1.0) - max(start, i.toDouble()))
                w[k] = overlap.toFloat()
                total += overlap
            }
            if (total <= 0.0) {
                w.fill(1f / w.size)
            } else {
                for (k in w.indices) w[k] = (w[k] / total).toFloat()
            }
            idx to w
        }
    }

    fun crop(src: GrayImage, x: Int, y: Int, w: Int, h: Int): GrayImage {
        require(x >= 0 && y >= 0 && w > 0 && h > 0 && x + w <= src.width && y + h <= src.height)
        val out = FloatArray(w * h)
        for (row in 0 until h) {
            System.arraycopy(src.pixels, (y + row) * src.width + x, out, row * w, w)
        }
        return GrayImage(w, h, out)
    }

    /** Places the image on a canvasW x canvasH canvas according to the fit mode. */
    fun place(src: GrayImage, canvasW: Int, canvasH: Int, fit: FitMode, background: Float = 0f): GrayImage =
        when (fit) {
            FitMode.STRETCH -> resample(src, canvasW, canvasH)
            FitMode.FILL -> {
                val targetAspect = canvasW.toDouble() / canvasH
                val srcAspect = src.width.toDouble() / src.height
                val (cw, ch) = if (srcAspect > targetAspect) {
                    (src.height * targetAspect).roundToInt().coerceIn(1, src.width) to src.height
                } else {
                    src.width to (src.width / targetAspect).roundToInt().coerceIn(1, src.height)
                }
                val cropped = crop(src, (src.width - cw) / 2, (src.height - ch) / 2, cw, ch)
                resample(cropped, canvasW, canvasH)
            }
            FitMode.FIT -> {
                val (w, h) = fitInside(src.width, src.height, canvasW, canvasH)
                val scaled = resample(src, w, h)
                val canvas = GrayImage(canvasW, canvasH, FloatArray(canvasW * canvasH) { background })
                blit(scaled, canvas, (canvasW - w) / 2, (canvasH - h) / 2)
                canvas
            }
        }

    /** Copies [src] into [dst] at (x, y), clipping what falls outside. */
    fun blit(src: GrayImage, dst: GrayImage, x: Int, y: Int) {
        for (sy in 0 until src.height) {
            val dy = y + sy
            if (dy !in 0 until dst.height) continue
            for (sx in 0 until src.width) {
                val dx = x + sx
                if (dx in 0 until dst.width) dst[dx, dy] = src[sx, sy]
            }
        }
    }
}
