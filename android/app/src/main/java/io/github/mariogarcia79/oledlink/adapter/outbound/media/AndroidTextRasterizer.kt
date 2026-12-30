package io.github.mariogarcia79.oledlink.adapter.outbound.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import io.github.mariogarcia79.oledlink.domain.imaging.ImageOps
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import io.github.mariogarcia79.oledlink.domain.model.TextStyle
import io.github.mariogarcia79.oledlink.domain.port.outbound.TextRasterizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil

/** Draws text with the system fonts (accents, ñ, monochrome emoji...). */
class AndroidTextRasterizer(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : TextRasterizer {

    override suspend fun renderWrapped(text: String, width: Int, minHeight: Int, fontSizePx: Int, style: TextStyle): GrayImage =
        withContext(dispatcher) {
            val paint = newPaint(style, fontSizePx)
            // StaticLayout breaks at spaces when a line reaches the edge, and cuts a word that is wider than a line
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .setLineSpacing(0f, 1f)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .build()
            val height = maxOf(minHeight, layout.height)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.BLACK)
            canvas.save()
            canvas.translate(0f, ((height - layout.height) / 2f).coerceAtLeast(0f))
            layout.draw(canvas)
            canvas.restore()
            toGray(bitmap)
        }

    override suspend fun renderLine(text: String, height: Int, fontSizePx: Int, style: TextStyle, maxWidth: Int): GrayImage =
        withContext(dispatcher) {
            val paint = newPaint(style, fontSizePx)
            // A little extra room on the right for the italic slant
            val width = (ceil(paint.measureText(text)).toInt() + if (style.italic) fontSizePx / 3 else 0).coerceIn(1, maxWidth)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.BLACK)
            val metrics = paint.fontMetrics
            val baseline = height / 2f - (metrics.ascent + metrics.descent) / 2f
            canvas.drawText(text, 0f, baseline, paint)
            toGray(bitmap)
        }

    private fun newPaint(style: TextStyle, size: Int) = TextPaint().apply {
        // No anti-aliasing: on a 1-bit screen grey edges just become noise
        isAntiAlias = false
        color = Color.WHITE
        textSize = size.toFloat()
        val wanted = (if (style.bold) Typeface.BOLD else 0) or (if (style.italic) Typeface.ITALIC else 0)
        typeface = Typeface.create(Typeface.DEFAULT, wanted)
        // If the font has no real bold or italic, fake it
        val got = typeface.style
        if (style.bold && got and Typeface.BOLD == 0) isFakeBoldText = true
        if (style.italic && got and Typeface.ITALIC == 0) textSkewX = -0.25f
        isUnderlineText = style.underline
        this.style = Paint.Style.FILL
    }

    private fun toGray(bitmap: Bitmap): GrayImage {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val gray = ImageOps.fromArgb(pixels, bitmap.width, bitmap.height)
        bitmap.recycle()
        return gray
    }
}
