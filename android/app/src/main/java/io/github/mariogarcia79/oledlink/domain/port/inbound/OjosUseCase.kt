package io.github.mariogarcia79.oledlink.domain.port.inbound

import io.github.mariogarcia79.oledlink.domain.model.Apart
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.DisplayItem
import io.github.mariogarcia79.oledlink.domain.model.FirmwarePackage
import io.github.mariogarcia79.oledlink.domain.model.FoundKeychain
import io.github.mariogarcia79.oledlink.domain.model.ImageOptions
import io.github.mariogarcia79.oledlink.domain.model.KeychainSettings
import io.github.mariogarcia79.oledlink.domain.model.LinkState
import io.github.mariogarcia79.oledlink.domain.model.MediaSource
import io.github.mariogarcia79.oledlink.domain.model.MonoBitmap
import io.github.mariogarcia79.oledlink.domain.model.OwnedKeychain
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import kotlinx.coroutines.flow.StateFlow

/*
 * Inbound ports: the use cases the application offers to the interface.
 */

/** Your own keychain: connection, memes, settings and update. */
interface KeychainUseCase {
    val link: StateFlow<LinkState>
    val bluetoothOn: StateFlow<Boolean>
    val apart: StateFlow<Apart>
    /** Progress of the current upload (0..1) or null. */
    val upload: StateFlow<Float?>
    val owned: OwnedKeychain?

    /** Starts keeping the connection (when the app is visible) and releases it (when it is not). */
    fun start()
    fun stop()

    suspend fun uploadMeme(content: DisplayContent)
    suspend fun deleteMeme(itemId: Int)
    suspend fun thumbnail(item: DisplayItem): MonoBitmap?
    suspend fun saveSettings(settings: KeychainSettings)
    suspend fun testMood(mood: Int)
    /** Wakes the keychain up (turns its screen on). */
    suspend fun wakeKeychain()
    suspend fun updateFirmware(firmware: FirmwarePackage)
    /** The keychain and the phone forget each other. */
    suspend fun unpair()
    /**
     * With the keychain plugged in over USB: deletes the Bluetooth bond on both sides and bonds again (PIN).
     * Useful when the keychain says it already has an owner but this phone lost the bond.
     */
    suspend fun repairBluetooth()
}

/** First set-up: find the keychain and bond it with the PIN on its screen. */
interface PairingUseCase {
    val found: StateFlow<List<FoundKeychain>>
    fun startSearch()
    fun stopSearch()
    suspend fun pair(keychain: FoundKeychain)
}

/** Turns images and GIFs into 128x64 memes. */
interface PrepareMemeUseCase {
    suspend fun loadMedia(source: MediaSource): SourceMedia
    fun compose(media: SourceMedia, name: String, options: ImageOptions): DisplayContent
}
