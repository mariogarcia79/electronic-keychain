package io.github.mariogarcia79.oledlink.domain.eyes

import kotlin.math.abs

/**
 * 1-bit canvas with the Adafruit GFX primitives the eyes use, translated line by line
 * (same rounding and same pixels as on the keychain). Clipping behaves like on the SSD1306.
 */
class MonoCanvas(val width: Int = 128, val height: Int = 64) {
    val pixels = BooleanArray(width * height)

    fun clear() = pixels.fill(false)

    operator fun get(x: Int, y: Int): Boolean = pixels[y * width + x]

    fun drawPixel(x: Int, y: Int, on: Boolean) {
        if (x < 0 || y < 0 || x >= width || y >= height) return
        pixels[y * width + x] = on
    }

    fun drawFastHLine(x0: Int, y: Int, w0: Int, on: Boolean) {
        if (y < 0 || y >= height) return
        var x = x0
        var w = w0
        if (x < 0) { w += x; x = 0 }
        if (x + w > width) w = width - x
        if (w <= 0) return
        pixels.fill(on, y * width + x, y * width + x + w)
    }

    fun drawFastVLine(x: Int, y0: Int, h0: Int, on: Boolean) {
        if (x < 0 || x >= width) return
        var y = y0
        var h = h0
        if (y < 0) { h += y; y = 0 }
        if (y + h > height) h = height - y
        if (h <= 0) return
        for (i in y until y + h) pixels[i * width + x] = on
    }

    fun fillRect(x: Int, y: Int, w: Int, h: Int, on: Boolean) {
        for (i in x until x + w) drawFastVLine(i, y, h, on)
    }

    fun drawLine(ax: Int, ay: Int, bx: Int, by: Int, on: Boolean) {
        if (ax == bx) {
            drawFastVLine(ax, minOf(ay, by), abs(by - ay) + 1, on)
            return
        }
        if (ay == by) {
            drawFastHLine(minOf(ax, bx), ay, abs(bx - ax) + 1, on)
            return
        }
        var x0 = ax; var y0 = ay; var x1 = bx; var y1 = by
        val steep = abs(y1 - y0) > abs(x1 - x0)
        if (steep) { var t = x0; x0 = y0; y0 = t; t = x1; x1 = y1; y1 = t }
        if (x0 > x1) { var t = x0; x0 = x1; x1 = t; t = y0; y0 = y1; y1 = t }
        val dx = x1 - x0
        val dy = abs(y1 - y0)
        var err = dx / 2
        val ystep = if (y0 < y1) 1 else -1
        while (x0 <= x1) {
            if (steep) drawPixel(y0, x0, on) else drawPixel(x0, y0, on)
            err -= dy
            if (err < 0) { y0 += ystep; err += dx }
            x0++
        }
    }

    fun fillCircle(x0: Int, y0: Int, r: Int, on: Boolean) {
        drawFastVLine(x0, y0 - r, 2 * r + 1, on)
        fillCircleHelper(x0, y0, r, 3, 0, on)
    }

    private fun fillCircleHelper(x0: Int, y0: Int, r: Int, corners: Int, delta0: Int, on: Boolean) {
        var f = 1 - r
        var ddFx = 1
        var ddFy = -2 * r
        var x = 0
        var y = r
        var px = x
        var py = y
        val delta = delta0 + 1
        while (x < y) {
            if (f >= 0) { y--; ddFy += 2; f += ddFy }
            x++
            ddFx += 2
            f += ddFx
            if (x < y + 1) {
                if (corners and 1 != 0) drawFastVLine(x0 + x, y0 - y, 2 * y + delta, on)
                if (corners and 2 != 0) drawFastVLine(x0 - x, y0 - y, 2 * y + delta, on)
            }
            if (y != py) {
                if (corners and 1 != 0) drawFastVLine(x0 + py, y0 - px, 2 * px + delta, on)
                if (corners and 2 != 0) drawFastVLine(x0 - py, y0 - px, 2 * px + delta, on)
                py = y
            }
            px = x
        }
    }

    fun fillRoundRect(x: Int, y: Int, w: Int, h: Int, r0: Int, on: Boolean) {
        val maxRadius = (if (w < h) w else h) / 2
        val r = if (r0 > maxRadius) maxRadius else r0
        fillRect(x + r, y, w - 2 * r, h, on)
        fillCircleHelper(x + w - r - 1, y + r, r, 1, h - 2 * r - 1, on)
        fillCircleHelper(x + r, y + r, r, 2, h - 2 * r - 1, on)
    }

    fun fillTriangle(ax: Int, ay: Int, bx: Int, by: Int, cx: Int, cy: Int, on: Boolean) {
        var x0 = ax; var y0 = ay; var x1 = bx; var y1 = by; var x2 = cx; var y2 = cy
        var t: Int
        if (y0 > y1) { t = y0; y0 = y1; y1 = t; t = x0; x0 = x1; x1 = t }
        if (y1 > y2) { t = y2; y2 = y1; y1 = t; t = x2; x2 = x1; x1 = t }
        if (y0 > y1) { t = y0; y0 = y1; y1 = t; t = x0; x0 = x1; x1 = t }
        if (y0 == y2) {
            var a = x0
            var b = x0
            if (x1 < a) a = x1 else if (x1 > b) b = x1
            if (x2 < a) a = x2 else if (x2 > b) b = x2
            drawFastHLine(a, y0, b - a + 1, on)
            return
        }
        val dx01 = x1 - x0; val dy01 = y1 - y0; val dx02 = x2 - x0; val dy02 = y2 - y0
        val dx12 = x2 - x1; val dy12 = y2 - y1
        var sa = 0
        var sb = 0
        val last = if (y1 == y2) y1 else y1 - 1
        var y = y0
        while (y <= last) {
            var a = x0 + sa / dy01
            var b = x0 + sb / dy02
            sa += dx01
            sb += dx02
            if (a > b) { t = a; a = b; b = t }
            drawFastHLine(a, y, b - a + 1, on)
            y++
        }
        sa = dx12 * (y - y1)
        sb = dx02 * (y - y0)
        while (y <= y2) {
            var a = x1 + sa / dy12
            var b = x0 + sb / dy02
            sa += dx12
            sb += dx02
            if (a > b) { t = a; a = b; b = t }
            drawFastHLine(a, y, b - a + 1, on)
            y++
        }
    }
}
