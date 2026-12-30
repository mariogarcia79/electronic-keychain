package io.github.mariogarcia79.oledlink.domain.eyes

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Mood of the eyes (same numbers as in the firmware). */
enum class Mood(val code: Int) {
    SAD(0), HAPPY(1), TIRED(2);

    companion object {
        fun fromCode(code: Int): Mood = entries.firstOrNull { it.code == code } ?: SAD
    }
}

/**
 * Exact translation of the firmware's eyes.cpp: same 32-bit floating-point maths, same random generator
 * and same drawing primitives, so the app's eyes are the keychain's eyes.
 * If something changes here it must change in the firmware too (EyesParityTest compares both).
 */
class EyesAnimator {
    private class Param {
        var v = 0f
        var target = 0f
        var tau = 0.2f
        fun set(t: Float, tauS: Float) { target = t; tau = tauS }
        fun step(dt: Float) {
            if (tau <= 0f) { v = target; return }
            v += (target - v) * (1.0f - exp(-dt / tau))
        }
    }

    private class Rect(val x0: Float, val y0: Float, val w: Float, val h: Float, val cx: Float, val cy: Float)

    var mood: Mood = Mood.SAD
        private set
    private var hopeful = false
    private var style = 0
    private var happyAnim = 0
    private var sadAnim = 0
    private var dizzyAnim = 0
    private var rng = 1
    private var last = 0L
    private var now = 0L

    private val sad = Param(); private val happy = Param(); private val tired = Param(); private val scale = Param()
    private val lookX = Param(); private val lookY = Param(); private val open = Param(); private val bounce = Param()
    private val dizzy = Param()
    private var dizzyOn = false
    private var floatX = 0f
    private var floatY = 0f
    private var floatZ = 1f
    /** How much of the mood shows (1 - dizziness). */
    private fun calm(): Float = 1 - dizzy.v

    /** Shaken: the eyes float [dx, dy] pixels away from their place. Only the eyes move, not the effects. */
    /** Inertia when the keychain moves: offset in pixels and size (below 1 further into the screen). */
    fun setFloat(dx: Float, dy: Float, zoom: Float = 1f) { floatX = dx; floatY = dy; floatZ = zoom }

    /** Shaken hard: dizzy whatever the mood; the mood stays underneath and comes back when it passes. */
    fun setDizzy(on: Boolean) {
        if (on == dizzyOn) return
        dizzyOn = on
        dizzy.set(if (on) 1.0f else 0.0f, if (on) 0.25f else 0.6f)
    }
    val isDizzy: Boolean get() = dizzyOn
    private var happyAt = 0L
    private var surpriseEnd = 0L
    private var joyEnd = 0L
    private var blinkStart = 0L
    private var nextBlink = 0L
    private var blinkDur = 0
    private var doubleBlink = false
    private var nextSaccade = 0L
    private var tear = false
    private var tearSide = -1
    private var tearStart = 0L
    private var nextTear = 0L

    private var phase = PH_AWAKE
    private var phaseStart = 0L
    private var seqOpen = 1f
    private var seqBar = 0f
    private var seqVisible = true

    val asleep: Boolean get() = phase == PH_ASLEEP
    val awake: Boolean get() = phase == PH_AWAKE
    val sleeping: Boolean get() = phase == PH_ASLEEP || phase == PH_FALLING

    private fun after(n: Long, t: Long) = n - t >= 0

    private fun rnd(): Int {                       // xorshift32
        rng = rng xor (rng shl 13)
        rng = rng xor (rng ushr 17)
        rng = rng xor (rng shl 5)
        return rng
    }

    private fun frand(a: Float, b: Float): Float = a + (b - a) * (rnd() and 0xFFFF).toFloat() / 65535.0f
    private fun irand(a: Int, b: Int): Long = a + (rnd().toUInt() % (b - a + 1).toUInt()).toLong()

    fun begin(t: Long, seed: Int) {
        rng = if (seed != 0) seed else 0x9E3779B9.toInt()
        last = t; now = t
        mood = Mood.SAD
        sad.v = 1f; sad.target = 1f
        happy.v = 0f; happy.target = 0f
        tired.v = 0f; tired.target = 0f
        scale.v = 1f; scale.target = 1f
        lookX.v = 0f; lookX.target = 0f
        lookY.v = 0.5f; lookY.target = 0.5f
        bounce.v = 0f; bounce.target = 0f
        nextTear = t + 6000
        wakeUp(t)
    }

    fun setLook(style: Int, happyAnim: Int, sadAnim: Int, dizzyAnim: Int = DIZZY_SPIRAL) {
        this.style = if (style in 0..3) style else 0
        this.happyAnim = if (happyAnim in 0..3) happyAnim else 0
        this.sadAnim = if (sadAnim in 0..3) sadAnim else 0
        this.dizzyAnim = if (dizzyAnim in 0..3) dizzyAnim else 0
        if (this.sadAnim != SAD_TEARS) tear = false
    }

    fun setHopeful(h: Boolean) { hopeful = h }

    /** From black the closed-eye line appears, thickens to "asleep" and they wake up. */
    fun wakeUp(t: Long, fromClosed: Boolean = false) {
        phase = PH_WAKING
        phaseStart = if (fromClosed) t - W_GROW else t
        open.v = 1f
        open.set(1f, 0.12f)
        blinkDur = 0
        doubleBlink = false
        nextBlink = t + W_OPEN + 1500
        nextSaccade = t + W_OPEN + 400
        lookX.set(0f, 0.3f)
        lookY.set(0.3f, 0.3f)
        tear = false
        last = t
        stepSequence(t)
    }

    /** They close until asleep. */
    fun sleep(t: Long) {
        if (phase == PH_FALLING || phase == PH_ASLEEP) return
        phase = PH_FALLING
        phaseStart = t
        blinkDur = 0
        tear = false
        lookX.set(0f, 0.5f)
        lookY.set(0.4f, 0.5f)
        stepSequence(t)
    }

    /** Asleep right away, without animation. */
    fun sleepNow(t: Long) {
        phase = PH_ASLEEP
        phaseStart = t
        blinkDur = 0
        tear = false
        lookX.v = 0f; lookX.target = 0f
        lookY.v = 0.4f; lookY.target = 0.4f
        stepSequence(t)
    }

    private fun stepSequence(t: Long) {
        val e = t - phaseStart
        seqVisible = true
        seqBar = BAR_H
        when (phase) {
            PH_WAKING -> when {
                e < W_BLACK -> { seqVisible = false; seqOpen = 0f }
                e < W_GROW -> { seqOpen = 0f; seqBar = 1 + (BAR_H - 1) * smooth01((e - W_BLACK).toFloat() / (W_GROW - W_BLACK)) }
                e < W_HOLD -> seqOpen = 0f
                e < W_PEEK -> seqOpen = 0.45f * smooth01((e - W_HOLD).toFloat() / (W_PEEK - W_HOLD))
                e < W_SHUT -> seqOpen = 0.45f * (1 - smooth01((e - W_PEEK).toFloat() / (W_SHUT - W_PEEK)))
                e < W_REST -> seqOpen = 0f
                e < W_OPEN -> seqOpen = smooth01((e - W_REST).toFloat() / (W_OPEN - W_REST))
                else -> { phase = PH_AWAKE; seqOpen = 1f }
            }
            PH_FALLING -> {
                seqOpen = if (e < F_CLOSE) 1 - smooth01(e.toFloat() / F_CLOSE) else 0f
                if (e >= F_END) phase = PH_ASLEEP
            }
            PH_ASLEEP -> seqOpen = 0f
            else -> seqOpen = 1f
        }
    }

    fun setMood(m: Mood, t: Long) {
        if (m == mood) return
        val prev = mood
        mood = m
        when (m) {
            Mood.HAPPY -> {
                sad.set(0f, 0.06f)
                tired.set(0f, 0.10f)
                scale.set(1.18f, 0.05f)
                lookX.set(0f, 0.08f)
                lookY.set(-0.4f, 0.08f)
                happyAt = t + 300
                surpriseEnd = t + 380
                joyEnd = t + 3500
                blinkDur = 0
                nextBlink = t + 450
                doubleBlink = true
                nextSaccade = t + 1000
                tear = false
            }
            Mood.SAD -> {
                happyAt = 0
                happy.set(0f, if (prev == Mood.HAPPY) 0.9f else 0.4f)
                tired.set(0f, 0.8f)
                sad.set(1f, 1.4f)
                scale.set(1f, 0.4f)
                lookX.set(0f, 0.8f)
                lookY.set(0.6f, 0.8f)
                nextSaccade = t + 2500
                nextTear = t + 3000
            }
            Mood.TIRED -> {
                happyAt = 0
                happy.set(0f, 0.5f)
                sad.set(0.4f, 1.0f)
                tired.set(1f, 1.0f)
                scale.set(1f, 0.4f)
                lookY.set(0.5f, 1.0f)
                nextSaccade = t + 3000
                tear = false
            }
        }
    }

    private fun scheduleBlink(t: Long) {
        nextBlink = when (mood) {
            Mood.HAPPY -> t + irand(1800, 4500)
            Mood.SAD -> t + irand(3000, 7000)
            Mood.TIRED -> t + irand(2500, 5000)
        }
    }

    private fun blinkOpen(t: Long): Float {
        if (blinkDur == 0) return 1f
        val p = (t - blinkStart).toFloat() / blinkDur
        if (p < 0f || p >= 1f) return 1f
        val closed = if (p < 0.4f) p / 0.4f else (1 - p) / 0.6f
        return 1 - 0.94f * closed
    }

    private fun newSaccade(t: Long) {
        when (mood) {
            Mood.HAPPY -> {
                lookX.set(frand(-1f, 1f), 0.07f)
                lookY.set(frand(-0.7f, 0.3f), 0.07f)
                nextSaccade = t + irand(700, 2200)
            }
            Mood.SAD -> if (hopeful) {
                lookX.set(frand(-0.9f, 0.9f), 0.25f)
                lookY.set(frand(-0.8f, -0.3f), 0.25f)
                nextSaccade = t + irand(1200, 2500)
            } else {
                lookX.set(frand(-0.5f, 0.5f), 0.45f)
                lookY.set(frand(0.2f, 0.7f), 0.45f)
                nextSaccade = t + irand(2500, 6000)
            }
            Mood.TIRED -> {
                lookX.set(frand(-0.3f, 0.3f), 0.8f)
                lookY.set(frand(0.4f, 0.8f), 0.8f)
                nextSaccade = t + irand(4000, 8000)
            }
        }
    }

    fun update(t: Long) {
        var dt = (t - last).toFloat() / 1000.0f
        if (dt < 0f) dt = 0f
        if (dt > 0.1f) dt = 0.1f
        last = t
        now = t

        if (happyAt != 0L && after(t, happyAt)) { happy.set(1f, 0.12f); happyAt = 0 }
        if (scale.target > 1f && after(t, surpriseEnd)) scale.set(1f, 0.25f)

        if (phase != PH_AWAKE) {
            stepSequence(t)
            sad.step(dt); happy.step(dt); tired.step(dt); scale.step(dt)
            lookX.step(dt); lookY.step(dt); bounce.set(0f, 0.2f); bounce.step(dt); dizzy.step(dt)
            return
        }

        if (blinkDur != 0 && after(t, blinkStart + blinkDur)) {
            blinkDur = 0
            if (doubleBlink) { doubleBlink = false; nextBlink = t + 100 } else scheduleBlink(t)
        }
        if (blinkDur == 0 && after(t, nextBlink)) {
            val dur = if (mood == Mood.HAPPY) 140 else if (mood == Mood.SAD) 240 else 420
            if (mood == Mood.HAPPY && (rnd().toUInt() % 4u) == 0u) doubleBlink = true
            blinkStart = t
            blinkDur = dur
        }

        if (after(t, nextSaccade)) newSaccade(t)

        if (tear && after(t, tearStart + TEAR_MS)) {
            tear = false
            nextTear = t + irand(8000, 16000)
        }
        if (!tear && sadAnim == SAD_TEARS && mood == Mood.SAD && !hopeful && sad.v > 0.8f && !dizzyOn && after(t, nextTear)) {
            tear = true
            tearStart = t
            tearSide = if (rnd() and 1 != 0) 1 else -1
        }

        var b = 0f
        if (mood == Mood.HAPPY) b = if (after(t, joyEnd)) 1.3f else 3.5f
        bounce.set(b, 0.2f)

        sad.step(dt); happy.step(dt); tired.step(dt); scale.step(dt)
        lookX.step(dt); lookY.step(dt); open.step(dt); bounce.step(dt); dizzy.step(dt)
    }

    private fun sigh(): Float {
        if (sadAnim != SAD_SIGH || mood != Mood.SAD) return 0f
        val p = (now % 7000L).toFloat() / 7000.0f
        if (p < 0.6f || p > 0.9f) return 0f
        return sin(3.14159265f * (p - 0.6f) / 0.3f)
    }

    private fun eyeRect(side: Int): Rect {
        val g = GEO[style]
        val sc = scale.v * floatZ  // floatZ: closer to the glass or deeper in the screen
        val calm = calm()
        val move = (if (style == STYLE_PUPIL) 0.35f else 1.0f) * (1 - 0.7f * dizzy.v)
        val t = now.toFloat() / 1000.0f
        // Dizzy, wobble: the eyes squash and stretch like jelly (each at its own time)
        val jelly = if (dizzyAnim == DIZZY_WOBBLE) 0.12f * dizzy.v * sin(t * PI2 * 1.1f + side) else 0.0f
        val w = g[0] * sc * (1 + 0.06f * happy.v * calm) * (1 + 0.06f * side * lookX.v) * (1 + jelly)
        val hFull = g[1] * sc * (1 - 0.20f * sad.v * calm) * (1 - jelly)
        var h = if (phase != PH_AWAKE) seqBar + (hFull - seqBar) * seqOpen else hFull * open.v * blinkOpen(now)
        if (h < 2f) h = 2f
        val hop = -abs(sin(t * PI2 * 1.6f)) * bounce.v * calm
        // Dizzy: the eyes sway a little, each its own way; shaken: they float (setFloat)
        val swayK = if (dizzyAnim == DIZZY_WOBBLE) 2.2f else if (dizzyAnim == DIZZY_SPIRAL) 1.0f else 0.8f
        var swayX = dizzy.v * swayK * 1.6f * sin(t * PI2 * 0.6f + side)
        var swayY = dizzy.v * swayK * 1.0f * sin(t * PI2 * 0.8f + 2 * side)
        // Dizzy, cross-eyed, eyes without pupils: the whole eyes drift towards the nose and bob out of step
        if (dizzyAnim == DIZZY_CROSSED && style != STYLE_PUPIL) {
            swayX -= side * g[3] * 0.22f * dizzy.v * (0.8f + 0.2f * sin(t * PI2 * 0.7f))
            swayY += side * 2.5f * dizzy.v * sin(t * PI2 * 0.9f)
        }
        val cx = CX + side * g[3] * floatZ + lookX.v * g[4] * move + swayX + floatX
        val drop = if (dizzyAnim == DIZZY_STARS) 5.0f * dizzy.v else 0.0f   // room for the little stars above
        val cy = CY + lookY.v * g[5] * move + hop + 3 * sigh() * sad.v * calm + swayY + floatY + drop
        return Rect(cx - w / 2, cy - h / 2, w, h, cx, cy)
    }

    private fun drawEye(c: MonoCanvas, side: Int) {
        val geo = GEO[style]
        val e = eyeRect(side)
        val x0 = px(e.x0); val y0 = px(e.y0); val w = px(e.w)
        var h = px(e.h)
        if (h < 1) h = 1
        val t = now.toFloat() / 1000.0f

        // Asleep or waking up: closed eyes are a line
        if (phase != PH_AWAKE && e.h <= seqBar + 1.5f) {
            if (!seqVisible) return
            var bh = px(seqBar)
            if (bh < 1) bh = 1
            c.fillRoundRect(x0, px(e.cy - seqBar / 2), w, bh, bh / 2, true)
            return
        }

        val calm = calm()
        val happyV = happy.v * calm
        val sadV = sad.v * calm
        val tiredV = tired.v * calm
        val shapes = phase == PH_AWAKE && (happyAnim == HAPPY_HEARTS || happyAnim == HAPPY_STARS) && happyV >= 0.5f
        if (shapes) {
            if (open.v * blinkOpen(now) < 0.45f) {
                c.fillRoundRect(x0, px(e.cy - 1.5f), w, 3, 1, true)
                return
            }
            val k = clamp01((happyV - 0.5f) * 2)
            val full = max(min(e.w, geo[1] * scale.v), 30.0f * scale.v)
            if (happyAnim == HAPPY_HEARTS) {
                var beat = sin(t * PI2 * 1.25f)
                if (beat < 0f) beat = 0f
                drawHeart(c, e.cx, e.cy, full * 1.1f * (0.6f + 0.4f * k) * (1 + 0.08f * beat))
            } else {
                val radius = full * 0.58f * (0.6f + 0.4f * k) * (1 + 0.06f * sin(t * PI2 * 0.8f))
                drawStar(c, e.cx, e.cy, radius, t * 0.5f * side)
            }
            return
        }

        val r = min(geo[2], min(w, h) / 2.0f).toInt()
        if (dizzyAnim == DIZZY_SPIRAL && style != STYLE_PUPIL && dizzy.v >= 0.05f && phase == PH_AWAKE) {
            // Eyes without pupils: the eye itself turns into a white spiral with its own shape (round, tall...)
            val k = clamp01(dizzy.v * 2)
            val shrink = 1 - k
            if (shrink > 0.05f) {
                val sw = px(e.w * shrink)
                val sh = px(e.h * shrink)
                if (sw >= 2 && sh >= 2) {
                    val sr = min(geo[2] * shrink, min(sw, sh) / 2.0f).toInt()
                    c.fillRoundRect(px(e.cx - sw / 2.0f), px(e.cy - sh / 2.0f), sw, sh, sr, true)
                }
            }
            val rx = (e.w / 2.0f - 1.0f) * k
            val ry = (e.h / 2.0f - 1.0f) * k
            val rot = t * PI2 * 0.8f * side
            // As many turns as fit with ~5 px between them along the narrow side (tall eyes get fewer)
            val turns = max(1.2f, min(2.5f, min(rx, ry) / 5.0f)) * PI2
            // From a little way out: right at the centre the turns are too tight for the pixels
            val a0 = 0.15f * turns
            var px0 = e.cx + rx * 0.15f * cos(a0 * side + rot)
            var py0 = e.cy + ry * 0.15f * sin(a0 * side + rot)
            var a = a0 + 0.25f
            while (a <= turns) {
                val f = a / turns
                val x = e.cx + rx * f * cos(a * side + rot)
                val y = e.cy + ry * f * sin(a * side + rot)
                c.drawLine(px(px0), px(py0), px(x), px(y), true)
                c.drawLine(px(px0) + 1, px(py0), px(x) + 1, px(y), true)
                c.drawLine(px(px0), px(py0) + 1, px(x), px(y) + 1, true)
                px0 = x
                py0 = y
                a += 0.25f
            }
        } else {
            c.fillRoundRect(x0, y0, w, h, r, true)
        }

        if (style == STYLE_PUPIL && h > 10 && happyV < 0.3f && dizzy.v < 0.3f) {
            val pr = 7 * scale.v
            c.fillCircle(px(e.cx + lookX.v * 9), px(e.cy + lookY.v * 6), px(pr), false)
        }
        // Dizzy: what goes inside the eye (spiral, pupils) depends on the chosen animation
        // (only the style with pupils: the other styles show it with the shape of the eye itself)
        if (dizzy.v >= 0.05f && phase == PH_AWAKE && style == STYLE_PUPIL) drawDizzyInside(c, e, w, h, side)
        if (h * 0.5f * sadV >= 1.0f) {
            val drop = px(h * 0.5f * sadV)
            val outer = if (side < 0) x0 - 1 else x0 + w
            val inner = if (side < 0) x0 + w else x0 - 1
            c.fillTriangle(outer, y0 - 1, inner, y0 - 1, outer, y0 + drop, false)
        }
        val s = sigh() * sadV
        if (h * 0.4f * s >= 1.0f) c.fillRect(x0 - 1, y0 - 1, w + 2, px(h * 0.4f * s) + 1, false)
        if (h * 0.45f * tiredV >= 1.0f) c.fillRect(x0 - 1, y0 - 1, w + 2, px(h * 0.45f * tiredV) + 1, false)
        if (h * 0.5f * happyV >= 1.0f) {
            val cutTop = px(y0 + h * (1 - 0.5f * happyV))
            val cw = w + 8
            val ch = h + 12
            c.fillRoundRect(x0 - 4, cutTop, cw, ch, (if (cw < ch) cw else ch) / 2, false)
        }
    }

    /** Dizzy, inside each eye; built from the eye's own rectangle, so it follows the chosen style. */
    private fun drawDizzyInside(c: MonoCanvas, e: Rect, w: Int, h: Int, side: Int) {
        val d = dizzy.v
        val t = now.toFloat() / 1000.0f
        when (dizzyAnim) {
            DIZZY_SPIRAL -> {
                if (w < 10 || h < 10) return
                val maxR = (min(w, h).toFloat() / 2.0f - 2.0f) * d
                if (maxR < 2f) return
                val rot = t * PI2 * 0.8f * side
                val turns = 2.5f * PI2
                var px0 = e.cx
                var py0 = e.cy
                var a = 0.3f
                while (a <= turns) {
                    val r = maxR * a / turns
                    val x = e.cx + r * cos(a * side + rot)
                    val y = e.cy + r * sin(a * side + rot)
                    c.drawLine(px(px0), px(py0), px(x), px(y), false)
                    c.drawLine(px(px0) + 1, px(py0), px(x) + 1, px(y), false)
                    px0 = x
                    py0 = y
                    a += 0.3f
                }
            }
            DIZZY_WOBBLE -> {
                if (h < 8) return
                val pr = (2.5f + 1.0f * d) * scale.v
                val x = e.cx + 4.0f * d * sin(t * PI2 * 0.35f + side * 0.5f)
                val y = e.cy + 1.5f * d * cos(t * PI2 * 0.5f)
                c.fillCircle(px(x), px(y), px(pr), false)
            }
            DIZZY_STARS -> {
                if (h < 8) return
                val pr = (3.0f + 1.0f * d) * scale.v
                val orbit = 2.5f * d
                val a = t * PI2 * 0.85f * side + (if (side > 0) 0.0f else 1.5707963f)
                c.fillCircle(px(e.cx + orbit * 1.3f * cos(a)), px(e.cy + orbit * sin(a)), px(pr), false)
            }
            DIZZY_CROSSED -> {
                if (h < 8) return
                val pr = (3.5f + 1.0f * d) * scale.v
                val toNose = e.w * 0.22f * d * (0.75f + 0.25f * sin(t * PI2 * 0.7f))
                val x = e.cx - side * toNose
                val y = e.cy + 2.0f * d * sin(t * PI2 * 0.9f + side)
                c.fillCircle(px(x), px(y), px(pr), false)
            }
        }
    }

    /** Dizzy eyelids: flat and relaxed (never slanted towards the nose, which looks angry), a little uneven. */
    private fun drawDizzyLids(c: MonoCanvas, side: Int) {
        if (dizzy.v < 0.05f || phase != PH_AWAKE) return
        val t = now.toFloat() / 1000.0f
        val d = dizzy.v
        val top: Float
        val bottom: Float
        when (dizzyAnim) {
            DIZZY_WOBBLE -> {
                top = d * (0.30f + 0.07f * sin(t * PI2 * 0.5f + side))
                bottom = d * (0.12f + 0.04f * sin(t * PI2 * 0.6f + 2 * side))
            }
            DIZZY_STARS -> { top = d * (0.18f + 0.04f * sin(t * PI2 * 0.7f + side)); bottom = 0f }
            DIZZY_CROSSED -> { top = d * 0.22f; bottom = 0f }
            else -> return
        }
        val e = eyeRect(side)
        val x0 = px(e.x0); val y0 = px(e.y0); val w = px(e.w); val h = px(e.h)
        val ht = px(h * top)
        val hb = px(h * bottom)
        if (ht >= 1) c.fillRect(x0 - 1, y0 - 1, w + 2, ht + 1, false)
        if (hb >= 1) c.fillRect(x0 - 1, y0 + h - hb, w + 2, hb + 2, false)
    }

    /** Little stars circling above the eyes. */
    private fun drawDizzyStars(c: MonoCanvas) {
        if (dizzyAnim != DIZZY_STARS || dizzy.v < 0.3f || phase != PH_AWAKE) return
        val t = now.toFloat() / 1000.0f
        for (i in 0 until 3) {
            val a = t * PI2 * 0.45f + i * (PI2 / 3)
            val x = 64 + 40 * cos(a)
            val y = 7 + 4.5f * sin(a)
            val r = (3.0f + 1.2f * sin(a)) * dizzy.v
            drawStar(c, x, y, r, t * 2.0f)
        }
    }

    private fun drawTear(c: MonoCanvas) {
        val e = eyeRect(tearSide)
        val p = (now - tearStart).toFloat() / TEAR_MS
        if (p < 0f || p >= 1f) return
        val x = if (tearSide < 0) e.x0 + 6 else e.x0 + e.w - 6
        val bottom = e.y0 + e.h
        val r: Float
        val y: Float
        if (p < 0.4f) {
            val k = p / 0.4f
            r = 2.6f * k; y = bottom + 1 + 2 * k
        } else {
            val q = (p - 0.4f) / 0.6f
            r = 2.6f; y = bottom + 3 + 22 * q * q
        }
        if (r < 0.6f) return
        val xx = px(x); val yy = px(y); val rr = px(r)
        c.fillCircle(xx, yy, rr, true)
        c.fillTriangle(xx - rr, yy - px(0.3f * r), xx + rr, yy - px(0.3f * r), xx, yy - px(2.6f * r), true)
    }

    private fun drawRain(c: MonoCanvas) {
        val count = (12 * clamp01((sad.v - 0.6f) / 0.4f)).toInt()
        for (i in 0 until count) {
            val h = hash32(1000 + i)
            val x = (h.toUInt() % 136u).toInt() - 4
            val speed = 45L + ((h ushr 8).toUInt() % 30u).toLong()
            val phase = ((h ushr 16).toUInt() % 84u).toLong()
            val y = ((now * speed / 1000L + phase) % 84L).toInt() - 12
            c.drawLine(x, y, x - 1, y + 3, true)
        }
    }

    private fun drawCloud(c: MonoCanvas) {
        if (sad.v < 0.6f) return
        val cxf = 64 + sin(now.toFloat() * PI2 * 0.2f / 1000.0f) * 3
        val cx = px(cxf)
        for (i in 0 until 3) {
            val x = cx - 6 + 6 * i
            val y = 14 + ((now * 22L / 1000L + i * 4L) % 10L).toInt()
            c.drawFastVLine(x, y, 2, true)
        }
        c.fillCircle(cx - 7, 8, 5, true)
        c.fillCircle(cx, 5, 6, true)
        c.fillCircle(cx + 7, 8, 5, true)
        c.fillRect(cx - 12, 8, 25, 5, true)
    }

    private fun drawSparkles(c: MonoCanvas) {
        if (happy.v < 0.5f) return
        val slot = (now / 350L).toInt()
        val age = (now % 350L).toFloat() / 350.0f
        val s = 1 + (2 * sin(3.14159265f * age)).toInt()
        for (j in 0 until 3) {
            val h = hash32(slot * 3 + j)
            val x = 6 + (h.toUInt() % 116u).toInt()
            val y = 4 + ((h ushr 8).toUInt() % 56u).toInt()
            c.drawFastHLine(x - s, y, 2 * s + 1, true)
            c.drawFastVLine(x, y - s, 2 * s + 1, true)
        }
    }

    /** Draws the eyes without clearing the canvas. */
    fun draw(c: MonoCanvas) {
        val fx = phase == PH_AWAKE && dizzy.v < 0.5f
        if (fx && mood == Mood.SAD && sadAnim == SAD_RAIN) drawRain(c)
        if (fx && mood == Mood.SAD && sadAnim == SAD_CLOUD) drawCloud(c)
        if (fx && mood == Mood.HAPPY && (happyAnim == HAPPY_SPARKLES || happyAnim == HAPPY_STARS)) drawSparkles(c)
        drawEye(c, -1)
        drawEye(c, +1)
        drawDizzyLids(c, -1)
        drawDizzyLids(c, +1)
        drawDizzyStars(c)
        if (tear) drawTear(c)
    }

    companion object {
        const val STYLE_PUPIL = 3
        const val HAPPY_HEARTS = 1
        const val HAPPY_STARS = 2
        const val HAPPY_SPARKLES = 3
        const val SAD_TEARS = 0
        const val SAD_RAIN = 1
        const val SAD_SIGH = 2
        const val SAD_CLOUD = 3
        const val DIZZY_SPIRAL = 0
        const val DIZZY_WOBBLE = 1
        const val DIZZY_STARS = 2
        const val DIZZY_CROSSED = 3
        private const val TEAR_MS = 1700
        private const val PH_AWAKE = 0
        private const val PH_WAKING = 1
        private const val PH_FALLING = 2
        private const val PH_ASLEEP = 3
        private const val BAR_H = 4.0f
        private const val W_BLACK = 200L
        private const val W_GROW = 600L
        private const val W_HOLD = 1000L
        private const val W_PEEK = 1500L
        private const val W_SHUT = 1650L
        private const val W_REST = 1800L
        private const val W_OPEN = 2300L
        private const val F_CLOSE = 700L
        private const val F_END = 1000L

        private fun smooth01(v: Float): Float {
            val t = if (v < 0f) 0f else if (v > 1f) 1f else v
            return t * t * (3 - 2 * t)
        }
        private const val CX = 64f
        private const val CY = 32f
        private const val PI2 = 6.2831853f

        // width, height, radius, spacing, gaze X, gaze Y
        private val GEO = arrayOf(
            floatArrayOf(36f, 36f, 8f, 26f, 10f, 7f),
            floatArrayOf(34f, 34f, 17f, 27f, 10f, 7f),
            floatArrayOf(24f, 44f, 12f, 22f, 10f, 5f),
            floatArrayOf(40f, 34f, 12f, 26f, 10f, 7f),
        )

        private fun clamp01(v: Float) = if (v < 0f) 0f else if (v > 1f) 1f else v

        /** lroundf: rounds half away from zero, as in C. */
        private fun px(v: Float): Int = if (v >= 0f) floor(v + 0.5f).toInt() else -floor(-v + 0.5f).toInt()

        private fun hash32(n: Int): Int {
            var x = n * 0x9E3779B1.toInt()
            x = x xor (x ushr 15)
            x *= 0x85EBCA77.toInt()
            x = x xor (x ushr 13)
            return x
        }

        private fun drawHeart(c: MonoCanvas, cx: Float, cy: Float, size: Float) {
            val r = size * 0.27f
            val rr = px(r)
            c.fillCircle(px(cx - r * 0.95f), px(cy - r * 0.35f), rr, true)
            c.fillCircle(px(cx + r * 0.95f), px(cy - r * 0.35f), rr, true)
            c.fillTriangle(px(cx - 1.9f * r), px(cy - 0.05f * r), px(cx + 1.9f * r), px(cy - 0.05f * r),
                px(cx), px(cy + 1.75f * r), true)
        }

        private fun drawStar(c: MonoCanvas, cx: Float, cy: Float, radius: Float, rot: Float) {
            val inner = radius * 0.45f
            for (i in 0 until 5) {
                val a = rot + i * (PI2 / 5) - 1.5707963f
                val al = a - PI2 / 10
                val ar = a + PI2 / 10
                val ox = px(cx + cos(a) * radius); val oy = px(cy + sin(a) * radius)
                val lx = px(cx + cos(al) * inner); val ly = px(cy + sin(al) * inner)
                val rx = px(cx + cos(ar) * inner); val ry = px(cy + sin(ar) * inner)
                c.fillTriangle(px(cx), px(cy), lx, ly, ox, oy, true)
                c.fillTriangle(px(cx), px(cy), ox, oy, rx, ry, true)
            }
        }
    }
}
