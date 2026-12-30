package io.github.mariogarcia79.oledlink.adapter.inbound.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.DisplayGeometry
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap

/**
 * An OLED "screen" with rounded corners showing a meme exactly as the keychain does: 128 × 64 pixels, all the
 * same size, with the thin lines between them, GIFs with their timing and texts moving like on the keychain
 * (20 fps, the same formulas as the firmware).
 */
class MemeView(context: Context, private val screen: Int, private val on: Int, private val radiusPx: Float) : View(context) {
    private var frames: List<MonoBitmap> = emptyList()
    private var delays: List<Int> = emptyList()
    private var frame = 0
    private var kind = ItemKind.STATIC
    private var speed = 0
    private var started = 0L
    private val painter = OledPainter()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = screen }
    private val rect = RectF()
    private val inner = RectF()
    private val clip = Path()
    /** Marks it with a border in the accent colour. */
    var chosen = false
        set(value) { field = value; invalidate() }
    var ringColor = 0
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val advance = object : Runnable {
        override fun run() {
            if (kind == ItemKind.ANIMATION) {
                if (frames.size < 2) return
                frame = (frame + 1) % frames.size
                invalidate()
                postDelayed(this, delays.getOrElse(frame) { 100 }.toLong().coerceAtLeast(DisplayGeometry.MIN_FRAME_DELAY_MS.toLong()))
            } else {
                invalidate()
                postDelayed(this, FRAME_MS)
            }
        }
    }

    fun setBitmap(mono: MonoBitmap?) {
        stop()
        frames = listOfNotNull(mono)
        delays = emptyList()
        kind = ItemKind.STATIC
        frame = 0
        invalidate()
    }

    fun setContent(content: DisplayContent) {
        stop()
        frames = content.frames
        delays = content.delaysMs
        kind = content.kind
        speed = content.scrollSpeed
        frame = 0
        started = SystemClock.uptimeMillis()
        start()
        invalidate()
    }

    private fun moving() = kind == ItemKind.SCROLL || kind == ItemKind.VSCROLL || (kind == ItemKind.ANIMATION && frames.size > 1)

    private fun start() {
        if (!moving() || !isAttachedToWindow) return
        postDelayed(advance, if (kind == ItemKind.ANIMATION) delays.getOrElse(0) { 100 }.toLong() else FRAME_MS)
    }

    private fun stop() = removeCallbacks(advance)

    override fun onAttachedToWindow() { super.onAttachedToWindow(); start() }
    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, w / 2)
    }

    /** What the keychain's screen shows now (128 × 64). */
    private fun visible(): MonoBitmap? {
        val src = frames.getOrNull(frame) ?: return null
        val t = SystemClock.uptimeMillis() - started
        return when (kind) {
            ItemKind.SCROLL -> {
                // Firmware Player: comes in from the right and leaves on the left
                val travel = src.width + DisplayGeometry.WIDTH
                val offset = (t * speed.coerceAtLeast(1) / 1000 % travel).toInt()
                src.window(offset - DisplayGeometry.WIDTH, DisplayGeometry.WIDTH)
            }
            ItemKind.VSCROLL -> src.verticalWindow(
                DisplayGeometry.vscrollOffset(t, src.height, speed), DisplayGeometry.HEIGHT, DisplayGeometry.VSCROLL_GAP,
            )
            else -> src
        }
    }

    override fun onDraw(c: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        clip.reset()
        clip.addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW)
        c.save()
        c.clipPath(clip)
        c.drawRect(rect, bg)
        visible()?.let { m ->
            if (m.width == DisplayGeometry.WIDTH && m.height == DisplayGeometry.HEIGHT) {
                painter.load(on, screen) { x, y -> m[x, y] }
                // A small bezel, like the black border around the real panel
                val margin = radiusPx / 3f
                inner.set(margin, margin, width - margin, height - margin)
                painter.draw(c, inner, screen)
            }
        }
        c.restore()
        if (chosen) {
            ring.color = ringColor
            ring.strokeWidth = radiusPx / 3f
            rect.inset(ring.strokeWidth / 2, ring.strokeWidth / 2)
            c.drawRoundRect(rect, radiusPx, radiusPx, ring)
        }
    }

    private companion object {
        const val FRAME_MS = 50L   // 20 fps, like the keychain
    }
}
