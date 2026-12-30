package io.github.mariogarcia79.oledlink.application

import io.github.mariogarcia79.oledlink.domain.model.FirmwarePackage
import io.github.mariogarcia79.oledlink.domain.model.LinkState
import io.github.mariogarcia79.oledlink.domain.port.inbound.CloudUseCase
import io.github.mariogarcia79.oledlink.domain.port.inbound.KeychainUseCase
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainGifts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Connects the keychain with the cloud: when the keychain is connected, it hands over the gifts stored on the phone
 * and, if a new downloaded and verified firmware exists, installs it automatically (and then deletes it from the phone).
 */
class CloudSync(
    private val scope: CoroutineScope,
    private val keychain: KeychainUseCase,
    private val gifts: KeychainGifts,
    private val cloud: CloudUseCase,
    private val io: CoroutineDispatcher,
    private val parseFirmware: (String, ByteArray) -> FirmwarePackage = FirmwareFiles::parse,
) {
    private val _autoUpdate = MutableStateFlow<String?>(null)
    /** Version being installed automatically, or null. */
    val autoUpdate: StateFlow<String?> = _autoUpdate.asStateFlow()

    @Volatile private var busy = false
    private val failed = HashSet<String>()

    fun start() {
        scope.launch { keychain.link.collect { if (it is LinkState.Ready) sync() } }
        scope.launch { cloud.inbox.collect { if (it > 0) sync() } }
        scope.launch { cloud.updates.collect { if (it.firmwareVersion != null) sync() } }
    }

    suspend fun sync() {
        if (busy) return
        val ready = keychain.link.value as? LinkState.Ready ?: return
        busy = true
        try {
            if (cloud.inbox.value > 0) {
                try {
                    cloud.deliverGifts(gifts)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // the keychain disconnected: it will be retried on the next connection
                }
            }
            val fw = withContext(io) { cloud.firmwareFor(ready.snapshot.identity.firmwareVersion) } ?: return
            if (fw.manifest.version in failed) return       // once per session: if it fails, by hand from Settings
            _autoUpdate.value = fw.manifest.version
            try {
                keychain.updateFirmware(parseFirmware(fw.manifest.file, fw.data))
                cloud.firmwareInstalled()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += fw.manifest.version
            } finally {
                _autoUpdate.value = null
            }
        } finally {
            busy = false
        }
    }
}
