package io.github.mariogarcia79.oledlink.adapter.inbound.ui.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF

/**
 * Draws a 1-bit picture of exactly the keychain's resolution (128 × 64) the way the real OLED looks: every pixel
 * the same size and a thin dark line between pixels (on the 0.96" panel the dot is about 87 % of the pitch:
 * 0.148 mm dots every 0.17 mm). The lines are only drawn when a pixel is big enough to show them.
 */
class OledPainter(private val cols: Int = 128, private val rows: Int = 64) {
    private val bitmap = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(cols * rows)
    private val paint = Paint().apply { isFilterBitmap = false; isAntiAlias = false; isDither = false }
    private val grid = Paint().apply { isAntiAlias = false; style = Paint.Style.FILL }
    private val src = Rect(0, 0, cols, rows)
    private val dst = RectF()

    /** Where the pixels went in the last draw (inside the box given). */
    val screenRect = RectF()

    /** Loads the picture: [lit] tells whether pixel (x, y) is on. */
    inline fun load(on: Int, off: Int, lit: (Int, Int) -> Boolean) {
        val px = pixelArray()
        for (y in 0 until rowCount()) for (x in 0 until colCount()) px[y * colCount() + x] = if (lit(x, y)) on else off
        commit()
    }

    fun pixelArray(): IntArray = pixels
    fun colCount() = cols
    fun rowCount() = rows
    fun commit() = bitmap.setPixels(pixels, 0, cols, 0, 0, cols, rows)

    /**
     * Draws it centred in [box] keeping the 2:1 shape. With room for at least 1 device pixel per screen pixel the
     * size is a whole multiple, so all pixels are equal; [gridColor] draws the lines between them.
     */
    fun draw(c: Canvas, box: RectF, gridColor: Int) {
        val fit = minOf(box.width() / cols, box.height() / rows)
        val pitch = if (fit >= 1f) kotlin.math.floor(fit) else fit
        val w = cols * pitch
        val h = rows * pitch
        val left = kotlin.math.round(box.left + (box.width() - w) / 2f)
        val top = kotlin.math.round(box.top + (box.height() - h) / 2f)
        dst.set(left, top, left + w, top + h)
        screenRect.set(dst)
        c.drawBitmap(bitmap, src, dst, paint)
        if (pitch < 3f) return                                  // too small: lines would only darken it
        val line = maxOf(1f, kotlin.math.round(pitch * 0.13f))
        grid.color = gridColor
        for (i in 1 until cols) {
            val x = left + i * pitch - line / 2f
            c.drawRect(x, top, x + line, top + h, grid)
        }
        for (j in 1 until rows) {
            val y = top + j * pitch - line / 2f
            c.drawRect(left, y, left + w, y + line, grid)
        }
    }
}
