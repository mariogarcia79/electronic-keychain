package io.github.mariogarcia79.oledlink.adapter.inbound.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import io.github.mariogarcia79.oledlink.domain.eyes.EyesAnimator
import io.github.mariogarcia79.oledlink.domain.eyes.MonoCanvas
import io.github.mariogarcia79.oledlink.domain.eyes.Mood

/**
 * The same eyes as the keychain (EyesAnimator is an exact copy of the firmware), on a simulated OLED: exactly
 * 128 × 64 pixels, all the same size, with the thin lines between pixels of the real panel ([OledPainter]).
 * [screenColor] is the panel (0: transparent); the eyes are drawn in [color].
 */
class EyesView(context: Context, color: Int, private val screenColor: Int = 0, private val radiusPx: Float = 0f) : View(context) {
    private val animator = EyesAnimator()
    private val canvas = MonoCanvas()
    private val painter = OledPainter(canvas.width, canvas.height)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = screenColor }
    private val box = RectF()
    private var start = SystemClock.uptimeMillis()
    private var running = false
    private val tick = object : Runnable {
        override fun run() { if (running) invalidate() }
    }

    var color: Int = color
        set(value) { field = value; invalidate() }

    /** Colour of the sleeping eyes (grey). 0 = same as awake. */
    var sleepColor: Int = 0

    /** Starts asleep instead of with the wake-up animation. */
    var startAsleep = false

    init {
        animator.begin(0, (Math.random() * Int.MAX_VALUE).toInt() or 1)
    }

    private fun now(): Long = SystemClock.uptimeMillis() - start

    fun setLook(style: Int, happy: Int, sad: Int, dizzy: Int = 0) = animator.setLook(style, happy, sad, dizzy)
    fun setDizzy(on: Boolean) = animator.setDizzy(on)
    fun setMood(mood: Mood) = animator.setMood(mood, now())
    fun setHopeful(h: Boolean) = animator.setHopeful(h)
    fun wakeUp() = animator.wakeUp(now(), fromClosed = animator.sleeping)
    fun sleep() = animator.sleep(now())
    val sleeping: Boolean get() = animator.sleeping

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, w / 2)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        if (startAsleep) animator.sleepNow(now()) else animator.wakeUp(now())
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        animator.update(now())
        canvas.clear()
        animator.draw(canvas)
        val on = if (animator.asleep && sleepColor != 0) sleepColor else color
        val lit = canvas.pixels
        val px = painter.pixelArray()
        for (i in px.indices) px[i] = if (lit[i]) on else screenColor
        painter.commit()
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        if (screenColor != 0) {
            c.drawRoundRect(box, radiusPx, radiusPx, bg)
            val margin = radiusPx / 3f
            box.inset(margin, margin)
        }
        painter.draw(c, box, screenColor)
        if (running && isShown) {
            removeCallbacks(tick)
            postDelayed(tick, FRAME_MS)
        }
    }

    private companion object {
        const val FRAME_MS = 50L   // 20 fps, like the keychain
    }
}
