package io.github.mariogarcia79.oledlink.domain.model

import io.github.mariogarcia79.oledlink.domain.eyes.Mood

/** What the keychain shows when it is not celebrating. */
enum class Show(val code: Int) {
    EYES(0), MEME(1), CAROUSEL(2);

    companion object {
        fun fromCode(code: Int): Show = entries.firstOrNull { it.code == code } ?: EYES
    }
}

/** Settings stored on the keychain (the firmware's KConfig). */
data class KeychainSettings(
    val show: Show = Show.EYES,
    val memeId: Int = 0,
    val intervalSeconds: Int = 8,
    /** OLED brightness, 0..255. */
    val brightness: Int = 0x7F,
    /** Shake sensitivity to turn the screen on, 1 (low) .. 10 (high). */
    val motion: Int = 7,
    val eyeStyle: Int = 0,
    val happyAnimation: Int = 0,
    val sadAnimation: Int = 0,
    val rotated180: Boolean = false,
    /** When shaken hard: 0 spirals, 1 wobble, 2 little stars, 3 cross-eyed. */
    val dizzyAnimation: Int = 0,
) {
    fun sanitized(): KeychainSettings = copy(
        intervalSeconds = intervalSeconds.coerceIn(2, 3600),
        brightness = brightness.coerceIn(0, 255),
        motion = motion.coerceIn(1, 10),
        eyeStyle = eyeStyle.coerceIn(0, 3),
        happyAnimation = happyAnimation.coerceIn(0, 3),
        sadAnimation = sadAnimation.coerceIn(0, 3),
        dizzyAnimation = dizzyAnimation.coerceIn(0, 3),
    )
}

/** Keychain status (the firmware's KStatus). */
data class KeychainStatus(
    val mood: Mood,
    val together: Boolean,
    val usb: Boolean,
    val charging: Boolean,
    val batteryLow: Boolean,
    val imuOk: Boolean,
    val oledOk: Boolean,
    /** The screen is on and the eyes are awake. */
    val awake: Boolean,
    /** Seconds since they stopped seeing each other; 0 if together; null if they have not met since boot. */
    val secondsApart: Long?,
    val batteryMv: Int,
    val batteryPercent: Int,
    val partnerRssi: Int,
    val uptimeSeconds: Long,
)

data class KeychainIdentity(
    val protocolVersion: Int,
    val firmwareVersion: String,
    val deviceId: Long,
    val coupleId: Long,
    val storageTotalBytes: Long,
    val storageUsedBytes: Long,
    val maxItems: Int,
)

/** The keychain bonded to this phone. */
data class OwnedKeychain(val address: String, val deviceId: Long, val name: String)

/** Keychain seen over Bluetooth during the search. */
data class FoundKeychain(val address: String, val deviceId: Long, val coupleId: Long, val name: String, val rssi: Int)

enum class LinkKind { USB, BLUETOOTH }

data class KeychainSnapshot(
    val kind: LinkKind,
    val identity: KeychainIdentity,
    val status: KeychainStatus,
    val settings: KeychainSettings,
    val memes: List<DisplayItem>,
)

enum class UpdateStage { PREPARING, SEARCHING, CONNECTING, SENDING, VALIDATING, RESTARTING, DONE }

data class UpdateProgress(val stage: UpdateStage, val fraction: Float = 0f)

sealed interface LinkState {
    /** No keychain has been bonded to this phone yet. */
    data object NotPaired : LinkState
    data object BluetoothOff : LinkState
    /** Waiting for the keychain to be in range. */
    data object Searching : LinkState
    data class Connecting(val kind: LinkKind) : LinkState
    data class Ready(val snapshot: KeychainSnapshot) : LinkState
    /** Updating the firmware; [recovering]: re-installing it after an update that was cut half-way. */
    data class Updating(val progress: UpdateProgress, val recovering: Boolean = false) : LinkState
}

/** Firmware for the Bluetooth update (the application .bin). */
class FirmwarePackage(val name: String, val application: ByteArray)

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Moment (phone clock) when the partner stopped being seen, or null if together or unknown. */
data class Apart(val together: Boolean, val sinceEpochMs: Long?)
