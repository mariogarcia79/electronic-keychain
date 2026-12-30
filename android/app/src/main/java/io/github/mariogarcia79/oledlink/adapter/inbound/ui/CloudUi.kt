package io.github.mariogarcia79.oledlink.adapter.inbound.ui

import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Segmented
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.MemeView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Ui
import io.github.mariogarcia79.oledlink.domain.cloud.CloudState
import io.github.mariogarcia79.oledlink.domain.cloud.CoupleState
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.TextSize
import io.github.mariogarcia79.oledlink.domain.model.TextOptions
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Cloud card on the home screen: gifts waiting for the keychain, send a gift, pending account,
 * updates. Hidden when there is no server.
 */
class CloudCard(private val host: MainActivity, private val ui: Ui) {
    private val p = ui.p
    private val cloud get() = host.container.cloud
    private val title = ui.text("", 16f, p.text, bold = true)
    private val detail = ui.text("", 14f, p.muted)
    private val action = ui.button("", filled = true) { onAction?.invoke() }
    private var onAction: (() -> Unit)? = null

    val view: View = ui.card().apply {
        addView(title, ui.matchWrap())
        addView(detail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(4) })
        addView(action, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(14) })
        visibility = View.GONE
    }

    fun bind() {
        host.screenScope.launch { cloud.state.collect { render() } }
        host.screenScope.launch { cloud.inbox.collect { render() } }
        host.screenScope.launch { cloud.updates.collect { render() } }
        host.screenScope.launch { host.container.cloudSync.autoUpdate.collect { render() } }
    }

    private fun show(t: String, d: String, button: String? = null, onClick: (() -> Unit)? = null) {
        view.visibility = View.VISIBLE
        title.text = t
        detail.text = d
        detail.visibility = if (d.isEmpty()) View.GONE else View.VISIBLE
        action.visibility = if (button == null) View.GONE else View.VISIBLE
        action.text = button ?: ""
        onAction = onClick
    }

    private fun render() {
        val updating = host.container.cloudSync.autoUpdate.value
        val upd = cloud.updates.value
        when (val s = cloud.state.value) {
            CloudState.Off -> view.visibility = View.GONE
            CloudState.Disabled -> show("Cuenta desactivada", "Habla con el administrador de Ojos.")
            CloudState.NeedsName -> show("Regalos para tu pareja", "Ponte un nombre para enlazarte con tu pareja, enviaros regalos y recibir actualizaciones.",
                "Ponerme un nombre") { host.askName() }
            is CloudState.Pending -> show("Esperando aprobación", "Tu cuenta «${s.name}» está pendiente. Huella: ${s.fingerprint}")
            is CloudState.Active -> when {
                updating != null -> show("Actualizando el llavero a $updating", "Deja el llavero cerca y la app abierta.")
                cloud.inbox.value > 0 -> show(
                    "🎁 ${giftsText(cloud.inbox.value)} de ${(s.couple as? CoupleState.Linked)?.partnerName ?: "tu pareja"}",
                    "Conecta el llavero para verlo en su pantalla.",
                )
                s.couple is CoupleState.Linked -> show(
                    "Tú y ${(s.couple as CoupleState.Linked).partnerName}",
                    upd.firmwareVersion?.let { "Firmware $it listo: se instala solo al conectar el llavero." } ?: "",
                    "Enviar un regalo",
                ) { GiftSheet(host, ui).show() }
                s.couple is CoupleState.Linking -> show("Enlazando con ${(s.couple as CoupleState.Linking).partnerName}", "Falta que abra la app para confirmar.")
                s.couple is CoupleState.Tampered -> show("El enlace no era seguro", "Las claves no coincidían y se ha deshecho. Enviaos un enlace nuevo.",
                    "Invitar a mi pareja") { host.shareInvite() }
                s.couple is CoupleState.InviteSent -> show("Invitación enviada", "Cuando tu pareja abra el enlace con Ojos quedaréis enlazados.",
                    "Compartir otra vez") { host.shareInvite() }
                else -> show("Enlázate con tu pareja", "Mándale un enlace por WhatsApp o donde quieras. Solo hay que hacerlo una vez.",
                    "Invitar a mi pareja") { host.shareInvite() }
            }
        }
    }

    private fun giftsText(n: Int) = if (n == 1) "Tienes un regalo" else "Tienes $n regalos"
}

/** Settings → Account and couple. */
class CloudSection(private val host: MainActivity, private val ui: Ui, private val row: (String, String, Int, () -> Unit) -> View) {
    private val p = ui.p
    private val cloud get() = host.container.cloud
    private val card = ui.card()
    val view: View = ui.column(14).apply {
        addView(ui.label("Cuenta y pareja"))
        addView(card, ui.matchWrap())
    }

    fun bind() {
        host.screenScope.launch { cloud.state.collect { render(it) } }
    }

    private fun divider() = View(host).apply { setBackgroundColor(p.line) }
    private fun add(v: View) {
        if (card.childCount > 0) card.addView(divider(), LinearLayout.LayoutParams(-1, 1).apply { topMargin = ui.dp(16); bottomMargin = ui.dp(16) })
        card.addView(v, ui.matchWrap())
    }
    private fun info(title: String, text: String) = ui.column(2).apply {
        addView(ui.text(title, 16f, p.text, bold = true))
        addView(ui.text(text, 14f, p.muted))
    }

    private fun render(s: CloudState) {
        card.removeAllViews()
        when (s) {
            CloudState.Off -> add(info("Sin conexión con ${io.github.mariogarcia79.oledlink.di.AppContainer.CLOUD_HOST}",
                "La app funciona igual, sin regalos ni actualizaciones automáticas. Se vuelve a intentar sola."))
            CloudState.Disabled -> add(info("Cuenta desactivada", "Habla con el administrador de Ojos."))
            CloudState.NeedsName -> add(row("Ponerme un nombre", "Sin usuario ni contraseña: tu cuenta son unas claves que no salen de este móvil", p.text) { host.askName() })
            is CloudState.Pending -> {
                add(info(s.name, "Pendiente de aprobación"))
                add(info("Huella de tu clave", s.fingerprint))
            }
            is CloudState.Active -> {
                add(info(s.name, "Huella ${s.fingerprint}"))
                when (val c = s.couple) {
                    is CoupleState.Linked -> {
                        add(info("Pareja: ${c.partnerName}", "Código de seguridad ${c.code}: si en su móvil sale el mismo, nadie se ha metido en medio."))
                        add(row("Deshacer la pareja", "Tendréis que enviaros un enlace nuevo", p.danger) { host.confirmUnlinkCouple() })
                    }
                    is CoupleState.Linking -> add(info("Enlazando con ${c.partnerName}", "Falta que abra Ojos para confirmar"))
                    else -> {
                        add(row("Invitar a mi pareja", "Le mandas un enlace; solo hace falta una vez", p.text) { host.shareInvite() })
                        add(row("Pegar un enlace", "Si te han enviado una invitación y no se abrió sola", p.text) { host.pasteLink() })
                    }
                }
                add(row("Borrar mi cuenta", "Se borra del servidor; la pareja también se deshace", p.danger) { host.confirmDeleteAccount() })
            }
        }
    }
}

/** Choose what to give. */
class GiftSheet(host: MainActivity, ui: Ui) : Sheet(host, ui) {
    init {
        body.addView(ui.text("Enviar un regalo", 20f, p.text, bold = true))
        body.addView(ui.text("Llega cifrado: solo vuestros móviles pueden verlo. Se verá en su llavero con una animación.", 14f, p.muted))
        body.addView(ui.button("Imagen o GIF") { dismiss(); host.pickGift() }, ui.matchWrap())
        body.addView(ui.button("Texto", filled = false) { dismiss(); TextEditorSheet(host, ui, gift = true).show() }, ui.matchWrap())
    }
}

/**
 * Text editor, for your own keychain or as a gift: three sizes, bold, italic and underline.
 * Still if it fits on the screen; otherwise it scrolls.
 */
class TextEditorSheet(host: MainActivity, ui: Ui, private val gift: Boolean) : Sheet(host, ui) {
    private val preview = MemeView(host, p.screen, p.screenOn, ui.dpf(16f))
    private val info = ui.text("", 13f, p.muted)
    private val input = EditText(host).apply {
        hint = "Escribe tu mensaje"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        setTextColor(p.text)
        setHintTextColor(p.muted)
        maxLines = 4
        filters = arrayOf(android.text.InputFilter.LengthFilter(200))
    }
    private var options = TextOptions()
    private var content: DisplayContent? = null
    private var job: Job? = null
    private val send = ui.button(if (gift) "Enviar a tu pareja" else "Subir al llavero") { send() }
    private val bold = toggle("N", true) { options = options.copy(style = options.style.copy(bold = it)) }
    private val italic = toggle("C", false) { options = options.copy(style = options.style.copy(italic = it)) }
    private val underline = toggle("S", false) { options = options.copy(style = options.style.copy(underline = it)) }

    init {
        body.addView(ui.text(if (gift) "Mensaje para tu pareja" else "Texto", 20f, p.text, bold = true))
        body.addView(preview, ui.matchWrap())
        body.addView(info)
        body.addView(input, ui.matchWrap())
        body.addView(ui.label("Tamaño"))
        val size = Segmented(ui, listOf("Pequeño", "Mediano", "Grande")) { i -> options = options.copy(size = TextSize.entries[i]); recompose() }
        size.set(1)
        body.addView(size.view, ui.matchWrap())
        body.addView(ui.row(10).apply {
            addView(bold, LinearLayout.LayoutParams(0, ui.dp(46), 1f))
            addView(italic, LinearLayout.LayoutParams(0, ui.dp(46), 1f))
            addView(underline, LinearLayout.LayoutParams(0, ui.dp(46), 1f))
        }, ui.matchWrap())
        body.addView(ui.row().apply {
            addView(ui.text("Invertir colores", 15f, p.text))
            addView(ui.hspace())
            addView(ui.switch { on -> options = options.copy(invert = on); recompose() })
        }, ui.matchWrap())
        body.addView(send, ui.matchWrap())
        send.isEnabled = false
        send.alpha = 0.5f
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = recompose()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })
    }

    /** B / I / U button: N (negrita), C (cursiva), S (subrayado). */
    private fun toggle(label: String, initial: Boolean, onChange: (Boolean) -> Unit): android.widget.TextView {
        var on = initial
        val t = ui.text(label, 17f, p.text, bold = label == "N")
        t.gravity = Gravity.CENTER
        if (label == "C") t.setTypeface(t.typeface, android.graphics.Typeface.ITALIC)
        if (label == "S") t.paintFlags = t.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
        fun paint() { t.background = ui.rounded(if (on) p.accent else p.surface2, 14f); t.setTextColor(if (on) p.onAccent else p.text) }
        paint()
        t.setOnClickListener { on = !on; paint(); onChange(on); recompose() }
        return t
    }

    private fun recompose() {
        job?.cancel()
        val text = input.text.toString().trim()
        job = host.screenScope.launch {
            delay(200)
            if (text.isEmpty()) { send.isEnabled = false; send.alpha = 0.5f; info.text = ""; return@launch }
            // Your own keychain with an old firmware only knows one moving line; the partner's updates on its own
            val ready = host.container.keychain.link.value as? io.github.mariogarcia79.oledlink.domain.model.LinkState.Ready
            val vertical = gift || (ready?.snapshot?.identity?.protocolVersion ?: 3) >= 3
            val c = try {
                host.container.memes.composeText(text, options, vertical)
            } catch (e: IllegalArgumentException) {
                content = null
                send.isEnabled = false
                send.alpha = 0.5f
                info.text = e.message ?: "No se puede preparar el texto"
                return@launch
            }
            content = c
            preview.setContent(c)
            info.text = when (c.kind) {
                io.github.mariogarcia79.oledlink.domain.model.ItemKind.VSCROLL -> "No cabe entero: irá subiendo poco a poco"
                io.github.mariogarcia79.oledlink.domain.model.ItemKind.SCROLL -> "No cabe quieto: se desplazará"
                else -> "Cabe en la pantalla"
            }
            send.isEnabled = true
            send.alpha = 1f
        }
    }

    private fun send() {
        val c = content ?: return
        dismiss()
        if (gift) {
            host.sendGift(c)
            return
        }
        val service = host.container.keychain
        if (service.link.value !is io.github.mariogarcia79.oledlink.domain.model.LinkState.Ready) {
            host.toast("Conecta el llavero para subirlo")
            return
        }
        host.container.scope.launch {
            try {
                service.uploadMeme(c)
                host.toast("Ya está en la pantalla del llavero")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                host.toast(host.uploadFailed(e))
            }
        }
    }
}

/** Dialog with a text field (name, pasted link). */
fun MainActivity.prompt(title: String, message: String, hint: String, initial: String, ok: String, onOk: (String) -> Unit) {
    val ui = Ui(this, io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Palette(isDarkNow(), container.prefs.accent))
    val input = EditText(this).apply {
        this.hint = hint
        setText(initial)
        setSingleLine()
        setTextColor(ui.p.text)
        setHintTextColor(ui.p.muted)
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ui.dp(22), ui.dp(4), ui.dp(22), 0)
        gravity = Gravity.CENTER_VERTICAL
        addView(input, LinearLayout.LayoutParams(-1, -2))
    }
    android.app.AlertDialog.Builder(this, dialogThemeId())
        .setTitle(title)
        .setMessage(message)
        .setView(box)
        .setNegativeButton("Ahora no", null)
        .setPositiveButton(ok) { _, _ -> onOk(input.text.toString()) }
        .show()
}
