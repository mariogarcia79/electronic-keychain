package io.github.mariogarcia79.oledlink.application

import io.github.mariogarcia79.oledlink.domain.port.outbound.FirmwareRescue
import io.github.mariogarcia79.oledlink.domain.model.Show
import io.github.mariogarcia79.oledlink.domain.model.Apart
import io.github.mariogarcia79.oledlink.domain.model.DeviceError
import io.github.mariogarcia79.oledlink.domain.model.DeviceException
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.DisplayItem
import io.github.mariogarcia79.oledlink.domain.model.FirmwarePackage
import io.github.mariogarcia79.oledlink.domain.model.FoundKeychain
import io.github.mariogarcia79.oledlink.domain.model.ItemKind
import io.github.mariogarcia79.oledlink.domain.model.KeychainSettings
import io.github.mariogarcia79.oledlink.domain.model.KeychainSnapshot
import io.github.mariogarcia79.oledlink.domain.model.KeychainStatus
import io.github.mariogarcia79.oledlink.domain.model.LinkKind
import io.github.mariogarcia79.oledlink.domain.model.LinkState
import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap
import io.github.mariogarcia79.oledlink.domain.model.OwnedKeychain
import io.github.mariogarcia79.oledlink.domain.model.UpdateProgress
import io.github.mariogarcia79.oledlink.domain.model.UpdateStage
import io.github.mariogarcia79.oledlink.domain.port.inbound.KeychainUseCase
import io.github.mariogarcia79.oledlink.domain.port.inbound.PairingUseCase
import io.github.mariogarcia79.oledlink.domain.port.outbound.AppPreferences
import io.github.mariogarcia79.oledlink.domain.port.outbound.BluetoothLinks
import io.github.mariogarcia79.oledlink.domain.port.outbound.FirmwareUpdater
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainGifts
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainLink
import io.github.mariogarcia79.oledlink.domain.port.outbound.UsbLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the connection with your own keychain while the app is visible: over USB when plugged in and otherwise
 * over Bluetooth. Reads its status every few seconds and offers the operations the interface needs.
 */
class KeychainService(
    private val scope: CoroutineScope,
    private val usb: UsbLinks,
    private val bluetooth: BluetoothLinks,
    private val updater: FirmwareUpdater,
    private val prefs: AppPreferences,
    private val rescue: FirmwareRescue,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timing: Timing = Timing(),
) : KeychainUseCase, PairingUseCase, KeychainGifts {

    class Timing(
        val statusEveryMs: Long = 2_500,
        val retryMs: Long = 4_000,
        val idleCheckMs: Long = 500,
        val afterDfuMs: Long = 1_500,
        val afterUpdateMs: Long = 5_000,
        val reconnectMs: Long = 25_000,
        val scanMs: Long = 10_000,
    )

    private val _link = MutableStateFlow<LinkState>(if (prefs.owned == null) LinkState.NotPaired else LinkState.Searching)
    override val link: StateFlow<LinkState> = _link.asStateFlow()
    override val bluetoothOn: StateFlow<Boolean> get() = bluetooth.enabled
    private val _apart = MutableStateFlow(prefs.apart)
    override val apart: StateFlow<Apart> = _apart.asStateFlow()
    private val _upload = MutableStateFlow<Float?>(null)
    override val upload: StateFlow<Float?> = _upload.asStateFlow()
    override val found: StateFlow<List<FoundKeychain>> get() = bluetooth.found
    override val owned: OwnedKeychain? get() = prefs.owned

    private var loop: Job? = null
    @Volatile private var current: KeychainLink? = null
    private val lock = Mutex()
    private val thumbs = HashMap<String, MonoBitmap>()

    @Volatile private var updating = false

    override fun start() {
        if (updating) return     // the update restarts the connection when it finishes
        startLoop()
    }

    private fun startLoop() {
        if (loop?.isActive == true) return
        loop = scope.launch { connectionLoop() }
    }

    override fun stop() {
        if (updating) return
        stopLoop()
    }

    private fun stopLoop() {
        loop?.cancel()
        loop = null
        closeCurrent()
    }

    private suspend fun connectionLoop() {
        while (scope.isActive) {
            val owned = prefs.owned
            val viaUsb = usb.attached.value
            if (!viaUsb && owned == null) { _link.value = LinkState.NotPaired; delay(timing.idleCheckMs); continue }
            if (!viaUsb && !bluetooth.enabled.value) { _link.value = LinkState.BluetoothOff; delay(timing.idleCheckMs); continue }
            // An update was cut half-way: the keychain may be waiting in the loader without a valid firmware
            val pending = rescue.load()
            // (not while updateFirmware is in charge: it handles its own retries)
            if (pending != null && !viaUsb && owned != null && !updating) {
                when (recover(owned.address, pending)) {
                    Recovery.DONE -> continue
                    Recovery.FAILED -> { delay(timing.retryMs); continue }
                    Recovery.NO_LOADER -> Unit      // not in the loader: its firmware may be fine, connect normally
                }
            }
            val kind = if (viaUsb) LinkKind.USB else LinkKind.BLUETOOTH
            if (_link.value !is LinkState.Ready) _link.value = LinkState.Connecting(kind)
            try {
                val l = if (viaUsb) usb.open() else bluetooth.open(owned!!.address)
                current = l
                session(l)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DeviceException) {
                closeCurrent()
                _link.value = if (kind == LinkKind.BLUETOOTH) LinkState.Searching else LinkState.Connecting(kind)
                delay(if (e.error == DeviceError.PERMISSION_DENIED) timing.retryMs * 3 else timing.retryMs)
            } catch (e: Exception) {
                closeCurrent()
                _link.value = LinkState.Searching
                delay(timing.retryMs)
            }
        }
    }

    /** Talks to the keychain until the connection drops or the preferred channel changes. */
    private suspend fun session(l: KeychainLink) {
        val identity = l.hello()
        // It answers with its normal firmware: whatever happened, it is whole, nothing left to recover
        if (rescue.load() != null) rescue.clear()
        var snapshot = KeychainSnapshot(l.kind, identity, l.status(), l.settings(), l.listMemes())
        publish(snapshot)
        l.setFast(false)          // connected and read: a relaxed connection until something has to be sent
        while (scope.isActive) {
            delay(timing.statusEveryMs)
            if (l.kind == LinkKind.BLUETOOTH && usb.attached.value) break        // plugged in: USB is better
            if (l.kind == LinkKind.USB && !usb.attached.value) break
            if (l.kind == LinkKind.BLUETOOTH && !bluetooth.enabled.value) break
            // While an upload or another operation is running, skip this poll: it would only queue up behind it
            if (!lock.tryLock()) continue
            val status = try { l.status() } finally { lock.unlock() }
            val ready = _link.value as? LinkState.Ready ?: break
            snapshot = ready.snapshot.copy(status = status)
            publish(snapshot)
        }
        closeCurrent()
    }

    private fun publish(snapshot: KeychainSnapshot) {
        _link.value = LinkState.Ready(snapshot)
        updateApart(snapshot.status)
    }

    private fun updateApart(status: KeychainStatus) {
        val previous = _apart.value
        val next = when {
            status.together -> Apart(true, null)
            status.secondsApart != null -> Apart(false, clock() - status.secondsApart * 1000)
            // The keychain has restarted and does not know since when: if they were together, count from now
            previous.together -> Apart(false, clock())
            else -> previous
        }
        // Small variations from rounding to seconds are not saved
        val same = next.together == previous.together &&
            (next.sinceEpochMs == previous.sinceEpochMs ||
                (next.sinceEpochMs != null && previous.sinceEpochMs != null && Math.abs(next.sinceEpochMs - previous.sinceEpochMs) < 5_000))
        if (!same) {
            _apart.value = next
            prefs.apart = next
        }
    }

    private fun closeCurrent() {
        val l = current ?: return
        current = null
        try {
            l.close()
        } catch (_: Exception) {
        }
    }

    /** Runs an operation on the current connection; if it breaks the link, the loop reconnects. */
    private suspend fun <T> withLink(block: suspend (KeychainLink) -> T): T = lock.withLock {
        val l = current ?: throw DeviceException(DeviceError.NOT_CONNECTED)
        try {
            block(l)
        } catch (e: DeviceException) {
            if (e.error.breaksConnection) closeCurrent()
            throw e
        }
    }

    private fun updateSnapshot(change: (KeychainSnapshot) -> KeychainSnapshot) {
        val ready = _link.value as? LinkState.Ready ?: return
        _link.value = LinkState.Ready(change(ready.snapshot))
    }

    // ------------------------------------------------------------------ memes

    override suspend fun uploadMeme(content: DisplayContent) {
        val ready = _link.value as? LinkState.Ready
        if (ready != null && ready.snapshot.identity.storageTotalBytes == 0L) {
            throw DeviceException(DeviceError.STORAGE, "La memoria de los memes del llavero no responde")
        }
        _upload.value = 0f
        try {
            withLink { l ->
                l.setFast(true)
                try {
                    val id = l.upload(content) { _upload.value = it }
                    // Read the list and the space first: the keychain may take a moment to answer, and once the
                    // screen starts fading to the new item it should not be interrupted
                    val memes = l.listMemes()
                    val identity = l.hello()
                    // What was just uploaded goes straight onto the screen as a fixed image (the rest of the settings stay)
                    val settings = l.settings().copy(show = Show.MEME, memeId = id).sanitized()
                    l.saveSettings(settings)
                    updateSnapshot { it.copy(memes = memes, identity = identity, settings = settings) }
                } finally {
                    l.setFast(false)
                }
            }
        } finally {
            _upload.value = null
        }
    }

    override suspend fun deleteMeme(itemId: Int) {
        withLink { l ->
            l.delete(itemId)
            val memes = l.listMemes()
            val identity = l.hello()
            updateSnapshot { it.copy(memes = memes, identity = identity) }
        }
    }

    override suspend fun thumbnail(item: DisplayItem): MonoBitmap? {
        // Vertical text: its top rows (the first 1024 bytes). A horizontal line has no thumbnail.
        if (item.kind == ItemKind.SCROLL || item.width != 128) return null
        if (item.kind != ItemKind.VSCROLL && item.height != 64) return null
        val ready = _link.value as? LinkState.Ready ?: return null
        val key = "${ready.snapshot.identity.deviceId}/${item.id}/${item.sizeBytes}"
        synchronized(thumbs) { thumbs[key] }?.let { return it }
        val offset = if (item.kind == ItemKind.ANIMATION) item.frameCount * 2L else 0L
        val bytes = withLink { it.read(item.id, offset, FRAME_BYTES) }
        if (bytes.size < FRAME_BYTES) return null
        val bitmap = MonoBitmap(128, 64, bytes)
        synchronized(thumbs) { thumbs[key] = bitmap }
        return bitmap
    }

    // ------------------------------------------------------------------ settings

    override suspend fun saveSettings(settings: KeychainSettings) {
        val clean = settings.sanitized()
        withLink { it.saveSettings(clean) }
        updateSnapshot { it.copy(settings = clean) }
    }

    override suspend fun testMood(mood: Int) {
        withLink { it.testMood(mood, TEST_SECONDS) }
    }

    override suspend fun wakeKeychain() {
        withLink { l ->
            l.wake()
            val status = l.status()
            updateSnapshot { it.copy(status = status) }
            updateApart(status)
        }
    }

    // ------------------------------------------------------------------ gifts (from the cloud)

    /** Uploads the gift and shows it with its animation. false if it does not fit on the keychain. */
    override suspend fun deliverGift(content: DisplayContent): Boolean {
        val ready = _link.value as? LinkState.Ready ?: throw DeviceException(DeviceError.NOT_CONNECTED)
        if (ready.snapshot.identity.storageTotalBytes == 0L) return false     // the meme memory does not answer
        _upload.value = 0f
        try {
            return withLink { l ->
                l.setFast(true)
                try {
                    val id = try {
                        l.upload(content) { _upload.value = it }
                    } catch (e: DeviceException) {
                        if (e.error == DeviceError.NO_SPACE || e.error == DeviceError.TOO_MANY_ITEMS) return@withLink false
                        throw e
                    }
                    val memes = l.listMemes()
                    val identity = l.hello()
                    l.showGift(id)          // last, so nothing interrupts the animation
                    updateSnapshot { it.copy(memes = memes, identity = identity) }
                    true
                } finally {
                    l.setFast(false)
                }
            }
        } finally {
            _upload.value = null
        }
    }

    override suspend fun unpair() {
        val owned = prefs.owned
        try {
            withLink { it.unpair() }
        } catch (e: DeviceException) {
            // If it is out of reach, it is forgotten on the phone anyway; the keychain accepts a new phone over USB
            if (e.error != DeviceError.NOT_CONNECTED) throw e
        }
        stop()
        owned?.let { bluetooth.forget(it.address) }
        prefs.owned = null
        _link.value = LinkState.NotPaired
        start()
    }

    override suspend fun repairBluetooth() {
        val ready = _link.value as? LinkState.Ready
        if (ready == null || ready.snapshot.kind != LinkKind.USB) {
            throw DeviceException(DeviceError.NOT_CONNECTED, "Enchufa el llavero al móvil por USB")
        }
        val deviceId = ready.snapshot.identity.deviceId
        // 1. The keychain forgets its owner (over USB there is no open Bluetooth link: it does so right away)
        withLink { it.unpair() }
        // 2. Its Bluetooth address: the saved one or, otherwise, found by scanning for its ID
        val known = prefs.owned?.takeIf { it.deviceId == deviceId }
        val found = findById(deviceId)
        val address = found?.address ?: known?.address
            ?: throw DeviceException(DeviceError.TIMEOUT, "No encuentro el llavero por Bluetooth: muévelo para encenderlo")
        // 3. The phone forgets the old bond and bonds again (the PIN shows on the keychain)
        bluetooth.forget(address)
        delay(1_000)
        bluetooth.pair(address)
        prefs.owned = OwnedKeychain(address, deviceId, found?.name ?: known?.name ?: "Ojos")
    }

    private suspend fun findById(deviceId: Long): FoundKeychain? {
        bluetooth.startScan()
        try {
            return kotlinx.coroutines.withTimeoutOrNull(timing.scanMs) {
                var hit: FoundKeychain? = null
                while (hit == null) {
                    hit = bluetooth.found.value.firstOrNull { it.deviceId == deviceId }
                    if (hit == null) delay(200)
                }
                hit
            }
        } finally {
            bluetooth.stopScan()
        }
    }

    // ------------------------------------------------------------------ Bluetooth update

    override suspend fun updateFirmware(firmware: FirmwarePackage) {
        if (updating) return
        val address = prefs.owned?.address
        updating = true
        try {
            var tries = 0
            while (true) {
                _link.value = LinkState.Updating(UpdateProgress(UpdateStage.PREPARING))
                // Once in the loader the old firmware gets overwritten: keep a copy first, until a new one runs
                // (if the copy cannot be saved, the keychain is not touched at all).
                rescue.save(firmware)
                // The keychain answers and restarts into the loader, which waits for the firmware over Bluetooth.
                // It refuses (LOW_BATTERY) if the battery could die half-way; then nothing has changed.
                try {
                    withLink { it.enterUpdateMode() }
                } catch (e: DeviceException) {
                    if (e.error == DeviceError.LOW_BATTERY || e.error == DeviceError.NOT_CONNECTED) rescue.clear()
                    throw e
                }
                stopLoop()
                delay(timing.afterDfuMs)
                try {
                    updater.update(address, firmware) { _link.value = LinkState.Updating(it) }
                    break
                } catch (e: DeviceException) {
                    // The loader restarted and the old firmware came back: ask for update mode again
                    if (e.error != DeviceError.NOT_IN_UPDATE_MODE || tries++ >= 1) throw e
                    startLoop()
                    if (!awaitReady(timing.reconnectMs)) throw e
                }
            }
            rescue.clear()
            _link.value = LinkState.Updating(UpdateProgress(UpdateStage.DONE, 1f))
            synchronized(thumbs) { thumbs.clear() }
            delay(timing.afterUpdateMs)
        } finally {
            updating = false
            _link.value = if (prefs.owned == null) LinkState.NotPaired else LinkState.Searching
            startLoop()
        }
    }

    private enum class Recovery { DONE, FAILED, NO_LOADER }

    /**
     * Installs again the firmware of an update that was cut. The loader only boots an image whose CRC it has
     * checked, so a half-written firmware never runs: the keychain waits in the loader until this succeeds.
     */
    private suspend fun recover(address: String, firmware: FirmwarePackage): Recovery {
        updating = true          // leaving the app must not cut the recovery
        try {
            _link.value = LinkState.Updating(UpdateProgress(UpdateStage.SEARCHING), recovering = true)
            updater.update(address, firmware) { _link.value = LinkState.Updating(it, recovering = true) }
            rescue.clear()
            synchronized(thumbs) { thumbs.clear() }
            _link.value = LinkState.Updating(UpdateProgress(UpdateStage.DONE, 1f), recovering = true)
            delay(timing.afterUpdateMs)
            _link.value = LinkState.Searching
            return Recovery.DONE
        } catch (e: CancellationException) {
            throw e
        } catch (e: DeviceException) {
            if (e.error == DeviceError.NOT_IN_UPDATE_MODE || e.error == DeviceError.BLUETOOTH_OFF) {
                _link.value = LinkState.Searching
                return Recovery.NO_LOADER
            }
            return Recovery.FAILED
        } catch (e: Exception) {
            return Recovery.FAILED
        } finally {
            updating = false
        }
    }

    private suspend fun awaitReady(timeoutMs: Long): Boolean =
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            while (_link.value !is LinkState.Ready || current == null) delay(100)
            true
        } ?: false

    // ------------------------------------------------------------------ pairing

    override fun startSearch() = bluetooth.startScan()

    override fun stopSearch() = bluetooth.stopScan()

    override suspend fun pair(keychain: FoundKeychain) {
        stop()
        bluetooth.stopScan()
        try {
            bluetooth.pair(keychain.address)
            val l = try {
                bluetooth.open(keychain.address)
            } catch (e: DeviceException) {
                // The keychain already had an owner: it accepts radio pairing but then deletes it and disconnects
                bluetooth.forget(keychain.address)
                throw DeviceException(DeviceError.PAIRING_FAILED, "Este llavero ya tiene dueño", e)
            }
            try {
                val identity = l.hello()
                prefs.owned = OwnedKeychain(keychain.address, identity.deviceId, keychain.name)
            } finally {
                l.close()
            }
        } finally {
            start()
        }
    }

    companion object {
        const val FRAME_BYTES = 1024
        const val TEST_SECONDS = 6
    }
}
