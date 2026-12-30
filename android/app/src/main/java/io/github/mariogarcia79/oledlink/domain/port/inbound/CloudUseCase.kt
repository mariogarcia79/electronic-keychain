package io.github.mariogarcia79.oledlink.domain.port.inbound

import io.github.mariogarcia79.oledlink.domain.cloud.CachedFirmware
import io.github.mariogarcia79.oledlink.domain.cloud.CloudState
import io.github.mariogarcia79.oledlink.domain.cloud.PendingUpdates
import io.github.mariogarcia79.oledlink.domain.model.DisplayContent
import io.github.mariogarcia79.oledlink.domain.port.outbound.KeychainGifts
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** Account, couple, gifts and updates through the server (optional). */
interface CloudUseCase {
    val state: StateFlow<CloudState>
    /** Downloaded gifts waiting for the keychain. */
    val inbox: StateFlow<Int>
    val updates: StateFlow<PendingUpdates>

    /** Checks the server, account, couple, notices and releases. Never throws. */
    suspend fun refresh(): CloudState
    suspend fun register(name: String)
    /** Creates an invite and returns the link to share. */
    suspend fun inviteLink(): String
    suspend fun acceptLink(text: String)
    suspend fun sendGift(content: DisplayContent)
    suspend fun unlink()
    suspend fun deleteAccount()

    /** Hands the stored gifts to the keychain. Returns how many were delivered. */
    suspend fun deliverGifts(keychain: KeychainGifts): Int
    /** Downloaded and verified firmware newer than [currentVersion], or null. */
    fun firmwareFor(currentVersion: String): CachedFirmware?
    fun firmwareInstalled()
    /** Downloaded and verified APK newer than the installed app, or null. */
    fun apkToInstall(): File?
}
