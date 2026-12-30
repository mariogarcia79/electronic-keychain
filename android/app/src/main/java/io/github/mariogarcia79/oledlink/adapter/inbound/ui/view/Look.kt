package io.github.mariogarcia79.oledlink.adapter.inbound.ui.view

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

/** App colours: light or dark, with an accent colour to choose. */
class Palette(val dark: Boolean, val accent: Int) {
    val bg = if (dark) 0xFF0E0E11.toInt() else 0xFFFAF8F6.toInt()
    val surface = if (dark) 0xFF18181C.toInt() else 0xFFFFFFFF.toInt()
    val surface2 = if (dark) 0xFF232329.toInt() else 0xFFF1EEEA.toInt()
    val text = if (dark) 0xFFF3F1F5.toInt() else 0xFF1B1A1E.toInt()
    val muted = if (dark) 0xFF9C99A3.toInt() else 0xFF77727C.toInt()
    val line = if (dark) 0xFF2A2930.toInt() else 0xFFE9E5E0.toInt()
    val danger = if (dark) 0xFFFF6B6B.toInt() else 0xFFD93A3A.toInt()
    val onAccent = if (luminance(accent) > 0.6) 0xFF111111.toInt() else Color.WHITE
    val accentSoft = blend(accent, bg, if (dark) 0.78f else 0.86f)
    val screen = 0xFF050506.toInt()
    val screenOn = 0xFFEAF2FF.toInt()

    companion object {
        val ACCENTS = intArrayOf(
            0xFFFF5C8A.toInt(), 0xFFFF7A59.toInt(), 0xFFF5A524.toInt(),
            0xFF2BB89A.toInt(), 0xFF3D8BFD.toInt(), 0xFF8B6CFF.toInt(),
        )

        fun luminance(c: Int): Double =
            (0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)) / 255.0

        fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) * (1 - t) + Color.red(b) * t).roundToInt(),
            (Color.green(a) * (1 - t) + Color.green(b) * t).roundToInt(),
            (Color.blue(a) * (1 - t) + Color.blue(b) * t).roundToInt(),
        )
    }
}

/** Interface pieces in the app's style (no AndroidX and no view XML). */
class Ui(val context: Context, val p: Palette) {
    fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()
    fun dpf(v: Float): Float = v * context.resources.displayMetrics.density

    fun text(value: String = "", sizeSp: Float = 15f, color: Int = p.text, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
            includeFontPadding = false
            setLineSpacing(0f, 1.15f)
        }

    fun light(value: String = "", sizeSp: Float): TextView = text(value, sizeSp).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        letterSpacing = -0.02f
    }

    fun label(value: String): TextView = text(value.uppercase(), 12f, p.muted, bold = true).apply {
        letterSpacing = 0.08f
    }

    fun column(gapDp: Int = 0): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        if (gapDp > 0) {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setSize(1, dp(gapDp)) }
        }
    }

    fun row(gapDp: Int = 0): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (gapDp > 0) {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setSize(dp(gapDp), 1) }
        }
    }

    fun rounded(color: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpf(radiusDp)
        if (strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
    }

    fun clickable(v: View, background: GradientDrawable?, onClick: () -> Unit) {
        val mask = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = background?.cornerRadius ?: dpf(16f) }
        val ripple = if (p.dark) 0x22FFFFFF else 0x18000000
        v.background = RippleDrawable(ColorStateList.valueOf(ripple), background, mask)
        v.isClickable = true
        v.setOnClickListener { onClick() }
    }

    fun card(): LinearLayout = column().apply {
        background = rounded(p.surface, 24f)
        setPadding(dp(20), dp(18), dp(20), dp(18))
    }

    fun button(label: String, filled: Boolean = true, color: Int = p.accent, onClick: () -> Unit): TextView =
        text(label, 15f, if (filled) p.onAccent else color, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(22), dp(12), dp(22), dp(12))
            clickable(this, if (filled) rounded(color, 24f) else rounded(Color.TRANSPARENT, 24f, Palette.blend(color, p.bg, 0.6f), 1), onClick)
        }

    fun icon(kind: IconView.Kind, sizeDp: Int = 44, color: Int = p.text, onClick: (() -> Unit)? = null): IconView =
        IconView(context, kind, color).apply {
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
            if (onClick != null) clickable(this, rounded(Color.TRANSPARENT, sizeDp / 2f), onClick)
        }

    fun slider(max: Int, onChange: (Int, Boolean) -> Unit): SeekBar = SeekBar(context).apply {
        this.max = max
        progressTintList = ColorStateList.valueOf(p.accent)
        thumbTintList = ColorStateList.valueOf(p.accent)
        progressBackgroundTintList = ColorStateList.valueOf(p.line)
        setPadding(dp(4), dp(10), dp(4), dp(10))
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) onChange(value, false)
            }
            override fun onStartTrackingTouch(s: SeekBar) = Unit
            override fun onStopTrackingTouch(s: SeekBar) = onChange(s.progress, true)
        })
    }

    fun switch(onChange: (Boolean) -> Unit): Switch = Switch(context).apply {
        thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(p.accent, p.muted))
        trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(p.accentSoft, p.line))
        setOnCheckedChangeListener { _, checked -> onChange(checked) }
    }

    fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    fun weight(w: Float = 1f) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w)
    fun frameMatch() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    fun space(hDp: Int): View = View(context).apply { layoutParams = LinearLayout.LayoutParams(1, dp(hDp)) }
    fun hspace(): View = View(context).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
}

/** Option selector in a pill (like the iOS / Material 3 ones). */
class Segmented(private val ui: Ui, labels: List<String>, private val onSelect: (Int) -> Unit) {
    val view: LinearLayout = ui.row().apply {
        background = ui.rounded(ui.p.surface2, 22f)
        setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4))
    }
    private val items = labels.mapIndexed { i, label ->
        ui.text(label, 14f, ui.p.muted, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(8), ui.dp(10), ui.dp(8), ui.dp(10))
            setOnClickListener { set(i); onSelect(i) }
            view.addView(this, ui.weight())
        }
    }
    var selected = -1
        private set

    fun set(index: Int) {
        selected = index
        items.forEachIndexed { i, t ->
            val on = i == index
            t.background = if (on) ui.rounded(ui.p.surface, 18f) else null
            t.setTextColor(if (on) ui.p.text else ui.p.muted)
            t.elevation = if (on) ui.dpf(1f) else 0f
        }
    }
}

/** Hand-drawn icons (rounded strokes), to avoid depending on resources. */
class IconView(context: Context, private var kind: Kind, color: Int) : View(context) {
    enum class Kind { BACK, GEAR, PLUS, BLUETOOTH, USB, CHECK, CLOSE, TRASH, UPLOAD, HEART, CHEVRON }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val path = Path()
    private val oval = RectF()

    fun setColor(c: Int) { paint.color = c; invalidate() }
    fun setKind(k: Kind) { kind = k; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height) * 0.5f       // the icon takes the central half
        val cx = width / 2f
        val cy = height / 2f
        val u = s / 24f                           // units of a 24 grid
        fun x(v: Float) = cx + (v - 12f) * u
        fun y(v: Float) = cy + (v - 12f) * u
        paint.strokeWidth = 2f * u
        paint.style = Paint.Style.STROKE
        path.reset()
        when (kind) {
            Kind.BACK -> { path.moveTo(x(15f), y(5f)); path.lineTo(x(8f), y(12f)); path.lineTo(x(15f), y(19f)) }
            Kind.CHEVRON -> { path.moveTo(x(9f), y(5f)); path.lineTo(x(16f), y(12f)); path.lineTo(x(9f), y(19f)) }
            Kind.PLUS -> { path.moveTo(x(12f), y(5f)); path.lineTo(x(12f), y(19f)); path.moveTo(x(5f), y(12f)); path.lineTo(x(19f), y(12f)) }
            Kind.CLOSE -> { path.moveTo(x(6f), y(6f)); path.lineTo(x(18f), y(18f)); path.moveTo(x(18f), y(6f)); path.lineTo(x(6f), y(18f)) }
            Kind.CHECK -> { path.moveTo(x(5f), y(12.5f)); path.lineTo(x(10f), y(17.5f)); path.lineTo(x(19f), y(7f)) }
            Kind.BLUETOOTH -> {
                path.moveTo(x(7f), y(7.5f)); path.lineTo(x(17f), y(16.5f)); path.lineTo(x(12f), y(21f)); path.lineTo(x(12f), y(3f))
                path.lineTo(x(17f), y(7.5f)); path.lineTo(x(7f), y(16.5f))
            }
            Kind.USB -> {
                path.moveTo(x(12f), y(3f)); path.lineTo(x(12f), y(18f))
                path.moveTo(x(12f), y(14f)); path.lineTo(x(7f), y(10f)); path.lineTo(x(7f), y(7f))
                path.moveTo(x(12f), y(12f)); path.lineTo(x(17f), y(8.5f)); path.lineTo(x(17f), y(6f))
                canvas.drawCircle(x(12f), y(19.5f), 1.6f * u, paint)
            }
            Kind.TRASH -> {
                path.moveTo(x(4f), y(7f)); path.lineTo(x(20f), y(7f))
                path.moveTo(x(9f), y(7f)); path.lineTo(x(9.5f), y(4f)); path.lineTo(x(14.5f), y(4f)); path.lineTo(x(15f), y(7f))
                path.moveTo(x(6f), y(7f)); path.lineTo(x(7f), y(20f)); path.lineTo(x(17f), y(20f)); path.lineTo(x(18f), y(7f))
            }
            Kind.UPLOAD -> {
                path.moveTo(x(12f), y(16f)); path.lineTo(x(12f), y(4f)); path.moveTo(x(7f), y(9f)); path.lineTo(x(12f), y(4f)); path.lineTo(x(17f), y(9f))
                path.moveTo(x(5f), y(15f)); path.lineTo(x(5f), y(20f)); path.lineTo(x(19f), y(20f)); path.lineTo(x(19f), y(15f))
            }
            Kind.HEART -> {
                paint.style = Paint.Style.FILL
                path.moveTo(x(12f), y(20f))
                path.cubicTo(x(4f), y(14f), x(2f), y(9f), x(5f), y(6f))
                path.cubicTo(x(8f), y(3f), x(11f), y(4.5f), x(12f), y(7f))
                path.cubicTo(x(13f), y(4.5f), x(16f), y(3f), x(19f), y(6f))
                path.cubicTo(x(22f), y(9f), x(20f), y(14f), x(12f), y(20f))
            }
            Kind.GEAR -> {
                oval.set(x(9f), y(9f), x(15f), y(15f))
                canvas.drawOval(oval, paint)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val c = Math.cos(a).toFloat(); val sn = Math.sin(a).toFloat()
                    path.moveTo(cx + c * 6.5f * u, cy + sn * 6.5f * u)
                    path.lineTo(cx + c * 9f * u, cy + sn * 9f * u)
                }
                oval.set(x(5.5f), y(5.5f), x(18.5f), y(18.5f))
                canvas.drawOval(oval, paint)
            }
        }
        canvas.drawPath(path, paint)
    }
}
