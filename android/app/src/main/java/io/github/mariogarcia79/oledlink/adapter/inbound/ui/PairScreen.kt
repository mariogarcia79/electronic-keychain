package io.github.mariogarcia79.oledlink.adapter.inbound.ui

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.content.res.ColorStateList
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.EyesView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.IconView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Ui
import io.github.mariogarcia79.oledlink.domain.eyes.Mood
import io.github.mariogarcia79.oledlink.domain.model.FoundKeychain
import io.github.mariogarcia79.oledlink.domain.model.LinkState
import kotlinx.coroutines.launch

/** First time: find your own keychain and bond it with the PIN shown on its screen. */
class PairScreen(private val host: MainActivity, private val ui: Ui) {
    private val p = ui.p
    private val service = host.container.keychain
    private val list = ui.column(10)
    private val hint = ui.text("", 14f, p.muted).apply { gravity = Gravity.CENTER }
    private val spinner = ProgressBar(host).apply { indeterminateTintList = ColorStateList.valueOf(p.accent) }
    private val eyes = EyesView(host, p.accent, p.screen, ui.dpf(16f)).apply { setMood(Mood.SAD); setHopeful(true) }
    private val enableBt = ui.button("Encender Bluetooth") { host.enableBluetooth() }
    private var busy = false

    val view: View = FrameLayout(host).apply {
        setBackgroundColor(p.bg)
        val scroll = ScrollView(host).apply { isFillViewport = true }
        val col = ui.column(14).apply {
            setPadding(ui.dp(28), ui.dp(40), ui.dp(28), ui.dp(32))
            gravity = Gravity.CENTER_HORIZONTAL
            addView(eyes, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(12) })
            addView(ui.text("Hola", 30f, p.text, bold = true).apply { gravity = Gravity.CENTER }, ui.matchWrap())
            addView(ui.text("Vamos a vincular tu llavero con este móvil. Solo hace falta una vez.", 16f, p.muted).apply { gravity = Gravity.CENTER }, ui.matchWrap())
            addView(ui.space(8))
            addView(ui.text("Mueve el llavero para encender su pantalla y tócalo en la lista. Después escribe el PIN que aparece en él.", 14f, p.muted).apply { gravity = Gravity.CENTER }, ui.matchWrap())
            addView(ui.space(8))
            addView(enableBt, ui.wrap())
            addView(spinner, LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)))
            addView(list, ui.matchWrap())
            addView(hint, ui.matchWrap())
            addView(ui.space(16))
            addView(ui.text("¿Ya estaba vinculado a otro móvil? Enchúfalo a este por USB y vuelve a intentarlo: con el cable puesto acepta un dueño nuevo.", 13f, p.muted).apply { gravity = Gravity.CENTER }, ui.matchWrap())
        }
        scroll.addView(col)
        addView(scroll, ui.frameMatch())
    }

    fun bind() {
        host.ensureBluetoothPermissions()
        host.screenScope.launch {
            service.bluetoothOn.collect { on ->
                enableBt.visibility = if (on) View.GONE else View.VISIBLE
                spinner.visibility = if (on) View.VISIBLE else View.GONE
                if (on) service.startSearch()
            }
        }
        host.screenScope.launch { service.found.collect { render(it) } }
        host.screenScope.launch {
            service.link.collect { if (it is LinkState.Ready) host.showHome() }   // plugged in over USB
        }
    }

    fun unbind() = service.stopSearch()

    private fun render(found: List<FoundKeychain>) {
        if (busy) return
        list.removeAllViews()
        hint.text = if (found.isEmpty()) "Buscando llaveros cerca…" else ""
        for (k in found) {
            val row = ui.row(14).apply {
                setPadding(ui.dp(18), ui.dp(14), ui.dp(14), ui.dp(14))
                addView(ui.icon(IconView.Kind.HEART, 28, p.accent))
                addView(ui.column(2).apply {
                    addView(ui.text(k.name, 16f, p.text, bold = true))
                    addView(ui.text(signal(k.rssi), 13f, p.muted))
                }, ui.weight())
                addView(ui.icon(IconView.Kind.CHEVRON, 28, p.muted))
            }
            ui.clickable(row, ui.rounded(p.surface, 20f)) { pair(k) }
            list.addView(row, ui.matchWrap())
        }
    }

    private fun pair(k: FoundKeychain) {
        if (busy) return
        busy = true
        hint.text = "Escribe el PIN que sale en la pantalla de ${k.name}"
        host.screenScope.launch {
            try {
                service.pair(k)
                host.toast("¡Vinculado!")
                host.showHome()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                hint.text = host.describe(e)
                busy = false
                service.startSearch()
            }
        }
    }

    private fun signal(rssi: Int) = when {
        rssi > -60 -> "Muy cerca"
        rssi > -75 -> "Cerca"
        else -> "Lejos"
    }
}
