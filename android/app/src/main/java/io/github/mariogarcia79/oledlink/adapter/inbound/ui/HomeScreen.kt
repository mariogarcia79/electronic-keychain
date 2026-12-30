package io.github.mariogarcia79.oledlink.adapter.inbound.ui

import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Segmented
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.content.res.ColorStateList
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.EyesView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.IconView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.MemeView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Ui
import io.github.mariogarcia79.oledlink.domain.eyes.Mood
import io.github.mariogarcia79.oledlink.domain.model.Apart
import io.github.mariogarcia79.oledlink.domain.model.DisplayItem
import io.github.mariogarcia79.oledlink.domain.model.LinkKind
import io.github.mariogarcia79.oledlink.domain.model.LinkState
import io.github.mariogarcia79.oledlink.domain.model.TextItems
import io.github.mariogarcia79.oledlink.domain.model.Show
import io.github.mariogarcia79.oledlink.domain.model.UpdateStage
import kotlinx.coroutines.launch

/**
 * Home: the eyes (only with Bluetooth on), how long since they last met, the display mode and the keychain's memes and texts.
 */
class HomeScreen(private val host: MainActivity, private val ui: Ui) {
    private val p = ui.p
    private val service = host.container.keychain

    private val eyes = EyesView(host, p.accent, p.screen, ui.dpf(16f)).apply {
        startAsleep = true
        sleepColor = p.muted
        setOnClickListener { tapEyes() }
    }
    private val sleepHint = ui.text("", 13f, p.muted).apply { gravity = Gravity.CENTER }
    /** Moment when waking the keychain was requested from the app (so an old status does not put the eyes back to sleep). */
    private var wakeAskedAt = 0L
    private val btOff = ui.column(12).apply {
        gravity = Gravity.CENTER
        addView(ui.icon(IconView.Kind.BLUETOOTH, 56, p.muted).apply { layoutParams = LinearLayout.LayoutParams(ui.dp(56), ui.dp(56)) })
        addView(ui.text("Enciende el Bluetooth para ver cómo están", 14f, p.muted).apply { gravity = Gravity.CENTER })
        addView(ui.button("Encender", filled = false) { host.enableBluetooth() }, ui.wrap())
    }
    private val eyesBox = FrameLayout(host).apply {
        addView(eyes, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        addView(btOff, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
    }

    private val headline = ui.light("", 44f).apply { gravity = Gravity.CENTER }
    private val subline = ui.text("", 15f, p.muted).apply { gravity = Gravity.CENTER }
    private val statusIcon = ui.icon(IconView.Kind.BLUETOOTH, 18, p.muted)
    private val statusText = ui.text("", 13f, p.muted)
    private val status = ui.row(2).apply {
        gravity = Gravity.CENTER
        addView(statusIcon)
        addView(statusText)
    }

    private val cloudCard = CloudCard(host, ui)
    // What the keychain shows, right on the home screen (also in Settings)
    private val modeLabel = ui.label("En el llavero")
    private val mode = Segmented(ui, listOf("Ojos", "Imagen fija", "Carrusel")) { i -> setShow(Show.entries[i]) }
    private val modeHint = ui.text("", 13f, p.muted)
    // Memes and texts on the keychain, in two tabs
    private var textTab = false
    private val tabs = Segmented(ui, listOf("Memes", "Texto")) { i -> textTab = i == 1; shownMemes = emptyList(); shownSelection = Int.MIN_VALUE; render() }
    private val memeTitle = ui.label("Memes")
    private val memeCount = ui.text("", 12f, p.muted)
    private val uploadBar = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = ColorStateList.valueOf(p.accent)
        progressBackgroundTintList = ColorStateList.valueOf(p.line)
        visibility = View.GONE
    }
    private val grid = GridLayout(host).apply { columnCount = 2 }
    private val memesEmpty = ui.text("Sube imágenes o GIF y elige en Ajustes cómo se ven en el llavero.", 14f, p.muted)

    private val updating = ui.column(16).apply {
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    private val updateText = ui.text("", 17f, p.text, bold = true).apply { gravity = Gravity.CENTER }
    private val updateDetail = ui.text("No cierres la app ni alejes el llavero", 14f, p.muted).apply { gravity = Gravity.CENTER }
    private val updateBar = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = ColorStateList.valueOf(p.accent)
        progressBackgroundTintList = ColorStateList.valueOf(p.line)
    }

    private var shownMemes: List<DisplayItem> = emptyList()
    private var shownSelection = -2

    val view: View = FrameLayout(host).apply {
        setBackgroundColor(p.bg)
        val scroll = ScrollView(host).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        val col = ui.column().apply { setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(32)) }

        val top = ui.row().apply {
            addView(ui.text(host.container.keychain.owned?.name ?: "Ojos", 15f, p.muted, bold = true))
            addView(ui.hspace())
            addView(ui.icon(IconView.Kind.GEAR, 44, p.text) { host.openSettings() })
        }
        col.addView(top, ui.matchWrap())
        col.addView(eyesBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(28) })
        col.addView(sleepHint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(2); bottomMargin = ui.dp(12) })
        col.addView(headline, ui.matchWrap())
        col.addView(subline, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })
        col.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(14) })
        col.addView(cloudCard.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(28) })
        col.addView(modeLabel, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(32) })
        col.addView(mode.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(10) })
        col.addView(modeHint, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })

        col.addView(tabs.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(32) })
        tabs.set(0)
        val memesHeader = ui.row(8).apply {
            addView(memeCount)
            addView(ui.hspace())
            addView(ui.button("Añadir", filled = true) { if (textTab) TextEditorSheet(host, ui, gift = false).show() else host.pickMeme() }
                .apply { minHeight = ui.dp(40); setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8)) })
        }
        col.addView(memesHeader, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        col.addView(uploadBar, LinearLayout.LayoutParams(-1, ui.dp(4)).apply { topMargin = ui.dp(12) })
        col.addView(memesEmpty, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        col.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        scroll.addView(col)
        addView(scroll, ui.frameMatch())

        updating.setBackgroundColor(p.bg)
        updating.setPadding(ui.dp(32), 0, ui.dp(32), 0)
        updating.addView(updateText, ui.matchWrap())
        updating.addView(updateBar, LinearLayout.LayoutParams(-1, ui.dp(6)))
        updating.addView(updateDetail, ui.matchWrap())
        addView(updating, ui.frameMatch())
    }

    fun bind() {
        cloudCard.bind()
        host.screenScope.launch { service.link.collect { render() } }
        host.screenScope.launch { service.bluetoothOn.collect { render() } }
        host.screenScope.launch { service.apart.collect { render() } }
        host.screenScope.launch {
            service.upload.collect { f ->
                uploadBar.visibility = if (f == null) View.GONE else View.VISIBLE
                uploadBar.progress = ((f ?: 0f) * 1000).toInt()
            }
        }
        // The "X min ago" text moves on by itself
        host.screenScope.launch {
            while (true) {
                kotlinx.coroutines.delay(15_000)
                render()
            }
        }
    }

    private fun render() {
        val link = service.link.value
        val btOn = service.bluetoothOn.value
        val ready = link as? LinkState.Ready
        val apart = service.apart.value

        // Eyes: only with the phone's Bluetooth on
        val showEyes = btOn
        eyes.visibility = if (showEyes) View.VISIBLE else View.INVISIBLE
        btOff.visibility = if (showEyes) View.GONE else View.VISIBLE
        val together = ready?.snapshot?.status?.together ?: apart.together
        // Connected: the same mood as the keychain (tests included); otherwise the last one known
        val mood = when {
            ready != null -> ready.snapshot.status.mood
            together -> Mood.HAPPY
            else -> Mood.SAD
        }
        ready?.snapshot?.settings?.let { eyes.setLook(it.eyeStyle, it.happyAnimation, it.sadAnimation, it.dizzyAnimation) }
        eyes.setMood(mood)

        // The app's eyes sleep and wake with the keychain screen
        val keychainAwake = ready?.snapshot?.status?.awake == true
        val justAsked = System.currentTimeMillis() - wakeAskedAt < 4_000
        if (keychainAwake && eyes.sleeping) eyes.wakeUp()
        else if (!keychainAwake && !justAsked && !eyes.sleeping) eyes.sleep()
        sleepHint.text = when {
            !showEyes -> ""
            keychainAwake || justAsked -> ""
            ready != null -> "Durmiendo · toca los ojos para despertarlo"
            else -> "Durmiendo"
        }

        // How long since they last met
        if (together) {
            headline.text = "Juntos"
            headline.setTextColor(p.accent)
            subline.text = "Ahora mismo se están viendo"
        } else {
            headline.setTextColor(p.text)
            val since = apart.sinceEpochMs
            if (since == null) {
                headline.text = "—"
                subline.text = "Todavía no se han visto"
            } else {
                headline.text = elapsed(System.currentTimeMillis() - since)
                subline.text = "sin veros"
            }
        }

        // Connection status
        when (link) {
            is LinkState.Ready -> {
                val s = link.snapshot.status
                statusIcon.setKind(if (link.snapshot.kind == LinkKind.USB) IconView.Kind.USB else IconView.Kind.BLUETOOTH)
                statusIcon.setColor(p.accent)
                val battery = when {
                    s.charging -> "cargando"
                    s.usb -> "cargada"
                    else -> "${s.batteryPercent} %"
                }
                statusText.text = "Conectado · batería $battery"
            }
            is LinkState.Connecting -> { statusIcon.setColor(p.muted); statusText.text = "Conectando…" }
            LinkState.Searching -> { statusIcon.setColor(p.muted); statusText.text = "Buscando tu llavero…" }
            LinkState.BluetoothOff -> { statusIcon.setColor(p.muted); statusText.text = "Bluetooth apagado" }
            LinkState.NotPaired -> { statusIcon.setColor(p.muted); statusText.text = "Sin llavero" }
            is LinkState.Updating -> Unit
        }

        // Update in progress
        if (link is LinkState.Updating) {
            updating.visibility = View.VISIBLE
            val step = when (link.progress.stage) {
                UpdateStage.PREPARING -> "Preparando el llavero…"
                UpdateStage.SEARCHING -> "Buscando el llavero en modo actualización…"
                UpdateStage.CONNECTING -> "Conectando…"
                UpdateStage.SENDING -> "Enviando firmware · ${(link.progress.fraction * 100).toInt()} %"
                UpdateStage.VALIDATING -> "Comprobando…"
                UpdateStage.RESTARTING -> "Reiniciando…"
                UpdateStage.DONE -> if (link.recovering) "¡Llavero recuperado!" else "¡Actualizado!"
            }
            // An update was cut half-way: the keychain waits in update mode until the firmware is installed again
            updateText.text = if (link.recovering && link.progress.stage != UpdateStage.DONE) {
                "La última actualización se cortó. Reinstalando el firmware… · $step"
            } else step
            updateBar.isIndeterminate = link.progress.stage != UpdateStage.SENDING
            updateBar.progress = (link.progress.fraction * 1000).toInt()
            updateDetail.visibility = if (link.progress.stage == UpdateStage.DONE) View.INVISIBLE else View.VISIBLE
        } else {
            updating.visibility = View.GONE
        }

        // Display mode
        val settings = ready?.snapshot?.settings
        val modeEnabled = settings != null
        mode.view.alpha = if (modeEnabled) 1f else 0.45f
        for (i in 0 until mode.view.childCount) mode.view.getChildAt(i).isEnabled = modeEnabled
        if (settings != null && mode.selected != settings.show.ordinal) mode.set(settings.show.ordinal)
        modeHint.text = when {
            settings == null -> "Conecta el llavero para cambiarlo."
            settings.show == Show.MEME -> "Toca un meme o un texto y elige «Mostrar en el llavero»."
            settings.show == Show.CAROUSEL -> "Van pasando todos cada ${settings.intervalSeconds} s (se cambia en Ajustes)."
            else -> "Los ojos se alegran cuando estáis cerca."
        }

        // Memes or texts (tab)
        val all = ready?.snapshot?.memes ?: emptyList()
        val memes = all.filter { TextItems.isText(it.name, it.kind) == textTab }
        val selection = when (settings?.show) {
            Show.MEME -> settings.memeId
            Show.CAROUSEL -> -1
            else -> -2
        }
        memeCount.text = if (ready == null) "" else if (textTab) "${memes.size} textos" else "${memes.size} memes"
        memesEmpty.visibility = if (memes.isEmpty()) View.VISIBLE else View.GONE
        memesEmpty.text = when {
            ready == null -> "Conecta el llavero para ver lo que tiene."
            textTab -> "Escribe un mensaje: con tres tamaños, negrita, cursiva y subrayado."
            else -> "Sube imágenes o GIF. Puedes quitarles el fondo y cambiarles el estilo."
        }
        if (memes != shownMemes || selection != shownSelection) {
            shownMemes = memes
            shownSelection = selection
            rebuildGrid(memes, selection)
        }
    }

    /** Changes what the keychain shows from the home screen. */
    private fun setShow(show: Show) {
        val ready = service.link.value as? LinkState.Ready ?: return
        val s = ready.snapshot.settings
        val memes = ready.snapshot.memes
        if (show != Show.EYES && memes.isEmpty()) {
            host.toast("Primero sube un meme o un texto")
            mode.set(s.show.ordinal)
            return
        }
        val memeId = if (show == Show.MEME && memes.none { it.id == s.memeId }) memes.first().id else s.memeId
        host.screenScope.launch {
            try {
                service.saveSettings(s.copy(show = show, memeId = memeId))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                host.toast("No se ha podido cambiar: ${host.describe(e)}")
                mode.set(s.show.ordinal)
            }
        }
    }

    private fun tapEyes() {
        if (!eyes.sleeping) return
        if (service.link.value !is LinkState.Ready) {
            host.toast("Conectando con el llavero…")
            return
        }
        wakeAskedAt = System.currentTimeMillis()
        eyes.wakeUp()
        sleepHint.text = ""
        host.screenScope.launch {
            try {
                service.wakeKeychain()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                host.toast(host.describe(e))
            }
        }
    }

    private fun rebuildGrid(memes: List<DisplayItem>, selection: Int) {
        grid.removeAllViews()
        val gap = ui.dp(10)
        val cell = (host.resources.displayMetrics.widthPixels - ui.dp(40) - gap) / 2
        memes.forEachIndexed { i, item ->
            val tile = ui.column(6)
            val meme = MemeView(host, p.screen, p.screenOn, ui.dpf(14f)).apply {
                ringColor = p.accent
                this.chosen = item.id == selection || selection == -1
            }
            tile.addView(meme, LinearLayout.LayoutParams(cell, cell / 2))
            tile.addView(ui.text(TextItems.label(item.name), 12f, p.muted).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            tile.setOnClickListener { host.openMeme(item) }
            tile.setOnLongClickListener { host.openMeme(item); true }
            grid.addView(tile, GridLayout.LayoutParams().apply {
                width = cell
                setMargins(if (i % 2 == 0) 0 else gap, 0, 0, gap)
            })
            host.screenScope.launch {
                try {
                    meme.setBitmap(service.thumbnail(item))
                } catch (_: Exception) {
                }
            }
        }
    }

    companion object {
        fun elapsed(ms: Long): String {
            val m = (ms / 60_000).coerceAtLeast(0)
            return when {
                m < 1 -> "un momento"
                m < 60 -> "$m min"
                m < 24 * 60 -> "${m / 60} h ${m % 60} min"
                m < 7 * 24 * 60 -> { val d = m / (24 * 60); "$d ${if (d == 1L) "día" else "días"} ${(m / 60) % 24} h" }
                else -> { val d = m / (24 * 60); "$d días" }
            }
        }
    }
}
