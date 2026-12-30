package io.github.mariogarcia79.oledlink.adapter.inbound.ui

import io.github.mariogarcia79.oledlink.domain.cloud.JsonException
import io.github.mariogarcia79.oledlink.domain.cloud.GiftException
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.Toast
import io.github.mariogarcia79.oledlink.OledLinkApp
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Palette
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Ui
import io.github.mariogarcia79.oledlink.adapter.inbound.background.CloudJobService
import io.github.mariogarcia79.oledlink.application.FirmwareFiles
import io.github.mariogarcia79.oledlink.domain.cloud.CloudException
import io.github.mariogarcia79.oledlink.domain.cloud.CloudState
import io.github.mariogarcia79.oledlink.domain.cloud.CloudUnavailableException
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.di.AppContainer
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import io.github.mariogarcia79.oledlink.domain.model.DisplayItem
import io.github.mariogarcia79.oledlink.domain.model.LinkState
import io.github.mariogarcia79.oledlink.domain.model.MediaException
import io.github.mariogarcia79.oledlink.domain.model.MediaSource
import io.github.mariogarcia79.oledlink.domain.model.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Single activity: switches between pairing, home and settings. */
class MainActivity : Activity() {
    val container: AppContainer get() = (application as OledLinkApp).container
    /** Coroutines of the visible screen; cancelled when the screen changes. */
    var screenScope = CoroutineScope(SupervisorJob() + UiDispatcher)
        private set

    private lateinit var root: FrameLayout
    private lateinit var ui: Ui
    private var screen = Screen.HOME
    private var pairScreen: PairScreen? = null

    private enum class Screen { PAIR, HOME, SETTINGS }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(root)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        screen = if (savedInstanceState?.getString("screen") == Screen.SETTINGS.name) Screen.SETTINGS else Screen.HOME
        applyTheme()
        ensureBluetoothPermissions()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        }
        CloudJobService.schedule(this)
        pendingLink = intent?.data?.toString()
        (application as OledLinkApp).takeLastCrash()?.let { showLastCrash(it) }
    }

    private fun showLastCrash(report: String) {
        AlertDialog.Builder(this, dialogTheme())
            .setTitle("La app se cerró por un fallo")
            .setMessage("Copia el error y envíaselo a quien te pasó la app.\n\n" + report.take(1500))
            .setNegativeButton("Cerrar", null)
            .setPositiveButton("Copiar el error") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Fallo de Ojos", report))
                toast("Copiado")
            }
            .show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.data?.toString()?.let { pendingLink = it; refreshCloud() }
    }

    override fun onResume() {
        super.onResume()
        refreshCloud()
    }

    // ------------------------------------------------------------------ nube (opcional)

    /** Pairing link received (App Link or ojos://) waiting for the account to be ready. */
    private var pendingLink: String? = null
    private var askedName = false

    private fun refreshCloud() {
        container.scope.launch {
            try {
                refreshCloudNow()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // The cloud is optional: a failure here must not close the app
                android.util.Log.w("Ojos", "Server poll failed", e)
            }
        }
    }

    private suspend fun refreshCloudNow() {
        run {
            val state = withContext(Dispatchers.IO) { container.cloud.refresh() }
            if (isDestroyed) return
            if (state == CloudState.NeedsName && (!askedName || pendingLink != null)) {
                askedName = true
                askName()
                return
            }
            pendingLink?.let { link ->
                if (state is CloudState.Active) {
                    pendingLink = null
                    confirmAcceptLink(link)
                } else if (state is CloudState.Pending) {
                    toast("Tu cuenta aún no está aprobada: abre el enlace cuando lo esté")
                    pendingLink = null
                }
            }
            installUpdateIfAny()
        }
    }

    fun askName() {
        prompt("¿Cómo te llamas?", "Tu pareja te verá con este nombre. Sin usuario ni contraseña: tu cuenta son unas claves " +
            "que se crean en este móvil y no salen de él.", "Tu nombre", container.cloud.state.value.let { "" }, "Continuar") { name ->
            container.scope.launch {
                try {
                    withContext(Dispatchers.IO) { container.cloud.register(name) }
                    toast("Cuenta creada. El administrador tiene que aprobarla")
                    refreshCloud()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    toast(describe(e))
                }
            }
        }
    }

    fun shareInvite() {
        container.scope.launch {
            try {
                val link = withContext(Dispatchers.IO) { container.cloud.inviteLink() }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, "Enlaza tu llavero con el mío en Ojos: $link")
                }
                startActivity(Intent.createChooser(send, "Enviar la invitación"))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(describe(e))
            }
        }
    }

    fun pasteLink() {
        val clip = (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
        prompt("Pegar el enlace", "Pega aquí el enlace que te ha enviado tu pareja.", "https://cdn.stealthdebug.org/link/…",
            if (text.contains("/link/")) text else "", "Enlazar") { acceptLink(it) }
    }

    private fun confirmAcceptLink(link: String) {
        AlertDialog.Builder(this, dialogTheme())
            .setTitle("Enlazar con tu pareja")
            .setMessage("¿Quieres enlazarte con la persona que te ha enviado este enlace? Podréis enviaros regalos a los llaveros.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Enlazar") { _, _ -> acceptLink(link) }
            .show()
    }

    private fun acceptLink(text: String) {
        container.scope.launch {
            try {
                withContext(Dispatchers.IO) { container.cloud.acceptLink(text) }
                toast("¡Enlazados! Cuando tu pareja abra la app quedará confirmado")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(describe(e))
            }
        }
    }

    fun confirmUnlinkCouple() {
        AlertDialog.Builder(this, dialogTheme())
            .setTitle("Deshacer la pareja")
            .setMessage("Dejaréis de poder enviaros regalos y los que estén esperando se perderán.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Deshacer") { _, _ -> cloudAction("Pareja deshecha") { container.cloud.unlink() } }
            .show()
    }

    fun confirmDeleteAccount() {
        AlertDialog.Builder(this, dialogTheme())
            .setTitle("Borrar mi cuenta")
            .setMessage("Se borra tu cuenta del servidor y se deshace la pareja. El llavero y sus memes no cambian.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Borrar") { _, _ -> cloudAction("Cuenta borrada") { container.cloud.deleteAccount() } }
            .show()
    }

    private fun cloudAction(done: String, block: suspend () -> Unit) {
        container.scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                toast(done)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(describe(e))
            }
        }
    }

    fun pickGift() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_GIFT)
    }

    fun sendGift(content: DisplayContent) {
        cloudAction("Regalo enviado. Lo verá cuando conecte su llavero") { container.cloud.sendGift(content) }
    }

    /** As soon as the app is opened with a new downloaded and verified version, it is installed. */
    private suspend fun installUpdateIfAny() {
        val apk = withContext(Dispatchers.IO) { container.cloud.apkToInstall() } ?: return
        if (!container.installer.canInstall()) {
            AlertDialog.Builder(this, dialogTheme())
                .setTitle("Actualización de Ojos")
                .setMessage("Hay una versión nueva. Para instalarla, permite a Ojos instalar aplicaciones (solo hace falta una vez).")
                .setNegativeButton("Ahora no", null)
                .setPositiveButton("Permitir") { _, _ ->
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
                .show()
            return
        }
        try {
            withContext(Dispatchers.IO) { container.installer.install(apk) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            toast("No se ha podido instalar la actualización")
        }
    }

    fun isDarkNow(): Boolean = isDark()
    fun dialogThemeId(): Int = dialogTheme()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("screen", screen.name)
    }

    override fun onStart() {
        super.onStart()
        container.refreshUsb()
        container.keychain.start()
    }

    override fun onStop() {
        container.keychain.stop()
        super.onStop()
    }

    override fun onDestroy() {
        screenScope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ tema

    private fun isDark(): Boolean = when (container.prefs.theme) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun applyTheme() {
        val palette = Palette(isDark(), container.prefs.accent)
        ui = Ui(this, palette)
        root.setBackgroundColor(palette.bg)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        var flags = window.decorView.systemUiVisibility
        @Suppress("DEPRECATION")
        flags = if (palette.dark) flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        else flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = flags
        show(screen)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (container.prefs.theme == ThemeMode.SYSTEM) applyTheme()
    }

    fun setTheme(mode: ThemeMode) {
        if (container.prefs.theme == mode) return
        container.prefs.theme = mode
        applyTheme()
    }

    fun setAccent(color: Int) {
        container.prefs.accent = color
        applyTheme()
    }

    // ------------------------------------------------------------------ navigation

    private fun show(target: Screen) {
        screenScope.cancel()
        screenScope = CoroutineScope(SupervisorJob() + UiDispatcher)
        pairScreen?.unbind()
        pairScreen = null
        val wantPair = target == Screen.HOME && container.keychain.owned == null &&
            container.keychain.link.value !is LinkState.Ready
        screen = if (wantPair) Screen.PAIR else target
        val v = when (screen) {
            Screen.PAIR -> PairScreen(this, ui).also { pairScreen = it; it.bind() }.view
            Screen.HOME -> HomeScreen(this, ui).also { it.bind() }.view
            Screen.SETTINGS -> SettingsScreen(this, ui).also { it.bind() }.view
        }
        root.removeAllViews()
        root.addView(v, FrameLayout.LayoutParams(-1, -1))
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(180).start()
        if (screen == Screen.HOME) {
            // If unbonded from elsewhere, go back to the pairing screen
            screenScope.launch {
                container.keychain.link.collect { if (it == LinkState.NotPaired && container.keychain.owned == null) show(Screen.HOME) }
            }
        }
    }

    fun showHome() = show(Screen.HOME)
    fun openSettings() = show(Screen.SETTINGS)

    @Deprecated("Se mantiene por compatibilidad con Android 12 o anterior")
    override fun onBackPressed() {
        if (screen == Screen.SETTINGS) show(Screen.HOME) else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // ------------------------------------------------------------------ permissions and Bluetooth

    fun ensureBluetoothPermissions() {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQ_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS && screen == Screen.PAIR) show(Screen.PAIR)
    }

    fun enableBluetooth() {
        ensureBluetoothPermissions()
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT)
        } catch (_: Exception) {
            toast("Enciende el Bluetooth en los ajustes del móvil")
        }
    }

    // ------------------------------------------------------------------ archivos

    fun pickMeme() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_MEME)
    }

    fun pickFirmware() {
        val ready = container.keychain.link.value as? LinkState.Ready
        if (ready == null) {
            toast("Conecta el llavero primero")
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_FIRMWARE)
    }

    @Deprecated("API clásica; la app no usa AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_MEME -> ComposeSheet(this, ui, MediaSource(uri.toString(), displayName(uri))).show()
            REQ_GIFT -> ComposeSheet(this, ui, MediaSource(uri.toString(), displayName(uri)), gift = true).show()
            REQ_FIRMWARE -> startFirmwareUpdate(uri)
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return uri.lastPathSegment ?: "meme"
    }

    private fun startFirmwareUpdate(uri: Uri) {
        val name = displayName(uri)
        screenScope.launch {
            val pkg = try {
                withContext(Dispatchers.IO) {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                    FirmwareFiles.parse(name, bytes)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                toast(describe(e))
                return@launch
            }
            AlertDialog.Builder(this@MainActivity, dialogTheme())
                .setTitle("Actualizar el llavero")
                .setMessage("Se enviará $name (${pkg.application.size / 1024} KB) por Bluetooth. Tarda un par de minutos: " +
                    "deja el llavero cerca y la app abierta. Los memes y los ajustes se conservan.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Actualizar") { _, _ ->
                    show(Screen.HOME)
                    container.scope.launch {
                        try {
                            container.keychain.updateFirmware(pkg)
                            toast("Firmware actualizado")
                        } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                            toast("No se ha podido actualizar: ${describe(e)}")
                        }
                    }
                }
                .show()
        }
    }

    // ------------------------------------------------------------------ dialogs

    fun openMeme(item: DisplayItem) = MemeSheet(this, ui, item).show()

    fun confirmUnpair() {
        AlertDialog.Builder(this, dialogTheme())
            .setTitle("Desvincular")
            .setMessage("El llavero olvidará este móvil y tendrás que vincularlo otra vez con el PIN.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Desvincular") { _, _ ->
                container.scope.launch {
                    try {
                        container.keychain.unpair()
                        show(Screen.HOME)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                        toast(describe(e))
                    }
                }
            }
            .show()
    }

    private fun dialogTheme(): Int =
        if (ui.p.dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert

    fun repairBluetooth() {
        val ready = container.keychain.link.value as? LinkState.Ready
        if (ready == null || ready.snapshot.kind != io.github.mariogarcia79.oledlink.domain.model.LinkKind.USB) {
            toast("Enchufa el llavero a este móvil por USB y vuelve a probar")
            return
        }
        ensureBluetoothPermissions()
        AlertDialog.Builder(this, dialogTheme())
            .setTitle("Volver a vincular")
            .setMessage("El llavero olvidará su vínculo Bluetooth y lo creará de nuevo con este móvil. " +
                "Deja el USB puesto y escribe el PIN que salga en su pantalla.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Vincular") { _, _ ->
                toast("Escribe el PIN que sale en el llavero")
                container.scope.launch {
                    try {
                        container.keychain.repairBluetooth()
                        toast("Vinculado de nuevo. Ya puedes desenchufarlo")
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        toast("No se ha podido vincular: ${describe(e)}")
                    }
                }
            }
            .show()
    }

    fun toast(text: String) {
        if (isDestroyed) return
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    /** After a failed upload: a cut connection never leaves anything half-saved on the keychain. */
    fun uploadFailed(e: Throwable): String =
        if (e is DeviceException && e.error.breaksConnection) {
            "Se cortó la conexión. El llavero no ha guardado nada a medias: vuelve a intentarlo."
        } else {
            "No se ha podido subir: ${describe(e)}"
        }

    fun describe(e: Throwable): String = when (e) {
        is DeviceException -> when (e.error) {
            DeviceError.NOT_CONNECTED -> e.message?.takeIf { it != e.error.name } ?: "El llavero no está conectado"
            DeviceError.BLUETOOTH_OFF -> "El Bluetooth está apagado"
            DeviceError.BLUETOOTH_UNAVAILABLE -> "Este móvil no tiene Bluetooth"
            DeviceError.NO_PERMISSION -> "Falta el permiso de Bluetooth"
            DeviceError.PAIRING_FAILED -> e.message?.takeIf { it != e.error.name } ?: "No se ha podido vincular. Revisa el PIN."
            DeviceError.TIMEOUT -> e.message?.takeIf { it != e.error.name } ?: "El llavero no contesta"
            DeviceError.NO_SPACE -> "No queda espacio en el llavero"
            DeviceError.STORAGE -> e.message?.takeIf { it != e.error.name } ?: "Error en la memoria del llavero"
            DeviceError.TOO_MANY_ITEMS -> "Hay demasiados memes"
            DeviceError.INCOMPATIBLE_FIRMWARE -> "Firmware antiguo: actualízalo por USB"
            DeviceError.PERMISSION_DENIED -> "Sin permiso para usar el USB"
            DeviceError.UPDATE_FAILED -> "La actualización se ha cortado. Acerca el móvil al llavero: se reinstalará sola " +
                "(el llavero no arranca un firmware a medias)"
            DeviceError.LOW_BATTERY -> "Batería baja: enchufa el llavero o cárgalo antes de actualizar"
            else -> e.message ?: e.error.name
        }
        is CloudUnavailableException -> "No hay conexión con el servidor de Ojos"
        is CloudException -> when (e.code) {
            "CONFLICT" -> "Ese nombre ya está pendiente de aprobar, o ya tienes pareja"
            "PENDING" -> "Tu cuenta aún no está aprobada"
            "NOT_FOUND" -> "El enlace ha caducado o ya se usó. Pide uno nuevo"
            "QUOTA" -> "Tu pareja tiene demasiados regalos sin ver"
            "TOO_LARGE" -> "El regalo es demasiado grande"
            "RATE_LIMITED" -> "Demasiados intentos: espera un poco"
            "FORBIDDEN" -> "Primero tenéis que estar enlazados"
            else -> "El servidor ha respondido ${e.code}"
        }
        is IllegalStateException -> e.message ?: "No se puede hacer ahora"
        is MediaException -> "No se puede leer la imagen"
        is IllegalArgumentException -> e.message ?: "Archivo no válido"
        // Internal errors carry English messages for developers; the user sees them in Spanish.
        is SecurityException -> "La actualización no tiene una firma válida"
        is GiftException -> "El regalo está dañado o no es para ti"
        is JsonException -> "El servidor ha enviado una respuesta no válida"
        is java.security.GeneralSecurityException -> "Error de cifrado en el móvil"
        else -> "Error inesperado (${e.javaClass.simpleName})"
    }

    private companion object {
        const val REQ_PERMISSIONS = 1
        const val REQ_ENABLE_BT = 2
        const val REQ_MEME = 3
        const val REQ_FIRMWARE = 4
        const val REQ_GIFT = 5
        const val REQ_NOTIFICATIONS = 6
    }
}
