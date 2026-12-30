package io.github.mariogarcia79.oledlink.domain.imaging

import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import kotlin.math.abs
import kotlin.math.max

/**
 * Separates objects from the background, looking at object contours.
 *
 * 1. Blur slightly and compute the edge strength (Sobel).
 * 2. Estimate the background tone from the image border (median and spread).
 * 3. Flood from the border through pixels that are background-like and not on an edge: that is the background.
 * 4. Everything else is foreground, including the inside of closed outlines. Tiny specks are dropped.
 *
 * Works on grey values 0..255. Returns null when there is nothing sensible to separate.
 */
object Segmenter {
    fun foreground(src: GrayImage): BooleanArray? {
        val w = src.width
        val h = src.height
        val n = w * h
        if (w < 8 || h < 8) return null
        val g = blur(src)
        val edges = edges(g, w, h)?.let { dilate(it, w, h) } ?: BooleanArray(n)

        val border = ArrayList<Float>(2 * (w + h))
        for (x in 0 until w) { border += g[x]; border += g[(h - 1) * w + x] }
        for (y in 1 until h - 1) { border += g[y * w]; border += g[y * w + w - 1] }
        val med = median(border)
        val mad = median(border.map { abs(it - med) })
        val tol = max(25f, 3f * mad)
        fun bgLike(i: Int) = !edges[i] && abs(g[i] - med) <= tol

        // Flood fill from the border
        val bg = BooleanArray(n)
        val queue = IntArray(n)
        var head = 0
        var tail = 0
        fun seed(i: Int) { if (!bg[i] && bgLike(i)) { bg[i] = true; queue[tail++] = i } }
        for (x in 0 until w) { seed(x); seed((h - 1) * w + x) }
        for (y in 0 until h) { seed(y * w); seed(y * w + w - 1) }
        while (head < tail) {
            val i = queue[head++]
            val x = i % w
            if (x > 0) seed(i - 1)
            if (x < w - 1) seed(i + 1)
            if (i >= w) seed(i - w)
            if (i < n - w) seed(i + w)
        }

        val fg = BooleanArray(n) { !bg[it] }
        removeSpecks(fg, w, h, max(12, n / 250))
        val share = fg.count { it }.toDouble() / n
        return if (share < 0.01 || share > 0.97) null else fg
    }

    /** Outlines of the picture, for the "drawing" style. True = line. */
    fun outlines(src: GrayImage): BooleanArray = edges(blur(src), src.width, src.height) ?: BooleanArray(src.width * src.height)

    private fun blur(src: GrayImage): FloatArray {
        val w = src.width
        val h = src.height
        val out = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f
            var count = 0
            for (dy in -1..1) for (dx in -1..1) {
                val xx = x + dx
                val yy = y + dy
                if (xx in 0 until w && yy in 0 until h) { sum += src.pixels[yy * w + xx]; count++ }
            }
            out[y * w + x] = sum / count
        }
        return out
    }

    /** Sobel magnitude, thresholded relative to the strongest edge. Null if the picture is flat. */
    private fun edges(g: FloatArray, w: Int, h: Int): BooleanArray? {
        val mag = FloatArray(w * h)
        var maxMag = 0f
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            fun p(dx: Int, dy: Int) = g[(y + dy) * w + x + dx]
            val gx = (p(1, -1) + 2 * p(1, 0) + p(1, 1)) - (p(-1, -1) + 2 * p(-1, 0) + p(-1, 1))
            val gy = (p(-1, 1) + 2 * p(0, 1) + p(1, 1)) - (p(-1, -1) + 2 * p(0, -1) + p(1, -1))
            val m = (abs(gx) + abs(gy)) / 8f
            mag[y * w + x] = m
            if (m > maxMag) maxMag = m
        }
        if (maxMag < 8f) return null
        val threshold = max(12f, 0.3f * maxMag)
        return BooleanArray(w * h) { mag[it] >= threshold }
    }

    private fun dilate(m: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = m.copyOf()
        for (y in 0 until h) for (x in 0 until w) {
            if (!m[y * w + x]) continue
            if (x > 0) out[y * w + x - 1] = true
            if (x < w - 1) out[y * w + x + 1] = true
            if (y > 0) out[(y - 1) * w + x] = true
            if (y < h - 1) out[(y + 1) * w + x] = true
        }
        return out
    }

    private fun removeSpecks(fg: BooleanArray, w: Int, h: Int, minSize: Int) {
        val seen = BooleanArray(fg.size)
        val stack = IntArray(fg.size)
        val component = IntArray(fg.size)
        for (start in fg.indices) {
            if (!fg[start] || seen[start]) continue
            var sp = 0
            var size = 0
            stack[sp++] = start
            seen[start] = true
            while (sp > 0) {
                val i = stack[--sp]
                component[size++] = i
                val x = i % w
                val next = intArrayOf(if (x > 0) i - 1 else -1, if (x < w - 1) i + 1 else -1, if (i >= w) i - w else -1, if (i < fg.size - w) i + w else -1)
                for (j in next) if (j >= 0 && fg[j] && !seen[j]) { seen[j] = true; stack[sp++] = j }
            }
            if (size < minSize) for (k in 0 until size) fg[component[k]] = false
        }
    }

    private fun median(v: List<Float>): Float {
        if (v.isEmpty()) return 0f
        val s = v.sorted()
        return s[s.size / 2]
    }
}
