package io.github.mariogarcia79.oledlink.adapter.inbound.ui

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.MemeView
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Segmented
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Ui
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.DisplayItem
import io.github.mariogarcia79.oledlink.domain.model.FitMode
import io.github.mariogarcia79.oledlink.domain.model.Background
import io.github.mariogarcia79.oledlink.domain.model.ImageStyle
import io.github.mariogarcia79.oledlink.domain.model.ImageOptions
import io.github.mariogarcia79.oledlink.domain.model.LinkState
import io.github.mariogarcia79.oledlink.domain.model.MediaSource
import io.github.mariogarcia79.oledlink.domain.model.Show
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Bottom sheet in the app's style. */
open class Sheet(protected val host: MainActivity, protected val ui: Ui) {
    protected val p = ui.p
    protected val dialog = Dialog(host)
    protected val body = ui.column(16).apply {
        background = ui.rounded(p.surface, 28f)
        setPadding(ui.dp(22), ui.dp(14), ui.dp(22), ui.dp(28))
        addView(View(host).apply { background = ui.rounded(p.line, 3f) }, LinearLayout.LayoutParams(ui.dp(40), ui.dp(5)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        })
    }

    fun show() {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(body)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.4f)
            attributes = attributes.apply { y = ui.dp(8) }
            decorView.setPadding(ui.dp(8), 0, ui.dp(8), 0)
        }
        dialog.show()
    }

    fun dismiss() = dialog.dismiss()
}

/** Image editor: preview exactly as it will look, style, background, fit, invert and upload or send. */
class ComposeSheet(host: MainActivity, ui: Ui, private val source: MediaSource, private val gift: Boolean = false) : Sheet(host, ui) {
    private val preview = MemeView(host, p.screen, p.screenOn, ui.dpf(16f))
    private val info = ui.text("Leyendo…", 13f, p.muted)
    private var media: SourceMedia? = null
    private var content: DisplayContent? = null
    private var options = ImageOptions(fit = FitMode.FILL)
    private val send = ui.button(if (gift) "Enviar a tu pareja" else "Subir al llavero") { if (gift) sendGift() else upload() }

    init {
        body.addView(ui.text(if (gift) "Regalo" else "Nuevo meme", 20f, p.text, bold = true))
        body.addView(preview, ui.matchWrap())
        body.addView(info)
        // Simple editor: style, background (removed by contours), fill, framing and invert
        body.addView(ui.label("Estilo"))
        val style = Segmented(ui, listOf("Foto", "Trama", "Contraste", "Dibujo")) { i ->
            options = options.copy(style = ImageStyle.entries[i]); recompose()
        }
        style.set(0)
        body.addView(style.view, ui.matchWrap())
        body.addView(ui.label("Fondo"))
        val fillRow = ui.row().apply {
            addView(ui.text("Rellenar figuras", 15f, p.text))
            addView(ui.hspace())
            addView(ui.switch { on -> options = options.copy(fillObjects = on); recompose() })
            visibility = View.GONE
        }
        val background = Segmented(ui, listOf("Original", "Oscuro", "Claro")) { i ->
            options = options.copy(background = Background.entries[i])
            fillRow.visibility = if (i == 0) View.GONE else View.VISIBLE
            recompose()
        }
        background.set(0)
        body.addView(background.view, ui.matchWrap())
        body.addView(fillRow, ui.matchWrap())
        body.addView(ui.label("Encuadre"))
        val fit = Segmented(ui, listOf("Rellenar", "Ajustar")) { i -> options = options.copy(fit = if (i == 0) FitMode.FILL else FitMode.FIT); recompose() }
        fit.set(0)
        body.addView(fit.view, ui.matchWrap())
        body.addView(ui.row().apply {
            addView(ui.text("Invertir colores", 15f, p.text))
            addView(ui.hspace())
            addView(ui.switch { on -> options = options.copy(invert = on); recompose() })
        }, ui.matchWrap())
        body.addView(send, ui.matchWrap())
        send.isEnabled = false
        send.alpha = 0.5f
        host.screenScope.launch {
            try {
                media = host.container.memes.loadMedia(source)
                recompose()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                info.text = host.describe(e)
            }
        }
    }

    private fun recompose() {
        val m = media ?: return
        host.screenScope.launch {
            val name = source.displayName.substringBeforeLast('.').take(24).ifBlank { "meme" }
            val c = withContext(Dispatchers.Default) { host.container.memes.compose(m, name, options) }
            content = c
            preview.setContent(c)
            val kb = (c.sizeBytes + 1023) / 1024
            info.text = if (c.frames.size > 1) "${c.frames.size} fotogramas · $kb KB" else "Imagen · $kb KB"
            send.isEnabled = true
            send.alpha = 1f
        }
    }

    private fun sendGift() {
        val c = content ?: return
        dismiss()
        host.sendGift(c)
    }

    private fun upload() {
        val c = content ?: return
        val service = host.container.keychain
        if (service.link.value !is LinkState.Ready) {
            host.toast("Conecta el llavero para subirlo")
            return
        }
        dismiss()
        // In the app scope: the upload goes on even if the screen changes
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

/** Options of a stored meme. */
class MemeSheet(host: MainActivity, ui: Ui, private val item: DisplayItem) : Sheet(host, ui) {
    init {
        val service = host.container.keychain
        val preview = MemeView(host, p.screen, p.screenOn, ui.dpf(16f))
        body.addView(ui.text(io.github.mariogarcia79.oledlink.domain.model.TextItems.label(item.name), 20f, p.text, bold = true))
        body.addView(preview, ui.matchWrap())
        host.screenScope.launch { try { preview.setBitmap(service.thumbnail(item)) } catch (_: Exception) {} }
        body.addView(ui.button("Mostrar en el llavero") {
            dismiss()
            val s = (service.link.value as? LinkState.Ready)?.snapshot?.settings ?: return@button
            host.screenScope.launch {
                try {
                    service.saveSettings(s.copy(show = Show.MEME, memeId = item.id))
                } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                    host.toast(host.describe(e))
                }
            }
        }, ui.matchWrap())
        body.addView(ui.button("Borrar", filled = false, color = p.danger) {
            dismiss()
            host.screenScope.launch {
                try {
                    service.deleteMeme(item.id)
                } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                    host.toast(host.describe(e))
                }
            }
        }, ui.matchWrap())
    }
}
