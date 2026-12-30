package io.github.mariogarcia79.oledlink.adapter.inbound.ui

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.EyesView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.IconView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.MemeView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Palette
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Segmented
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Ui
import io.github.mariogarcia79.oledlink.domain.eyes.Mood
import io.github.mariogarcia79.oledlink.domain.model.KeychainSettings
import io.github.mariogarcia79.oledlink.domain.model.LinkState
import io.github.mariogarcia79.oledlink.domain.model.Show
import io.github.mariogarcia79.oledlink.domain.model.ThemeMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Settings: what the keychain shows, the eyes, the app's look and the firmware. */
class SettingsScreen(private val host: MainActivity, private val ui: Ui) {
    private val p = ui.p
    private val service = host.container.keychain
    private var settings: KeychainSettings? = null
    private var pending: KeychainSettings? = null
    private var saveJob: Job? = null

    private val keychainBlock = ui.column(14)
    private val offlineNote = ui.text("Conecta el llavero para cambiar estos ajustes.", 14f, p.muted)

    private val show = Segmented(ui, listOf("Ojos", "Un meme", "Carrusel")) { i -> change { it.copy(show = Show.entries[i]) } }
    private val memePicker = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
    private val memePickerBox = HorizontalScrollView(host).apply { isHorizontalScrollBarEnabled = false; addView(memePicker) }
    private val intervalLabel = ui.text("", 14f, p.muted)
    private val interval = ui.slider(INTERVALS.lastIndex) { v, done -> intervalLabel.text = "Cambia cada ${fmtSeconds(INTERVALS[v])}"; if (done) change { it.copy(intervalSeconds = INTERVALS[v]) } }
    private val intervalBox = ui.column(2).apply { addView(intervalLabel); addView(interval, ui.matchWrap()) }
    private val brightness = ui.slider(255) { v, done -> if (done) change { it.copy(brightness = v) } }
    private val motion = ui.slider(9) { v, done -> if (done) change { it.copy(motion = v + 1) } }
    private val rotate = ui.switch { on -> if (settings != null && settings!!.rotated180 != on) change { it.copy(rotated180 = on) } }

    private val styleTiles = ArrayList<Tile>()
    private val happyTiles = ArrayList<Tile>()
    private val sadTiles = ArrayList<Tile>()
    private val dizzyTiles = ArrayList<Tile>()

    private val firmware = ui.text("", 14f, p.muted)
    private val cloudSection = CloudSection(host, ui) { t, d, c, f -> row(t, d, c, f) }

    private class Tile(val box: LinearLayout, val eyes: EyesView)

    val view: View = FrameLayout(host).apply {
        setBackgroundColor(p.bg)
        val scroll = ScrollView(host).apply { isVerticalScrollBarEnabled = false }
        val col = ui.column(28).apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(40)) }

        col.addView(ui.row(4).apply {
            addView(ui.icon(IconView.Kind.BACK, 44, p.text) { host.showHome() })
            addView(ui.text("Ajustes", 22f, p.text, bold = true))
        }, ui.matchWrap())

        // --- Llavero
        keychainBlock.addView(ui.label("En el llavero"))
        keychainBlock.addView(offlineNote)
        keychainBlock.addView(ui.card().apply {
            addView(ui.text("Qué enseña", 16f, p.text, bold = true))
            addView(show.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            addView(memePickerBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            addView(intervalBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            addView(ui.text("Al encontrarse con el otro llavero siempre salen los ojos felices un momento.", 13f, p.muted),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        }, ui.matchWrap())
        keychainBlock.addView(ui.card().apply {
            addView(ui.text("Brillo", 16f, p.text, bold = true))
            addView(brightness, ui.matchWrap())
            addView(ui.text("Sensibilidad al movimiento", 16f, p.text, bold = true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
            addView(ui.text("Cuánto hay que agitarlo para que se encienda. Del 7 hacia abajo, andar o llevarlo en el bolso no lo enciende; en lo más bajo hay que agitarlo fuerte unos segundos", 13f, p.muted))
            addView(motion, ui.matchWrap())
            addView(ui.row().apply {
                addView(ui.text("Poca", 12f, p.muted)); addView(ui.hspace()); addView(ui.text("Mucha", 12f, p.muted))
            }, ui.matchWrap())
            addView(ui.row().apply {
                addView(ui.text("Girar la pantalla", 16f, p.text, bold = true)); addView(ui.hspace()); addView(rotate)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        }, ui.matchWrap())

        // --- Ojos
        keychainBlock.addView(ui.label("Ojos").apply { setPadding(0, ui.dp(14), 0, 0) })
        keychainBlock.addView(ui.card().apply {
            addView(ui.text("Estilo", 16f, p.text, bold = true))
            addView(tiles(STYLES, styleTiles, Mood.SAD) { i -> change { it.copy(eyeStyle = i) } }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            addView(ui.text("Cuando están juntos", 16f, p.text, bold = true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(18) })
            addView(tiles(HAPPY, happyTiles, Mood.HAPPY) { i -> change { it.copy(happyAnimation = i) } }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            addView(ui.text("Cuando están lejos", 16f, p.text, bold = true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(18) })
            addView(tiles(SAD, sadTiles, Mood.SAD) { i -> change { it.copy(sadAnimation = i) } }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            addView(ui.text("Cuando los agitas mucho", 16f, p.text, bold = true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(18) })
            addView(ui.text("Se marean, estén como estén, y se les pasa a los pocos segundos.", 13f, p.muted))
            addView(tiles(DIZZY, dizzyTiles, Mood.SAD, dizzy = true) { i -> change { it.copy(dizzyAnimation = i) } }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            addView(ui.row(10).apply {
                addView(ui.button("Probar feliz", filled = false) { test(1) }, ui.weight())
                addView(ui.button("Probar triste", filled = false) { test(0) }, ui.weight())
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(18) })
            addView(ui.button("Probar mareo", filled = false) { test(3) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
        }, ui.matchWrap())
        col.addView(keychainBlock, ui.matchWrap())

        // --- Account and couple (optional cloud)
        col.addView(cloudSection.view, ui.matchWrap())

        // --- App
        col.addView(ui.column(14).apply {
            addView(ui.label("App"))
            addView(ui.card().apply {
                addView(ui.text("Tema", 16f, p.text, bold = true))
                val theme = Segmented(ui, listOf("Sistema", "Claro", "Oscuro")) { i -> host.setTheme(ThemeMode.entries[i]) }
                theme.set(host.container.prefs.theme.ordinal)
                addView(theme.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
                addView(ui.text("Color", 16f, p.text, bold = true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(18) })
                addView(swatches(), LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
            }, ui.matchWrap())
        }, ui.matchWrap())

        // --- Firmware and bond
        col.addView(ui.column(14).apply {
            addView(ui.label("Llavero"))
            addView(ui.card().apply {
                addView(row("Actualizar firmware", "Elige el .zip, .uf2 o .bin y se envía por Bluetooth") { host.pickFirmware() })
                addView(firmware, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(4) })
                addView(View(host).apply { setBackgroundColor(p.line) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = ui.dp(16); bottomMargin = ui.dp(16) })
                addView(row("Volver a vincular por Bluetooth", "Con el llavero enchufado por USB. Si dice que ya tiene dueño pero este móvil no se conecta") { host.repairBluetooth() })
                addView(View(host).apply { setBackgroundColor(p.line) }, LinearLayout.LayoutParams(-1, 1).apply { topMargin = ui.dp(16); bottomMargin = ui.dp(16) })
                addView(row("Desvincular", "El llavero y este móvil se olvidan", p.danger) { host.confirmUnpair() })
            }, ui.matchWrap())
        }, ui.matchWrap())

        scroll.addView(col)
        addView(scroll, ui.frameMatch())
    }

    private fun row(title: String, detail: String, color: Int = p.text, onClick: () -> Unit): View = ui.row(12).apply {
        val texts = ui.column(4).apply {
            addView(ui.text(title, 16f, color, bold = true))
            addView(ui.text(detail, 13f, p.muted))
        }
        addView(texts, ui.weight())
        addView(ui.icon(IconView.Kind.CHEVRON, 28, p.muted))
        setPadding(0, ui.dp(4), 0, ui.dp(4))
        setOnClickListener { onClick() }
    }

    private fun tiles(names: List<String>, out: MutableList<Tile>, mood: Mood, dizzy: Boolean = false, onPick: (Int) -> Unit): View {
        val grid = ui.column(10)
        var rowView: LinearLayout? = null
        names.forEachIndexed { i, name ->
            if (i % 2 == 0) rowView = ui.row(10).also { grid.addView(it, ui.matchWrap()) }
            val eyes = EyesView(host, p.accent, p.screen, ui.dpf(10f)).apply { setMood(mood); setDizzy(dizzy) }
            val box = ui.column(6).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(ui.dp(10), ui.dp(12), ui.dp(10), ui.dp(10))
                addView(eyes, ui.matchWrap())
                addView(ui.text(name, 13f, p.text).apply { gravity = Gravity.CENTER })
                setOnClickListener { onPick(i) }
            }
            out += Tile(box, eyes)
            rowView!!.addView(box, ui.weight())
        }
        return grid
    }

    private fun swatches(): View = ui.row(12).apply {
        val current = host.container.prefs.accent
        for (c in Palette.ACCENTS) {
            val dot = View(host).apply {
                background = ui.rounded(c, 20f, if (c == current) p.text else 0, if (c == current) 3 else 0)
                setOnClickListener { host.setAccent(c) }
            }
            addView(dot, LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)))
        }
    }

    fun bind() {
        cloudSection.bind()
        host.screenScope.launch { service.link.collect { render(it) } }
    }

    private fun render(link: LinkState) {
        val ready = link as? LinkState.Ready
        if (ready == null) pending = null
        val s = pending ?: ready?.snapshot?.settings
        val enabled = s != null
        offlineNote.visibility = if (enabled) View.GONE else View.VISIBLE
        setEnabled(keychainBlock, enabled)
        keychainBlock.alpha = if (enabled) 1f else 0.45f
        firmware.text = ready?.let {
            "Versión ${it.snapshot.identity.firmwareVersion} · llavero %08X".format(it.snapshot.identity.deviceId)
        } ?: ""
        if (s == null || s == settings) return
        settings = s
        show.set(s.show.ordinal)
        brightness.progress = s.brightness
        motion.progress = s.motion - 1
        rotate.isChecked = s.rotated180
        val idx = INTERVALS.indexOfFirst { it >= s.intervalSeconds }.let { if (it < 0) INTERVALS.lastIndex else it }
        interval.progress = idx
        intervalLabel.text = "Cambia cada ${fmtSeconds(INTERVALS[idx])}"
        intervalBox.visibility = if (s.show == Show.CAROUSEL) View.VISIBLE else View.GONE
        memePickerBox.visibility = if (s.show == Show.MEME) View.VISIBLE else View.GONE
        if (s.show == Show.MEME && ready != null) buildMemePicker(ready, s)

        styleTiles.forEachIndexed { i, t ->
            t.eyes.setLook(i, s.happyAnimation, s.sadAnimation, s.dizzyAnimation)
            mark(t, i == s.eyeStyle)
        }
        happyTiles.forEachIndexed { i, t ->
            t.eyes.setLook(s.eyeStyle, i, s.sadAnimation, s.dizzyAnimation)
            mark(t, i == s.happyAnimation)
        }
        sadTiles.forEachIndexed { i, t ->
            t.eyes.setLook(s.eyeStyle, s.happyAnimation, i, s.dizzyAnimation)
            mark(t, i == s.sadAnimation)
        }
        // Each dizzy animation drawn with the chosen eye style
        dizzyTiles.forEachIndexed { i, t ->
            t.eyes.setLook(s.eyeStyle, s.happyAnimation, s.sadAnimation, i)
            mark(t, i == s.dizzyAnimation)
        }
    }

    private fun buildMemePicker(ready: LinkState.Ready, s: KeychainSettings) {
        memePicker.removeAllViews()
        val memes = ready.snapshot.memes
        if (memes.isEmpty()) {
            memePicker.addView(ui.text("Todavía no hay memes: súbelos desde el inicio.", 13f, p.muted))
            return
        }
        for (item in memes) {
            val v = MemeView(host, p.screen, p.screenOn, ui.dpf(10f)).apply {
                ringColor = p.accent
                chosen = item.id == s.memeId
                setOnClickListener { change { it.copy(memeId = item.id) } }
            }
            memePicker.addView(v, LinearLayout.LayoutParams(ui.dp(112), ui.dp(56)).apply { rightMargin = ui.dp(8) })
            host.screenScope.launch { try { v.setBitmap(service.thumbnail(item)) } catch (_: Exception) {} }
        }
    }

    private fun mark(t: Tile, on: Boolean) {
        t.box.background = if (on) ui.rounded(p.accentSoft, 18f, p.accent, 2) else ui.rounded(p.surface2, 18f)
    }

    private fun setEnabled(v: View, enabled: Boolean) {
        v.isEnabled = enabled
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) setEnabled(v.getChildAt(i), enabled)
    }

    /** Changes a setting: shown immediately and saved to the keychain (grouping quick successive changes). */
    private fun change(edit: (KeychainSettings) -> KeychainSettings) {
        val ready = service.link.value as? LinkState.Ready ?: return
        val next = edit(pending ?: ready.snapshot.settings).sanitized()
        pending = next
        render(ready)
        saveJob?.cancel()
        saveJob = host.screenScope.launch {
            delay(150)
            try {
                service.saveSettings(next)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                host.toast("No se ha podido guardar: ${host.describe(e)}")
            }
            if (pending == next) pending = null
            render(service.link.value)
        }
    }

    private fun test(mood: Int) {
        host.screenScope.launch {
            try {
                service.testMood(mood)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                host.toast(host.describe(e))
            }
        }
    }

    companion object {
        val STYLES = listOf("Clásicos", "Redondos", "Alargados", "Con pupila")
        val HAPPY = listOf("Sonrisa", "Corazones", "Estrellas", "Brillos")
        val SAD = listOf("Lágrimas", "Lluvia", "Suspiros", "Nube")
        val DIZZY = listOf("Espirales", "Tambaleo", "Estrellitas", "Bizcos")
        val INTERVALS = intArrayOf(3, 5, 8, 10, 15, 20, 30, 45, 60, 120, 300, 600)

        fun fmtSeconds(s: Int): String = if (s < 60) "$s s" else "${s / 60} min"
    }
}
