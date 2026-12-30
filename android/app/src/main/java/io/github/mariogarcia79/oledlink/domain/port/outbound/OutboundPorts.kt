package io.github.mariogarcia79.oledlink.domain.port.outbound

import io.github.mariogarcia79.oledlink.domain.model.Apart
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.model.DisplayItem
import io.github.mariogarcia79.oledlink.domain.model.FirmwarePackage
import io.github.mariogarcia79.oledlink.domain.model.FoundKeychain
import io.github.mariogarcia79.oledlink.domain.model.GrayImage
import io.github.mariogarcia79.oledlink.domain.model.TextStyle
import io.github.mariogarcia79.oledlink.domain.model.KeychainIdentity
import io.github.mariogarcia79.oledlink.domain.model.KeychainSettings
import io.github.mariogarcia79.oledlink.domain.model.KeychainStatus
import io.github.mariogarcia79.oledlink.domain.model.LinkKind
import io.github.mariogarcia79.oledlink.domain.model.MediaSource
import io.github.mariogarcia79.oledlink.domain.model.OwnedKeychain
import io.github.mariogarcia79.oledlink.domain.model.SourceMedia
import io.github.mariogarcia79.oledlink.domain.model.ThemeMode
import io.github.mariogarcia79.oledlink.domain.model.UpdateProgress
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

/*
 * Outbound ports: what the application needs from the outside. The same frame protocol goes over USB or
 * Bluetooth; each channel is an adapter that returns a KeychainLink.
 */

/** Open connection with the keychain. Every operation throws DeviceException if it fails. */
interface KeychainLink : Closeable {
    val kind: LinkKind
    /**
     * Asks for a fast connection (short Bluetooth intervals) while transferring, and a relaxed one otherwise:
     * short intervals keep the radio busy on both sides and cost battery. USB: nothing to do.
     */
    fun setFast(fast: Boolean) {}
    suspend fun hello(): KeychainIdentity
    suspend fun listMemes(): List<DisplayItem>
    /** Sends the meme and returns the id the keychain assigns to it. */
    suspend fun upload(content: DisplayContent, onProgress: (Float) -> Unit = {}): Int
    suspend fun delete(itemId: Int)
    /** Reads stored meme data (without the header). */
    suspend fun read(itemId: Int, offset: Long, length: Int): ByteArray
    suspend fun status(): KeychainStatus
    suspend fun settings(): KeychainSettings
    suspend fun saveSettings(settings: KeychainSettings)
    /** Forces a mood (0 sad, 1 happy, 2 tired, 3 dizzy) for a few seconds to test the animations. */
    suspend fun testMood(mood: Int, seconds: Int)
    /** The keychain forgets this phone. */
    suspend fun unpair()
    /** The keychain restarts into the loader, ready to receive firmware over Bluetooth. */
    suspend fun enterUpdateMode()
    /** Turns the keychain screen on (with the wake-up animation). */
    suspend fun wake()
    /** Gift animation, then shows that meme for a few seconds. */
    suspend fun showGift(itemId: Int)
}

interface UsbLinks {
    val attached: StateFlow<Boolean>
    fun refresh()
    suspend fun open(): KeychainLink
}

interface BluetoothLinks {
    val enabled: StateFlow<Boolean>
    val found: StateFlow<List<FoundKeychain>>
    /** null if usable; otherwise the error (no permission, turned off...). */
    fun readiness(): io.github.mariogarcia79.oledlink.domain.model.DeviceError?
    fun startScan()
    fun stopScan()
    /** Bonds the phone with the keychain: Android asks for the PIN shown on the keychain screen. */
    suspend fun pair(address: String)
    suspend fun open(address: String): KeychainLink
    /** Deletes the bond on the phone side. */
    fun forget(address: String)
}

interface FirmwareUpdater {
    /** Updates a keychain already in update mode. [appAddress] is its normal address. */
    suspend fun update(appAddress: String?, firmware: FirmwarePackage, onProgress: (UpdateProgress) -> Unit)
}

/**
 * Copy of a firmware being installed, kept on the phone until the keychain runs a valid firmware again.
 * The loader overwrites the old firmware while it receives the new one: if the transfer is cut, only this copy
 * can bring the keychain back, so it survives closing the app.
 */
interface FirmwareRescue {
    fun save(firmware: FirmwarePackage)
    fun load(): FirmwarePackage?
    fun clear()
}

interface AppPreferences {
    var owned: OwnedKeychain?
    var theme: ThemeMode
    var accent: Int
    var apart: Apart
}

/** Reads images and GIFs. Throws MediaException if it cannot. */
interface MediaDecoder {
    suspend fun decode(source: MediaSource, maxWorkingSize: Int): SourceMedia
}

/** Turns text into an image with the system fonts. */
interface TextRasterizer {
    /**
     * Text broken into centred lines at the edge of [width] (by words; a word longer than a line is cut).
     * As tall as the lines need, never less than [minHeight] (then centred vertically).
     */
    suspend fun renderWrapped(text: String, width: Int, minHeight: Int, fontSizePx: Int, style: TextStyle): GrayImage
    /** One line of text, as wide as it needs (up to [maxWidth]), centred vertically. */
    suspend fun renderLine(text: String, height: Int, fontSizePx: Int, style: TextStyle, maxWidth: Int): GrayImage
}
